package io.keyroll.app.core;

import java.security.MessageDigest;
import java.util.Random;

/**
 * The rolling key engine.
 *
 * Two layers are combined:
 *   1. WINDOW LAYER - a key that rotates every WINDOW_SECS seconds (TOTP-like window index).
 *   2. ROLL LAYER   - a chained keystream whose state evolves for every 32-byte block,
 *                     so ciphertext can only be opened by replaying the roll from block 0.
 */
public final class RollEngine {

    public static final int WINDOW_SECS = 30;

    private RollEngine() {}

    public static long windowOf(long epochSec) {
        return epochSec / WINDOW_SECS;
    }

    public static int secsLeftInWindow(long epochSec) {
        return (int) (WINDOW_SECS - (epochSec % WINDOW_SECS));
    }

    /** MK = PBKDF2(passphrase, salt) */
    public static byte[] masterKey(char[] pass, byte[] salt, int iterations) {
        byte[] pw = new String(pass).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return Kdf.pbkdf2(pw, salt, iterations, 32);
    }

    /** WK = SHA256(MK || 0x01 || window) : the rotating window key. */
    public static byte[] windowKey(byte[] mk, long window) {
        return Kdf.sha256(mk, new byte[]{0x01}, Kdf.u64(window));
    }

    /** PK = SHA256(WK || 0x02 || nonce) : per-file payload key. */
    public static byte[] payloadKey(byte[] wk, byte[] nonce) {
        return Kdf.sha256(wk, new byte[]{0x02}, nonce);
    }

    /** The live key shown in the HUD: it rolls once per second inside the window. */
    public static String liveKey(byte[] wk, long epochSec) {
        byte[] h = Kdf.sha256(wk, new byte[]{0x04}, Kdf.u64(epochSec));
        return Kdf.hex(h).substring(0, 32);
    }

    /** Stable per-window key code (what a QR shares to another device). */
    public static String windowCode(byte[] wk, long window) {
        byte[] h = Kdf.sha256(wk, new byte[]{0x05}, Kdf.u64(window));
        return Kdf.base32(h, 26);
    }

    public static void random(byte[] dst) {
        new Random().nextBytes(dst);           // reseeded seed source; replaced in Activity with SecureRandom
    }

    /** Chained (rolling) keystream: each block depends on the previous digest. */
    public static final class Roll {
        private final byte[] pk;
        private final MessageDigest md = Kdf.sha();
        private byte[] state;
        private long counter;
        private final byte[] buf = new byte[32];
        private int pos = 32;

        public Roll(byte[] payloadKey, byte[] nonce, long startBlock) {
            this.pk = payloadKey;
            this.counter = startBlock;
            this.state = Kdf.sha256(payloadKey, new byte[]{0x03}, nonce);
            long skip = startBlock;
            if (skip > 0) {
                // fast-forward the chain without keeping intermediate data
                for (long i = 0; i < skip; i++) state = next(state);
            }
            this.counter = startBlock;
        }

        private byte[] next(byte[] prev) {
            md.reset();
            md.update(prev);
            md.update(pk);
            md.update(Kdf.u64(counter));
            counter++;
            return md.digest();
        }

        private void refill() {
            state = next(state);
            System.arraycopy(state, 0, buf, 0, 32);
            pos = 0;
        }

        public void xor(byte[] data, int off, int len) {
            for (int i = 0; i < len; i++) {
                if (pos == 32) refill();
                data[off + i] ^= buf[pos++];
            }
        }
    }
}
