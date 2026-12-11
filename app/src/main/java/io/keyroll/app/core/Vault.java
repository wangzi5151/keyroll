package io.keyroll.app.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * .kroll container format
 *
 *  magic(8) ver(1) flags(1) rsv(2) iter(4) window(8) created(8) ttl(8)
 *  salt(16) nonce(16) nameLen(2) name(nameLen) payloadLen(8) tag(32) ciphertext(...)
 */
public final class Vault {

    public static final String MAGIC = "KEYROLL1";
    public static final int VERSION = 1;
    public static final int ITERATIONS = 120000;

    public static final int E_BADPASS = 1;
    public static final int E_EXPIRED = 2;
    public static final int E_CORRUPT = 3;
    public static final int E_EMPTY = 4;
    public static final int E_NOFILE = 5;

    private static final SecureRandom RNG = new SecureRandom();

    private Vault() {}

    public static class VaultException extends Exception {
        public final int code;

        public VaultException(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    public interface Progress {
        void onProgress(float fraction);
    }

    public static class Meta {
        public String name = "vault.bin";
        public int iterations = ITERATIONS;
        public int nameBytesLen;
        public long window;
        public long created;
        public long ttl;
        public long payloadLen;
        public boolean timeLocked;

        public long expiresAt() {
            return ttl <= 0 ? 0 : created + ttl;
        }

        public boolean isExpired(long nowSec) {
            return ttl > 0 && nowSec >= expiresAt();
        }
    }

    // ------------------------------------------------------------------ encrypt

    public static byte[] encrypt(byte[] plain, String name, char[] pass, long ttlSeconds,
                                 long nowSec, Progress cb) {
        byte[] salt = new byte[16];
        byte[] nonce = new byte[16];
        RNG.nextBytes(salt);
        RNG.nextBytes(nonce);

        long window = RollEngine.windowOf(nowSec);
        byte[] mk = RollEngine.masterKey(pass, salt, ITERATIONS);
        byte[] wk = RollEngine.windowKey(mk, window);
        byte[] pk = RollEngine.payloadKey(wk, nonce);

        byte[] ct = plain.clone();
        RollEngine.Roll roll = new RollEngine.Roll(pk, nonce, 0);
        int total = ct.length;
        int chunk = Math.max(1024, total / 200);
        for (int off = 0; off < total; off += chunk) {
            int n = Math.min(chunk, total - off);
            roll.xor(ct, off, n);
            if (cb != null) cb.onProgress(Math.min(0.99f, (off + n) / (float) Math.max(1, total)));
        }

        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        if (nameBytes.length > 0xFFFF) {
            throw new IllegalArgumentException("文件名过长（> 65535 字节），容器头存不下");
        }
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        try {
            h.write(MAGIC.getBytes(StandardCharsets.US_ASCII));
            h.write(VERSION);
            h.write(ttlSeconds > 0 ? 0x03 : 0x01);
            h.write(0); h.write(0);                       // reserved
            h.write(Kdf.u32(ITERATIONS));
            h.write(Kdf.u64(window));
            h.write(Kdf.u64(nowSec));
            h.write(Kdf.u64(ttlSeconds));
            h.write(salt);
            h.write(nonce);
            h.write(new byte[]{(byte) (nameBytes.length >>> 8), (byte) nameBytes.length});
            h.write(nameBytes);
            h.write(Kdf.u64(ct.length));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        byte[] header = h.toByteArray();
        byte[] tag = Kdf.hmac(wk, header, ct);

        ByteArrayOutputStream out = new ByteArrayOutputStream(header.length + 32 + ct.length);
        try {
            out.write(header);
            out.write(tag);
            out.write(ct);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        if (cb != null) cb.onProgress(1f);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ decrypt

    public static byte[] decrypt(byte[] blob, char[] pass, long nowSec, Progress cb, Meta metaOut)
            throws VaultException {
        Meta m = peek(blob);
        if (m.timeLocked && m.isExpired(nowSec)) {
            throw new VaultException(E_EXPIRED, "密钥窗口已关闭 / key window burned");
        }
        int nameLen = m.nameBytesLen;
        int headerLen = 8 + 1 + 1 + 2 + 4 + 8 + 8 + 8 + 16 + 16 + 2 + nameLen + 8;
        byte[] header = new byte[headerLen];
        System.arraycopy(blob, 0, header, 0, headerLen);
        byte[] tag = new byte[32];
        System.arraycopy(blob, headerLen, tag, 0, 32);
        int ctLen = blob.length - headerLen - 32;
        if (ctLen < 0) throw new VaultException(E_CORRUPT, "容器被截断 / truncated container");
        if (ctLen != m.payloadLen) {
            throw new VaultException(E_CORRUPT, "载荷长度与头部记录不符 / payload length mismatch");
        }
        byte[] ct = new byte[ctLen];
        System.arraycopy(blob, headerLen + 32, ct, 0, ctLen);

        byte[] salt = new byte[16];
        byte[] nonce = new byte[16];
        System.arraycopy(blob, 40, salt, 0, 16);
        System.arraycopy(blob, 56, nonce, 0, 16);

        byte[] mk = RollEngine.masterKey(pass, salt, m.iterations);
        byte[] wk = RollEngine.windowKey(mk, m.window);

        byte[] expect = Kdf.hmac(wk, header, ct);
        if (!Kdf.ctEquals(expect, tag)) {
            // HMAC 验不过分不清是口令错还是内容被改：统一报 E_BADPASS，
            // 载荷长度、魔数、截断这类结构问题在上面已先用 E_CORRUPT 拦下。
            throw new VaultException(E_BADPASS, "口令或实时密钥不匹配 / key mismatch");
        }

        byte[] pk = RollEngine.payloadKey(wk, nonce);
        RollEngine.Roll roll = new RollEngine.Roll(pk, nonce, 0);
        int chunk = Math.max(1024, ctLen / 200);
        for (int off = 0; off < ctLen; off += chunk) {
            int n = Math.min(chunk, ctLen - off);
            roll.xor(ct, off, n);
            if (cb != null) cb.onProgress(Math.min(0.99f, (off + n) / (float) Math.max(1, ctLen)));
        }
        if (cb != null) cb.onProgress(1f);
        if (metaOut != null) {
            metaOut.name = m.name;
            metaOut.window = m.window;
            metaOut.created = m.created;
            metaOut.ttl = m.ttl;
            metaOut.payloadLen = ctLen;
            metaOut.timeLocked = m.timeLocked;
        }
        return ct;
    }

    public static Meta peek(byte[] blob) throws VaultException {
        if (blob == null || blob.length < 8 + 1 + 1 + 2 + 4 + 8 + 8 + 8 + 16 + 16 + 2 + 8 + 32) {
            throw new VaultException(E_CORRUPT, "不是有效的 .kroll 容器");
        }
        String magic = new String(blob, 0, 8, StandardCharsets.US_ASCII);
        if (!MAGIC.equals(magic)) throw new VaultException(E_CORRUPT, "魔数校验失败");
        Meta m = new Meta();
        m.iterations = readInt(blob, 12);
        m.window = readLong(blob, 16);
        m.created = readLong(blob, 24);
        m.ttl = readLong(blob, 32);
        m.timeLocked = (blob[9] & 0x02) != 0;
        int nameLen = ((blob[72] & 0xFF) << 8) | (blob[73] & 0xFF);
        if (nameLen < 0 || 74 + nameLen + 8 + 32 > blob.length) throw new VaultException(E_CORRUPT, "头部损坏");
        m.name = new String(blob, 74, nameLen, StandardCharsets.UTF_8);
        m.nameBytesLen = nameLen;
        m.payloadLen = readLong(blob, 74 + nameLen);
        return m;
    }

    private static int readInt(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static long readLong(byte[] b, int o) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[o + i] & 0xFF);
        return v;
    }

    // ------------------------------------------------------------------ bundles

    public static byte[] zip(List<byte[]> items, List<String> names) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        for (int i = 0; i < items.size(); i++) {
            ZipEntry e = new ZipEntry(sanitize(names.get(i)));
            zos.putNextEntry(e);
            zos.write(items.get(i));
            zos.closeEntry();
        }
        zos.finish();
        zos.close();
        return bos.toByteArray();
    }

    public static List<String> listZip(byte[] zip) throws IOException {
        List<String> out = new ArrayList<>();
        ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zip));
        ZipEntry e;
        while ((e = zis.getNextEntry()) != null) out.add(e.getName());
        zis.close();
        return out;
    }

    public static String sanitize(String name) {
        if (name == null) return "file.bin";
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replace('\u0000', '_');
        return name.isEmpty() ? "file.bin" : name;
    }
}
