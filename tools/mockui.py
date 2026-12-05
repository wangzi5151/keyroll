"""Layout mock of NeonPanel (same arithmetic as NeonPanel.java) for visual review.

ASCII only - this is a layout/preview render, the real app draws Chinese via the
system font. Screen: 1080x2400 @ density 3.0 (xxhdpi).
"""
import math
import random

from PIL import Image, ImageDraw, ImageFont

W, H = 1080, 2400
D = 3.0
MONO = '/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf'
MONO_R = '/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf'

BG = (5, 7, 13)
CYAN = (0, 229, 255)
MAGENTA = (255, 45, 149)
VIOLET = (139, 92, 255)
MINT = (53, 214, 164)
DIM = (65, 98, 122)

random.seed(7)


def fnt(px, bold=True):
    return ImageFont.truetype(MONO if bold else MONO_R, int(px))


def main(out='build/ui-mock.png'):
    img = Image.new('RGB', (W, H), BG)
    dr = ImageDraw.Draw(img, 'RGBA')

    # gradient
    for y in range(H):
        t = y / H
        if t < 0.5:
            k = t / 0.5
            c = (int(7 + 0 * k), int(16 - 9 * k), int(24 - 11 * k))
        else:
            k = (t - 0.5) / 0.5
            c = (int(5 + 6 * k), int(7 - 1 * k), int(13 + 7 * k))
        dr.line([0, y, W, y], fill=c)

    # hex rain
    hexs = "0123456789ABCDEF"
    for i in range(22):
        colw = W / 22
        y0 = random.uniform(-300, H)
        for k in range(14):
            yy = y0 + k * D * 15
            if -20 < yy < H + 20:
                a = 38 + (k * 13) % 110
                dr.text((i * colw + colw * 0.25, yy), random.choice(hexs), font=fnt(D * 11, False),
                        fill=(27, 107, 138, a))

    # perspective grid
    horizon = H * 0.55
    for i in range(13):
        x0 = (W / 12) * i
        x1 = W / 2 + (x0 - W / 2) * 0.12
        dr.line([x0, H, x1, horizon], fill=(13, 34, 51), width=2)
    for i in range(14):
        f = i / 14
        y = horizon + (H - horizon) * f * f
        dr.line([0, y, W, y], fill=(43, 140, 176, int(64 * (1 - f)) + 8), width=2)

    # particles
    for i in range(0, 48, 2):
        px = random.uniform(0, W)
        py = random.uniform(0, H)
        col = (255, 45, 149, 90) if i % 4 == 0 else (0, 229, 255, 90)
        dr.ellipse([px, py, px + 4, py + 4], fill=col)

    # header
    dr.text((20 * D, 44 * D - 27 * D * 0.8), "KEYROLL", font=fnt(27 * D), fill=(234, 253, 255))
    dr.text((20 * D, 44 * D + 12), "LIVE ROLLING KEY // ROLLING CIPHER", font=fnt(9.5 * D, False),
            fill=(63, 169, 199))

    # status chip
    label = "ARMED"
    tw = dr.textlength(label, font=fnt(10 * D))
    cw, ch = tw + 26 * D, 22 * D
    x0 = W - 20 * D - cw
    dr.rounded_rectangle([x0, 28 * D, x0 + cw, 28 * D + ch], radius=ch / 2, outline=CYAN, width=3,
                         fill=(0, 229, 255, 30))
    dr.ellipse([x0 + 10 * D - 2.6 * D, 28 * D + ch / 2 - 2.6 * D, x0 + 10 * D + 2.6 * D,
                28 * D + ch / 2 + 2.6 * D], fill=CYAN)
    dr.text((x0 + 17 * D, 28 * D + ch / 2 - 3.4 * D), label, font=fnt(10 * D), fill=CYAN)

    # key card
    card_top = H * 0.125
    card_h = min(H * 0.315, D * 300)
    card = [16 * D, card_top, W - 16 * D, card_top + card_h]
    dr.rounded_rectangle(card, radius=14 * D, fill=(6, 12, 20), outline=(0, 229, 255), width=4)
    k = 18 * D
    for a, b in [((card[0], card[1] + k), (card[0], card[1])),
                 ((card[0], card[1]), (card[0] + k, card[1])),
                 ((card[2] - k, card[3]), (card[2], card[3])),
                 ((card[2], card[3]), (card[2], card[3] - k))]:
        dr.line([a, b], fill=MAGENTA, width=6)

    dr.text((card[0] + 18 * D, card[1] + 14 * D), "LIVE KEY / ROLLING", font=fnt(9 * D, False),
            fill=(46, 127, 153))

    key = "A3F91C7EBD52048FA6C1D9387B04E25F"
    cellw = (card[2] - card[0] - 36 * D) / 8
    size = min(cellw * 0.9, (card_h - 96 * D) / 4.6)
    kf = fnt(size)
    first_y = card[1] + 60 * D
    for row in range(4):
        for col in range(8):
            ch_ = key[row * 8 + col]
            cx = card[0] + 18 * D + col * cellw
            cy = first_y + row * size * 1.12
            dr.text((cx, cy), ch_, font=kf, fill=CYAN if row % 2 == 0 else (143, 239, 255))

    bar_y = card[3] - 36 * D
    bar_w = card[2] - card[0] - 36 * D
    dr.rounded_rectangle([card[0] + 18 * D, bar_y, card[0] + 18 * D + bar_w, bar_y + 5 * D],
                         radius=3 * D, fill=(11, 25, 38))
    dr.rounded_rectangle([card[0] + 18 * D, bar_y, card[0] + 18 * D + bar_w * 0.62, bar_y + 5 * D],
                         radius=3 * D, fill=CYAN)
    dr.text((card[0] + 18 * D, bar_y + 8 * D), "WIN PBYWWDRCBP", font=fnt(9.5 * D), fill=(63, 169, 199))
    t2 = "ROLL 19s"
    dr.text((card[2] - 18 * D - dr.textlength(t2, font=fnt(9.5 * D)), bar_y + 8 * D), t2,
            font=fnt(9.5 * D), fill=CYAN)

    # buttons
    gap = 12 * D
    top = card[3] + 16 * D
    bh = max(54 * D, min(88 * D, H * 0.072))
    bw = (W - 32 * D - gap) / 2
    labels = [("ENCRYPT", CYAN), ("DECRYPT", MAGENTA), ("LIVE KEY", VIOLET), ("BLACKBOX", MINT)]
    for i, (lab, col) in enumerate(labels):
        x = 16 * D + (i % 2) * (bw + gap)
        y = top + (i // 2) * (bh + gap)
        dr.rounded_rectangle([x, y, x + bw, y + bh], radius=10 * D, fill=(7, 14, 22), outline=col, width=4)
        dr.text((x + 15 * D, y + 14 * D), lab, font=fnt(13 * D), fill=(242, 254, 255))
        dr.text((x + 15 * D, y + 34 * D), "action", font=fnt(9.5 * D, False), fill=(111, 168, 188))
        ax, ay = x + bw - 26 * D, y + 34 * D
        dr.line([(ax, ay - 7 * D), (ax + 7 * D, ay), (ax, ay + 7 * D)], fill=col, width=5)

    # telemetry
    tele_top = top + bh * 2 + gap + 14 * D
    tele_bot = H - 104 * D
    dr.rounded_rectangle([16 * D, tele_top, W - 16 * D, tele_bot], radius=12 * D, fill=(6, 12, 20),
                         outline=(18, 48, 63), width=3)
    dr.text((30 * D, tele_top + 9 * D), "TELEMETRY", font=fnt(8.5 * D, False), fill=(46, 127, 153))
    rows = [("WINDOW IDX", "58,900,123"), ("KEY MATERIAL", "PBKDF2-120K > SHA-256"),
            ("CIPHER", "KROLL-1 chained roll"), ("ROLL BLOCK", "A3F91C7E..."),
            ("ENTROPY", "256 bit / nominal"), ("LOCK STATE", "ARMED")]
    ry = tele_top + 36 * D
    bar_base = tele_bot - 16 * D
    for a, b in rows:
        if ry > bar_base - 30 * D:
            break
        dr.text((30 * D, ry), a, font=fnt(9.5 * D), fill=(63, 169, 199))
        dr.text((30 * D + 104 * D, ry), b, font=fnt(9.5 * D), fill=(159, 232, 255))
        dr.line([30 * D, ry + 14 * D, W - 30 * D, ry + 14 * D], fill=(13, 35, 49), width=2)
        ry += 22 * D
    bx = 30 * D
    bwid = (W - 30 * D - bx) / 24
    for i in range(24):
        v = 0.35 + 0.65 * abs(math.sin(i * 0.7 + 1.3))
        hh = 10 * D * v
        dr.rectangle([bx + i * bwid, bar_base - hh, bx + i * bwid + bwid * 0.55, bar_base],
                     fill=(0, 229, 255, 200 - i * 4))

    # footer
    fy = H - 66 * D
    dr.text((18 * D, fy - 26 * D), "> sealed report.pdf -> 84 KB", font=fnt(9 * D, False), fill=(87, 224, 255))
    dr.text((18 * D, fy - 13 * D), "> key engine ready (612ms)", font=fnt(9 * D, False), fill=(37, 65, 79))
    dr.text((18 * D, H - 26 * D), "KEYROLL v1.0 - SHA-256 ROLL CHAIN - PBKDF2-120K", font=fnt(9 * D, False),
            fill=(27, 49, 64))

    img.save(out)
    print('mock ->', out)


if __name__ == '__main__':
    import sys
    main(sys.argv[1] if len(sys.argv) > 1 else 'build/ui-mock.png')
