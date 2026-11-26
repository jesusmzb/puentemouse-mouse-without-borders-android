package com.jesusmzb.puentemouse;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;

/**
 * Esquema de la matriz de Mouse Without Borders: hasta 4 equipos en una fila (o 2×2). Resalta este
 * tablet y el PC al que está conectado, como la vista de equipos de PowerToys.
 */
public class MatrixView extends View {
    private String[] machines = new String[0];
    private boolean oneRow = true;
    private String me = "", pc = "";
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG), small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private final int colPrimary, colOnPrimary, colSurface, colOnSurface, colOutline, colSecondary;

    public MatrixView(Context c, AttributeSet a) {
        super(c, a);
        d = c.getResources().getDisplayMetrics().density;
        TypedArray t = c.obtainStyledAttributes(new int[] {
                com.google.android.material.R.attr.colorPrimaryContainer, com.google.android.material.R.attr.colorOnPrimaryContainer,
                com.google.android.material.R.attr.colorSurfaceContainerHighest, com.google.android.material.R.attr.colorOnSurface,
                com.google.android.material.R.attr.colorOutline, com.google.android.material.R.attr.colorSecondaryContainer});
        colPrimary = t.getColor(0, 0xFFDAE2FF);
        colOnPrimary = t.getColor(1, 0xFF001848);
        colSurface = t.getColor(2, 0xFFE3E2E9);
        colOnSurface = t.getColor(3, 0xFF1A1B21);
        colOutline = t.getColor(4, 0xFF757780);
        colSecondary = t.getColor(5, 0xFFDBE2F9);
        t.recycle();
        text.setTextSize(14 * d * getResources().getConfiguration().fontScale);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        small.setTextSize(12 * d * getResources().getConfiguration().fontScale);
        small.setTextAlign(Paint.Align.CENTER);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2 * d);
    }

    /** Equipos de la matriz (vacíos = hueco), este tablet y el PC conectado. */
    void set(String[] m, boolean oneRow, String me, String pc) {
        this.machines = m == null ? new String[0] : m.clone();
        this.oneRow = oneRow;
        this.me = me == null ? "" : me;
        this.pc = pc == null ? "" : pc;
        requestLayout();
        invalidate();
        setContentDescription(describe());
    }

    boolean hasData() {
        for (String s : machines) if (s != null && !s.isEmpty()) return true;
        return false;
    }

    /** Lista en texto para lectores de pantalla: "Fila 1: PORTATIL, PC, este tablet". */
    private String describe() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < machines.length; i++) {
            String n = machines[i];
            if (n == null || n.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            if (!oneRow) sb.append(i < 2 ? "arriba " : "abajo ").append(i % 2 == 0 ? "izquierda: " : "derecha: ");
            sb.append(n.equalsIgnoreCase(me) ? getContext().getString(R.string.matrix_this_tablet, n) : n);
        }
        return sb.toString();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        int rows = oneRow ? 1 : 2;
        int height = (int) (rows * 64 * d + (rows - 1) * 8 * d);
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(Canvas c) {
        int cols = oneRow ? 4 : 2;
        // en una fila sólo se dibujan las casillas ocupadas, en orden, centradas
        java.util.List<Integer> slots = new java.util.ArrayList<>();
        for (int i = 0; i < machines.length && i < 4; i++)
            if (!oneRow || (machines[i] != null && !machines[i].isEmpty())) slots.add(i);
        if (oneRow) cols = Math.max(1, slots.size());
        float gap = 8 * d, bw = Math.min(200 * d, (getWidth() - gap * (cols - 1)) / cols), bh = 64 * d;
        float total = cols * bw + (cols - 1) * gap, x0 = (getWidth() - total) / 2;
        for (int k = 0; k < slots.size(); k++) {
            int i = slots.get(k);
            int col = oneRow ? k : i % 2, row = oneRow ? 0 : i / 2;
            RectF r = new RectF(x0 + col * (bw + gap), row * (bh + gap), x0 + col * (bw + gap) + bw, row * (bh + gap) + bh);
            String n = machines[i] == null ? "" : machines[i];
            boolean isMe = !n.isEmpty() && n.equalsIgnoreCase(me), isPc = !n.isEmpty() && n.equalsIgnoreCase(pc);
            if (n.isEmpty()) {
                stroke.setColor(colOutline);
                stroke.setPathEffect(new android.graphics.DashPathEffect(new float[] {6 * d, 4 * d}, 0));
                c.drawRoundRect(r, 12 * d, 12 * d, stroke);
                stroke.setPathEffect(null);
                continue;
            }
            box.setColor(isMe ? colPrimary : isPc ? colSecondary : colSurface);
            c.drawRoundRect(r, 12 * d, 12 * d, box);
            if (isMe) { stroke.setColor(colOnPrimary); c.drawRoundRect(r, 12 * d, 12 * d, stroke); }
            int fg = isMe ? colOnPrimary : colOnSurface;
            text.setColor(fg);
            small.setColor(fg);
            String name = TextUtils.ellipsize(n, new android.text.TextPaint(text), bw - 16 * d, TextUtils.TruncateAt.END).toString();
            String label = isMe ? getContext().getString(R.string.matrix_label_me) : isPc ? getContext().getString(R.string.matrix_label_pc) : "";
            float cy = r.centerY();
            if (label.isEmpty()) {
                c.drawText(name, r.centerX(), cy + text.getTextSize() / 3, text);
            } else {
                c.drawText(name, r.centerX(), cy - 2 * d, text);
                c.drawText(label, r.centerX(), cy + small.getTextSize() + 2 * d, small);
            }
        }
    }
}
