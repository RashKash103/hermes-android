#!/usr/bin/env python3
"""Draws the app's icons from the turtle in TurtleSprites.kt.

Writes the adaptive launcher icon's foreground, background and monochrome layers, and the
notification icon, as vector drawables: one path per colour, a square per pixel. Run it after
changing the turtle:

    python3 -I scripts/turtle-icons.py
"""

import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent.parent
SPRITES = ROOT / "android/app/src/main/kotlin/io/github/rashkash103/hermes/ui/mascot/TurtleSprites.kt"
RES = ROOT / "android/app/src/main/res/drawable"

# The sand the turtle stands on.
BACKGROUND = "#F3E9D2"
# Pixels left out of the one-colour icons, so the face and shell still read.
HOLES = set("EWsP")


def frame(name: str) -> list[str]:
    text = SPRITES.read_text()
    body = re.search(r"val " + name + r" = listOf\((.*?)\n  \)", text, re.S)
    if not body:
        raise SystemExit(f"no frame {name} in {SPRITES}")
    return re.findall(r'"([^"]*)"', body.group(1))


def palette() -> dict[str, str]:
    text = SPRITES.read_text()
    return {c: "#" + argb[2:] for c, argb in re.findall(r"'(.)' to Color\(0x([0-9A-Fa-f]{8})\)", text)}


def runs(rows: list[str], keep) -> str:
    """Path data for the pixels [keep] picks, as one rectangle per horizontal run."""
    out = []
    for y, line in enumerate(rows):
        x = 0
        while x < len(line):
            if keep(line[x]):
                start = x
                while x < len(line) and keep(line[x]):
                    x += 1
                out.append(f"M{start},{y}h{x - start}v1h{start - x}z")
            else:
                x += 1
    return "".join(out)


def vector(size_dp: int, viewport: tuple[int, int], body: str) -> str:
    w, h = viewport
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        "<!-- Drawn by scripts/turtle-icons.py from TurtleSprites.kt: change the turtle there. -->\n"
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    android:width="{size_dp}dp"\n'
        f'    android:height="{size_dp}dp"\n'
        f'    android:viewportWidth="{w}"\n'
        f'    android:viewportHeight="{h}">\n'
        f"{body}"
        "</vector>\n"
    )


def group(rows: list[str], span: float, fills: dict[str, str]) -> str:
    """The turtle centred in a square [span] units wide, 62% of its width."""
    width, height = max(map(len, rows)), len(rows)
    # The adaptive icon's safe zone is the middle 66 of 108; keep the turtle well inside it.
    scale = span * 0.62 / width
    dx = (span - width * scale) / 2
    dy = (span - height * scale) / 2 + scale * 0.5
    paths = "".join(
        f'    <path android:fillColor="{color}" android:pathData="{data}" />\n'
        for color, data in fills.items()
        if data
    )
    return (
        f'  <group android:translateX="{dx:.3f}" android:translateY="{dy:.3f}"'
        f' android:scaleX="{scale:.4f}" android:scaleY="{scale:.4f}">\n'
        + paths
        + "  </group>\n"
    )


def main() -> None:
    rows = [r.rstrip(".") for r in frame("idle")]
    colours = palette()
    used = sorted({c for r in rows for c in r if c != "."})
    colour_paths = {colours[c]: runs(rows, lambda ch, c=c: ch == c) for c in used}
    one = {"#FFFFFF": runs(rows, lambda ch: ch not in HOLES and ch != ".")}

    (RES / "ic_launcher_foreground.xml").write_text(vector(108, (108, 108), group(rows, 108, colour_paths)))
    (RES / "ic_launcher_monochrome.xml").write_text(vector(108, (108, 108), group(rows, 108, one)))
    (RES / "ic_launcher_background.xml").write_text(
        vector(108, (108, 108), f'  <path android:fillColor="{BACKGROUND}" android:pathData="M0,0h108v108h-108z" />\n')
    )
    # The status bar shows only the shape; fill more of the square, as system icons do.
    width = max(map(len, rows))
    pad = (width - len(rows)) / 2
    note = vector(
        24,
        (width, width),
        f'  <group android:translateY="{pad:.3f}">\n'
        f'    <path android:fillColor="#FFFFFF" android:pathData="{one["#FFFFFF"]}" />\n'
        "  </group>\n",
    )
    (RES / "ic_turtle.xml").write_text(note)
    print("wrote", ", ".join(p for p in ["ic_launcher_foreground", "ic_launcher_monochrome", "ic_launcher_background", "ic_turtle"]))


if __name__ == "__main__":
    main()
