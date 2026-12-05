package io.keyroll.app.core;

import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** SHA-256 / HMAC / PBKDF2 primitives, pure java (no provider assumptions). */
public final class Kdf {

    private Kdf() {}

    public static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] sha256(byte[] a) {
        return sha().digest(a);
    }

    public static byte[] sha256(byte[] a, byte[] b) {
        MessageDigest d = sha();
        d.update(a);
        d.update(b);
        return d.digest();
    }

    public static byte[] sha256(byte[] a, byte[] b, byte[] c) {
        MessageDigest d = sha();
        d.update(a);
        d.update(b);
        d.update(c);
        return d.digest();
    }

    public static byte[] hmac(byte[] key, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] p : parts) mac.update(p);
            return mac.doFinal();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** PBKDF2-HMAC-SHA256, implemented directly so behaviour is identical everywhere. */
    public static byte[] pbkdf2(byte[] password, byte[] salt, int iterations, int outLen) {
        byte[] out = new byte[outLen];
        int blocks = (outLen + 31) / 32;
        byte[] block = new byte[4];
        int off = 0;
        for (int i = 1; i <= blocks; i++) {
            block[0] = (byte) (i >>> 24);
            block[1] = (byte) (i >>> 16);
            block[2] = (byte) (i >>> 8);
            block[3] = (byte) i;
            byte[] u = hmac(password, salt, block);
            byte[] t = u.clone();
            for (int it = 1; it < iterations; it++) {
                u = hmac(password, u);
                for (int k = 0; k < 32; k++) t[k] ^= u[k];
            }
            int n = Math.min(32, outLen - off);
            System.arraycopy(t, 0, out, off, n);
            off += n;
        }
        return out;
    }

    public static boolean ctEquals(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        int r = 0;
        for (int i = 0; i < a.length; i++) r |= a[i] ^ b[i];
        return r == 0;
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    public static String hex(byte[] b) {
        char[] c = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            c[i * 2] = HEX[(b[i] >> 4) & 0xF];
            c[i * 2 + 1] = HEX[b[i] & 0xF];
        }
        return new String(c);
    }

    public static byte[] unhex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) ((Character.digit(s.charAt(i * 2), 16) << 4)
                    | Character.digit(s.charAt(i * 2 + 1), 16));
        }
        return out;
    }

    /** Crockford-ish base32, used for short human/QR shareable key codes. */
    private static final String B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    public static String base32(byte[] data, int chars) {
        StringBuilder sb = new StringBuilder(chars);
        int acc = 0, bits = 0, i = 0;
        while (sb.length() < chars) {
            if (bits < 5) {
                acc = (acc << 8) | (i < data.length ? data[i++] & 0xFF : 0);
                bits += 8;
            }
            sb.append(B32.charAt((acc >> (bits - 5)) & 0x1F));
            bits -= 5;
        }
        return sb.toString();
    }

    public static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            return s.getBytes();
        }
    }

    public static byte[] u32(int v) {
        return new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    public static byte[] u64(long v) {
        return new byte[]{(byte) (v >>> 56), (byte) (v >>> 48), (byte) (v >>> 40),
                (byte) (v >>> 32), (byte) (v >>> 24), (byte) (v >>> 16),
                (byte) (v >>> 8), (byte) v};
    }
}
