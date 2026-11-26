package com.jesusmzb.puentemouse;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;

import com.google.android.material.color.DynamicColors;

/**
 * Touchpad flotante y translúcido para controlar el PC sin dejar de usar el tablet. Se mueve
 * arrastrando la barra y se cambia de tamaño con la esquina. El botón de teclado hace que lo que
 * escribas con el teclado del tablet (en pantalla o físico) vaya al PC.
 */
final class FloatingPad {
    private final MwbService service;
    private final WindowManager wm;
    private final float d;
    private View root;
    private ControlActivity.TouchpadView pad;
    private WindowManager.LayoutParams lp;
    private boolean keyboardToPc;
    /** true: el touchpad mueve el PC; false: mueve el puntero del tablet. */
    private volatile boolean targetPc = true;
    private android.widget.TextView title;
    private KeyForwarder keys;

    FloatingPad(MwbService service, WindowManager wm) {
        this.service = service;
        this.wm = wm;
        this.d = service.getResources().getDisplayMetrics().density;
    }

    boolean isShown() { return root != null; }

    /** El teclado físico escribe donde está el puntero: en el PC si el touchpad controla el PC. */
    boolean keyboardToPc() { return root != null && (targetPc || keyboardToPc); }

    boolean targetPc() { return targetPc; }

    /** Cambia lo que controla el touchpad (lo llama el servicio al cruzar un borde). */
    void setTargetPc(boolean pc) {
        targetPc = pc;
        if (title != null) title.post(() -> title.setText(pc ? R.string.pad_title : R.string.pad_title_tablet));
        if (!pc && keys != null) keys.releaseAll();
    }

    KeyForwarder keys() { return keys; }

    void show(MwbClient client) {
        if (root != null) return;
        Context themed = DynamicColors.wrapContextIfAvailable(new ContextThemeWrapper(service, R.style.Theme_PuenteMouse));
        root = LayoutInflater.from(themed).inflate(R.layout.floating_pad, null);
        float alpha = Settings.prefs(service).getFloat(Settings.PAD_ALPHA, 0.55f);
        root.setAlpha(alpha);
        com.google.android.material.slider.Slider opacity = root.findViewById(R.id.padOpacity);
        opacity.setValue(Math.round(alpha * 20) / 20f);
        opacity.addOnChangeListener((sl, v, fromUser) -> {
            root.setAlpha(v);
            Settings.prefs(service).edit().putFloat(Settings.PAD_ALPHA, v).apply();
        });
        root.findViewById(R.id.padOpacityButton).setOnClickListener(v -> {
            View row = root.findViewById(R.id.padOpacityRow);
            row.setVisibility(row.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        pad = root.findViewById(R.id.padSurface);
        keys = new KeyForwarder(client, Settings.layout(service));
        title = root.findViewById(R.id.padTitle);
        targetPc = true;
        pad.setSink(new ControlActivity.TouchpadView.Sink() {
            @Override public void move(int dx, int dy) {
                if (targetPc) client.sendMouseMove(dx, dy); else service.padTabletMove(dx, dy);
            }
            @Override public void event(int wm, int wheel) {
                if (targetPc) client.sendMouseEvent(wm, wheel); else service.padTabletEvent(wm, wheel);
            }
        }, keys);

        SharedPreferences p = Settings.prefs(service);
        lp = new WindowManager.LayoutParams(
                p.getInt("pad_w", (int) (420 * d)), p.getInt("pad_h", (int) (300 * d)),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = p.getInt("pad_x", (int) (24 * d));
        lp.y = p.getInt("pad_y", (int) (96 * d));
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        clampToScreen();

        root.findViewById(R.id.padClose).setOnClickListener(v -> hide());
        root.findViewById(R.id.padKeyboard).setOnClickListener(v -> toggleKeyboard());
        root.findViewById(R.id.padHeader).setOnTouchListener(new DragListener(false));
        root.findViewById(R.id.padResize).setOnTouchListener(new DragListener(true));
        try {
            wm.addView(root, lp);
        } catch (Exception e) {
            root = null;
        }
    }

    void hide() {
        if (root == null) return;
        if (keyboardToPc) setKeyboard(false);
        pad.releaseButtons();
        if (keys != null) keys.releaseAll();
        save();
        try { wm.removeView(root); } catch (Exception ignored) { }
        root = null;
        pad = null;
    }

    private void toggleKeyboard() { setKeyboard(!keyboardToPc); }

    private void setKeyboard(boolean on) {
        keyboardToPc = on;
        root.findViewById(R.id.padKeyboard).setActivated(on);
        root.findViewById(R.id.padKeyboard).setAlpha(on ? 1f : 0.6f);
        InputMethodManager imm = service.getSystemService(InputMethodManager.class);
        if (on) {
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            wm.updateViewLayout(root, lp);
            pad.setImeEnabled(true);
            pad.requestFocus();
            pad.postDelayed(() -> imm.showSoftInput(pad, 0), 150);
        } else {
            pad.setImeEnabled(false);
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            wm.updateViewLayout(root, lp);
        }
    }

    private void clampToScreen() {
        int sw = service.getResources().getDisplayMetrics().widthPixels, sh = service.getResources().getDisplayMetrics().heightPixels;
        lp.width = Math.max((int) (200 * d), Math.min(lp.width, sw));
        lp.height = Math.max((int) (150 * d), Math.min(lp.height, sh));
        lp.x = Math.max(0, Math.min(lp.x, sw - (int) (80 * d)));
        lp.y = Math.max(0, Math.min(lp.y, sh - (int) (60 * d)));
    }

    private void save() {
        if (lp == null) return;
        Settings.prefs(service).edit().putInt("pad_x", lp.x).putInt("pad_y", lp.y)
                .putInt("pad_w", lp.width).putInt("pad_h", lp.height).apply();
    }

    /** Arrastrar la barra mueve la ventana; arrastrar la esquina cambia el tamaño. */
    private final class DragListener implements View.OnTouchListener {
        private final boolean resize;
        private float startX, startY;
        private int origX, origY, origW, origH;

        DragListener(boolean resize) { this.resize = resize; }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = e.getRawX(); startY = e.getRawY();
                    origX = lp.x; origY = lp.y; origW = lp.width; origH = lp.height;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) (e.getRawX() - startX), dy = (int) (e.getRawY() - startY);
                    if (resize) { lp.width = origW + dx; lp.height = origH + dy; }
                    else { lp.x = origX + dx; lp.y = origY + dy; }
                    clampToScreen();
                    try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    save();
                    return true;
                default:
                    return false;
            }
        }
    }
}
