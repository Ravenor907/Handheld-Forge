"""The list of systems fetched from GitHub (docs/designs/briefs/catalog-refresh-spec.md).
A local web server stands in for GitHub; nothing here touches the network or the real home folder."""

import copy
import http.server
import json
import os
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

from handheld_forge import catalog_refresh, cli, config, download
from handheld_forge.catalog_refresh import CatalogRefresh
from handheld_forge.config import ImageSource

MAIN = json.loads(config.CATALOG_PATH.read_text("utf-8"))
LABS = json.loads(config.LABS_PATH.read_text("utf-8"))
SLOW_PATTERN = r"(a+)+$"
FILES: dict[str, object] = {}  # path -> bytes, an HTTP status, "drip", "hang" or "redirect"
HITS: list[str] = []
RELEASE = threading.Event()  # lets "hang" and "drip" handlers go when a test ends


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        HITS.append(self.path)
        body = FILES.get(self.path, 404)
        try:
            if body == "hang":
                RELEASE.wait(10)
            elif body == "drip":
                self.send_response(200)
                self.end_headers()
                for _ in range(60):  # six seconds at most, so a missing limit fails and not hangs
                    if RELEASE.wait(0.1):
                        break
                    self.wfile.write(b" ")
            elif body == "redirect":
                self.send_response(302)
                self.send_header("Location", "/elsewhere")
                self.end_headers()
            elif isinstance(body, int):
                self.send_error(body)
            else:
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
        except OSError:
            pass  # the app hung up


def entry(distro_id, data=MAIN):
    return copy.deepcopy(next(d for d in data["distros"] if d["id"] == distro_id))


def new_system(distro_id="newos", **more):
    return {"id": distro_id, "name": "New OS", "enabled": True, "images": [
        {"label": "ISO", "iso_url": "https://new.example/new.iso"}], **more}


def listing(*entries, **more):
    return {"schema": 1, "distros": list(entries), **more}


class Base(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.server.daemon_threads = True
        cls.base = f"http://127.0.0.1:{cls.server.server_port}"
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def setUp(self):
        FILES.clear()
        HITS.clear()
        RELEASE.clear()
        self.addCleanup(RELEASE.set)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)
        env = mock.patch.dict(os.environ, {
            "XDG_DATA_HOME": tmp.name, "XDG_CONFIG_HOME": tmp.name, "XDG_CACHE_HOME": tmp.name,
            "NO_PROXY": "*", "no_proxy": "*"})
        env.start()
        self.addCleanup(env.stop)
        self.clock = 1_000_000.0
        self.logs: list[str] = []

    def refresh(self, **more) -> CatalogRefresh:
        args = {"base_url": self.base, "now": lambda: self.clock, "log": self.logs.append}
        return CatalogRefresh(self.tmp / "saved", **{**args, **more})

    def serve(self, main, labs=None):
        FILES["/distros.json"] = main if isinstance(main, (bytes, int, str)) else json.dumps(main).encode()
        FILES["/labs.json"] = json.dumps(labs or LABS).encode()

    def fetched(self, *entries, labs=None):
        """The lists after fetching these entries, as the next start would see them. A good new
        system rides along, so the file is never thrown away whole."""
        self.serve(listing(*entries, new_system("companion")), labs)
        self.assertTrue(self.refresh().fetch(), self.logs)
        return self.refresh().load()

    def by_id(self, lists):
        return {d.id: d for d in lists.main}

    def assert_built_in(self, changed):
        """Fetching this entry for a built-in system leaves the built-in one in use."""
        got = self.by_id(self.fetched(changed))[changed["id"]]
        self.assertEqual(self.by_id(catalog_refresh.built_in())[changed["id"]], got, changed)


class FetchTests(Base):
    def test_good_list_replaces_the_built_in_one(self):
        steam = entry("steamos")
        url = "https://steamdeck-images.steamos.cloud/recovery/other.img.bz2"
        steam["images"][0]["iso_url"] = url
        lists = self.fetched(steam, labs=listing(new_system("newlab")))
        self.assertEqual(["steamos", "companion"], [d.id for d in lists.main])  # left out is not shown
        self.assertEqual(url, self.by_id(lists)["steamos"].images[0].iso_url)
        self.assertEqual([("newlab", True)], [(d.id, d.labs) for d in lists.labs])
        self.assertEqual(catalog_refresh.built_in().boot_menu, lists.boot_menu)  # none sent
        self.assertEqual(["/distros.json", "/labs.json"], HITS)

    def test_boot_menu_comes_with_the_list(self):
        self.serve(listing(new_system(), boot_menu=["Hold the new button."]))
        self.assertTrue(self.refresh().fetch())
        self.assertEqual(["Hold the new button."], self.refresh().load().boot_menu)

    def test_nothing_saved_for_a_bad_file(self):
        good = json.dumps(listing(new_system())).encode()
        bad = [b"not json", b"[" * 100_000, json.dumps({"schema": 2, "distros": [new_system()]}).encode(),
               good + b" " * (256 * 1024), json.dumps(listing(new_system(enabled=False))).encode(),
               json.dumps(listing({"id": "steamos"})).encode(),  # only a built-in fallback is left
               500, 404, "redirect", "hang"]
        for body in bad:
            self.logs.clear()
            self.serve(body)
            self.assertFalse(self.refresh(timeout=0.5).fetch(), str(body)[:60])
            self.assertEqual(catalog_refresh.built_in(), self.refresh().load())
            self.assertFalse((self.tmp / "saved/distros.json").exists())
            self.assertEqual(1, len(self.logs), self.logs)
        self.assertNotIn("/elsewhere", HITS)

    def test_a_server_that_drips_stops_at_the_limit(self):
        self.serve("drip")
        start = time.monotonic()
        self.assertFalse(self.refresh(timeout=0.5).fetch())
        self.assertLess(time.monotonic() - start, 2)
        self.assertFalse((self.tmp / "saved/distros.json").exists())

    def test_two_fetches_at_once_keep_their_own_limits(self):
        """The start-up fetch and an asked one can overlap: one running out of time leaves the other be."""
        self.serve("drip")
        refresh = self.refresh(timeout=1.5)
        first = threading.Thread(target=refresh.fetch)
        start = time.monotonic()
        first.start()
        time.sleep(0.7)
        second = time.monotonic()
        self.assertFalse(refresh.fetch())
        self.assertGreater(time.monotonic() - second, 1.3)
        first.join(3)
        self.assertLess(time.monotonic() - start, 4)

    def test_once_a_day_and_when_asked(self):
        self.serve(listing(new_system()))
        self.assertTrue(self.refresh().refresh_if_due())
        self.clock += 23 * 3600
        self.assertFalse(self.refresh().refresh_if_due())
        self.assertEqual(2, len(HITS))
        self.assertTrue(self.refresh().fetch())  # asked for
        self.assertEqual(4, len(HITS))
        self.clock += 25 * 3600
        self.assertTrue(self.refresh().refresh_if_due())
        self.assertEqual(6, len(HITS))
        self.clock -= 3600  # the clock was set back
        self.assertTrue(self.refresh().refresh_if_due())

    def test_a_bad_labs_file_only_logs(self):
        self.serve(listing(new_system()))
        FILES["/labs.json"] = b"nope"
        self.assertTrue(self.refresh().fetch())
        self.assertEqual(catalog_refresh.built_in().labs, self.refresh().load().labs)
        self.assertEqual(1, len(self.logs))

    def test_saved_copy_from_another_version_is_ignored(self):
        self.serve(listing(new_system()))
        self.assertTrue(self.refresh(version="0.9").fetch())
        self.assertEqual("newos", self.refresh(version="0.9").load().main[0].id)
        self.assertEqual(catalog_refresh.built_in(), self.refresh().load())
        self.assertTrue(self.refresh().refresh_if_due())

    def test_the_command_line_uses_the_saved_list(self):
        self.serve(listing(new_system()))
        self.assertTrue(CatalogRefresh(base_url=self.base).fetch())  # the app's own data folder
        self.assertTrue((self.tmp / "handheld-forge/distros.json").is_file())
        with mock.patch("builtins.print") as printed:
            self.assertEqual(0, cli.main(["distros"]))
        self.assertIn("newos", str(printed.call_args_list))


class EntryTests(Base):
    def test_one_bad_entry_is_dropped_alone(self):
        for broken in ({"format": "raw-zip"}, {"name": 5}, {"install_steps": [1]}, {"images": "x"}):
            lists = self.fetched(new_system(**broken, distro_id="bad"), new_system("good"))
            self.assertEqual(["good", "companion"], [d.id for d in lists.main], broken)
        http_one = entry("steamos")
        http_one["images"][0]["iso_url"] = http_one["images"][0]["iso_url"].replace("https", "http")
        self.assert_built_in(http_one)
        self.assert_built_in({**entry("steamos"), "format": "raw-zip"})

    def test_text_that_cannot_be_shown(self):
        self.serve(listing(new_system("bad", name="\ud800"), new_system(), boot_menu=["\udfff"]))
        self.assertTrue(self.refresh().fetch())
        lists = self.refresh().load()
        self.assertEqual(["newos"], [d.id for d in lists.main])
        self.assertEqual(catalog_refresh.built_in().boot_menu, lists.boot_menu)

    def test_signature_downgrade(self):
        unsigned = entry("bazzite-deck")
        unsigned["images"][0]["require_signature"] = False
        self.assert_built_in(unsigned)
        (self.tmp / "other.pub").write_text("x")
        for key in ("keys/other.pub", None, "keys/../distros.json"):
            self.assert_built_in({**entry("bazzite-deck"), "public_key": key})
        added = entry("bazzite-deck")
        added["images"].append(dict(added["images"][1]))
        self.assert_built_in(added)
        self.assert_built_in({**entry("steamos"), "public_key": "keys/../distros.json"})

    def test_a_dropped_checksum_or_another_host(self):
        cachy = entry("cachyos-handheld")
        cachy["images"][0]["checksum_url"] = None
        self.assert_built_in(cachy)
        for distro_id, field in (("steamos", "iso_url"), ("cachyos-handheld", "latest_page"),
                                 ("bazzite-deck", "signature_url")):
            moved = entry(distro_id)
            url = moved["images"][0][field]
            for other in ("https://evil.example/" + url.split("/", 3)[3],
                          url.replace("https://", "https://x@"), url.replace("https://", "https://x\\@")):
                moved["images"][0][field] = other
                self.assert_built_in(moved)
        self.assertEqual("new.example", config.host_of(self.fetched().main[0].images[0].iso_url))

    def test_min_drive_gb(self):
        for bad in (4294967296, 0, -1, 16.5, True, "16"):
            self.assert_built_in({**entry("steamos"), "min_drive_gb": bad})
            self.assertNotIn("bad", self.by_id(self.fetched(new_system("bad", min_drive_gb=bad))))
        self.assert_built_in({**entry("bazzite-deck"), "min_drive_gb": 8})
        self.assertEqual(64, self.by_id(self.fetched({**entry("steamos"), "min_drive_gb": 64}))
                         ["steamos"].min_drive_gb)

    def test_ids_stay_in_their_own_file(self):
        batocera = entry("batocera", LABS)
        lists = self.fetched(batocera, labs=listing(batocera, entry("steamos"), new_system("companion"),
                                                    new_system("newlab")))
        self.assertEqual(["companion"], [d.id for d in lists.main])
        # steamos is a regular id; companion is already a regular system.
        self.assertEqual(["batocera", "newlab"], [d.id for d in lists.labs])

    def test_too_long(self):
        long_pattern = new_system("p", images=[{
            "label": "a", "iso_url": "https://new.example/1.iso", "latest_page": "https://new.example/",
            "latest_pattern": r"(\d)" + "x?" * 99}])
        self.assertEqual(202, len(long_pattern["images"][0]["latest_pattern"]))
        url = "https://new.example/".ljust(2001, "a")
        long_url = new_system("u", images=[{"label": "a", "iso_url": url}])
        self.assertEqual(["companion"], [d.id for d in self.fetched(long_pattern, long_url).main])


class PatternTests(Base):
    def setUp(self):
        super().setUp()
        quick = mock.patch.object(config, "MATCH_TIMEOUT", 0.5)
        quick.start()
        self.addCleanup(quick.stop)

    def look_up(self, img, page):
        with mock.patch.object(download, "fetch_text", return_value=page):
            return download.newest_build(img, self.logs.append)

    def test_an_ordinary_newer_build_is_used(self):
        img = ImageSource("a", "https://a.example/os-1.iso", "https://a.example/os-1.sha", None, False,
                          "https://a.example/", r"os-(\d+)\.iso")
        self.assertEqual("https://a.example/os-3.iso", self.look_up(img, "os-2.iso os-3.iso").iso_url)

    def test_the_build_never_changes_the_server(self):
        img = ImageSource("a", "https://a.example/os.iso", "https://a.example/os.sha", None, False,
                          "https://a.example/", r"https://([a-z]+)\.example/os\.iso")
        self.assertEqual(img, self.look_up(img, "https://evil.example/os.iso"))
        self.assertEqual(1, len(self.logs))

    def test_patterns_that_never_finish(self):
        bad = new_system("bad", images=[{
            "label": "a", "iso_url": "https://new.example/" + "a" * 40 + "!",
            "latest_page": "https://new.example/", "latest_pattern": SLOW_PATTERN}])
        start = time.monotonic()
        self.assertEqual(["companion"], [d.id for d in self.fetched(bad).main])
        self.assertLess(time.monotonic() - start, 5)
        self.assertNotIn("a" * 40, (self.tmp / "saved/distros.json").read_text())  # costs nothing next start
        for pattern, page in ((r"os-(a+)+$", "os-" + "a" * 40 + "!"),
                              (r"os-(a|a)*x", "os-" + "a" * 3_000_000)):  # deep backtracking
            img = ImageSource("a", "https://a.example/os-a", None, None, False, "https://a.example/", pattern)
            img_build = mock.patch.object(ImageSource, "build", "a")
            self.logs.clear()
            start = time.monotonic()
            with img_build:
                self.assertEqual(img, self.look_up(img, page))
            self.assertLess(time.monotonic() - start, 5)
            self.assertEqual(1, len(self.logs), self.logs)

    def test_many_slow_entries_share_one_budget(self):
        slow = [new_system(f"s{i}", images=[{
            "label": "a", "iso_url": "https://new.example/" + "a" * 40 + f"!{i}",
            "latest_page": "https://new.example/", "latest_pattern": SLOW_PATTERN}]) for i in range(20)]
        with mock.patch.object(catalog_refresh, "MATCH_BUDGET", 1):
            start = time.monotonic()
            self.assertEqual(["companion"], [d.id for d in self.fetched(*slow).main])
        self.assertLess(time.monotonic() - start, 5)


try:
    import PySide6  # noqa: F401
    HAVE_QT = True
except ImportError:
    HAVE_QT = False


@unittest.skipUnless(HAVE_QT, "PySide6 not installed")
class WindowTests(Base):
    def setUp(self):
        super().setUp()
        os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
        from PySide6.QtWidgets import QApplication

        from handheld_forge import gui

        self.gui = gui
        self.app = QApplication.instance() or QApplication([])
        self.app.setStyleSheet(gui.STYLE)
        drives = mock.patch.object(gui, "list_drives", return_value=[])
        drives.start()
        self.addCleanup(drives.stop)

    def window(self, **more):
        w = self.gui.MainWindow(self.refresh(**more))
        w.show()
        self.addCleanup(w.close)
        return w

    def settle(self, w):
        end = time.monotonic() + 5
        while w._fetches and time.monotonic() < end:
            self.app.processEvents()
            time.sleep(0.01)
        self.assertFalse(w._fetches)

    def tiles(self, w):
        return [t.property("distro") for t in w.system_tiles if t.tag != "Labs"]

    def test_the_window_builds_when_the_fetch_fails(self):
        w = self.window(base_url="http://127.0.0.1:1")
        w.refresh_catalog(asked=False)
        self.assertEqual("bazzite-deck", w._distro().id)
        self.settle(w)
        self.assertEqual("bazzite-deck", w._distro().id)
        self.assertEqual(1, len(self.logs))

    def test_closing_leaves_no_thread(self):
        self.serve("hang")
        w = self.window()
        start = time.monotonic()
        w.refresh_catalog(asked=False)
        self.assertLess(time.monotonic() - start, 0.5)  # start-up doesn't wait
        thread = w._fetches[0].thread
        while not HITS:
            time.sleep(0.01)
        w.close()
        self.assertFalse(thread.is_alive())

    def test_asked_takes_effect_at_once_and_automatic_at_next_start(self):
        steam = entry("steamos")
        steam["name"] = "SteamOS 4"
        self.serve(listing(entry("bazzite-deck"), steam, new_system()), listing(new_system("newlab")))
        w = self.window()
        w.refresh_catalog(asked=False)
        self.settle(w)
        self.assertEqual(["bazzite-deck", "steamos", "cachyos-handheld"], self.tiles(w))
        self.assertEqual(["bazzite-deck", "steamos", "newos"], self.tiles(self.window()))  # next start

        w.os_group.buttons()[0].setChecked(True)
        next(t for t in w.system_tiles if t.property("distro") == "steamos").setChecked(True)
        w.refresh_catalog(asked=True)
        self.settle(w)
        self.assertEqual(["bazzite-deck", "steamos", "newos"], self.tiles(w))
        self.assertEqual("SteamOS 4", w._distro().name)  # the same system stays picked
        self.assertEqual(["newlab"], [d.id for d in w.labs_systems])

        # The picked system goes away, with its confirm screen open.
        next(t for t in w.system_tiles if t.property("distro") == "newos").setChecked(True)
        w.stack.setCurrentWidget(w.confirm_page)
        self.serve(listing(entry("steamos")))
        w.refresh_catalog(asked=True)
        self.settle(w)
        self.assertIs(w.choose_page, w.stack.currentWidget())
        self.assertEqual("steamos", w._distro().id)

    def test_nothing_changes_under_a_running_job(self):
        self.serve(listing(new_system()))
        w = self.window()
        w.thread = object()
        w.refresh_catalog(asked=True)
        self.settle(w)
        self.assertEqual(3, len(self.tiles(w)))
        w.thread = None

    def test_check_for_updates_also_reads_the_list(self):
        self.serve(listing(new_system()))
        w = self.window()
        with mock.patch.object(self.gui.subprocess, "Popen") as popen:
            next(a for a in w.app_menu_btn.menu().actions() if a.text() == "Check for updates").trigger()
        self.settle(w)
        self.assertEqual(1, popen.call_count)
        self.assertEqual(["newos"], self.tiles(w))


if __name__ == "__main__":
    unittest.main()
