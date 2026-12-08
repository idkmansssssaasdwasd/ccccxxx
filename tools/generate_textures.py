#!/usr/bin/env python3
"""Generates the 16x16 pixel-art textures plus item/model JSON for the CustomDisc resource pack.
Pure standard library (no Pillow). Run from anywhere:  python3 tools/generate_textures.py
"""
import json, math, os, struct, zlib

ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "resourcepack", "assets", "customdisc"))
TEX = os.path.join(ROOT, "textures", "item")
MODELS = os.path.join(ROOT, "models", "item")
ITEMS = os.path.join(ROOT, "items")
for d in (TEX, MODELS, ITEMS):
    os.makedirs(d, exist_ok=True)


def c(h, a=255):
    h = h.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)


def new():
    return [[(0, 0, 0, 0) for _ in range(16)] for _ in range(16)]


def write_png(path, img):
    raw = bytearray()
    for row in img:
        raw.append(0)
        for r, g, b, a in row:
            raw += bytes((r, g, b, a))

    def chunk(tag, data):
        body = tag + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 16, 16, 8, 6, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)


def put(img, pts, col):
    for x, y in pts:
        img[y][x] = col


# ----------------------------------------------------------------------------- discs
RIM = c("#0b0b10")
VINYL_A = c("#17171f")
VINYL_B = c("#22222c")
SHINE = c("#5b5b73")
SHINE2 = c("#3a3a4a")
WHITE = c("#ffffff")


def shade(col, f):
    return (int(col[0] * f), int(col[1] * f), int(col[2] * f), 255)


def glyph_youtube(img):
    put(img, [(9, 5), (9, 6), (10, 6), (9, 7), (10, 7), (11, 7), (9, 8), (10, 8), (9, 9)], WHITE)


def glyph_soundcloud(img):
    put(img, [(4, 7), (4, 8), (5, 6), (5, 7), (5, 8), (5, 9), (6, 5), (6, 6), (6, 7), (6, 8), (6, 9), (6, 10)], WHITE)


def glyph_tiktok(img):
    put(img, [(11, 5), (11, 6), (11, 7), (11, 8)], c("#fe2c55"))
    put(img, [(10, 5), (10, 6), (10, 7), (10, 8)], c("#25f4ee"))
    put(img, [(9, 9), (10, 9), (9, 10)], WHITE)
    put(img, [(10, 5), (10, 6), (10, 7)], WHITE)


def glyph_note(img):
    put(img, [(10, 5), (10, 6), (10, 7), (10, 8), (11, 5), (11, 6), (9, 9), (10, 9), (9, 10)], WHITE)


def draw_disc(label, glyph, split=None):
    img = new()
    label_dark = shade(label, 0.65)
    for y in range(16):
        for x in range(16):
            dx, dy = x + 0.5 - 8, y + 0.5 - 8
            d = math.hypot(dx, dy)
            if d > 7.6 or d < 1.0:
                continue
            if d > 6.9:
                col = RIM
            elif d <= 1.9:
                col = label_dark
            elif d <= 4.0:
                col = label
                if split is not None and dx < 0:
                    col = split
            elif d <= 4.7:
                col = label_dark
            else:
                col = VINYL_A if int(d * 1.6) % 2 == 0 else VINYL_B
                if dx + dy < -4.5 and d > 5.0:
                    col = SHINE if (x + y) % 2 == 0 else SHINE2
                elif dx + dy > 5.6:
                    col = SHINE2
            img[y][x] = col
    glyph(img)
    return img


discs = {
    "disc_youtube": draw_disc(c("#e62117"), glyph_youtube),
    "disc_soundcloud": draw_disc(c("#ff5500"), glyph_soundcloud),
    "disc_tiktok": draw_disc(c("#fe2c55"), glyph_tiktok, split=c("#25f4ee")),
    "disc_generic_0": draw_disc(c("#8e44ad"), glyph_note),
    "disc_generic_1": draw_disc(c("#1abc9c"), glyph_note),
    "disc_generic_2": draw_disc(c("#f1c40f"), glyph_note),
    "disc_generic_3": draw_disc(c("#ff6fb5"), glyph_note),
}

# ----------------------------------------------------------------------------- MP3 player
def draw_mp3():
    img = new()
    BODY, HI, LO = c("#2b2d33"), c("#4a4d57"), c("#14151a")
    for y in range(16):
        for x in range(3, 13):
            if (x in (3, 12)) and (y in (0, 15)):
                continue
            col = BODY
            if x == 3 or y == 0:
                col = HI
            if x == 12 or y == 15:
                col = LO
            img[y][x] = col
    # screen (x4..11, y1..6)
    SB, SBG = c("#0b0c10"), c("#13324a")
    for y in range(1, 7):
        for x in range(4, 12):
            edge = x in (4, 11) or y in (1, 6)
            img[y][x] = SB if edge else SBG
    # equalizer bars inside x5..10, y2..5
    heights = [2, 3, 4, 2, 3, 1]
    for i, h in enumerate(heights):
        x = 5 + i
        for k in range(h):
            y = 5 - k
            img[y][x] = c("#d6fff0") if k == h - 1 else c("#3ddc84")
    # click wheel centre (8, 11)
    for y in range(7, 15):
        for x in range(4, 12):
            d = math.hypot(x + 0.5 - 8, y + 0.5 - 11)
            if d <= 3.6:
                img[y][x] = c("#8d909a") if d > 3.0 else c("#c9ccd4")
            if d < 1.45:
                img[y][x] = c("#3a3d46")
    img[10][7] = c("#6b6f7b")  # centre button highlight
    put(img, [(7, 8), (8, 8), (7, 13), (8, 13), (5, 10), (5, 11), (10, 10), (10, 11)], c("#555966"))
    put(img, [(13, 3), (13, 4)], c("#9aa0ab"))  # hold switch
    return img


mp3 = draw_mp3()

# ----------------------------------------------------------------------------- output
names = []
for name, img in list(discs.items()) + [("mp3_player", mp3)]:
    names.append(name)
    write_png(os.path.join(TEX, name + ".png"), img)
    with open(os.path.join(MODELS, name + ".json"), "w") as f:
        json.dump({"parent": "minecraft:item/generated", "textures": {"layer0": "customdisc:item/" + name}}, f, indent=2)
    with open(os.path.join(ITEMS, name + ".json"), "w") as f:
        json.dump({"model": {"type": "minecraft:model", "model": "customdisc:item/" + name}}, f, indent=2)

print("Generated", len(names), "textures/models/item definitions in", ROOT)
