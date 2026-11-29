"""Loads the distro catalog (distros.json).

Adding a new OS later means adding an entry to distros.json, not new code.
"""

from __future__ import annotations

import functools
import json
import re
import signal
import subprocess
import sys
import threading
from collections.abc import Callable
from dataclasses import dataclass, field, replace
from pathlib import Path

from .store import INDEX, LEFTOVER_SUFFIXES, VENTOY

PACKAGE_DIR = Path(__file__).resolve().parent
CATALOG_PATH = PACKAGE_DIR / "distros.json"
LABS_PATH = PACKAGE_DIR / "labs.json"  # shared with the Android app; shown once Labs is on

# A fetched list brings its own patterns, and Python can't stop a match that never finishes, so any
# pattern the built-in lists don't have runs in a helper process that is stopped at this limit. So
# does every match on a publisher's page. The helper's own alarm ends it a moment later, should the
# app be gone by then.
MATCH_TIMEOUT = 2.0
_MATCHER = """import signal, sys
signal.signal(signal.SIGALRM, signal.SIG_DFL)
signal.setitimer(signal.ITIMER_REAL, float(sys.argv[1]))
import json, re
pattern, text, newest = json.load(sys.stdin)
found = (m.group(1) for m in re.finditer(pattern, text))
print(json.dumps(max(found, default=None) if newest else next(found, None)))
"""


class MatchError(ValueError):
    pass


class MatchTimeout(MatchError):
    pass


@functools.cache
def built_in_patterns() -> frozenset[str]:
    return frozenset(img.get("latest_pattern")
                     for path in (CATALOG_PATH, LABS_PATH) if path.is_file()
                     for d in json.loads(path.read_text(encoding="utf-8"))["distros"]
                     for img in d.get("images", []))


def start_helper(limit: float) -> subprocess.Popen:
    """The one place a matching process is started."""
    return subprocess.Popen([sys.executable, "-I", "-S", "-c", _MATCHER, str(limit + 0.5)],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)


def match_build(pattern: str, text: str, newest: bool = False, timeout: float | None = None,
                running: set | None = None, stop: threading.Event | None = None) -> str | None:
    """The pattern's first group in the text (or, with newest, the highest of them all, on a page
    that isn't ours). MatchError when it's broken, MatchTimeout when it doesn't finish in time. The
    helper is in `running` while it works, for another thread to kill after setting `stop`."""
    if not newest and pattern in built_in_patterns():
        return next((m.group(1) for m in re.finditer(pattern, text)), None)
    limit = MATCH_TIMEOUT if timeout is None else timeout
    try:
        with start_helper(limit) as proc:
            try:
                if running is not None:
                    running.add(proc)
                if stop is not None and stop.is_set():
                    proc.kill()
                out = proc.communicate(json.dumps([pattern, text, newest]).encode(), timeout=limit)[0]
            finally:
                proc.kill()
                if running is not None:
                    running.discard(proc)
        if proc.returncode == -signal.SIGALRM:
            raise MatchTimeout(f"the pattern {pattern!r} didn't finish in time")
        if proc.returncode:
            raise MatchError(f"the pattern {pattern!r} couldn't be matched")
        return json.loads(out)
    except subprocess.TimeoutExpired as e:
        raise MatchTimeout(f"the pattern {pattern!r} didn't finish in time") from e
    except OSError as e:
        raise MatchError(f"the pattern {pattern!r} couldn't be matched ({e})") from e


def safe_file_name(url: str) -> bool:
    """Whether the address ends in a name that can be saved as it is: nothing hidden, nothing that
    walks out of the folder, and not one of the image store's own names (its index, Ventoy's folder,
    or the marker that says another image is verified)."""
    name = url.rsplit("/", 1)[-1]
    return (bool(re.fullmatch(r"[A-Za-z0-9_+-][A-Za-z0-9._+-]{0,199}", name))
            and name.lower() not in (INDEX, VENTOY) and not name.lower().endswith(LEFTOVER_SUFFIXES))


def host_of(url: str) -> str | None:
    """The server an address points at; None unless it's plainly written (no user name, backslash,
    space or escape that two readers could take differently)."""
    m = re.fullmatch(r"https?://([A-Za-z0-9.-]+)(?::\d+)?(?:[/?#][!-\[\]-~]*)?", url)
    return m.group(1).lower() if m else None


@dataclass(frozen=True)
class ImageSource:
    label: str
    iso_url: str
    checksum_url: str | None  # None when the publisher has no checksum (SteamOS)
    signature_url: str | None
    require_signature: bool
    # Publishers with no "latest" link (CachyOS names each build by date): a page to read and a
    # pattern whose first group is the build, newest sorting last. It must match iso_url too, so
    # the newest build found on the page can replace the known one in the URLs.
    latest_page: str | None = None
    latest_pattern: str | None = None
    # What a fetched pattern found in iso_url when the list was checked, so it is never matched again.
    found: str | None = field(default=None, compare=False)

    @property
    def filename(self) -> str:
        return self.iso_url.rstrip("/").rsplit("/", 1)[-1]

    @property
    def build(self) -> str | None:
        try:
            return self.found or (
                match_build(self.latest_pattern, self.iso_url) if self.latest_pattern else None)
        except (MatchError, re.error, IndexError):
            return None

    def at(self, build: str) -> ImageSource:
        """The same source pointed at another build."""
        known = self.build
        swap = lambda u: u.replace(known, build) if u else u  # noqa: E731
        return replace(self, iso_url=swap(self.iso_url), checksum_url=swap(self.checksum_url),
                       found=build if self.found else None)


@dataclass(frozen=True)
class Distro:
    id: str
    name: str
    edition: str
    enabled: bool
    min_drive_gb: int
    public_key: Path | None
    images: list[ImageSource] = field(default_factory=list)
    format: str = "iso"
    # How the desktop app makes the drive: "copy" lays out partitions and copies the ISO's
    # files (no password); "raw" writes the image byte for byte, which Linux only allows
    # after the admin password (SteamOS's disk image, CachyOS's ISO).
    write: str = "copy"
    # What to do after booting the drive, and anything to know before erasing it.
    install_steps: list[str] = field(default_factory=list)
    warning: str | None = None
    labs: bool = False

    @property
    def needs_password(self) -> bool:
        return self.write == "raw"


class CatalogError(ValueError):
    pass


def load_catalog(path: Path = CATALOG_PATH) -> list[Distro]:
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    if data.get("schema") != 1:
        raise CatalogError(f"Unsupported catalog schema: {data.get('schema')!r}")

    distros: list[Distro] = []
    seen: set[str] = set()
    for raw in data["distros"]:
        if raw["id"] in seen:
            raise CatalogError(f"Duplicate distro id: {raw['id']}")
        seen.add(raw["id"])
        distros.append(parse_entry(raw))
    return distros


def parse_entry(raw: dict, find: Callable[[str, str], str | None] | None = None) -> Distro:
    """`find(pattern, url)` stands in for the matching of each image's own build."""
    images = [
        ImageSource(
            label=img["label"],
            iso_url=img["iso_url"],
            checksum_url=img.get("checksum_url"),
            signature_url=img.get("signature_url"),
            require_signature=bool(img.get("require_signature", False)),
            latest_page=img.get("latest_page"),
            latest_pattern=img.get("latest_pattern"),
        )
        for img in raw.get("images", [])
    ]
    for img in images:
        if bool(img.latest_page) != bool(img.latest_pattern):
            raise CatalogError(f"{raw['id']}: latest_page and latest_pattern go together")
    if find:
        images = [replace(i, found=find(i.latest_pattern, i.iso_url)) if i.latest_pattern else i
                  for i in images]
    for img in images:
        if img.latest_pattern and not (img.found if find else img.build):
            raise CatalogError(f"{raw['id']}: latest_pattern doesn't match its own iso_url")
        for url in (img.iso_url, img.checksum_url, img.signature_url, img.latest_page):
            if url is not None and not url.startswith("https://"):
                raise CatalogError(f"{raw['id']}: only https URLs are allowed ({url})")
        if img.require_signature and not img.signature_url:
            raise CatalogError(f"{raw['id']}: require_signature set but no signature_url")

    key = raw.get("public_key")
    key_path = (PACKAGE_DIR / key) if key else None
    if any(i.require_signature for i in images) and (key_path is None or not key_path.is_file()):
        raise CatalogError(f"{raw['id']}: signature required but public key missing")
    if raw.get("enabled") and not images:
        raise CatalogError(f"{raw['id']}: enabled but has no images")

    return Distro(
        id=raw["id"],
        name=raw["name"],
        edition=raw.get("edition", ""),
        enabled=bool(raw.get("enabled", False)),
        format=raw.get("format", "iso"),
        write="raw" if raw.get("format", "iso") != "iso" or raw.get("write") == "raw" else "copy",
        install_steps=list(raw.get("install_steps", [])),
        warning=raw.get("warning"),
        min_drive_gb=int(raw.get("min_drive_gb", 16)),
        public_key=key_path,
        images=images,
    )


def load_labs(path: Path = LABS_PATH) -> list[Distro]:
    """Labs systems (Batocera, SystemRescue): hidden until Labs is turned on. Empty if the file is missing."""
    if not Path(path).is_file():
        return []
    return [replace(d, labs=True) for d in load_catalog(path) if d.enabled]


def load_boot_menu(path: Path = CATALOG_PATH) -> list[str]:
    """How to open the boot menu on common handhelds; the same for every system."""
    return list(json.loads(Path(path).read_text(encoding="utf-8")).get("boot_menu", []))


def install_guide(distro: Distro, boot_menu: list[str] | None = None) -> str:
    """Plain-text "what now" for a finished drive: opening the boot menu, then the installer."""
    menu = load_boot_menu() if boot_menu is None else boot_menu
    parts = []
    if menu:
        parts.append("Open the boot menu:\n" + "\n".join(f"- {line}" for line in menu))
    if distro.install_steps:
        parts.append("Then:\n" + "\n".join(f"{i}. {s}" for i, s in enumerate(distro.install_steps, 1)))
    return "\n\n".join(parts)


def get_distro(distro_id: str, catalog: list[Distro] | None = None,
               labs: list[Distro] | None = None) -> Distro:
    catalog = catalog if catalog is not None else load_catalog()
    for d in catalog + (load_labs() if labs is None else labs):
        if d.id == distro_id:
            return d
    raise KeyError(distro_id)
