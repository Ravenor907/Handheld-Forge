"""Command line interface. Running with no arguments opens the GUI."""

from __future__ import annotations

import argparse
import sys
import time

from . import APP_NAME, __version__
from .catalog_refresh import CatalogRefresh
from .config import get_distro, install_guide
from .progress import Progress
from .preflight import SleepBlocker, can_start, checks, read_state
from .download import prepare_iso
from .drives import list_drives
from . import settings

DEFAULT_DISTRO = "bazzite-deck"


class _Bar:
    """Single-line progress readout for the terminal."""

    def __init__(self) -> None:
        self.last = 0.0
        self.progress = Progress()

    def __call__(self, stage: str, done: int, total: int) -> None:
        self.progress.update(stage, done, total)
        now = time.monotonic()
        if now - self.last < 0.25 and done != total:
            return
        self.last = now
        line = f"\r{self.progress.percent:3d}%  {stage:>8}"
        if total > 0:
            line += f"  {min(done, total) / 1e9:6.2f}/{total / 1e9:.2f} GB"
            left = self.progress.time_left(done, total)
            if left:
                line += f", {left}"
        sys.stderr.write(f"{line:<70}")
        sys.stderr.flush()


def _log(msg: str) -> None:
    sys.stderr.write(f"\n{msg}\n")


def cmd_distros(_: argparse.Namespace) -> int:
    lists = CatalogRefresh().load()
    for d in lists.main:
        state = ("ready, asks for password" if d.needs_password else "ready") if d.enabled else "planned"
        print(f"{d.id:<20} {state:<8} {d.name}")
    if settings.load().labs:
        print("\nLabs:")
        for d in lists.labs:
            print(f"{d.id:<22} {d.name}, {d.edition}")
    return 0


def cmd_drives(a: argparse.Namespace) -> int:
    drives = list_drives(include_ineligible=a.all)
    if not drives:
        print("No USB drives found. Plug one in and try again.")
        return 1
    for d in drives:
        flag = "" if d.eligible else f"  [blocked: {d.reason}]"
        print(f"{d.label}{flag}")
    return 0


def _usable(distro) -> bool:
    if not distro.enabled:
        print(f"{distro.name} isn't available yet.", file=sys.stderr)
    return distro.enabled


def cmd_download(a: argparse.Namespace) -> int:
    lists = CatalogRefresh().load()
    distro = get_distro(a.distro, lists.main, lists.labs)
    if not _usable(distro):
        return 1
    img = prepare_iso(distro, _Bar(), _log)
    sig = "verified" if img.signature_verified else "not available"
    print(f"\n{img.path}\nsha256 {img.sha256}  signature {sig}")
    return 0


def cmd_create(a: argparse.Namespace) -> int:
    from .maker import make_drive

    lists = CatalogRefresh().load()
    distro = get_distro(a.distro, lists.main, lists.labs)
    if not _usable(distro):
        return 1
    drive = next((d for d in list_drives() if d.path == a.device), None)
    if drive is None:
        print(f"{a.device} is not an eligible USB drive. See: handheld-forge drives --all", file=sys.stderr)
        return 1
    if drive.size < distro.min_drive_gb * 1000**3 * 0.93:
        print(f"Use a drive of {distro.min_drive_gb} GB or larger.", file=sys.stderr)
        return 1
    items = checks(read_state())
    for c in items:
        if not c.ok:
            print(f"{'Blocked' if c.required else 'Warning'}: {c.title}. {c.detail}", file=sys.stderr)
    if not can_start(items, acknowledged=True):
        return 1
    if not a.yes:
        print(f"This will ERASE everything on {drive.label}")
        if distro.needs_password:
            print(f"{distro.name} is written byte for byte, so Linux will ask for your password once.")
        if distro.warning:
            print(distro.warning)
        print("Leave the drive plugged in until it's done. This can take 30 minutes or more.")
        if input("Type ERASE to continue: ").strip() != "ERASE":
            print("Cancelled.")
            return 1
    bar = _Bar()
    s = settings.load()
    with SleepBlocker():
        img = prepare_iso(distro, bar, _log, stream=s.streaming and distro.needs_password)
        make_drive(distro, drive, img.path, bar, _log, verify=s.verify, live=img.live)
    print(f"\n{distro.name} boot drive is ready.\n\n{install_guide(distro, lists.boot_menu)}")
    return 0


def _drive(path: str):
    drive = next((d for d in list_drives() if d.path == path), None)
    if drive is None:
        print(f"{path} is not an eligible USB drive. See: handheld-forge drives --all", file=sys.stderr)
    return drive


def _erase_ok(a: argparse.Namespace, drive, what: str) -> bool:
    if a.yes:
        return True
    print(f"This will ERASE everything on {drive.label} {what}")
    if input("Type ERASE to continue: ").strip() != "ERASE":
        print("Cancelled.")
        return False
    return True


def cmd_write(a: argparse.Namespace) -> int:
    from pathlib import Path

    from . import jobs
    drive = _drive(a.device)
    if drive is None:
        return 1
    f = jobs.look_at(Path(a.file))
    if f.warning:
        print(f.warning)
    if not _erase_ok(a, drive, f"and write {f.path.name} ({f.kind.label}) to it."):
        return 1
    with SleepBlocker():
        jobs.write_own_file(drive, f, _Bar(), _log, verify=settings.load().verify)
    print("\nDone. The drive is ready.")
    return 0


def cmd_format(a: argparse.Namespace) -> int:
    from pathlib import Path

    from . import jobs
    if a.name and not a.file:
        print("--name is the name of a file on the drive: add --file.", file=sys.stderr)
        return 1
    drive = _drive(a.device)
    if drive is None:
        return 1
    path = Path(a.file) if a.file else None
    jobs.format_files(drive, a.fs, path, a.name)  # refuse before asking to erase
    kind = jobs.FS_NAMES[a.fs]
    size = " of at most 32 GB" if a.fs == "fat32" else ""
    if not _erase_ok(a, drive, f"and make one {kind} partition{size}."):
        return 1
    with SleepBlocker():
        names, ejected = jobs.format_drive(drive, a.fs, path, a.name, _Bar(), _log,
                                           verify=settings.load().verify)
    unplug = "It's safe to unplug." if ejected else "Eject it before you unplug it."
    if not names:
        if a.fs not in jobs.RAW_FORMATS:  # made by the system, left plugged in
            unplug = "Unplug it and plug it back in to use it."
        print(f"\nDone. One empty {kind} drive. {unplug}")
        return 0
    print(f"\nDone. On the drive: {', '.join(names)}. {unplug}")
    if a.fs == "fat32":
        print("A BIOS flash button needs the exact name the board's manual gives "
              "(e.g. MSI.ROM or GIGABYTE.bin).")
    return 0


def cmd_ventoy(a: argparse.Namespace) -> int:
    from pathlib import Path

    from . import jobs
    drive = _drive(a.device)
    if drive is None:
        return 1
    if a.action == "install":
        if not _erase_ok(a, drive, "and install Ventoy."):
            return 1
        with SleepBlocker():
            jobs.install_ventoy(drive, not a.no_secure_boot, _Bar(), _log)
        print("\nVentoy is installed. Add images with: handheld-forge ventoy add --device "
              f"{drive.path} FILE...")
        return 0
    if a.action == "add":
        plans = [jobs.plan_import(Path(f)) for f in a.files]
        for p in plans:
            note = "" if p.bootable else "  (Ventoy won't list this in its menu)"
            print(f"{p.source.name} -> {p.target}{', unpacked' if p.unpacks else ''}{note}")
        with SleepBlocker():
            jobs.import_images(drive, plans, _Bar(), _log, verify=settings.load().verify,
                               boot_next=a.boot_next)
        print("\nDone.")
        return 0
    if a.action == "boot-next":
        jobs.set_boot_next(drive, a.image or None, _log)
        return 0
    if a.action == "remove":
        jobs.remove_image(drive, a.image, _log)
        return 0
    info = jobs.ventoy_info(drive)
    if info is None:
        print("This drive doesn't have Ventoy on it.")
        return 1
    sb = {True: "Secure Boot support on", False: "Secure Boot support off", None: ""}[info.secure_boot]
    print(f"Ventoy {info.version or '(version unknown)'}  {sb}")
    print(f"{info.free / 1e9:.1f} GB free of {info.size / 1e9:.1f} GB")
    for f in info.files:
        star = "  starts on its own" if f.name == info.boot_next else ""
        print(f"  {f.name:<40} {f.size / 1e9:6.2f} GB{star}")
    return 0


def _labs_on() -> bool:
    if not settings.load().labs:
        print("This is a Labs tool. Turn Labs on with: handheld-forge labs on", file=sys.stderr)
        return False
    return True


def cmd_labs(a: argparse.Namespace) -> int:
    s = settings.load()
    if a.setting in ("on", "off"):
        s.labs = a.setting == "on"
    elif a.setting:
        if a.value not in ("on", "off"):
            print("Use on or off.", file=sys.stderr)
            return 1
        setattr(s, {"stream": "stream", "skip-check": "skip_check"}[a.setting], a.value == "on")
    settings.save(s)
    print(f"Labs: {'on' if s.labs else 'off'}")
    print(f"  stream (write while downloading): {'on' if s.stream else 'off'}")
    print(f"  skip-check (don't read the drive back): {'on' if s.skip_check else 'off'}")
    return 0


def cmd_test_drive(a: argparse.Namespace) -> int:
    from . import jobs
    if not _labs_on():
        return 1
    drive = _drive(a.device)
    if drive is None or not _erase_ok(a, drive, "to test its real speed and size."):
        return 1
    report = jobs.test_drive(drive, _Bar(), _log)
    return 2 if report.fake or report.failing else 0


def cmd_check_drive(a: argparse.Namespace) -> int:
    from pathlib import Path

    from . import jobs
    if not _labs_on():
        return 1
    drive = _drive(a.device)
    if drive is None:
        return 1
    at = jobs.check_drive(drive, Path(a.file), _Bar(), _log)
    if at is None:
        print("\nThe drive matches the image.")
    else:
        print(f"\nThe drive differs from the image at byte {at}.")
    return 0 if at is None else 2


def main(argv: list[str] | None = None) -> int:
    argv = sys.argv[1:] if argv is None else argv
    if not argv:
        from .gui import run
        return run()

    p = argparse.ArgumentParser(prog="handheld-forge", description=f"{APP_NAME} {__version__}")
    p.add_argument("--version", action="version", version=__version__)
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("gui", help="open the window (default)")
    sub.add_parser("distros", help="list supported operating systems")
    s = sub.add_parser("drives", help="list USB drives you can write to")
    s.add_argument("--all", action="store_true", help="also show blocked disks and why")
    s = sub.add_parser("download", help="download and verify the latest ISO only")
    s.add_argument("--distro", default=DEFAULT_DISTRO)
    s = sub.add_parser("create", help="download, verify and write a boot drive")
    s.add_argument("--device", required=True, help="e.g. /dev/sdb")
    s.add_argument("--distro", default=DEFAULT_DISTRO)
    s.add_argument("--yes", action="store_true", help="skip the ERASE confirmation")
    s = sub.add_parser("write", help="write your own image file (.iso, .img, .gz, .xz, .bz2, .zip)")
    s.add_argument("--device", required=True)
    s.add_argument("file")
    s.add_argument("--yes", action="store_true", help="skip the ERASE confirmation")
    s = sub.add_parser("format", help="erase the drive to one exFAT, FAT32, NTFS or ext4 partition")
    s.add_argument("--device", required=True)
    kind = s.add_mutually_exclusive_group()
    kind.add_argument("--fs", choices=["exfat", "fat32", "ntfs", "ext4"], default="exfat",
                      help="file system (default exfat; FAT32 is at most 32 GB)")
    kind.add_argument("--fat32", dest="fs", action="store_const", const="fat32", help="same as --fs fat32")
    s.add_argument("--file", help="put this file, or the files in a zip, on the drive")
    s.add_argument("--name", help="name on the drive for a single --file")
    s.add_argument("--yes", action="store_true", help="skip the ERASE confirmation")
    s = sub.add_parser("ventoy", help="install Ventoy, list, add or remove images, pick one to start")
    s.add_argument("action", choices=["install", "list", "add", "boot-next", "remove"])
    s.add_argument("--device", required=True)
    s.add_argument("files", nargs="*", help="images to add")
    s.add_argument("--image", help="for boot-next (empty for the menu) and remove")
    s.add_argument("--boot-next", help="with add: start this image on its own")
    s.add_argument("--no-secure-boot", action="store_true", help="install without Secure Boot support")
    s.add_argument("--yes", action="store_true", help="skip the ERASE confirmation")
    s = sub.add_parser("labs", help="turn Labs on or off, or change a Labs setting")
    s.add_argument("setting", nargs="?", choices=["on", "off", "stream", "skip-check"])
    s.add_argument("value", nargs="?")
    s = sub.add_parser("test-drive", help="Labs: test a drive's real speed and size (erases it)")
    s.add_argument("--device", required=True)
    s.add_argument("--yes", action="store_true", help="skip the ERASE confirmation")
    s = sub.add_parser("check-drive", help="Labs: compare a drive with an image without writing")
    s.add_argument("--device", required=True)
    s.add_argument("file")
    s = sub.add_parser("update", help="update Handheld Forge to the latest version")
    s.add_argument("--force", action="store_true", help="reinstall even if already up to date")
    s.add_argument("--ask", action="store_true", help=argparse.SUPPRESS)
    s = sub.add_parser("uninstall", help="remove Handheld Forge completely")
    s.add_argument("--keep-downloads", action="store_true", help="keep downloaded system images")
    s.add_argument("--keep-source", action="store_true", help="keep the downloaded copy of the code")
    s.add_argument("--yes", action="store_true", help="don't ask first")
    s.add_argument("--ask", action="store_true", help=argparse.SUPPRESS)
    sub.add_parser("fix-menu", help="put Handheld Forge back in the app launcher and say what was wrong")
    sub.add_parser("setup-menu", help=argparse.SUPPRESS)  # older name, same as fix-menu
    a = p.parse_args(argv)

    if a.cmd == "gui":
        from .gui import run
        return run()
    if a.cmd in ("update", "uninstall", "fix-menu", "setup-menu"):
        from . import installer
        if a.cmd == "update":
            return installer.run_update(ask=a.ask, force=a.force)
        if a.cmd == "uninstall":
            return installer.run_uninstall(ask=a.ask or not a.yes, keep_downloads=a.keep_downloads,
                                           keep_source=a.keep_source)
        report = installer.fix_menu()
        print("\n".join(report))
        return 1 if any(line.startswith("Problem") for line in report) else 0
    try:
        return {"distros": cmd_distros, "drives": cmd_drives, "download": cmd_download,
                "create": cmd_create, "write": cmd_write, "format": cmd_format, "ventoy": cmd_ventoy,
                "labs": cmd_labs, "test-drive": cmd_test_drive, "check-drive": cmd_check_drive}[a.cmd](a)
    except KeyboardInterrupt:
        print("\nCancelled.", file=sys.stderr)
        return 130
    except Exception as e:
        print(f"\nError: {e}", file=sys.stderr)
        return 1
