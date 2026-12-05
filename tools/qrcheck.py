"""Independent verifier for a QR matrix produced by QrCode.java.

Does not reuse the encoder logic: re-derives function patterns, reads format info
with BCH validation, unmasks, de-interleaves and runs Reed-Solomon syndrome checks.
"""
import sys

DATA_CODEWORDS = [16, 28, 44, 64, 86, 108, 124, 154, 182, 216]
EC_BLOCKS = [(10, [16]), (16, [28]), (26, [44]), (18, [32, 32]), (24, [43, 43]),
             (16, [27] * 4), (18, [31] * 4), (22, [38, 38, 39, 39]), (22, [36, 36, 36, 37, 37]),
             (26, [43, 43, 43, 43, 44])]
ALIGN = [[], [6, 18], [6, 22], [6, 26], [6, 30], [6, 34], [6, 22, 38], [6, 24, 42],
         [6, 26, 46], [6, 28, 50]]

EXP = [0] * 512
LOG = [0] * 256


def _init_gf():
    x = 1
    for i in range(255):
        EXP[i] = x
        LOG[x] = i
        x <<= 1
        if x >= 256:
            x ^= 0x11D
    for i in range(255, 512):
        EXP[i] = EXP[i - 255]


def mul(a, b):
    if a == 0 or b == 0:
        return 0
    return EXP[LOG[a] + LOG[b]]


_init_gf()


def read_matrix(path):
    rows = [l.strip() for l in open(path) if l.strip()]
    return [[c == '1' for c in r] for r in rows]


def get_bit(v, i):
    return (v >> i) & 1


def main():
    m = read_matrix('build/qr.txt')
    payload = open('build/qr.payload').read().strip()
    n = len(m)
    assert all(len(r) == n for r in m), 'matrix not square'
    ver = (n - 17) // 4
    print(f'matrix {n}x{n} -> version {ver}')
    ok = True

    # --- finder patterns ---
    corners = [(0, 0), (n - 7, 0), (0, n - 7)]
    for cx, cy in corners:
        ring = all(m[cy][cx + i] for i in range(7))
        inner_light = not any(m[cy + 1][cx + i] for i in range(1, 6))
        core = m[cy + 3][cx + 3]
        ok &= ring and inner_light and core
    print('finder patterns:', 'OK' if ok else 'BROKEN')

    # --- timing ---
    timing = all(m[6][i] == (i % 2 == 0) for i in range(8, n - 8)) and \
             all(m[i][6] == (i % 2 == 0) for i in range(8, n - 8))
    print('timing patterns:', 'OK' if timing else 'BROKEN')
    ok &= timing

    # --- format info (read from top-left copy) ---
    bits = 0
    for i in range(15):
        if i < 6:
            b = m[i][8]
        elif i == 6:
            b = m[7][8]
        elif i == 7:
            b = m[8][8]
        elif i == 8:
            b = m[8][7]
        else:
            b = m[8][14 - i]
        if b:
            bits |= 1 << i
    fmt = bits ^ 0x5412
    data = fmt >> 10
    rem = fmt & 0x3FF
    chk = (data << 10) | rem
    # BCH-15 verify: remainder of (data<<10|rem) mod g(x) must be zero
    v = chk
    for i in range(14, 9, -1):
        if (v >> i) & 1:
            v ^= 0x537 << (i - 10)
    print(f'format bits=0x{bits:04X} level={(data>>3)&3} mask={data&7} bch_ok={v == 0}')
    ok &= (v == 0)
    mask = data & 7

    # --- function map ---
    fn = [[False] * n for _ in range(n)]
    for y in range(n):
        for x in range(n):
            pass
    for i in range(n):
        fn[6][i] = fn[i][6] = True
    for cx, cy in [(3, 3), (n - 4, 3), (3, n - 4)]:
        for dy in range(-4, 5):
            for dx in range(-4, 5):
                x, y = cx + dx, cy + dy
                if 0 <= x < n and 0 <= y < n:
                    fn[y][x] = True
    centers = ALIGN[ver - 1]
    for i in range(len(centers)):
        for j in range(len(centers)):
            if (i, j) in ((0, 0), (0, len(centers) - 1), (len(centers) - 1, 0)):
                continue
            for dy in range(-2, 3):
                for dx in range(-2, 3):
                    fn[centers[j] + dy][centers[i] + dx] = True
    if ver >= 7:
        for i in range(18):
            a, b = n - 11 + i % 3, i // 3
            fn[b][a] = fn[a][b] = True
    for i in range(9):
        fn[8][i] = True
        fn[i][8] = True
    for i in range(8):
        fn[8][n - 1 - i] = True
        fn[n - 1 - i][8] = True
    fn[n - 8][8] = True

    def masked(x, y):
        if mask == 0: return (x + y) % 2 == 0
        if mask == 1: return y % 2 == 0
        if mask == 2: return x % 3 == 0
        if mask == 3: return (x + y) % 3 == 0
        if mask == 4: return (x // 3 + y // 2) % 2 == 0
        if mask == 5: return (x * y) % 2 + (x * y) % 3 == 0
        if mask == 6: return ((x * y) % 2 + (x * y) % 3) % 2 == 0
        return ((x + y) % 2 + (x * y) % 3) % 2 == 0

    # --- read bits ---
    bitstream = []
    right = n - 1
    while right >= 1:
        if right == 6:
            right = 5
        for vert in range(n):
            for j in range(2):
                x = right - j
                upward = ((right + 1) & 2) == 0
                y = n - 1 - vert if upward else vert
                if fn[y][x]:
                    continue
                bitstream.append(m[y][x] ^ masked(x, y))
        right -= 2

    ec_per_block, datas = EC_BLOCKS[ver - 1]
    total_cw = sum(datas) + ec_per_block * len(datas)
    bits = bitstream[:total_cw * 8]
    cw = [int(''.join('1' if b else '0' for b in bits[i * 8:(i + 1) * 8]), 2) for i in range(total_cw)]
    print(f'read {total_cw} codewords ({len(bitstream)} module bits available)')

    # --- de-interleave ---
    blocks = [{'d': [], 'e': []} for _ in datas]
    p = 0
    maxd = max(datas)
    for i in range(maxd):
        for bi, dl in enumerate(datas):
            if i < dl:
                blocks[bi]['d'].append(cw[p]); p += 1
    for i in range(ec_per_block):
        for bi in range(len(datas)):
            blocks[bi]['e'].append(cw[p]); p += 1

    # --- RS syndrome check (all syndromes must vanish) ---
    bad = 0
    for blk in blocks:
        total = blk['d'] + blk['e']
        for i in range(ec_per_block):
            s = 0
            for j, c in enumerate(total):
                s ^= mul(c, EXP[(i * (len(total) - 1 - j)) % 255])
            if s != 0:
                bad += 1
    print('RS syndromes:', 'ALL ZERO (valid)' if bad == 0 else f'{bad} NON-ZERO (corrupt)')
    ok &= (bad == 0)

    # --- decode payload ---
    stream = []
    for blk in blocks:
        for b in blk['d']:
            stream.extend([(b >> (7 - k)) & 1 for k in range(8)])
    idx = 0

    def take(k):
        nonlocal idx
        v = 0
        for _ in range(k):
            v = (v << 1) | stream[idx]
            idx += 1
        return v

    mode = take(4)
    ln = take(8 if ver < 10 else 16)
    text = ''.join(chr(take(8)) for _ in range(ln))
    print(f'mode={mode:04b} len={ln} text="{text}"')
    match = (mode == 4 and text == payload)
    print('payload roundtrip:', 'MATCH' if match else 'MISMATCH')
    ok &= match
    print('\nQR VERDICT:', 'VALID' if ok else 'INVALID')
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
