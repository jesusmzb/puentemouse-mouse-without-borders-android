package com.jesusmzb.puentemouse;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Flecha de cursor que se dibuja encima de todo. La punta está en (pad, pad). */
public class CursorView extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    final int pad;
    final int sizePx;
    private boolean pressed;

    public CursorView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        float k = d * 1.4f;
        pad = Math.round(2 * d);
        path.moveTo(0, 0);
        path.lineTo(0, 17 * k);
        path.lineTo(4.5f * k, 13 * k);
        path.lineTo(7.5f * k, 20 * k);
        path.lineTo(10 * k, 19 * k);
        path.lineTo(7 * k, 12.3f * k);
        path.lineTo(12.5f * k, 12.3f * k);
        path.close();
        path.offset(pad, pad);
        fill.setColor(0xFFFFFFFF);
        fill.setStyle(Paint.Style.FILL);
        stroke.setColor(0xFF000000);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.5f * d);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        sizePx = Math.round(22 * k) + pad * 2;
    }

    void setPressed2(boolean p) {
        if (p != pressed) {
            pressed = p;
            fill.setColor(p ? 0xFFFFD54F : 0xFFFFFFFF);
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawPath(path, fill);
        canvas.drawPath(path, stroke);
    }
}
