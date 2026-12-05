"""Generate the KeyRoll launcher icon with PIL (no external assets)."""
import math
import os

from PIL import Image, ImageDraw, ImageFilter

S = 1024          # supersampled canvas
OUT = 512


def hexagon(cx, cy, r, rot=0.0):
    return [(cx + r * math.cos(rot + i * math.pi / 3.0),
             cy + r * math.sin(rot + i * math.pi / 3.0)) for i in range(6)]


def main(dst):
    img = Image.new('RGBA', (S, S), (5, 7, 13, 255))
    dr = ImageDraw.Draw(img)

    # --- background radial gradient -------------------------------------
    step = 4
    for y in range(0, S, step):
        for x in range(0, S, step):
            d = math.hypot(x - S / 2, y - S / 2) / (S / 2)
            t = min(1.0, d)
            r = int(5 + 10 * (1 - t) ** 2)
            g = int(7 + 40 * (1 - t) ** 3)
            b = int(13 + 62 * (1 - t) ** 3)
            dr.rectangle([x, y, x + step - 1, y + step - 1], fill=(r, g, b, 255))

    # --- glow layers -----------------------------------------------------
    glow = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    for i, r in enumerate((0.46, 0.36, 0.26)):
        gd.line(hexagon(S / 2, S / 2, S * r) + [hexagon(S / 2, S / 2, S * r)[0]],
                fill=(0, 229, 255, 90 - i * 20), width=10 - i * 2, joint='curve')
    gd.line(hexagon(S / 2, S / 2, S * 0.40, math.pi / 6) +
            [hexagon(S / 2, S / 2, S * 0.40, math.pi / 6)[0]],
            fill=(255, 45, 149, 70), width=8, joint='curve')
    glow = glow.filter(ImageFilter.GaussianBlur(26))
    img = Image.alpha_composite(img, glow)

    # --- crisp rings -----------------------------------------------------
    dr = ImageDraw.Draw(img)
    dr.line(hexagon(S / 2, S / 2, S * 0.46) + [hexagon(S / 2, S / 2, S * 0.46)[0]],
            fill=(0, 229, 255, 235), width=6, joint='curve')
    for k in range(12):                      # tick marks / key barrel
        a = k * math.pi / 6
        x1, y1 = S / 2 + S * 0.30 * math.cos(a), S / 2 + S * 0.30 * math.sin(a)
        x2, y2 = S / 2 + S * 0.335 * math.cos(a), S / 2 + S * 0.335 * math.sin(a)
        dr.line([x1, y1, x2, y2], fill=(0, 229, 255, 150), width=5)

    # --- keyhole glyph ---------------------------------------------------
    kh = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    kd = ImageDraw.Draw(kh)
    cx, cy = S / 2, S / 2 - S * 0.03
    kd.ellipse([cx - S * 0.105, cy - S * 0.105, cx + S * 0.105, cy + S * 0.105],
               fill=(255, 45, 149, 255))
    kd.polygon([(cx - S * 0.055, cy + S * 0.055), (cx + S * 0.055, cy + S * 0.055),
                (cx + S * 0.082, cy + S * 0.215), (cx - S * 0.082, cy + S * 0.215)],
               fill=(255, 45, 149, 255))
    kh = kh.filter(ImageFilter.GaussianBlur(18))
    img = Image.alpha_composite(img, kh)
    dr = ImageDraw.Draw(img)
    dr.ellipse([cx - S * 0.095, cy - S * 0.095, cx + S * 0.095, cy + S * 0.095],
               fill=(255, 60, 160, 255))
    dr.polygon([(cx - S * 0.05, cy + S * 0.05), (cx + S * 0.05, cy + S * 0.05),
                (cx + S * 0.075, cy + S * 0.205), (cx - S * 0.075, cy + S * 0.205)],
               fill=(255, 60, 160, 255))

    # --- scanlines -------------------------------------------------------
    ov = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    od = ImageDraw.Draw(ov)
    for y in range(0, S, 6):
        od.line([0, y, S, y], fill=(0, 0, 0, 46))
    img = Image.alpha_composite(img, ov)

    img = img.resize((OUT, OUT), Image.LANCZOS).convert('RGB')
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    img.save(dst, 'PNG', optimize=True)
    print('icon ->', dst, os.path.getsize(dst), 'bytes')


if __name__ == '__main__':
    import sys
    main(sys.argv[1] if len(sys.argv) > 1 else 'res/mipmap/ic_launcher.png')
