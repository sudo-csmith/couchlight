"""Makes the textures for the player look's buttons ("Skip intro", "Skip", "Next episode") and the
next-episode card.

Writes into kodi/skin.estuary.couchlight/media/couch/:
  next.png, skip.png   icons, white on transparent, 48x48 (drawn at 24x24; tinted dark by the skin)
  capl.png, capr.png   white half discs, 64x128, the two ends of the countdown fill (drawn at 32x64)
  card.png             white rounded square, 96x96, corners of 24 (drawn with border="24", tinted)
  thumbmask.png        the next-episode still's shape, 376x212 with corners of 12 (used as diffuse)
Needs Pillow and numpy. Push the files to .kodi/addons/skin.estuary.couchlight/media/couch/ on the Shield.
"""
import os

import numpy as np
from PIL import Image, ImageDraw

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "kodi", "skin.estuary.couchlight", "media", "couch")
K = 8          # drawn at 8x, then reduced: smooth edges


def rounded_poly(draw, pts, r, fill=255):
    """A polygon with rounded corners: the polygon shrunk by r, grown back by a disc of radius r."""
    pts = np.array(pts, float)
    c = pts.mean(axis=0)
    inner = [tuple(p + (c - p) / np.linalg.norm(c - p) * r * 1.6) for p in pts]
    draw.polygon(inner, fill=fill)
    for i in range(len(inner)):
        a, b = inner[i], inner[(i + 1) % len(inner)]
        draw.line([a, b], fill=fill, width=int(2 * r))
        draw.ellipse([a[0] - r, a[1] - r, a[0] + r, a[1] + r], fill=fill)


def icon(name, shapes):
    size = 48 * K
    im = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(im)
    for kind, pts in shapes:
        pts = [(x * K, y * K) for x, y in pts]
        if kind == "tri":
            rounded_poly(d, pts, 2.2 * K)
        else:                                       # a bar with round ends
            (x0, y0), (x1, y1) = pts
            d.rounded_rectangle([x0, y0, x1, y1], radius=(x1 - x0) / 2, fill=255)
    alpha = im.resize((48, 48), Image.LANCZOS)
    white = Image.new("L", (48, 48), 255)
    Image.merge("RGBA", (white, white, white, alpha)).save(os.path.join(OUT, name + ".png"))


# Next episode: a play triangle and a bar.   Skip: two triangles and a bar.
icon("next", [("tri", [(7, 7), (7, 41), (33, 24)]), ("bar", [(36, 7), (42, 41)])])
icon("skip", [("tri", [(2, 9), (2, 39), (21, 24)]), ("tri", [(18, 9), (18, 39), (37, 24)]), ("bar", [(39, 9), (45, 39)])])

# Half discs for the two ends of the countdown fill.
disc = Image.new("L", (512, 512), 0)
ImageDraw.Draw(disc).ellipse([0, 0, 511, 511], fill=255)
disc = disc.resize((128, 128), Image.LANCZOS)
white = Image.new("L", (64, 128), 255)
for name, box in (("capl", (0, 0, 64, 128)), ("capr", (64, 0, 128, 128))):
    Image.merge("RGBA", (white, white, white, disc.crop(box))).save(os.path.join(OUT, name + ".png"))


def rounded(name, w, h, r):
    """A white rounded rectangle of exactly w x h, corners of radius r, smooth edges."""
    big = Image.new("L", (w * 4, h * 4), 0)
    ImageDraw.Draw(big).rounded_rectangle([0, 0, w * 4 - 1, h * 4 - 1], radius=r * 4, fill=255)
    a = big.resize((w, h), Image.LANCZOS)
    full = Image.new("L", (w, h), 255)
    Image.merge("RGBA", (full, full, full, a)).save(os.path.join(OUT, name + ".png"))


rounded("card", 96, 96, 24)
rounded("thumbmask", 376, 212, 12)
print("written to", OUT)
