"""The list of systems, fetched from the repo on GitHub so a changed address or a new system needs no
app update. A fetched list is checked entry by entry against the built-in one before it is used; the
rules are in docs/designs/briefs/catalog-refresh-spec.md and the Android app follows them too."""

from __future__ import annotations

import hashlib
import http.client
import json
import os
import re
import socket
import sys
import tempfile
import threading
import time
import urllib.request
from collections.abc import Callable
from dataclasses import dataclass, replace
from pathlib import Path

from . import __version__, config
from .config import Distro, host_of
from .download import USER_AGENT

BASE_URL = "https://raw.githubusercontent.com/Ravenor907/Handheld-Forge/main/handheld_forge"
MAIN, LABS = "distros.json", "labs.json"
CAP = 256 * 1024
TIMEOUT = 10.0  # for the whole fetch of one file
DAY = 24 * 60 * 60
FORMATS = {"iso", "raw-bz2", "raw-gz", "raw-xz"}
ADDRESSES = ("iso_url", "checksum_url", "signature_url", "latest_page")


@dataclass(frozen=True)
class Lists:
    main: list[Distro]
    labs: list[Distro]
    boot_menu: list[str]


def data_dir() -> Path:
    base = os.environ.get("XDG_DATA_HOME") or str(Path.home() / ".local/share")
    return Path(base) / "handheld-forge"


def built_in() -> Lists:
    return Lists(config.load_catalog(), config.load_labs(), config.load_boot_menu())


def _addresses(d: Distro) -> list[str]:
    return [u for i in d.images for u in (i.iso_url, i.checksum_url, i.signature_url, i.latest_page) if u]


def _showable(v) -> bool:
    """False for text with half a character in it, which the window can't draw."""
    try:
        json.dumps(v, ensure_ascii=False).encode("utf-8")
        return True
    except UnicodeEncodeError:
        return False


def _strings(v) -> bool:
    return isinstance(v, list) and all(isinstance(x, str) for x in v) and _showable(v)


def _well_formed(raw: dict) -> bool:
    """The types and sizes the built-in lists can be trusted to have and a fetched one can't."""
    def text(d: dict, *keys: str, needed: bool = False) -> bool:
        return all(isinstance(d.get(k), str) or (not needed and d.get(k) is None) for k in keys)

    images = raw.get("images", [])
    if not (_showable(raw) and text(raw, "id", "name", needed=True)
            and text(raw, "edition", "warning", "public_key", "write")
            and raw.get("format", "iso") in FORMATS and _strings(raw.get("install_steps", []))
            and isinstance(images, list) and all(isinstance(i, dict) for i in images)):
        return False
    gb = raw.get("min_drive_gb", 16)
    if type(gb) is not int or not 1 <= gb <= 4096:
        return False
    for img in images:
        if not (text(img, "label", "iso_url", needed=True) and text(img, *ADDRESSES, "latest_pattern")):
            return False
        if len(img.get("latest_pattern") or "") > 200:
            return False
        if any(len(u) > 2000 or not host_of(u) for u in (img.get(k) for k in ADDRESSES) if u is not None):
            return False
    return True


def _entry(raw: dict, known: dict[str, Distro], find: Callable) -> Distro | None:
    """One fetched entry, or None (or an exception) when it must be dropped."""
    if not _well_formed(raw):
        return None
    d = config.parse_entry(raw, find)  # the built-in loader's own checks
    if not all(config.safe_file_name(i.iso_url) for i in d.images):
        return None
    key = raw.get("public_key")
    if key is not None and not (re.fullmatch(r"keys/[A-Za-z0-9_-]+\.pub", key) and d.public_key.is_file()):
        return None
    old = known.get(d.id)
    if old is None:
        return d
    # How the drive is written, and what is said before erasing it, stay as built in.
    if (d.format, d.write) != (old.format, old.write) or (old.warning and not (d.warning or "").strip()):
        return None
    if d.min_drive_gb < old.min_drive_gb:
        return None
    if old.images and old.images[0].require_signature:
        signed = [i.require_signature for i in old.images]
        if d.public_key != old.public_key or any(
                not img.require_signature and (i >= len(signed) or signed[i])
                for i, img in enumerate(d.images)):
            return None
    if any(was.checksum_url and not new.checksum_url for new, was in zip(d.images, old.images, strict=False)):
        return None
    hosts = {host_of(u) for u in _addresses(old)}
    return d if all(host_of(u) in hosts for u in _addresses(d)) else None


@dataclass(frozen=True)
class _Checked:
    distros: list[Distro]
    boot_menu: list[str] | None
    text: str  # what to save: dropped entries are cut down to their id, so they cost nothing again


class _Finder:
    """Each entry's own build, for one file. Built-in patterns are matched here. Others are looked up
    in what a saved copy recorded; for a fetched file they run in helpers that share one time budget,
    and MatchTimeout means the file is to be thrown away."""

    def __init__(self, recorded: list | None, stop: threading.Event | None, running: set | None) -> None:
        self.saved = recorded is not None
        self.found = {(p, u): b for p, u, b in recorded or ()}
        self.stop, self.running = stop or threading.Event(), running
        self.left = config.MATCH_TIMEOUT

    def __call__(self, pattern: str, url: str) -> str | None:
        if pattern in config.built_in_patterns():
            return config.match_build(pattern, url)
        if not self.saved and (pattern, url) not in self.found:
            if self.left <= 0 or self.stop.is_set():
                raise config.MatchTimeout("out of time")
            start = time.monotonic()
            try:
                self.found[pattern, url] = config.match_build(
                    pattern, url, timeout=self.left, running=self.running, stop=self.stop)
            finally:  # a match that fails has used its time too
                self.left -= time.monotonic() - start
        return self.found.get((pattern, url))


def check(text: str, shipped: list[Distro], other: list[Distro], saved: bool = False,
          stop: threading.Event | None = None, running: set | None = None) -> _Checked | None:
    """A list held against the built-in ones, or None for a file to throw away. `shipped` is the
    built-in list of the same file, `other` the one of the other file. A dropped entry with an id in
    `shipped` is replaced by the built-in entry. A `saved` copy starts no process; a fetched one is
    given up when `stop` is set."""
    try:
        data = json.loads(text)
        if data.get("schema") != 1:
            return None
        known = {d.id: d for d in other + shipped}
        elsewhere = {d.id for d in other}
        fallback = {d.id: d for d in shipped}
        find = _Finder(data["found"] if saved else None, stop, running)
        distros, kept, seen, usable = [], [], set(), False
        for raw in data["distros"]:
            if find.stop.is_set():
                return None
            distro_id = raw.get("id") if isinstance(raw, dict) else None
            if not isinstance(distro_id, str) or distro_id in seen:
                continue
            seen.add(distro_id)
            try:
                entry = None if distro_id in elsewhere else _entry(raw, known, find)
            except config.MatchTimeout:
                raise
            except Exception:  # noqa: BLE001 - whatever is wrong with it, only this entry goes
                entry = None
            kept.append(raw if entry else {"id": distro_id})
            usable = usable or bool(entry and entry.enabled)
            if entry or distro_id in fallback:
                distros.append(entry or fallback[distro_id])
        if not usable:
            return None
        menu = data.get("boot_menu")
        menu = menu if _strings(menu) else None
        found = [[p, u, b] for (p, u), b in find.found.items() if b]
        return _Checked(distros, menu, json.dumps(
            {"schema": 1, "boot_menu": menu, "distros": kept, "found": found}))
    except Exception:  # noqa: BLE001 - not JSON, not a list of systems, nested too deep, out of time
        return None


def _digest(version: str, when: str, body: bytes) -> str:
    return hashlib.sha256(f"{version} {when}\n".encode() + body).hexdigest()


class _NoRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None  # nothing but the two files is fetched


def _hang_up(socks: list[socket.socket]) -> None:
    for s in list(socks):
        try:
            s.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass


class CatalogRefresh:
    def __init__(self, directory: Path | None = None, base_url: str = BASE_URL,
                 version: str = __version__, now: Callable[[], float] = time.time,
                 timeout: float = TIMEOUT, log: Callable[[str], None] | None = None) -> None:
        self.dir = directory or data_dir()
        self.base_url, self.version, self.now, self.timeout = base_url, version, now, timeout
        self.log = log or (lambda m: print(m, file=sys.stderr))
        self._stop = threading.Event()
        self._socks: list[socket.socket] = []
        self._helpers: set = set()  # matching processes at work

    def load(self) -> Lists:
        """The saved lists where they are still good, else the built-in ones. Never touches the network."""
        shipped = built_in()
        main = self._checked(MAIN, shipped.main, shipped.labs)
        labs = self._checked(LABS, shipped.labs, shipped.main)
        regular = main.distros if main else shipped.main
        ids = {d.id for d in regular}
        return Lists(
            regular,
            [replace(d, labs=True) for d in (labs.distros if labs else shipped.labs)
             if d.enabled and d.id not in ids],
            (main and main.boot_menu) or shipped.boot_menu,
        )

    def refresh_if_due(self) -> bool:
        saved = self._saved(MAIN)
        # A time in the future means the clock was set back: don't wait for it to catch up.
        return (saved is None or not 0 <= self.now() - saved[0] <= DAY) and self.fetch()

    def fetch(self) -> bool:
        """Fetches, checks and saves. True when the main list was good and is saved. Blocking."""
        shipped = built_in()
        if not self._fetch_one(MAIN, shipped.main, shipped.labs):
            return False
        self._fetch_one(LABS, shipped.labs, shipped.main)
        return True

    def cancel(self) -> None:
        """Ends a fetch that's under way, from another thread; nothing more is saved."""
        self._stop.set()
        _hang_up(self._socks)
        for helper in list(self._helpers):
            helper.kill()

    def _checked(self, name: str, shipped: list[Distro], other: list[Distro]) -> _Checked | None:
        saved = self._saved(name)
        return check(saved[1], shipped, other, saved=True) if saved else None

    def _saved(self, name: str) -> tuple[float, str] | None:
        """(time fetched, text). The first line is "<app version> <time> <SHA-256 of the rest and
        those two>"; another version's copy is ignored, a damaged one deleted."""
        path = self.dir / name
        try:
            data = path.read_bytes()
        except OSError:
            return None
        try:
            first, body = data.split(b"\n", 1)
            version, when, digest = first.decode().split(" ")
            if digest == _digest(version, when, body):
                return (float(when), body.decode()) if version == self.version else None
        except ValueError:
            pass
        self.log(f"The saved {name} is damaged; using the built-in list")
        try:
            path.unlink(missing_ok=True)
        except OSError:
            pass
        return None

    def _fetch_one(self, name: str, shipped: list[Distro], other: list[Distro]) -> bool:
        try:
            checked = check(self._download(f"{self.base_url}/{name}"), shipped, other,
                            stop=self._stop, running=self._helpers)
            if checked is None:
                raise ValueError("not a usable list")
            if self._stop.is_set():
                return False
            self.dir.mkdir(parents=True, exist_ok=True)
            fd, tmp = tempfile.mkstemp(suffix=".tmp", dir=self.dir)
            try:
                when, body = str(self.now()), checked.text.encode()
                with os.fdopen(fd, "wb") as f:
                    f.write(f"{self.version} {when} {_digest(self.version, when, body)}\n".encode() + body)
                os.replace(tmp, self.dir / name)
            finally:
                Path(tmp).unlink(missing_ok=True)
            return True
        except (OSError, ValueError, http.client.HTTPException) as e:
            if not self._stop.is_set():
                self.log(f"Couldn't refresh {name}: {e}")
            return False

    def _download(self, url: str) -> str:
        """The whole file within the time limit: the connection is shut at the deadline, so a server
        that sends a byte now and then can't stretch it."""
        mine: list[socket.socket] = []  # this download's; self._socks has every one, for cancel()
        late, stop, every = threading.Event(), self._stop, self._socks

        def open_socket(address, timeout=None, source_address=None):
            """As socket.create_connection, but each socket can be shut from outside before it starts
            to connect. The copy kept for that stays good once TLS has taken the socket over."""
            error: OSError = OSError("the server has no address")
            for family, kind, proto, _, target in socket.getaddrinfo(*address, type=socket.SOCK_STREAM):
                sock = None
                try:
                    sock = socket.socket(family, kind, proto)
                    mine.append(sock.dup())
                    every.append(mine[-1])
                    sock.settimeout(timeout)
                    if not (late.is_set() or stop.is_set()):
                        sock.connect(target)
                    if late.is_set() or stop.is_set():  # decided while still connecting
                        raise TimeoutError("timed out")
                    return sock
                except OSError as e:
                    error = e
                    if sock:
                        sock.close()
            raise error

        def recorded(kind):
            class Connection(kind):
                def __init__(self, *args, **more):
                    super().__init__(*args, **more)
                    self._create_connection = open_socket  # what connect() calls, before any TLS
            return Connection

        class Http(urllib.request.HTTPHandler):
            def http_open(self, req):
                return self.do_open(recorded(http.client.HTTPConnection), req)

        class Https(urllib.request.HTTPSHandler):
            def https_open(self, req):
                return self.do_open(recorded(http.client.HTTPSConnection), req)

        timer = threading.Timer(self.timeout, lambda: (late.set(), _hang_up(mine)))
        timer.daemon = True
        timer.start()
        try:
            opener = urllib.request.build_opener(_NoRedirects, Http, Https)
            request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
            with opener.open(request, timeout=self.timeout) as r:
                if r.status != 200:
                    raise ValueError(f"the server answered {r.status}")
                out = bytearray()
                while not self._stop.is_set() and (chunk := r.read1(8192)):
                    out += chunk
                    if len(out) > CAP:
                        raise ValueError(f"larger than {CAP} bytes")
            if late.is_set():
                raise TimeoutError("timed out")
            return out.decode("utf-8")
        finally:
            timer.cancel()
            for s in mine:
                every.remove(s)
                s.close()
