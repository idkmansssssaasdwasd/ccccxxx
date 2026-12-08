#!/usr/bin/env python3
"""Generates every texture, model and item definition of the CustomDisc resource pack.

Usage:  python3 tools/generate_textures.py        (needs Pillow: pip install pillow)

Output goes to src/main/resources/pack/assets/customdisc/ . Vanilla discs are never touched:
the plugin points items at these custom models with the item_model component.
"""
import colorsys
import json
import math
import os

from PIL import Image

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "main", "resources", "pack", "assets", "customdisc")
TEX = os.path.join(ROOT, "textures", "item")
MODELS = os.path.join(ROOT, "models", "item")
ITEMS = os.path.join(ROOT, "items")
for d in (TEX, MODELS, ITEMS):
    os.makedirs(d, exist_ok=True)

DISC_COUNT = 16


def hsv(h, s, v):
    r, g, b = colorsys.hsv_to_rgb(h % 1.0, s, v)
    return (int(r * 255), int(g * 255), int(b * 255), 255)


def make_disc(index):
    """A vinyl-style disc. 16 hues x 4 label patterns => 16 unique discs."""
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    px = img.load()
    hue = index / DISC_COUNT
    label_a = hsv(hue, 0.75, 0.95)
    label_b = hsv(hue + 0.08, 0.55, 0.65)
    label_c = hsv(hue + 0.5, 0.35, 1.0)
    pattern = index % 4
    cx = cy = 7.5
    for y in range(16):
        for x in range(16):
            dx, dy = x - cx, y - cy
            d = math.hypot(dx, dy)
            if d > 7.45:
                continue
            if d > 6.6:
                px[x, y] = (14, 14, 18, 255)            # rim
            elif d > 3.5:
                groove = int(d * 2) % 2 == 0
                px[x, y] = (30, 30, 36, 255) if groove else (22, 22, 27, 255)
            else:
                # label with four possible patterns
                if pattern == 0:
                    c = label_a if d > 1.6 else label_b
                elif pattern == 1:
                    c = label_a if y % 2 == 0 else label_b
                elif pattern == 2:
                    c = label_a if (x + y) < 15 else label_b
                else:
                    c = label_a if d < 2.3 else label_c
                px[x, y] = c
            if d < 1.1:
                px[x, y] = (0, 0, 0, 0)                  # spindle hole
    # glossy highlight on the upper-left of the vinyl
    for (x, y) in [(3, 3), (4, 2), (5, 2), (2, 4), (2, 5), (3, 4)]:
        r, g, b, a = px[x, y]
        if a:
            px[x, y] = (min(r + 60, 255), min(g + 60, 255), min(b + 70, 255), 255)
    return img


def make_mp3():
    """Classic click-wheel player: dark body, bright screen with equalizer, wheel, buttons."""
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    px = img.load()
    body = (38, 38, 44, 255)
    body_edge = (86, 86, 96, 255)
    body_dark = (22, 22, 26, 255)

    # body (x 3..12, y 0..15) with rounded corners
    for y in range(16):
        for x in range(3, 13):
            if (x in (3, 12)) and (y in (0, 15)):
                continue
            edge = x in (3, 12) or y in (0, 15)
            px[x, y] = body_edge if edge else body
    for y in range(1, 15):                                # subtle shading on the right side
        px[11, y] = body_dark

    # screen (x 4..11, y 2..7)
    for y in range(2, 8):
        for x in range(4, 12):
            frame = x in (4, 11) or y in (2, 7)
            px[x, y] = (18, 40, 52, 255) if frame else (120, 205, 230, 255)
    # equalizer bars inside the screen (x 5..10, y 3..6)
    heights = [1, 3, 2, 4, 2, 3]
    bar_cols = [(20, 90, 120, 255), (28, 120, 150, 255)]
    for i, h in enumerate(heights):
        x = 5 + i
        for k in range(h):
            y = 6 - k
            if y >= 3:
                px[x, y] = bar_cols[i % 2]

    # click wheel: ring radius 3.4 centred at (7.5, 11.0)
    cx, cy = 7.5, 11.0
    for y in range(8, 15):
        for x in range(4, 12):
            d = math.hypot(x - cx, y - cy)
            if d <= 3.6:
                px[x, y] = (196, 196, 206, 255) if d > 1.5 else (24, 24, 28, 255)
    # buttons around the wheel: top, bottom, left, right marks
    for (x, y) in [(7, 8), (8, 8), (7, 14), (8, 14), (4, 11), (11, 11)]:
        px[x, y] = (84, 84, 94, 255)
    # centre select button highlight
    px[7, 10] = (70, 70, 80, 255)
    # tiny play/pause marks next to the wheel edge
    px[5, 9] = (255, 255, 255, 255)
    px[10, 9] = (255, 255, 255, 255)
    return img


def write_json(path, data):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2)
        f.write("\n")


def write_item(name):
    write_json(os.path.join(ITEMS, name + ".json"),
               {"model": {"type": "minecraft:model", "model": "customdisc:item/" + name}})
    write_json(os.path.join(MODELS, name + ".json"),
               {"parent": "minecraft:item/generated", "textures": {"layer0": "customdisc:item/" + name}})


def main():
    seen = set()
    for i in range(DISC_COUNT):
        name = "disc_%02d" % i
        img = make_disc(i)
        raw = img.tobytes()
        assert raw not in seen, "duplicate disc texture"
        seen.add(raw)
        img.save(os.path.join(TEX, name + ".png"))
        write_item(name)
    make_mp3().save(os.path.join(TEX, "mp3_player.png"))
    write_item("mp3_player")
    write_json(os.path.join(ROOT, "lang", "en_us.json"), {"item.customdisc.mp3_player": "MP3 Player"})
    pack_root = os.path.join(ROOT, "..", "..")
    write_json(os.path.join(pack_root, "pack.mcmeta"), {
        "pack": {
            "description": "CustomDisc - discs and MP3 player",
            "min_format": 90,
            "max_format": 99
        }
    })
    print("Generated %d unique disc textures, the MP3 player and pack metadata." % DISC_COUNT)


if __name__ == "__main__":
    main()
