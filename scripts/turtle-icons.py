#!/usr/bin/env python3
"""Draws the app's icons: a flat sea turtle seen from above, swimming up and to the left.

Writes the adaptive launcher icon's foreground, background and monochrome layers, and the
notification icon, as vector drawables. The turtle is described once here, in its own
coordinates (shell centred at 0,4; head up), and placed with its shell at the icon's centre.
Run it after changing the turtle:

    python3 -I scripts/turtle-icons.py

The animated pixel turtle inside the app is a separate drawing (ui/mascot/TurtleSprites.kt).
"""

import math
import pathlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "android/app/src/main/res/drawable"

BACKGROUND = "#2E6B4B"
FLIPPER = "#8CD17D"
RIM = "#F2C14E"
SHELL = "#F3E9D2"
MARK = "#2E6B4B"
EYE = "#1F3D2B"

ROTATION = -20  # degrees: swimming up and to the left
SCALE = 0.78  # keeps the flipper tips well inside the adaptive icon's 66-unit safe zone

FRONT_FLIPPER = "M10,-14 C22,-24 36,-22 40,-12 C30,-10 20,-6 12,-2 Z"
BACK_FLIPPER = "M10,18 C18,18 25,23 27,31 C20,31 13,28 8,24 Z"
TAIL = "M-3.5,27 L0,34 L3.5,27 Z"
NECK = "M-5.5,-26 h11 v9 h-11 Z"


def ellipse(cx: float, cy: float, rx: float, ry: float) -> str:
    return f"M{cx - rx:g},{cy:g} a{rx:g},{ry:g} 0 1,0 {2 * rx:g},0 a{rx:g},{ry:g} 0 1,0 {-2 * rx:g},0 Z"


def hexagon(cx: float, cy: float, r: float) -> str:
    pts = [(cx + r * math.cos(math.radians(a - 90)), cy + r * math.sin(math.radians(a - 90))) for a in range(0, 360, 60)]
    return "M" + " L".join(f"{x:.2f},{y:.2f}" for x, y in pts) + " Z"


HEAD = ellipse(0, -26, 10.5, 10.5)
EYES = ellipse(-4.3, -28.5, 2, 2) + ellipse(4.3, -28.5, 2, 2)
SHELL_RIM = ellipse(0, 4, 21, 25)
SHELL_FACE = ellipse(0, 4, 17, 21)
SHELL_MARK = hexagon(0, 4, 7.5)


def path(fill: str, data: str, indent: str, even_odd: bool = False) -> str:
    rule = ' android:fillType="evenOdd"' if even_odd else ""
    return f'{indent}<path android:fillColor="{fill}"{rule} android:pathData="{data}" />\n'


def flippers(fill: str, indent: str) -> str:
    """Both sides: the right as drawn, the left mirrored."""
    inner = indent + "  "
    return (
        path(fill, FRONT_FLIPPER, indent)
        + path(fill, BACK_FLIPPER, indent)
        + f'{indent}<group android:scaleX="-1">\n'
        + path(fill, FRONT_FLIPPER, inner)
        + path(fill, BACK_FLIPPER, inner)
        + f"{indent}</group>\n"
    )


def coloured(i: str) -> str:
    return (
        flippers(FLIPPER, i)
        + path(FLIPPER, TAIL, i)
        + path(FLIPPER, NECK, i)
        + path(FLIPPER, HEAD, i)
        + path(EYE, EYES, i)
        + path(RIM, SHELL_RIM, i)
        + path(SHELL, SHELL_FACE, i)
        + path(MARK, SHELL_MARK, i)
    )


def one_colour(fill: str):
    """The silhouette, with the eyes and the shell's mark cut out so the turtle keeps its face."""
    return lambda i: (
        flippers(fill, i)
        + path(fill, TAIL, i)
        + path(fill, NECK, i)
        + path(fill, HEAD + EYES, i, even_odd=True)
        + path(fill, SHELL_RIM + SHELL_MARK, i, even_odd=True)
    )


def _bezier_outline(path: str) -> list:
    """Points along a flipper path: an M, then C segments, then Z."""
    nums = [float(n) for n in path.replace("M", " ").replace("C", " ").replace("Z", " ").replace(",", " ").split()]
    pts = [(nums[0], nums[1])]
    rest = nums[2:]
    for i in range(0, len(rest), 6):
        p0 = pts[-1]
        c1, c2, p3 = (rest[i], rest[i + 1]), (rest[i + 2], rest[i + 3]), (rest[i + 4], rest[i + 5])
        for k in range(1, 17):
            t = k / 16
            u = 1 - t
            pts.append(tuple(u**3 * a + 3 * u * u * t * b + 3 * u * t * t * c + t**3 * d for a, b, c, d in zip(p0, c1, c2, p3)))
    return pts


def _inside(pts: list, x: float, y: float) -> bool:
    hit = False
    for (x1, y1), (x2, y2) in zip(pts, pts[1:] + pts[:1]):
        if (y1 > y) != (y2 > y) and x < (x2 - x1) * (y - y1) / (y2 - y1) + x1:
            hit = not hit
    return hit


def centre_of_mass() -> tuple:
    """Where the turtle's filled area balances, in its own coordinates: the icon centres on this,
    so the head and flippers don't pull it off to one side."""
    front, back = _bezier_outline(FRONT_FLIPPER), _bezier_outline(BACK_FLIPPER)
    shapes = [
        lambda x, y: x * x / 21**2 + (y - 4) ** 2 / 25**2 <= 1,  # shell
        lambda x, y: x * x + (y + 26) ** 2 <= 10.5**2,  # head
        lambda x, y: -5.5 <= x <= 5.5 and -26 <= y <= -17,  # neck
        lambda x, y: 27 <= y <= 34 and abs(x) <= 3.5 * (34 - y) / 7,  # tail
        lambda x, y: _inside(front, abs(x), y) or _inside(back, abs(x), y),  # flippers, both sides
    ]
    sx = sy = n = 0
    step = 0.25
    y = -37.0
    while y <= 35:
        x = -41.0
        while x <= 41:
            if any(f(x, y) for f in shapes):
                sx, sy, n = sx + x, sy + y, n + 1
            x += step
        y += step
    return sx / n, sy / n


def placed(body, centre: float, scale: float) -> str:
    """The turtle rotated and scaled about its own origin, moved so its centre of mass is at (centre, centre)."""
    a = math.radians(ROTATION)
    sx, sy = centre_of_mass()
    x = (sx * math.cos(a) - sy * math.sin(a)) * scale
    y = (sx * math.sin(a) + sy * math.cos(a)) * scale
    return (
        f'  <group android:translateX="{centre - x:.3f}" android:translateY="{centre - y:.3f}">\n'
        f'    <group android:rotation="{ROTATION}" android:scaleX="{scale}" android:scaleY="{scale}">\n'
        + body("      ")
        + "    </group>\n  </group>\n"
    )


def vector(size_dp: int, viewport: int, body: str) -> str:
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        "<!-- Drawn by scripts/turtle-icons.py: change the turtle there. -->\n"
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    android:width="{size_dp}dp"\n'
        f'    android:height="{size_dp}dp"\n'
        f'    android:viewportWidth="{viewport}"\n'
        f'    android:viewportHeight="{viewport}">\n'
        f"{body}"
        "</vector>\n"
    )


def main() -> None:
    white = one_colour("#FFFFFF")
    (RES / "ic_launcher_foreground.xml").write_text(vector(108, 108, placed(coloured, 54, SCALE)))
    (RES / "ic_launcher_monochrome.xml").write_text(vector(108, 108, placed(white, 54, SCALE)))
    (RES / "ic_launcher_background.xml").write_text(
        vector(108, 108, f'  <path android:fillColor="{BACKGROUND}" android:pathData="M0,0h108v108h-108z" />\n')
    )
    # The status bar shows only the shape: fill most of the square, as system icons do.
    (RES / "ic_turtle.xml").write_text(vector(24, 80, placed(white, 40, 0.98)))
    print("wrote ic_launcher_foreground, ic_launcher_monochrome, ic_launcher_background, ic_turtle")


if __name__ == "__main__":
    main()
