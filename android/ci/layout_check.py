"""Checks one uiautomator dump of a Handheld Forge demo screen; used by layout-check.sh."""
import re
import sys


def nodes(xml):
    for m in re.finditer(r"<node [^>]*>", xml):
        n = m.group(0)
        text = re.search(r' text="([^"]*)"', n).group(1)
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", re.search(r'bounds="([^"]*)"', n).group(1)))
        if text:
            yield text, (x1, y1, x2, y2)


def main():
    path, demo, label, size, dens = sys.argv[1:6]
    width, height = map(int, size.split("x"))
    dp = int(dens) / 160
    found = dict(nodes(open(path, encoding="utf-8").read()))
    problems = []
    if demo == "labs-tools":
        # One more dump per scroll step; the last is the end of the page, where the BIOS card's button must be.
        views = [found] + [dict(nodes(open(f, encoding="utf-8").read())) for f in sys.argv[6:]]
        for button in ("Test", "Check", label):
            heights = [d[button][3] - d[button][1] for d in views if button in d]
            if not heights:
                problems.append(f'tool button "{button}" is not on the page')
            elif max(heights) > 30 * dp:
                problems.append(f'tool button "{button}" wraps onto more than one line ({max(heights)} px tall)')
            elif max(heights) < 12 * dp:
                problems.append(f'tool button "{button}" is never wholly on screen ({max(heights)} px tall)')
        found = views[-1]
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
