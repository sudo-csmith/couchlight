"""
Draws the README banner (1280 x 400) in a light and a dark version, as SVG and PNG, into docs/.

Left: the app's icon, its name and a one-line tagline. Right: an invented drawing of a TV showing a
home screen. Every tile is made up here (gradients and simple shapes): no real app icons, logos,
artwork or screenshots. Text is turned into outlines with the Manrope font that ships with the Kodi
look, so the SVG needs no fonts.

usage: python tools/make-banner.py        (needs: pip install fonttools skia-python)
"""
import re
from pathlib import Path

import skia
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parent.parent
FONTS = ROOT / "kodi" / "skin.estuary.couchlight" / "fonts"
OUT = ROOT / "docs"
W, H = 1280, 400

THEMES = {
    "light": dict(bg1="#F6F7FA", bg2="#E9ECF3", title="#141821", text="#4A5263", muted="#8A93A6",
                  frame="#20242C", stand="#C9CED8", icon="#1B1F26", shadow="#0B1020", shadow_alpha=0.10),
    "dark": dict(bg1="#0E1117", bg2="#171C26", title="#F3F5F9", text="#B7BFCE", muted="#7D879A",
                 frame="#05070A", stand="#2A303C", icon="#283041", shadow="#000000", shadow_alpha=0.45),
}


class Font:
    def __init__(self, file):
        self.font = TTFont(FONTS / file)
        self.glyphs = self.font.getGlyphSet()
        self.cmap = self.font.getBestCmap()
        self.upm = self.font["head"].unitsPerEm
        self.hmtx = self.font["hmtx"]

    def width(self, text, size):
        return sum(self.hmtx[self.cmap[ord(c)]][0] for c in text) * size / self.upm

    def path(self, text, x, y, size):
        """SVG path data for the text with its baseline starting at (x, y)."""
        pen = SVGPathPen(self.glyphs)
        scale = size / self.upm
        for c in text:
            name = self.cmap[ord(c)]
            self.glyphs[name].draw(TransformPen(pen, (scale, 0, 0, -scale, x, y)))
            x += self.hmtx[name][0] * scale
        # Two decimals are plenty for a 1280-wide drawing (and keep the file small).
        return re.sub(r"-?\d+\.\d{3,}", lambda m: f"{float(m.group()):.2f}", pen.getCommands())


BOLD = Font("Manrope-600.ttf")
REGULAR = Font("Manrope-500.ttf")


def text(font, s, x, y, size, fill, opacity=1.0):
    return f'<path d="{font.path(s, x, y, size)}" fill="{fill}" opacity="{opacity}"/>'


def num(v):
    """A coordinate with at most two decimals, without floating-point noise."""
    return f"{v:.2f}".rstrip("0").rstrip(".")


def rect(x, y, w, h, r, fill, opacity=1.0, extra=""):
    return (f'<rect x="{num(x)}" y="{num(y)}" width="{num(w)}" height="{num(h)}" rx="{num(r)}" fill="{fill}" '
            f'opacity="{num(opacity)}" {extra}/>')


def gradient(gid, c1, c2, x2="1", y2="1"):
    return (f'<linearGradient id="{gid}" x1="0" y1="0" x2="{x2}" y2="{y2}">'
            f'<stop offset="0" stop-color="{c1}"/><stop offset="1" stop-color="{c2}"/></linearGradient>')


def house(cx, cy, s, fill):
    """The app's icon: a plain house, as in android/app/src/main/res/drawable/banner.xml."""
    pts = [(160, 50), (215, 95), (200, 95), (200, 135), (120, 135), (120, 95), (105, 95)]
    d = "M" + " L".join(f"{cx + (px - 160) * s:.1f},{cy + (py - 92.5) * s:.1f}" for px, py in pts) + " Z"
    return f'<path d="{d}" fill="{fill}"/>'


def tv(t):
    """An invented home screen: Continue watching, a library row and an apps row."""
    x0, y0, w, h = 676, 44, 548, 308          # screen
    parts = [
        # soft shadow, stand, bezel and screen
        rect(x0 - 2, y0 + 14, w + 4, h + 4, 22, t["shadow"], t["shadow_alpha"]),
        f'<path d="M{x0 + w / 2 - 70},{y0 + h + 12} L{x0 + w / 2 + 70},{y0 + h + 12} L{x0 + w / 2 + 92},{y0 + h + 26} '
        f'L{x0 + w / 2 - 92},{y0 + h + 26} Z" fill="{t["stand"]}"/>',
        rect(x0 - 10, y0 - 10, w + 20, h + 20, 20, t["frame"]),
        f'<g clip-path="url(#screen)">',
        rect(x0, y0, w, h, 10, "url(#ocean)"),
        f'<circle cx="{x0 + w - 60}" cy="{y0 + 30}" r="190" fill="#7C6BFF" opacity="0.10"/>',
    ]
    # top row: label, three small round buttons and the clock
    parts += [rect(x0 + 24, y0 + 22, 96, 9, 4.5, "#FFFFFF", 0.55)]
    # The clock sits against the right margin (like the tiles' right edge); the buttons end a clear
    # gap before it.
    clock_x = x0 + w - 24 - BOLD.width("8:30", 21)
    for i in range(3):
        parts.append(f'<circle cx="{clock_x - 20 - 9 - (2 - i) * 26:.1f}" cy="{y0 + 28}" r="9" fill="#FFFFFF" opacity="0.16"/>')
    parts.append(text(BOLD, "8:30", clock_x, y0 + 36, 21, "#FFFFFF", 0.92))
    # Continue watching: three wide tiles of invented art, with progress lines
    arts = [("#FF8A5B", "#C2386B"), ("#2FB7A4", "#1E5D8C"), ("#F2C94C", "#E0703A")]
    tile_w, tile_h, gap = 156, 82, 14
    for i, (c1, c2) in enumerate(arts):
        tx, ty = x0 + 24 + i * (tile_w + gap), y0 + 46
        parts.append(rect(tx, ty, tile_w, tile_h, 10, f"url(#art{i})"))
        if i == 0:      # a setting sun over hills
            parts += [f'<circle cx="{tx + 104}" cy="{ty + 44}" r="20" fill="#FFE8B0" opacity="0.9"/>',
                      f'<path d="M{tx},{ty + 62} Q{tx + 40},{ty + 40} {tx + 80},{ty + 58} T{tx + tile_w},{ty + 52} '
                      f'V{ty + tile_h} H{tx} Z" fill="#5A1E4C" opacity="0.75"/>']
        elif i == 1:    # waves
            for k in range(3):
                yy = ty + 38 + k * 14
                parts.append(f'<path d="M{tx},{yy} q19,-9 39,0 t39,0 t39,0 t39,0" stroke="#FFFFFF" stroke-width="3" '
                             f'fill="none" opacity="{0.55 - k * 0.12:.2f}"/>')
        else:           # mountains
            parts += [f'<path d="M{tx + 10},{ty + tile_h} L{tx + 58},{ty + 30} L{tx + 92},{ty + 62} L{tx + 116},{ty + 40} '
                      f'L{tx + tile_w},{ty + tile_h} Z" fill="#6B2A1A" opacity="0.55"/>']
        if i == 0:      # focused tile: thin white outline
            parts.append(rect(tx - 3, ty - 3, tile_w + 6, tile_h + 6, 12, "none", 1, 'stroke="#FFFFFF" stroke-width="2.5"'))
        parts += [rect(tx + 10, ty + tile_h - 10, tile_w - 20, 3, 1.5, "#FFFFFF", 0.25),
                  rect(tx + 10, ty + tile_h - 10, (tile_w - 20) * (0.7, 0.35, 0.55)[i], 3, 1.5, "#FFFFFF", 0.9),
                  rect(tx, ty + tile_h + 9, 70 + i * 12, 7, 3.5, "#FFFFFF", 0.35)]
    # Library: a label, two pills and a row of posters
    ly = y0 + 160
    parts += [rect(x0 + 24, ly, 52, 8, 4, "#FFFFFF", 0.5),
              rect(x0 + 90, ly - 7, 70, 22, 11, "#6C5CE7", 0.95),
              rect(x0 + 168, ly - 7, 62, 22, 11, "#FFFFFF", 0.14)]
    posters = [("#3A7BD5", "#00D2FF"), ("#8E2DE2", "#4A00E0"), ("#F7971E", "#FFD200"), ("#11998E", "#38EF7D"),
               ("#EB5757", "#7B2FF7"), ("#4B6CB7", "#182848"), ("#F857A6", "#FF5858")]
    for i in range(8):
        px = x0 + 24 + i * 58
        parts.append(rect(px, ly + 26, 46, 66, 6, f"url(#poster{i % len(posters)})"))
        parts.append(f'<circle cx="{px + 23}" cy="{ly + 52}" r="{8 + (i * 5) % 7}" fill="#FFFFFF" opacity="0.18"/>')
    # Apps: small rounded tiles in plain colours, no logos
    ay = y0 + h - 44
    for i, c in enumerate(["#2D3748", "#3B4B6B", "#4A3F6B", "#2F5D62", "#5B4636", "#3D4F7C", "#2B3A55"]):
        parts.append(rect(x0 + 24 + i * 72, ay, 62, 32, 7, c, 0.95))
        parts.append(rect(x0 + 24 + i * 72 + 21, ay + 11, 20, 10, 3, "#FFFFFF", 0.35))
    parts.append("</g>")
    return parts


def banner(name, t):
    defs = [
        gradient("bg", t["bg1"], t["bg2"]),
        gradient("ocean", "#16304F", "#2C2452"),
        f'<clipPath id="screen"><rect x="676" y="44" width="548" height="308" rx="10"/></clipPath>',
    ]
    arts = [("#FF8A5B", "#C2386B"), ("#2FB7A4", "#1E5D8C"), ("#F2C94C", "#E0703A")]
    defs += [gradient(f"art{i}", c1, c2) for i, (c1, c2) in enumerate(arts)]
    posters = [("#3A7BD5", "#00D2FF"), ("#8E2DE2", "#4A00E0"), ("#F7971E", "#FFD200"), ("#11998E", "#38EF7D"),
               ("#EB5757", "#7B2FF7"), ("#4B6CB7", "#182848"), ("#F857A6", "#FF5858")]
    defs += [gradient(f"poster{i}", c1, c2, x2="0.3") for i, (c1, c2) in enumerate(posters)]

    body = [rect(0, 0, W, H, 0, "url(#bg)")]
    # icon, name and tagline
    body += [rect(72, 118, 96, 96, 24, t["icon"]), house(120, 168, 0.62, "#FFFFFF")]
    body.append(text(BOLD, "Couchlight", 192, 190, 64, t["title"]))
    body.append(text(REGULAR, "A calm home screen for your TV,", 74, 266, 27, t["text"]))
    body.append(text(REGULAR, "set up in one go and undone just as easily.", 74, 302, 27, t["text"]))
    body.append(text(REGULAR, "Free and open source", 74, 346, 18, t["muted"]))
    body += tv(t)

    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">'
           f'<defs>{"".join(defs)}</defs>{"".join(body)}</svg>\n')
    OUT.mkdir(exist_ok=True)
    (OUT / f"banner-{name}.svg").write_text(svg, encoding="utf-8")

    dom = skia.SVGDOM.MakeFromStream(skia.MemoryStream(svg.encode("utf-8")))
    surface = skia.Surface(W, H)
    with surface as canvas:
        dom.render(canvas)
    surface.makeImageSnapshot().save(str(OUT / f"banner-{name}.png"), skia.kPNG)


for theme_name, theme in THEMES.items():
    banner(theme_name, theme)
    print(f"docs/banner-{theme_name}.svg and .png")
