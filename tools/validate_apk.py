"""Strict pre-flight validator for the hand-built APK.

Re-implements the structural checks Android's PackageParser / ResTable /
ResXMLTree perform, plus the Android 11+ packaging rules that aapt-free builds
tend to violate:

  * resources.arsc must be STORED and 4-byte aligned (targetSdk >= 30)
  * every chunk size must stay inside its parent
  * every string reference must be in range
  * every ResTable entry must have a valid value type
  * manifest package must equal the arsc package name
  * every drawable entry must point at a file that exists in the zip
"""
import struct
import sys
import zipfile

FAIL = []


def bad(msg):
    FAIL.append(msg)
    print('  FAIL  ' + msg)


def ok(msg):
    print('  ok    ' + msg)


# ---------------------------------------------------------------- string pool

def parse_pool(buf, off, limit):
    t, hs, sz, cnt, styles = struct.unpack_from('<HHIII', buf, off)
    if t != 0x0001:
        bad(f'pool: wrong type 0x{t:04x} at {off}')
        return None
    if hs < 28 or sz < hs:
        bad(f'pool: bad header {hs}/{sz}')
        return None
    if off + sz > limit:
        bad('pool: overflows parent')
    flags, strings_start, styles_start = struct.unpack_from('<III', buf, off + 16)
    utf8 = bool(flags & 0x100)
    out = []
    for i in range(cnt):
        so = struct.unpack_from('<I', buf, off + hs + 4 * i)[0]
        p = off + strings_start + so
        if p >= off + sz:
            bad(f'pool: string {i} offset out of range')
            out.append('')
            continue
        if utf8:
            n1 = buf[p]
            if n1 & 0x80:
                n1 = ((n1 & 0x7F) << 8) | buf[p + 1]
                p += 2
            else:
                p += 1
            n2 = buf[p]
            if n2 & 0x80:
                n2 = ((n2 & 0x7F) << 8) | buf[p + 1]
                p += 2
            else:
                p += 1
            out.append(buf[p:p + n2].decode('utf-8', 'replace'))
        else:
            n = struct.unpack_from('<H', buf, p)[0]
            p += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from('<H', buf, p)[0]
                p += 2
            out.append(buf[p:p + 2 * n].decode('utf-16-le', 'replace'))
    return out


# ---------------------------------------------------------------- AXML

def check_axml(data, name='AndroidManifest.xml'):
    print(f'[{name}]')
    t, hs, sz = struct.unpack_from('<HHI', data, 0)
    if t != 0x0003 or hs != 8 or sz != len(data):
        bad(f'axml: bad root chunk type=0x{t:04x} hs={hs} size={sz} len={len(data)}')
        return {}
    p = 8
    pool = None
    rmap = []
    root_attrs = {}
    depth = 0
    root_tag = None
    while p < len(data):
        t, chs, csz = struct.unpack_from('<HHI', data, p)
        if csz < 8 or p + csz > len(data):
            bad(f'axml: chunk @{p} type=0x{t:04x} size={csz} overflows')
            return root_attrs
        if t == 0x0001:
            pool = parse_pool(data, p, p + csz)
        elif t == 0x0180:
            n = (csz - 8) // 4
            rmap = [struct.unpack_from('<I', data, p + 8 + 4 * i)[0] for i in range(n)]
        elif t == 0x0102:
            line, com, ns, nm = struct.unpack_from('<IIII', data, p + 8)
            a_start, a_size, a_count, id_idx, cls_idx, style_idx = struct.unpack_from(
                '<HHHHHH', data, p + 24)
            if a_start != 20 or a_size != 20:
                bad(f'axml: attr ext sizes {a_start}/{a_size}')
            if 16 + a_start + a_size * a_count > csz:
                bad(f'axml: attrs overflow chunk @{p}')
            if pool and (nm >= len(pool) or (ns != 0xFFFFFFFF and ns >= len(pool))):
                bad(f'axml: element name index {nm} out of range')
            tag = pool[nm] if pool and nm < len(pool) else '?'
            if depth == 0:
                root_tag = tag
            depth += 1
            if depth == 1:
                for i in range(a_count):
                    ao = p + 16 + a_start + i * a_size
                    ans, an, raw = struct.unpack_from('<III', data, ao)
                    if pool and an >= len(pool):
                        bad('axml: attr name index out of range')
                        continue
                    aname = pool[an]
                    vtype = data[ao + 15]
                    vdata = struct.unpack_from('<I', data, ao + 16)[0]
                    if vtype == 0x03:
                        if not pool or vdata >= len(pool):
                            bad(f'axml: attr {aname} string value out of range')
                        else:
                            root_attrs[aname] = pool[vdata]
                    else:
                        root_attrs[aname] = (vtype, vdata)
        elif t == 0x0103:
            depth -= 1
            if depth < 0:
                bad('axml: end element without start')
        p += csz

    if p != len(data):
        bad(f'axml: chunks end at {p}, file {len(data)}')
    if root_tag != 'manifest':
        bad(f'axml: root tag is {root_tag!r}, expected manifest')
    else:
        ok('root element <manifest>')
    if 'package' not in root_attrs:
        bad('axml: manifest has no package attribute')
    else:
        ok(f"package = {root_attrs['package']}")
    for must in ('versionCode', 'versionName', 'icon', 'label', 'theme'):
        if must not in root_attrs and must not in _collect_all_attrs(data, pool):
            bad(f'axml: missing android:{must}')
    return root_attrs


def _collect_all_attrs(data, pool):
    """cheap second pass to gather attribute names across all elements"""
    names = set()
    p = 8
    while p < len(data):
        t, chs, csz = struct.unpack_from('<HHI', data, p)
        if csz < 8:
            break
        if t == 0x0102:
            a_start, a_size, a_count = struct.unpack_from('<HHH', data, p + 24)
            for i in range(a_count):
                ao = p + 16 + a_start + i * a_size
                an = struct.unpack_from('<I', data, ao + 4)[0]
                if pool and an < len(pool):
                    names.add(pool[an])
        p += csz
    return names


# ---------------------------------------------------------------- ARSC

def check_arsc(data, manifest_pkg, zip_names):
    print('[resources.arsc]')
    t, hs, sz, pkgs = struct.unpack_from('<HHII', data, 0)
    if t != 0x0002 or hs < 12:
        bad(f'arsc: bad table header 0x{t:04x}')
        return
    if sz != len(data):
        bad(f'arsc: table size {sz} != file {len(data)}')
    else:
        ok(f'table size matches file ({sz} bytes), {pkgs} package(s)')

    pool = None
    p = hs
    pkg_name = None
    while p < sz:
        t, chs, csz = struct.unpack_from('<HHI', data, p)
        if csz < 8 or p + csz > sz:
            bad(f'arsc: chunk 0x{t:04x} @{p} size {csz} overflows')
            return
        if t == 0x0001:
            pool = parse_pool(data, p, p + csz)
            ok(f'global value strings: {len(pool)}')
        elif t == 0x0200:
            pid = struct.unpack_from('<I', data, p + 8)[0]
            raw = data[p + 12:p + 12 + 256]
            pkg_name = raw.decode('utf-16-le', 'ignore').split('\x00')[0]
            if pid != 0x7F:
                bad(f'arsc: package id 0x{pid:02x} (expected 0x7f)')
            if chs < 0x11C:
                bad(f'arsc: package header size 0x{chs:x} too small')
            ts_off, last_t, ks_off, last_k, tid_off = struct.unpack_from(
                '<IIIII', data, p + 12 + 256)
            if not (chs <= ts_off < csz) or not (chs <= ks_off < csz):
                bad('arsc: string pool offsets outside package')
            types = parse_pool(data, p + ts_off, p + csz)
            keys = parse_pool(data, p + ks_off, p + csz)
            ok(f'package "{pkg_name}": {len(types)} types, {len(keys)} keys')
            if pkg_name and manifest_pkg and pkg_name != manifest_pkg:
                bad(f'arsc package "{pkg_name}" != manifest "{manifest_pkg}"')

            q = p + chs
            n_type_chunks = 0
            while q < p + csz:
                tt, ths, tsz = struct.unpack_from('<HHI', data, q)
                if tsz < 8 or q + tsz > p + csz:
                    bad(f'arsc: sub-chunk 0x{tt:04x} @{q} bad size {tsz}')
                    break
                if tt == 0x0202:
                    tid, r0, r1, cnt = struct.unpack_from('<BBHI', data, q + 8)
                    if ths != 16:
                        bad(f'arsc: typeSpec header {ths}')
                    if q + ths + 4 * cnt > q + tsz:
                        bad('arsc: typeSpec flags overflow')
                elif tt == 0x0201:
                    n_type_chunks += 1
                    tid, flags, rsv, cnt, estart = struct.unpack_from('<BBHII', data, q + 8)
                    if ths < 20:
                        bad(f'arsc: type header {ths} too small')
                    if estart < ths + 4 * cnt:
                        bad('arsc: entriesStart overlaps offsets array')
                    if estart > tsz:
                        bad('arsc: entriesStart beyond chunk')
                    for i in range(cnt):
                        eo = struct.unpack_from('<I', data, q + ths + 4 * i)[0]
                        if eo == 0xFFFFFFFF:
                            continue
                        ep = q + estart + eo
                        if ep + 8 > q + tsz:
                            bad(f'arsc: entry {i} offset out of chunk')
                            continue
                        esz, efl = struct.unpack_from('<HH', data, ep)
                        k = struct.unpack_from('<I', data, ep + 4)[0]
                        if k >= len(keys):
                            bad(f'arsc: entry key index {k} >= {len(keys)}')
                            continue
                        if efl & 1:
                            continue
                        vt = data[ep + esz + 3]
                        vd = struct.unpack_from('<I', data, ep + esz + 4)[0]
                        if vt not in (0x01, 0x03, 0x10, 0x11, 0x12, 0x1C):
                            bad(f'arsc: entry {keys[k]} unknown value type 0x{vt:02x}')
                        if vt == 0x03:
                            if not pool or vd >= len(pool):
                                bad(f'arsc: entry {keys[k]} string idx {vd} out of range')
                            else:
                                path = pool[vd]
                                tname = types[tid - 1] if tid - 1 < len(types) else '?'
                                if tname in ('mipmap', 'drawable') and path not in zip_names:
                                    bad(f'{tname}/{keys[k]} -> {path} missing from zip')
                                else:
                                    ok(f'{tname}/{keys[k]} -> {path}')
                    if not (ths <= tsz):
                        bad('arsc: type chunk size < header')
                q += tsz
            if n_type_chunks == 0:
                bad('arsc: package has no type chunk')
        p += csz


# ---------------------------------------------------------------- main

def main(path):
    z = zipfile.ZipFile(path)
    infos = z.infolist()
    names = set(z.namelist())
    print(f'[{path}]  {len(infos)} entries')

    print('[zip packaging]')
    for info in infos:
        if info.filename == 'resources.arsc':
            if info.compress_type != 0:
                bad('resources.arsc is compressed (Android 11+ requires STORED)')
            else:
                ok('resources.arsc stored uncompressed')
        if info.compress_type == 0:
            with open(path, 'rb') as f:
                data = f.read()
            off = info.header_offset
            nl, el = struct.unpack_from('<HH', data, off + 26)
            dstart = off + 30 + nl + el
            if info.filename in ('resources.arsc', 'classes.dex') and dstart % 4:
                bad(f'{info.filename} not 4-byte aligned (offset {dstart})')
    if 'resources.arsc' not in names:
        bad('missing resources.arsc')
    if 'classes.dex' not in names:
        bad('missing classes.dex')
    dex = z.read('classes.dex')
    if dex[:4] != b'dex\n':
        bad('classes.dex has no dex magic')
    else:
        ok(f'classes.dex {len(dex)} bytes, version {dex[4:7].decode(errors="replace")}')

    attrs = check_axml(z.read('AndroidManifest.xml'))
    if 'resources.arsc' in names:
        check_arsc(z.read('resources.arsc'), attrs.get('package'), names)
    else:
        print('[resources.arsc]  (absent - resource-less build)')

    print()
    if FAIL:
        print(f'RESULT: {len(FAIL)} problem(s)')
        return 1
    print('RESULT: ALL CHECKS PASSED')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1] if len(sys.argv) > 1 else 'build/keyroll-signed.apk'))
