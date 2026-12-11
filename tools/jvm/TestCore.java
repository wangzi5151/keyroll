import io.keyroll.app.core.Kdf;
import io.keyroll.app.core.QrCode;
import io.keyroll.app.core.RollEngine;
import io.keyroll.app.core.Vault;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** JVM harness for the pure-java core (no android.* dependencies). */
public class TestCore {

    static int pass = 0, fail = 0;

    static void check(String what, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + what);
        } else {
            fail++;
            System.out.println("  FAIL  " + what);
        }
    }

    public static void main(String[] a) throws Exception {
        long now = 1_767_000_000L;

        // ---------- roundtrip ----------
        byte[] plain = new byte[300_000];
        for (int i = 0; i < plain.length; i++) plain[i] = (byte) (i * 31 + (i >> 8));
        char[] pw = "T3st-pässword-密钥".toCharArray();

        long t0 = System.currentTimeMillis();
        byte[] blob = Vault.encrypt(plain, "secret 档案.bin", pw, 0, now, null);
        long enc = System.currentTimeMillis() - t0;
        System.out.println("encrypt 300KB in " + enc + "ms, blob=" + blob.length);

        Vault.Meta meta = new Vault.Meta();
        t0 = System.currentTimeMillis();
        byte[] back = Vault.decrypt(blob, pw, now, null, meta);
        long dec = System.currentTimeMillis() - t0;
        System.out.println("decrypt in " + dec + "ms");
        check("roundtrip bytes identical", Arrays.equals(plain, back));
        check("meta name preserved", "secret 档案.bin".equals(meta.name));
        check("meta window = now/30", meta.window == now / 30);

        // ---------- wrong passphrase ----------
        try {
            Vault.decrypt(blob, "wrong-pass".toCharArray(), now, null, null);
            check("wrong pass rejected", false);
        } catch (Vault.VaultException e) {
            check("wrong pass rejected (code " + e.code + ")", e.code == Vault.E_BADPASS);
        }

        // ---------- tamper detection ----------
        byte[] tampered = blob.clone();
        tampered[tampered.length - 5] ^= 0x01;
        try {
            Vault.decrypt(tampered, pw, now, null, null);
            check("tamper rejected", false);
        } catch (Vault.VaultException e) {
            check("tamper rejected (code " + e.code + ")", e.code == Vault.E_BADPASS || e.code == Vault.E_CORRUPT);
        }

        // ---------- truncated container: tag missing -> E_CORRUPT, not a crash ----------
        // 空载荷容器只有 header + 32 字节 tag，截掉 10 字节后 tag 不完整。
        byte[] emptyBlob = Vault.encrypt(new byte[0], "empty.txt", pw, 0, now, null);
        check("empty file roundtrip", Vault.decrypt(emptyBlob, pw, now, null, null).length == 0);
        byte[] cutEmpty = Arrays.copyOf(emptyBlob, emptyBlob.length - 10);
        try {
            Vault.decrypt(cutEmpty, pw, now, null, null);
            check("truncated tag rejected", false);
        } catch (Vault.VaultException e) {
            check("truncated tag rejected (code " + e.code + ")", e.code == Vault.E_CORRUPT);
        }

        // ---------- truncated payload: length in header no longer matches ----------
        byte[] cut = Arrays.copyOf(blob, blob.length - 10);
        try {
            Vault.decrypt(cut, pw, now, null, null);
            check("truncated payload rejected", false);
        } catch (Vault.VaultException e) {
            check("truncated payload rejected (code " + e.code + ")", e.code == Vault.E_CORRUPT);
        }

        // ---------- trailing garbage after ciphertext -> E_CORRUPT ----------
        byte[] padded = Arrays.copyOf(blob, blob.length + 7);
        try {
            Vault.decrypt(padded, pw, now, null, null);
            check("trailing garbage rejected", false);
        } catch (Vault.VaultException e) {
            check("trailing garbage rejected (code " + e.code + ")", e.code == Vault.E_CORRUPT);
        }

        // ---------- overlong file name (> 65535 bytes) refused at encrypt time ----------
        char[] big = new char[70000];
        Arrays.fill(big, 'a');
        try {
            Vault.encrypt(plain, new String(big), pw, 0, now, null);
            check("overlong name refused", false);
        } catch (IllegalArgumentException e) {
            check("overlong name refused", true);
        }

        // ---------- time lock ----------
        byte[] locked = Vault.encrypt("时效密钥".getBytes(StandardCharsets.UTF_8), "lock.txt", pw, 60, now, null);
        check("locked file opens inside window",
                new String(Vault.decrypt(locked, pw, now + 30, null, null), StandardCharsets.UTF_8).equals("时效密钥"));
        try {
            Vault.decrypt(locked, pw, now + 61, null, null);
            check("expired file refused", false);
        } catch (Vault.VaultException e) {
            check("expired file refused (code " + e.code + ")", e.code == Vault.E_EXPIRED);
        }

        // ---------- live key rolls ----------
        byte[] mk = RollEngine.masterKey(pw, new byte[16], Vault.ITERATIONS);
        byte[] wk = RollEngine.windowKey(mk, now / 30);
        String k1 = RollEngine.liveKey(wk, now);
        String k2 = RollEngine.liveKey(wk, now + 1);
        check("live key is 32 hex and rolls each second", k1.length() == 32 && !k1.equals(k2));
        check("window key stable inside window",
                RollEngine.windowKey(mk, now / 30) == wk || Arrays.equals(RollEngine.windowKey(mk, now / 30), wk));
        check("base32 code length 26", RollEngine.windowCode(wk, now / 30).length() == 26);

        // ---------- pbkdf2 vector (RFC 6070 style, HMAC-SHA256) ----------
        byte[] dk = Kdf.pbkdf2("password".getBytes(StandardCharsets.UTF_8),
                "salt".getBytes(StandardCharsets.UTF_8), 2, 32);
        check("pbkdf2-sha256 known vector",
                Kdf.hex(dk).equals("AE4D0C95AF6B46D32D0ADFF928F06DD02A303F8EF3C251DFD6E2D85A95474C43"));

        // ---------- QR ----------
        String payload = "KEYROLL1|W=58900000|K=" + RollEngine.windowCode(wk, now / 30);
        QrCode qr = QrCode.encode(payload);
        System.out.println("QR v" + qr.version + " size " + qr.size + " for " + payload.length() + " bytes");
        StringBuilder sb = new StringBuilder();
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) sb.append(qr.modules[y][x] ? '1' : '0');
            sb.append('\n');
        }
        java.nio.file.Files.write(java.nio.file.Paths.get("build/qr.txt"), sb.toString().getBytes());
        java.nio.file.Files.write(java.nio.file.Paths.get("build/qr.payload"), payload.getBytes());
        System.out.println("QR matrix written to build/qr.txt");
        java.nio.file.Files.write(java.nio.file.Paths.get("build/qr.cw"), Kdf.hex(QrCode.DEBUG_CW).getBytes());
        StringBuilder fb2 = new StringBuilder();
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) fb2.append(QrCode.DEBUG_FN[y][x] ? '1' : '0');
            fb2.append('\n');
        }
        java.nio.file.Files.write(java.nio.file.Paths.get("build/qr.fn"), fb2.toString().getBytes());
        StringBuilder ib = new StringBuilder();
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) ib.append(QrCode.DEBUG_IDX[y][x]).append(' ');
            ib.append('\n');
        }
        java.nio.file.Files.write(java.nio.file.Paths.get("build/qr.idx"), ib.toString().getBytes());

        System.out.println("\n" + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
