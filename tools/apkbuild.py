"""
KeyRoll offline APK toolchain (no aapt / no Android SDK native binaries).

Provides:
  * binary XML (AXML) writer for AndroidManifest.xml
  * resources.arsc writer for simple (non-complex) resources
  * resources.arsc reader (used to resolve framework resource ids from android.jar)
  * APK zip assembly + apksigner invocation

Pure python3 + stdlib.
"""
import io
import os
import struct
import subprocess
import zipfile

# ---------------------------------------------------------------- string pool

RES_STRING_POOL_TYPE = 0x0001
RES_TABLE_TYPE = 0x0002
RES_XML_TYPE = 0x0003
RES_XML_START_NAMESPACE_TYPE = 0x0100
RES_XML_END_NAMESPACE_TYPE = 0x0101
RES_XML_START_ELEMENT_TYPE = 0x0102
RES_XML_END_ELEMENT_TYPE = 0x0103
RES_XML_RESOURCE_MAP_TYPE = 0x0180
RES_TABLE_PACKAGE_TYPE = 0x0200
RES_TABLE_TYPE_TYPE = 0x0201
RES_TABLE_TYPE_SPEC_TYPE = 0x0202

TYPE_REFERENCE = 0x01
TYPE_STRING = 0x03
TYPE_INT_DEC = 0x10
TYPE_INT_HEX = 0x11

UTF8_FLAG = 0x100


def _utf8_len(n: int) -> bytes:
    if n > 0x7F:
        return struct.pack('<H', 0x8000 | n)
    return struct.pack('<B', n)


def string_pool(strings, utf8=True) -> bytes:
    """Serialize a ResStringPool chunk."""
    offsets, data = [], bytearray()
    for s in strings:
        offsets.append(len(data))
        raw = s.encode('utf-8')
        if utf8:
            data += _utf8_len(len(s)) + _utf8_len(len(raw)) + raw + b'\x00'
        else:
            enc = s.encode('utf-16-le')
            n = len(s)
            if n > 0x7FFF:
                data += struct.pack('<HH', 0x8000 | (n >> 16), n & 0xFFFF)
            else:
                data += struct.pack('<H', n)
            data += enc + b'\x00\x00'
    while len(data) % 4:
        data += b'\x00'
    count = len(strings)
    hdr = 28
    flags = UTF8_FLAG if utf8 else 0
    size = hdr + 4 * count + len(data)
    out = bytearray(struct.pack('<HHIIIIII', RES_STRING_POOL_TYPE, hdr, size,
                                count, 0, flags, hdr + 4 * count, 0))
    out += b''.join(struct.pack('<I', o) for o in offsets)
    out += data
    return bytes(out)


# ----------------------------------------------------------------- AXML

# android.R.attr ids (frameworks/base/core/res/res/values/public.xml, stable since API 1..)
ATTR_IDS = {
    'theme': 0x01010000,
    'label': 0x01010001,
    'icon': 0x01010002,
    'name': 0x01010003,
    'permission': 0x01010006,
    'debuggable': 0x0101000f,
    'exported': 0x01010010,
    'screenOrientation': 0x0101001e,
    'configChanges': 0x0101001f,
    'minSdkVersion': 0x0101020c,
    'versionCode': 0x0101021b,
    'versionName': 0x0101021c,
    'targetSdkVersion': 0x01010270,
    'allowBackup': 0x01010280,
    'hardwareAccelerated': 0x010102d3,
    'largeHeap': 0x0101035a,
    'supportsRtl': 0x010103af,
    'usesCleartextTraffic': 0x010104ec,
    'requestLegacyExternalStorage': 0x01010603,
    'roundIcon': 0x0101052c,
}

ANDROID_NS = 'http://schemas.android.com/apk/res/android'


class E:
    """Tiny element tree for the manifest."""

    def __init__(self, tag, attrs=None, children=None):
        self.tag = tag
        self.attrs = attrs or []      # list of (ns_prefix|None, name, (type, value))
        self.children = children or []


def _attr_chunk(ns_idx, name_idx, raw_idx, vtype, data):
    return struct.pack('<IIIHBBI', ns_idx, name_idx, raw_idx, 8, 0, vtype, data)


def axml(root: E) -> bytes:
    # 1. collect strings: attribute names first (they need resource map entries)
    attr_names = []
    for elem in _walk_all(root):
        for prefix, n, _ in elem.attrs:
            if prefix == 'android' and n in ATTR_IDS and n not in attr_names:
                attr_names.append(n)

    strings = list(attr_names)
    idx = {s: i for i, s in enumerate(strings)}

    def sidx(s):
        if s not in idx:
            idx[s] = len(strings)
            strings.append(s)
        return idx[s]

    # namespace prefix + uri are needed as pool entries too
    sidx('android')
    sidx(ANDROID_NS)

    nodes = bytearray()

    # start namespace
    nodes += struct.pack('<HHIIIII', RES_XML_START_NAMESPACE_TYPE, 16, 24,
                         -1 & 0xFFFFFFFF, 0xFFFFFFFF, idx['android'], idx[ANDROID_NS])

    def emit(elem):
        ns_idx = 0xFFFFFFFF
        name_idx = sidx(elem.tag)
        attrs = bytearray()
        cnt = 0
        line, comment = 0xFFFFFFFF, 0xFFFFFFFF
        for prefix, aname, (vtype, value) in elem.attrs:
            ans = idx['android'] if prefix == 'android' else 0xFFFFFFFF
            an = sidx(aname)
            raw = 0xFFFFFFFF
            if vtype == 'str':
                raw = sidx(value)
                data = raw
                dt = TYPE_STRING
            elif vtype == 'ref':
                data, dt = value, TYPE_REFERENCE
            elif vtype == 'int':
                data, dt = value, TYPE_INT_DEC
            elif vtype == 'hex':
                data, dt = value, TYPE_INT_HEX
            elif vtype == 'bool':
                data = -1 & 0xFFFFFFFF if value else 0
                dt = TYPE_INT_DEC
            else:
                raise ValueError(vtype)
            attrs += _attr_chunk(ans, an, raw, dt, data)
            cnt += 1
        body = struct.pack('<IIHHHHHH', ns_idx, name_idx, 20, 20, cnt, 0, 0, 0) + bytes(attrs)
        out = struct.pack('<HHIII', RES_XML_START_ELEMENT_TYPE, 16, 16 + len(body),
                          line, comment) + body
        for c in elem.children:
            out += emit(c)
        body = struct.pack('<II', ns_idx, name_idx)
        out += struct.pack('<HHIII', RES_XML_END_ELEMENT_TYPE, 16, 16 + len(body),
                           line, comment) + body
        return out

    nodes += emit(root)
    nodes += struct.pack('<HHIIIII', RES_XML_END_NAMESPACE_TYPE, 16, 24,
                         -1 & 0xFFFFFFFF, 0xFFFFFFFF, idx['android'], idx[ANDROID_NS])

    pool = string_pool(strings)
    rmap = struct.pack('<HHI', RES_XML_RESOURCE_MAP_TYPE, 8, 8 + 4 * len(attr_names))
    rmap += b''.join(struct.pack('<I', ATTR_IDS[n]) for n in attr_names)

    total = 8 + len(pool) + len(rmap) + len(nodes)
    return struct.pack('<HHI', RES_XML_TYPE, 8, total) + pool + rmap + bytes(nodes)


def _walk_all(elem):
    yield elem
    for c in elem.children:
        yield from _walk_all(c)


# ----------------------------------------------------------------- ARSC write

def _value_chunk(vtype, data):
    return struct.pack('<HBBI', 8, 0, vtype, data)


def build_arsc(pkg_name: str, res: dict) -> bytes:
    """
    res = ordered dict:  typename -> ordered dict of entry_name -> ('file', path) | ('string', s) | ('ref', id) | ('int', n)
    """
    # global value string pool
    values = []
    for tname, entries in res.items():
        for ename, (kind, v) in entries.items():
            if kind == 'file':
                values.append(v)

    # key strings (entry names) must be sorted, as aapt does
    keys = sorted({ename for _, entries in res.items() for ename in entries},
                  key=lambda s: s.encode('utf-8'))
    key_idx = {k: i for i, k in enumerate(keys)}

    type_names = list(res.keys())
    tpool = string_pool(type_names)
    kpool = string_pool(keys)

    types_blob = bytearray()
    for tid, tname in enumerate(type_names, start=1):
        entries = res[tname]
        entry_names = sorted(entries.keys(), key=lambda s: s.encode('utf-8'))
        n = len(entry_names)
        # typeSpec
        spec = struct.pack('<HHIBBHI', RES_TABLE_TYPE_SPEC_TYPE, 16, 16 + 4 * n,
                           tid, 0, 0, n) + b'\x00' * (4 * n)
        types_blob += spec
        # type
        offs = bytearray()
        data = bytearray()
        for ename in entry_names:
            kind, v = entries[ename]
            offs += struct.pack('<I', len(data))
            data += struct.pack('<HHI', 8, 0, key_idx[ename])
            if kind == 'file':
                data += _value_chunk(TYPE_STRING, values.index(v))
            elif kind == 'string':
                # additional string values are appended after file paths
                if v not in values:
                    values.append(v)
                data += _value_chunk(TYPE_STRING, values.index(v))
            elif kind == 'ref':
                data += _value_chunk(TYPE_REFERENCE, v)
            elif kind == 'int':
                data += _value_chunk(TYPE_INT_DEC, v)
            else:
                raise ValueError(kind)
        while len(offs) % 4:
            offs += b'\x00'
        hdr_size = 84  # 8 + 4 + 4 + 4 + 64-byte config
        entries_start = hdr_size + 4 * n
        size = entries_start + len(data)
        cfg = struct.pack('<I', 64) + b'\x00' * 60
        tchunk = struct.pack('<HHIBBHII', RES_TABLE_TYPE_TYPE, hdr_size, size,
                             tid, 0, 0, n, entries_start) + cfg + bytes(offs) + bytes(data)
        types_blob += tchunk

    # package header
    name_u16 = pkg_name.encode('utf-16-le').ljust(256, b'\x00')[:256]
    pkg_hdr_size = 0x120            # 8 + 4 + 256 + 5*4
    type_strings_off = pkg_hdr_size
    last_public_type = len(type_names)
    key_strings_off = type_strings_off + len(tpool)
    last_public_key = len(keys)
    pkg_mid = struct.pack('<IIIII', type_strings_off, last_public_type,
                          key_strings_off, last_public_key, 0)
    pkg_body = struct.pack('<I', 0x7F) + name_u16 + pkg_mid + tpool + kpool + bytes(types_blob)
    pkg_size = 8 + len(pkg_body)
    package = struct.pack('<HHI', RES_TABLE_PACKAGE_TYPE, pkg_hdr_size, pkg_size) + pkg_body

    gpool = string_pool(values) if values else string_pool([])
    total = 12 + len(gpool) + len(package)
    table_hdr = struct.pack('<HHII', RES_TABLE_TYPE, 12, total, 1)
    return table_hdr + gpool + package


# ----------------------------------------------------------------- ARSC read

def read_arsc(data: bytes):
    """Return dict {(typename, entryname): (resid, kind, value)} for a 0x7f/0x01 table."""
    out = {}

    def chunks(buf, start, end):
        p = start
        while p < end:
            t, hs, sz = struct.unpack_from('<HHI', buf, p)
            yield p, t, hs, sz
            if sz == 0:
                break
            p += sz

    _, _, total = struct.unpack_from('<HHI', data, 0)
    for off, t, hs, sz in chunks(data, 0, min(total, len(data))):
        if t != RES_TABLE_TYPE:
            continue
        for poff, pt, phs, psz in chunks(data, off + hs, off + sz):
            if pt != RES_TABLE_PACKAGE_TYPE:
                continue
            pid = struct.unpack_from('<I', data, poff + 8)[0]
            ts_off, _, ks_off = struct.unpack_from('<III', data, poff + 8 + 4 + 256)
            types_pool = _parse_pool(data, poff + ts_off)
            keys_pool = _parse_pool(data, poff + ks_off)
            for coff, ct, chs, csz in chunks(data, poff + phs, poff + psz):
                if ct != RES_TABLE_TYPE_TYPE:
                    continue
                tid, tflags, _, cnt, estart = struct.unpack_from('<BBHII', data, coff + 8)
                tname = types_pool[tid - 1] if tid - 1 < len(types_pool) else '?'
                pairs = []
                for i in range(cnt):
                    if tflags & 0x01:      # FLAG_SPARSE: (u16 idx, u16 off/4)
                        idx16, o16 = struct.unpack_from('<HH', data, coff + chs + 4 * i)
                        pairs.append((idx16, o16 * 4))
                    elif tflags & 0x02:    # FLAG_OFFSET16: u16 off/4
                        o16 = struct.unpack_from('<H', data, coff + chs + 2 * i)[0]
                        if o16 == 0xFFFF:
                            continue
                        pairs.append((i, o16 * 4))
                    else:
                        eo = struct.unpack_from('<I', data, coff + chs + 4 * i)[0]
                        if eo == 0xFFFFFFFF:
                            continue
                        pairs.append((i, eo))
                for i, eo in pairs:
                    ep = coff + estart + eo
                    esz, eflags = struct.unpack_from('<HH', data, ep)
                    if eflags & 1:  # complex (bag)
                        out[(tname, keys_pool[struct.unpack_from('<I', data, ep + 4)[0]])] = \
                            ((pid << 24) | (tid << 16) | i, 'bag', None)
                        continue
                    kidx = struct.unpack_from('<I', data, ep + 4)[0]
                    vtype = data[ep + esz + 3]
                    vdata = struct.unpack_from('<I', data, ep + esz + 4)[0]
                    out[(tname, keys_pool[kidx])] = ((pid << 24) | (tid << 16) | i, vtype, vdata)
    return out


def _parse_pool(buf, off):
    t, hs, sz, cnt = struct.unpack_from('<HHII', buf, off)
    flags = struct.unpack_from('<I', buf, off + 16)[0]
    strings_start = struct.unpack_from('<I', buf, off + 20)[0]
    res = []
    utf8 = bool(flags & UTF8_FLAG)
    for i in range(cnt):
        so = struct.unpack_from('<I', buf, off + hs + 4 * i)[0]
        p = off + strings_start + so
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
            res.append(buf[p:p + n2].decode('utf-8', 'replace'))
        else:
            n = struct.unpack_from('<H', buf, p)[0]
            p += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from('<H', buf, p)[0]
                p += 2
            res.append(buf[p:p + 2 * n].decode('utf-16-le', 'replace'))
    return res


def framework_ids(android_jar: str, wanted: dict):
    """wanted = {(typename, entryname): key} -> dict key->resid"""
    with zipfile.ZipFile(android_jar) as z:
        table = read_arsc(z.read('resources.arsc'))
    res = {}
    for (t, n), key in wanted.items():
        if (t, n) in table:
            res[key] = table[(t, n)][0]
    return res


# ----------------------------------------------------------------- apk assembly

def _align_extra(base: int, align: int) -> bytes:
    """Build a padding extra-field so that base+len(extra) is a multiple of align."""
    for extra_len in range(4, 4 + align):
        if (base + extra_len) % align == 0:
            return struct.pack('<HH', 0xD935, extra_len - 4) + b'\x00' * (extra_len - 4)
    return b''


def write_zip(path: str, entries):
    """
    entries: list of (name, bytes, method) where method is 0 (store) or 8 (deflate),
    and name may be prefixed with 'align4:' to request 4-byte alignment of the data.
    Android 11+ requires resources.arsc to be stored uncompressed AND 4-byte aligned.
    """
    import binascii
    import time
    import zlib

    now = time.localtime()
    dos_time = (now.tm_hour << 11) | (now.tm_min << 5) | (now.tm_sec // 2)
    dos_date = ((now.tm_year - 1980) << 9) | (now.tm_mon << 5) | now.tm_mday

    out = bytearray()
    central = bytearray()

    for item in entries:
        name, data, method = item
        align = 0
        if name.startswith('align4:'):
            align = 4
            name = name[len('align4:'):]
        raw = data
        if method == 8:
            comp = zlib.compressobj(9, zlib.DEFLATED, -15)
            raw = comp.compress(data) + comp.flush()
        crc = binascii.crc32(data) & 0xFFFFFFFF
        nb = name.encode('utf-8')
        base = len(out) + 30 + len(nb)
        extra = _align_extra(base, align) if align else b''
        offset = len(out)

        out += struct.pack('<IHHHHHIIIHH', 0x04034B50, 20, 0, method,
                           dos_time, dos_date, crc, len(raw), len(data),
                           len(nb), len(extra))
        out += nb + extra + raw

        central += struct.pack('<IHHHHHHIIIHHHHHII', 0x02014B50, 20, 20, 0, method,
                               dos_time, dos_date, crc, len(raw), len(data),
                               len(nb), 0, 0, 0, 0, 0o600 << 16, offset)
        central += nb

    cd_offset = len(out)
    out += central
    out += struct.pack('<IHHHHIIH', 0x06054B50, 0, 0, len(entries), len(entries),
                       len(central), cd_offset, 0)

    with open(path, 'wb') as f:
        f.write(out)
    return path


def build_apk(out_apk: str, manifest_bytes: bytes, arsc_bytes: bytes,
              dex: str, res_files: dict, extra: dict = None):
    entries = [('AndroidManifest.xml', manifest_bytes, 0)]
    if arsc_bytes is not None:
        # stored + 4-byte aligned: required by Android 11+ for targetSdk >= 30
        entries.append(('align4:resources.arsc', arsc_bytes, 0))
    for name, path in res_files.items():
        with open(path, 'rb') as f:
            entries.append((name, f.read(), 8))
    with open(dex, 'rb') as f:
        entries.append(('classes.dex', f.read(), 8))
    for name, path in (extra or {}).items():
        with open(path, 'rb') as f:
            entries.append((name, f.read(), 8))
    return write_zip(out_apk, entries)


def sign(apk: str, keystore: str, alias: str, storepass: str,
         apksigner_jar: str, out: str = None):
    cmd = ['java', '-jar', apksigner_jar, 'sign',
           '--ks', keystore, '--ks-key-alias', alias,
           '--ks-pass', 'pass:' + storepass, '--key-pass', 'pass:' + storepass,
           '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'true',
           '--v3-signing-enabled', 'true']
    if out:
        cmd += ['--out', out]
    cmd.append(apk)
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError('apksigner failed:\n' + r.stdout + r.stderr)
    return out or apk
