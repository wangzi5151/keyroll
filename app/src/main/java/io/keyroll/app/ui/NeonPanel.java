package io.keyroll.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The whole HUD: perspective grid, hex rain, rolling key display, neon buttons,
 * live telemetry. One custom view, no layout XML, drawn by hand at 60fps.
 */
public class NeonPanel extends View {

    public interface Listener {
        void onAction(int which);
    }

    public static final int A_ENCRYPT = 0;
    public static final int A_DECRYPT = 1;
    public static final int A_SHARE = 2;
    public static final int A_LOG = 3;

    private static final int BG = 0xFF05070D;
    private static final int CYAN = 0xFF00E5FF;
    private static final int MAGENTA = 0xFFFF2D95;
    private static final int VIOLET = 0xFF8B5CFF;
    private static final int MINT = 0xFF35D6A4;
    private static final int GRID = 0xFF0D2233;
    private static final int DIM = 0xFF41627A;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint monoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rr = new RectF();
    private final Random rnd = new Random(42);

    private final String[] rainCols;
    private final float[] rainY;
    private final float[] rainSpeed;
    private final float[] particles = new float[48];
    private final float[] eq = new float[24];

    private String liveKey = "--------------------------------";
    private String prevKey = liveKey;
    private String windowCode = "";
    private String windowIdx = "";
    private int secLeft = 30;
    private float windowFrac = 1f;
    private String status = "AWAITING KEY";
    private boolean armed = false;
    private boolean busy = false;
    private float busyProgress = 0f;
    private String busyLabel = "";
    private final List<String> log = new ArrayList<>();
    private long keyChangedAt = 0;
    private int ticks = 0;

    private final RectF[] btn = new RectF[4];
    private final RectF card = new RectF();
    private int pressed = -1;
    private Listener listener;

    private final float d;
    private final long startTime;

    public NeonPanel(Context c) {
        this(c, null);
    }

    public NeonPanel(Context c, AttributeSet a) {
        super(c, a);
        d = getResources().getDisplayMetrics().density;
        startTime = SystemClock.uptimeMillis();

        Typeface mono = Typeface.MONOSPACE;
        Typeface cond = Typeface.create("sans-serif-condensed", Typeface.BOLD);

        keyPaint.setTypeface(Typeface.create(mono, Typeface.BOLD));
        keyPaint.setColor(CYAN);

        textPaint.setTypeface(cond);
        textPaint.setColor(0xFFE6F7FF);

        smallPaint.setTypeface(mono);
        smallPaint.setColor(DIM);

        monoPaint.setTypeface(mono);
        monoPaint.setColor(CYAN);

        rainCols = new String[22];
        rainY = new float[22];
        rainSpeed = new float[22];
        String hex = "0123456789ABCDEF";
        for (int i = 0; i < rainCols.length; i++) {
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < 14; k++) sb.append(hex.charAt(rnd.nextInt(16)));
            rainCols[i] = sb.toString();
            rainY[i] = rnd.nextFloat() * 1600;
            rainSpeed[i] = 22f + rnd.nextFloat() * 70f;
        }
        for (int i = 0; i < particles.length; i += 2) {
            particles[i] = rnd.nextFloat();
            particles[i + 1] = rnd.nextFloat();
        }
        for (int i = 0; i < eq.length; i++) eq[i] = rnd.nextFloat();
        for (int i = 0; i < 4; i++) btn[i] = new RectF();
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setKey(String live, String code, long window, int secLeft, float frac, boolean armed) {
        if (!live.equals(liveKey)) {
            prevKey = liveKey;
            liveKey = live;
            keyChangedAt = SystemClock.uptimeMillis();
        }
        this.windowCode = code;
        this.windowIdx = String.format("%,d", window);
        this.secLeft = secLeft;
        this.windowFrac = frac;
        this.armed = armed;
        this.status = armed ? "ARMED" : "IDLE";
        invalidate();
    }

    public void setBusy(boolean b, String label, float progress) {
        busy = b;
        busyLabel = label == null ? "" : label;
        busyProgress = progress;
        invalidate();
    }

    public void addLog(String s) {
        log.add(0, s);
        while (log.size() > 6) log.remove(log.size() - 1);
        invalidate();
    }

    // ------------------------------------------------------------------ draw

    @Override
    protected void onDraw(Canvas c) {
        long t = SystemClock.uptimeMillis();
        float w = getWidth(), h = getHeight();
        ticks++;

        drawBackground(c, w, h, t);
        drawHeader(c, w, h);

        float cardTop = h * 0.125f;
        float cardH = Math.min(h * 0.315f, d * 300);
        card.set(d * 16, cardTop, w - d * 16, cardTop + cardH);
        drawKeyCard(c, card, t);

        float gap = d * 12;
        float btnsTop = card.bottom + d * 16;
        float bh = Math.max(d * 54, Math.min(d * 88, h * 0.072f));
        drawButtons(c, w, btnsTop, bh, gap);

        float teleTop = btnsTop + bh * 2 + gap + d * 14;
        drawTelemetry(c, w, teleTop, h - d * 104);

        drawFooter(c, w, h);
        if (busy) drawBusy(c, w, h);

        postInvalidateOnAnimation();
    }

    private void drawBackground(Canvas c, float w, float h, long t) {
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFF071018, 0xFF05070D, 0xFF0B0614}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);

        // hex rain
        smallPaint.setTextSize(d * 11);
        float colW = w / rainCols.length;
        for (int i = 0; i < rainCols.length; i++) {
            float y = (rainY[i] + t * 0.001f * rainSpeed[i]) % (h + 300 * d) - 150 * d;
            String s = rainCols[i];
            for (int k = 0; k < s.length(); k++) {
                float yy = y + k * d * 15;
                if (yy < -20 || yy > h + 20) continue;
                smallPaint.setColor(Color.argb(38 + (k * 13) % 110, 0x1B, 0x6B, 0x8A));
                c.drawText(s.substring(k, k + 1), i * colW + colW * 0.25f, yy, smallPaint);
            }
        }

        // perspective grid
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d);
        p.setColor(GRID);
        float horizon = h * 0.55f;
        for (int i = 0; i <= 12; i++) {
            float x0 = (w / 12f) * i;
            float x1 = w / 2f + (x0 - w / 2f) * 0.12f;
            c.drawLine(x0, h, x1, horizon, p);
        }
        for (int i = 0; i < 14; i++) {
            float f = (i + (t % 1600) / 1600f) / 14f;
            float y = horizon + (h - horizon) * f * f;
            p.setColor(Color.argb((int) (64 * (1 - f)) + 8, 0x2B, 0x8C, 0xB0));
            c.drawLine(0, y, w, y, p);
        }
        p.setStyle(Paint.Style.FILL);

        // particles
        for (int i = 0; i < particles.length; i += 2) {
            float px = (particles[i] * w + t * 0.012f * (1 + i % 5)) % w;
            float py = (particles[i + 1] * h + (float) Math.sin((t * 0.0006) + i) * 30 * d) % h;
            p.setColor(i % 4 == 0 ? 0x55FF2D95 : 0x5500E5FF);
            c.drawCircle(px, py, d * (i % 6 == 0 ? 2.1f : 1.1f), p);
        }

        // scanline sweep
        float sy = (t % 5200) / 5200f * h;
        p.setShader(new LinearGradient(0, sy - 70 * d, 0, sy + 70 * d,
                new int[]{0x0000E5FF, 0x1E00E5FF, 0x0000E5FF}, null, Shader.TileMode.CLAMP));
        c.drawRect(0, sy - 70 * d, w, sy + 70 * d, p);
        p.setShader(null);
    }

    private void drawHeader(Canvas c, float w, float h) {
        float x = d * 20, y = d * 44;
        textPaint.setTextSize(d * 27);
        textPaint.setColor(0xFFEAFDFF);
        textPaint.setShadowLayer(d * 9, 0, 0, 0xFF00B8D4);
        c.drawText("KEYROLL", x, y, textPaint);
        textPaint.clearShadowLayer();

        smallPaint.setTextSize(d * 9.5f);
        smallPaint.setColor(0xFF3FA9C7);
        c.drawText("LIVE ROLLING KEY // 时轮密钥", x, y + d * 30, smallPaint);

        String s = busy ? "BUSY" : status;
        int col = busy ? VIOLET : (armed ? CYAN : 0xFF3B4A5A);
        monoPaint.setTextSize(d * 10);
        float tw = monoPaint.measureText(s);
        float cw = tw + d * 26, ch = d * 22;
        rr.set(w - d * 20 - cw, d * 28, w - d * 20, d * 28 + ch);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d * 1.2f);
        p.setColor(col);
        p.setShadowLayer(d * 6, 0, 0, col);
        c.drawRoundRect(rr, ch / 2, ch / 2, p);
        p.clearShadowLayer();
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(36, Color.red(col), Color.green(col), Color.blue(col)));
        c.drawRoundRect(rr, ch / 2, ch / 2, p);
        monoPaint.setColor(col);
        c.drawCircle(rr.left + d * 10, rr.centerY(), d * 2.6f, monoPaint);
        c.drawText(s, rr.left + d * 17, rr.centerY() + d * 3.4f, monoPaint);
    }

    private void drawKeyCard(Canvas c, RectF box, long t) {
        p.setColor(0xE6060C14);
        p.setStyle(Paint.Style.FILL);
        c.drawRoundRect(box, d * 14, d * 14, p);

        float breath = (float) (0.55 + 0.45 * Math.sin(t * 0.0022));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d * 1.3f);
        p.setColor(Color.argb((int) (150 + 90 * breath), 0x00, 0xE5, 0xFF));
        p.setShadowLayer(d * 10 * breath, 0, 0, 0xCC00E5FF);
        c.drawRoundRect(box, d * 14, d * 14, p);
        p.clearShadowLayer();

        // corner brackets
        p.setColor(MAGENTA);
        p.setStrokeWidth(d * 2);
        float k = d * 18;
        c.drawLine(box.left, box.top + k, box.left, box.top, p);
        c.drawLine(box.left, box.top, box.left + k, box.top, p);
        c.drawLine(box.right - k, box.bottom, box.right, box.bottom, p);
        c.drawLine(box.right, box.bottom, box.right, box.bottom - k, p);
        p.setStyle(Paint.Style.FILL);

        smallPaint.setTextSize(d * 9);
        smallPaint.setColor(0xFF2E7F99);
        c.drawText("LIVE KEY · 实时滚动密钥", box.left + d * 18, box.top + d * 24, smallPaint);

        // digits: 4 rows x 8
        float cellW = (box.width() - d * 36) / 8f;
        float size = Math.min(cellW * 0.9f, (box.height() - d * 96) / 4.6f);
        keyPaint.setTextSize(size);
        keyPaint.setShadowLayer(d * 8, 0, 0, 0x9900E5FF);
        long since = SystemClock.uptimeMillis() - keyChangedAt;
        boolean scrambling = since < 230;
        int n = Math.min(32, liveKey.length());
        float firstRowY = box.top + d * 60 + size * 0.85f;
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 8; col++) {
                int i = row * 8 + col;
                if (i >= n) continue;
                char ch = liveKey.charAt(i);
                if (scrambling && ((i * 7 + ticks) % 3 != 0)) {
                    ch = "0123456789ABCDEF".charAt((i * 5 + (int) (since / 22)) % 16);
                }
                float cx = box.left + d * 18 + col * cellW + cellW / 2f;
                float cy = firstRowY + row * size * 1.12f;
                keyPaint.setColor(row % 2 == 0 ? CYAN : 0xFF8FEFFF);
                String s = String.valueOf(ch);
                c.drawText(s, cx - keyPaint.measureText(s) / 2f, cy, keyPaint);
            }
        }
        keyPaint.clearShadowLayer();

        // window timer
        float barY = box.bottom - d * 36;
        float barW = box.width() - d * 36;
        rr.set(box.left + d * 18, barY, box.left + d * 18 + barW, barY + d * 5);
        p.setColor(0xFF0B1926);
        c.drawRoundRect(rr, d * 3, d * 3, p);
        RectF fill = new RectF(rr.left, rr.top, rr.left + barW * Math.max(0f, windowFrac), rr.bottom);
        int barCol = windowFrac > 0.33f ? CYAN : MAGENTA;
        p.setColor(barCol);
        p.setShadowLayer(d * 7, 0, 0, windowFrac > 0.33f ? 0xAA00E5FF : 0xAAFF2D95);
        c.drawRoundRect(fill, d * 3, d * 3, p);
        p.clearShadowLayer();

        monoPaint.setTextSize(d * 9.5f);
        monoPaint.setColor(0xFF3FA9C7);
        String left = "WIN " + (windowCode.isEmpty() ? "----" : windowCode.substring(0, Math.min(10, windowCode.length())));
        c.drawText(left, box.left + d * 18, barY + d * 22, monoPaint);
        monoPaint.setColor(barCol);
        String secTxt = "ROLL " + String.format("%02d", secLeft) + "s";
        c.drawText(secTxt, box.right - d * 18 - monoPaint.measureText(secTxt), barY + d * 22, monoPaint);
    }

    private void drawButtons(Canvas c, float w, float top, float bh, float gap) {
        float left = d * 16;
        float bw = (w - left * 2 - gap) / 2f;
        String[] labels = {"ENCRYPT", "DECRYPT", "LIVE KEY", "BLACKBOX"};
        String[] zh = {"密封文件", "解锁文件", "密钥二维码", "运行日志"};
        int[] accent = {CYAN, MAGENTA, VIOLET, MINT};

        for (int i = 0; i < 4; i++) {
            float x = left + (i % 2) * (bw + gap);
            float y = top + (i / 2) * (bh + gap);
            btn[i].set(x, y, x + bw, y + bh);
            boolean down = pressed == i;

            p.setColor(down ? 0xFF0E2534 : 0xFF070E16);
            c.drawRoundRect(btn[i], d * 10, d * 10, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(d * 1.2f);
            p.setColor(accent[i]);
            p.setShadowLayer(down ? d * 16 : d * 8, 0, 0, accent[i]);
            c.drawRoundRect(btn[i], d * 10, d * 10, p);
            p.clearShadowLayer();
            p.setStyle(Paint.Style.FILL);

            textPaint.setTextSize(d * 13);
            textPaint.setColor(0xFFF2FEFF);
            c.drawText(labels[i], btn[i].left + d * 15, btn[i].top + d * 28, textPaint);
            smallPaint.setTextSize(d * 9.5f);
            smallPaint.setColor(0xFF6FA8BC);
            c.drawText(zh[i], btn[i].left + d * 15, btn[i].top + d * 46, smallPaint);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(d * 1.7f);
            p.setColor(accent[i]);
            float ax = btn[i].right - d * 26, ay = btn[i].top + d * 34;
            path.reset();
            path.moveTo(ax, ay - d * 7);
            path.lineTo(ax + d * 7, ay);
            path.lineTo(ax, ay + d * 7);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    private void drawTelemetry(Canvas c, float w, float top, float bottom) {
        if (bottom - top < d * 70) return;
        float left = d * 16, right = w - d * 16;

        p.setColor(0xFF060C14);
        rr.set(left, top, right, bottom);
        c.drawRoundRect(rr, d * 12, d * 12, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d);
        p.setColor(0xFF12303F);
        c.drawRoundRect(rr, d * 12, d * 12, p);
        p.setStyle(Paint.Style.FILL);

        smallPaint.setTextSize(d * 8.5f);
        smallPaint.setColor(0xFF2E7F99);
        c.drawText("TELEMETRY · 引擎遥测", left + d * 14, top + d * 18, smallPaint);

        String[][] rows = {
                {"WINDOW IDX", windowIdx},
                {"KEY MATERIAL", "PBKDF2-120K → SHA-256"},
                {"CIPHER", "KROLL-1 · chained roll"},
                {"ROLL BLOCK", liveKey.substring(0, Math.min(8, liveKey.length())) + "…"},
                {"ENTROPY", "256 bit / " + (armed ? "nominal" : "idle")},
                {"LOCK STATE", armed ? "ARMED" : "IDLE"},
        };
        float barBase = bottom - d * 16;
        float ry = top + d * 36;
        for (int i = 0; i < rows.length; i++) {
            if (ry > barBase - d * 30) break;
            monoPaint.setTextSize(d * 9.5f);
            monoPaint.setColor(0xFF3FA9C7);
            c.drawText(rows[i][0], left + d * 14, ry, monoPaint);
            monoPaint.setColor(i == 3 && !armed ? 0xFF5B7688 : 0xFF9FE8FF);
            c.drawText(rows[i][1], left + d * 118, ry, monoPaint);
            p.setColor(0xFF0D2331);
            c.drawRect(left + d * 14, ry + d * 5, right - d * 14, ry + d * 5.6f, p);
            ry += d * 22;
        }

        // animated spectrum bar
        float bx = left + d * 14, by = barBase;
        float bw = (right - d * 14 - bx) / eq.length;
        for (int i = 0; i < eq.length; i++) {
            float v = (float) (0.35 + 0.65 * Math.abs(Math.sin((ticks * 0.05) + i * 0.7 + eq[i] * 6)));
            float hh = d * 10 * v;
            p.setColor(Color.argb(200 - i * 4, 0x00, 0xE5, 0xFF));
            c.drawRect(bx + i * bw, by - hh, bx + i * bw + bw * 0.55f, by, p);
        }
    }

    private void drawFooter(Canvas c, float w, float h) {
        smallPaint.setTextSize(d * 9);
        float y = h - d * 66;
        if (log.isEmpty()) {
            smallPaint.setColor(0xFF2C4657);
            c.drawText("> 等待指令 / standby · roll engine idle", d * 18, y, smallPaint);
        } else {
            for (int i = 0; i < Math.min(3, log.size()); i++) {
                smallPaint.setColor(i == 0 ? 0xFF57E0FF : 0xFF25414F);
                String s = "> " + log.get(i);
                if (s.length() > 58) s = s.substring(0, 58) + "…";
                c.drawText(s, d * 18, y - i * d * 13, smallPaint);
            }
        }
        smallPaint.setColor(0xFF1B3140);
        c.drawText("KEYROLL v1.0 · SHA-256 ROLL CHAIN · PBKDF2-120K", d * 18, h - d * 26, smallPaint);
    }

    private void drawBusy(Canvas c, float w, float h) {
        p.setColor(0xD802060A);
        c.drawRect(0, 0, w, h, p);
        float r = d * 46, cx = w / 2f, cy = h / 2f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d * 3);
        p.setColor(0xFF0E2230);
        c.drawCircle(cx, cy, r, p);
        p.setColor(CYAN);
        p.setShadowLayer(d * 12, 0, 0, 0xFF00E5FF);
        rr.set(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(rr, -90, 360 * Math.max(0.01f, busyProgress), false, p);
        p.clearShadowLayer();
        p.setStyle(Paint.Style.FILL);
        monoPaint.setTextSize(d * 14);
        monoPaint.setColor(0xFFEAFDFF);
        String pct = (int) (busyProgress * 100) + "%";
        c.drawText(pct, cx - monoPaint.measureText(pct) / 2f, cy + d * 5, monoPaint);
        smallPaint.setTextSize(d * 10);
        smallPaint.setColor(0xFF57E0FF);
        c.drawText(busyLabel, cx - smallPaint.measureText(busyLabel) / 2f, cy + r + d * 30, smallPaint);
        smallPaint.setColor(0xFF2E7F99);
        c.drawText("rolling cipher · do not close", cx - smallPaint.measureText("rolling cipher · do not close") / 2f,
                cy + r + d * 46, smallPaint);
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getAction()) {
            case MotionEvent.ACTION_DOWN:
                pressed = hit(e.getX(), e.getY());
                invalidate();
                return pressed >= 0;
            case MotionEvent.ACTION_UP:
                int up = hit(e.getX(), e.getY());
                if (up >= 0 && up == pressed && listener != null) listener.onAction(up);
                pressed = -1;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = -1;
                invalidate();
                return true;
            default:
                return pressed >= 0;
        }
    }

    private int hit(float x, float y) {
        for (int i = 0; i < 4; i++) if (btn[i].contains(x, y)) return i;
        return -1;
    }

    public String currentKey() {
        return liveKey;
    }

    public String currentCode() {
        return windowCode;
    }
}
