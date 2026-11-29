"""Checks one uiautomator dump of a Handheld Forge demo screen; used by layout-check.sh."""
import re
import sys

FORMATS = ("exFAT", "FAT32", "NTFS", "ext4")


def nodes(xml):
    for m in re.finditer(r"<node [^>]*>", xml):
        n = m.group(0)
        text = re.search(r' text="([^"]*)"', n).group(1)
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", re.search(r'bounds="([^"]*)"', n).group(1)))
        if text:
            yield text, (x1, y1, x2, y2)


def top_bar(all_nodes, width, dp, font):
    """The app name, Labs, Update and the version: each one line, all on one row, none overlapping."""
    problems = []
    bar = {}
    words = [(word, word) for word in ("Handheld Forge", "Labs", "Update")] + [("version", r"v\d.*")]
    for name, wanted in words:
        # The topmost match: systems also carry a "Labs" tag further down.
        hits = [b for t, b in all_nodes if re.fullmatch(wanted, t)]
        if not hits:
            problems.append(f"top bar: {name} is not on the screen")
            continue
        x1, y1, x2, y2 = bar[name] = min(hits, key=lambda b: b[1])
        if x1 < 0 or x2 > width or x2 <= x1:
            problems.append(f"top bar: {name} is partly off the screen at {bar[name]}")
        # One line of the 13 sp bar text is about 15 dp at font 1.0, two lines about 30.
        if y2 - y1 > 22 * font * dp:
            problems.append(f"top bar: {name} wraps onto more than one line ({y2 - y1} px tall)")
    names = list(bar)
    for i, a in enumerate(names):
        for b in names[i + 1:]:
            p, q = bar[a], bar[b]
            if min(p[3], q[3]) <= max(p[1], q[1]):
                problems.append(f"top bar: {a} and {b} are not on the same row")
            if min(p[2], q[2]) > max(p[0], q[0]):
                problems.append(f"top bar: {a} and {b} overlap")
    return problems


def format_screen(demo, found, after_tap, dp, font):
    """Format drive's confirm screen: all four formats offered, each can take a file, no label cut."""
    problems = []
    views = [found]
    if demo == "confirm-format":
        if any(name not in found for name in FORMATS):
            problems.append("the Format drive screen is missing a format")
        # As opened, exFAT is chosen. At a large font the file row sits just below the fold, so
        # one scroll may come first: its dump follows the FAT32 one.
        if not any("Choose file" in v for v in [found, *after_tap[1:]]):
            problems.append('"Choose file" is not on the exFAT screen, even after one scroll')
        # The dump after tapping FAT32: no file is picked, so one can be chosen.
        views += after_tap
        if not after_tap or "Choose file" not in after_tap[0]:
            problems.append('"Choose file" is not on the FAT32 screen')
        elif "Erase and format" not in after_tap[0]:
            problems.append('"Erase and format" is not on the FAT32 screen')
    for label in ("Go back", *FORMATS, "Choose file", "Remove file", "Erase and format"):
        # One line is at most about 30 dp at font 1.0, two lines about 40 or more.
        heights = [d[label][3] - d[label][1] for d in views if label in d]
        if heights and max(heights) > 30 * font * dp:
            problems.append(f'"{label}" wraps onto more than one line ({max(heights)} px)')
    return problems


def main():
    if sys.argv[1] == "--center":
        # Where to tap a text, as "x y"; nothing when it isn't on the screen.
        b = dict(nodes(open(sys.argv[2], encoding="utf-8").read())).get(sys.argv[3])
        if b:
            print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
        return 0
    path, demo, label, size, dens, font = sys.argv[1:7]
    width, height = map(int, size.split("x"))
    dp = int(dens) / 160
    all_nodes = list(nodes(open(path, encoding="utf-8").read()))
    found = dict(all_nodes)
    problems = top_bar(all_nodes, width, dp, float(font)) if demo == "labs" else []
    if demo == "labs-tools":
        # One more dump per scroll step; the last is the page's end.
        views = [found] + [dict(nodes(open(f, encoding="utf-8").read())) for f in sys.argv[7:]]
        for button in ("Test", "Check", label):
            heights = [d[button][3] - d[button][1] for d in views if button in d]
            if not heights:
                problems.append(f'tool button "{button}" is not on the page')
            elif max(heights) > 30 * dp:
                problems.append(f'tool button "{button}" wraps onto more than one line ({max(heights)} px)')
            elif max(heights) < 12 * dp:
                problems.append(f'tool button "{button}" is never wholly on screen ({max(heights)} px tall)')
        found = views[-1]
    if demo.startswith("confirm-format"):
        after_tap = [dict(nodes(open(f, encoding="utf-8").read())) for f in sys.argv[7:]]
        problems += format_screen(demo, found, after_tap, dp, float(font))
    b = found.get(label)
    if b is None:
        problems.append(f'"{label}" is not on the screen')
    else:
        x1, y1, x2, y2 = b
        if y2 > height or y1 < 0 or x1 < 0 or x2 > width:
            problems.append(f'"{label}" is partly off the screen at {b}')
        if y2 - y1 > 30 * dp:
            problems.append(f'"{label}" wraps onto more than one line ({y2 - y1} px tall)')
    # Tiles side by side keep their titles level.
    tops = {t: found[t][1] for t in ("Bazzite", "SteamOS", "CachyOS") if t in found}
    if len(set(tops.values())) > 1:
        problems.append(f"system tile titles are not level: {tops}")
    for p in problems:
        print(f"FAIL {demo}: {p}")
    if not problems:
        print(f"ok   {demo}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
