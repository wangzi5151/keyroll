package io.keyroll.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import io.keyroll.app.core.QrCode;

/** Renders a QR matrix with a quiet zone and a neon frame. */
public class QrView extends View {

    private boolean[][] mods;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;

    public QrView(Context c) {
        super(c);
        d = getResources().getDisplayMetrics().density;
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(d * 1.5f);
        frame.setColor(0xFF00E5FF);
    }

    public void setCode(String text) {
        try {
            mods = QrCode.encode(text).modules;
        } catch (Exception e) {
            mods = null;
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float side = Math.min(w, h) - d * 12;
        float left = (w - side) / 2f, top = (h - side) / 2f;

        p.setColor(0xFFF4FBFF);
        RectF card = new RectF(left, top, left + side, top + side);
        c.drawRoundRect(card, d * 8, d * 8, p);

        if (mods != null && mods.length > 0) {
            int n = mods.length;
            float cell = side / (n + 8f);
            float ox = left + cell * 4, oy = top + cell * 4;
            p.setColor(0xFF04090F);
            for (int y = 0; y < n; y++)
                for (int x = 0; x < n; x++)
                    if (mods[y][x]) c.drawRect(ox + x * cell, oy + y * cell,
                            ox + (x + 1) * cell, oy + (y + 1) * cell, p);
        }

        frame.setShadowLayer(d * 10, 0, 0, 0xFF00E5FF);
        c.drawRoundRect(new RectF(left - d * 3, top - d * 3, left + side + d * 3, top + side + d * 3),
                d * 10, d * 10, frame);
        frame.clearShadowLayer();
    }
}
