package com.jesus.mwbclient;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Control inverso: el tablet controla el PC. La pantalla entera es un touchpad; el mouse y el teclado
 * físicos conectados al tablet también se envían al PC. Se vuelve al tablet llevando el puntero del PC
 * al borde donde está el tablet (el PC lo avisa con NextMachine), con el botón Salir o con Atrás.
 */
public class ControlActivity extends AppCompatActivity {
    static volatile ControlActivity active;

    private MwbClient client;
    private KeyForwarder keys;
    private TouchpadView pad;
    private TextView hint;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        boolean capture = this instanceof CaptureActivity;
        setContentView(capture ? R.layout.activity_capture : R.layout.activity_control);
        pad = findViewById(R.id.touchpad);
        hint = findViewById(R.id.controlHint);
        if (capture) {
            pad.exitOnTouch = this::finish;   // tocar la pantalla devuelve el tablet
        } else {
            findViewById(R.id.exit).setOnClickListener(v -> finish());
            findViewById(R.id.keyboardButton).setOnClickListener(v -> toggleKeyboard());
        }
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { finish(); }
        });
        immersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        client = MwbService.connectedClient();
        if (client == null) {
            hint.setText(R.string.control_not_connected);
            pad.setClient(null, null);
            return;
        }
        keys = new KeyForwarder(client, Settings.layout(this));
        pad.setClient(client, keys);
        active = this;
        MwbService.onControlStarted();
        if (!(this instanceof CaptureActivity)) hint.setText(getString(R.string.control_hint, sideText()));
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (keys != null) keys.releaseAll();
        pad.releaseButtons();
        if (active == this) active = null;
        if (this instanceof CaptureActivity && !isFinishing()) finish();  // al perder el foco se vuelve al tablet
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        MwbService.onControlEnded();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // un mouse físico conectado al tablet manda sus movimientos aquí (no mueve el puntero del tablet)
        // los eventos capturados van a la vista con el foco: el touchpad tiene que tenerlo
        if (hasFocus) { pad.requestFocus(); pad.requestPointerCapture(); immersive(); }
    }

    /** El PC devolvió el control al tablet (el puntero salió por el borde del tablet). */
    static void backToTablet() {
        ControlActivity a = active;
        if (a != null) a.runOnUiThread(a::finish);
    }

    private String sideText() {
        char side = MwbService.sideFromPc();
        int res = side == 'L' ? R.string.side_left : side == 'R' ? R.string.side_right
                : side == 'U' ? R.string.side_top : side == 'D' ? R.string.side_bottom : 0;
        return res == 0 ? getString(R.string.control_side_unknown) : getString(R.string.control_side, getString(res));
    }

    private void immersive() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    private void toggleKeyboard() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        pad.setImeEnabled(true);
        pad.requestFocus();
        pad.post(() -> imm.showSoftInput(pad, 0));
    }

    // ---------------------------------------------------------------- teclado físico

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (BuildConfig.DEBUG) android.util.Log.i("MwbKeys", "actividad " + KeyEvent.keyCodeToString(e.getKeyCode()) + " " + e.getAction() + " t=" + e.getEventTime());
        if (keys != null && e.getSource() != 0 && (e.getSource() & android.view.InputDevice.SOURCE_KEYBOARD) != 0
                && !isSystemKey(e.getKeyCode())) {
            if (keys.onKey(e)) return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private static boolean isSystemKey(int code) {
        return code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_APP_SWITCH;
    }

    /** Tecla física recibida por el servicio de accesibilidad (llega antes que los atajos de Android). */
    boolean onFilteredKey(KeyEvent e) {
        if (BuildConfig.DEBUG) android.util.Log.i("MwbKeys", "filtro " + KeyEvent.keyCodeToString(e.getKeyCode()) + " " + e.getAction() + " t=" + e.getEventTime());
        if (keys == null || isSystemKey(e.getKeyCode())) return false;
        return keys.onKey(e);
    }

    // ================================================================ touchpad

    public static class TouchpadView extends View {
        /** A dónde van los movimientos y clics: el PC o el propio tablet (touchpad flotante). */
        interface Sink {
            void move(int dx, int dy);
            void event(int wm, int wheel);
        }

        private Sink client;
        private KeyForwarder keys;
        private final float density;
        private float lastX, lastY, accX, accY, scrollAccX, scrollAccY;
        private float downX, downY;
        private long downTime, lastTapTime, lastMoveTime;
        private int maxFingers;
        private boolean moved, dragging, scrolling;
        private int buttons;   // botones del mouse físico pulsados
        Runnable exitOnTouch;  // modo captura: tocar la pantalla sale

        public TouchpadView(Context c, AttributeSet a) {
            super(c, a);
            density = c.getResources().getDisplayMetrics().density;
            setFocusable(true);
            setFocusableInTouchMode(true);
        }

        void setClient(MwbClient c, KeyForwarder k) {
            keys = k;
            client = c == null ? null : new Sink() {
                @Override public void move(int dx, int dy) { c.sendMouseMove(dx, dy); }
                @Override public void event(int wm, int wheel) { c.sendMouseEvent(wm, wheel); }
            };
        }

        void setSink(Sink s, KeyForwarder k) { client = s; keys = k; }

        void releaseButtons() {
            if (client == null) return;
            if (dragging) client.event(Mwb.WM_LBUTTONUP, 0);
            if ((buttons & MotionEvent.BUTTON_PRIMARY) != 0) client.event(Mwb.WM_LBUTTONUP, 0);
            if ((buttons & MotionEvent.BUTTON_SECONDARY) != 0) client.event(Mwb.WM_RBUTTONUP, 0);
            dragging = false;
            buttons = 0;
        }

        // ------------------------------------------------ dedos sobre la pantalla

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (exitOnTouch != null) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN && !e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) exitOnTouch.run();
                return true;
            }
            if (client == null) return true;
            int n = e.getPointerCount();
            float x = 0, y = 0;
            for (int i = 0; i < n; i++) { x += e.getX(i); y += e.getY(i); }
            x /= n; y /= n;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downTime = SystemClock.uptimeMillis();
                    downX = lastX = x; downY = lastY = y;
                    maxFingers = 1; moved = false; scrolling = false;
                    accX = accY = scrollAccX = scrollAccY = 0;
                    // tocar y volver a tocar enseguida = arrastrar (como en Windows)
                    if (downTime - lastTapTime < 300) { dragging = true; client.event(Mwb.WM_LBUTTONDOWN, 0); }
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_POINTER_UP:
                    maxFingers = Math.max(maxFingers, e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN ? n : maxFingers);
                    lastX = x; lastY = y;   // el centro cambia al poner o quitar un dedo
                    break;
                case MotionEvent.ACTION_MOVE: {
                    float dx = x - lastX, dy = y - lastY;
                    lastX = x; lastY = y;
                    if (Math.hypot(x - downX, y - downY) > 6 * density) moved = true;
                    if (n >= 2) {
                        // dos dedos = rueda (desplazamiento natural, como el touchpad de Windows)
                        scrolling = true;
                        scrollAccY += dy * 3f / density * 2;
                        scrollAccX -= dx * 3f / density * 2;
                        int wy = (int) scrollAccY, wx = (int) scrollAccX;
                        if (Math.abs(wy) >= 6) { client.event(Mwb.WM_MOUSEWHEEL, wy); scrollAccY -= wy; }
                        if (Math.abs(wx) >= 6) { client.event(Mwb.WM_MOUSEHWHEEL, wx); scrollAccX -= wx; }
                    } else if (!scrolling) {
                        movePointer(dx, dy, e.getEventTime() - lastMoveTime);
                        lastMoveTime = e.getEventTime();
                    }
                    break;
                }
                case MotionEvent.ACTION_UP: {
                    long held = SystemClock.uptimeMillis() - downTime;
                    if (dragging) {
                        client.event(Mwb.WM_LBUTTONUP, 0);
                        dragging = false;
                        lastTapTime = 0;
                    } else if (!moved && held < 250) {
                        if (maxFingers == 1) { click(Mwb.WM_LBUTTONDOWN, Mwb.WM_LBUTTONUP); lastTapTime = SystemClock.uptimeMillis(); }
                        else if (maxFingers == 2) click(Mwb.WM_RBUTTONDOWN, Mwb.WM_RBUTTONUP);
                        else click(Mwb.WM_MBUTTONDOWN, Mwb.WM_MBUTTONUP);
                    } else {
                        lastTapTime = 0;
                    }
                    break;
                }
                case MotionEvent.ACTION_CANCEL:
                    releaseButtons();
                    break;
                default:
                    break;
            }
            return true;
        }

        private void click(int down, int up) {
            client.event(down, 0);
            client.event(up, 0);
        }

        /** Movimiento con aceleración, en "píxeles del PC". */
        private void movePointer(float dx, float dy, long dtMs) {
            float dist = (float) Math.hypot(dx, dy) / density;           // dp
            float speed = dist / Math.max(4, dtMs);                       // dp/ms
            float gain = 1.2f + Math.min(2.5f, speed * 1.5f);
            accX += dx / density * gain * 1.6f;
            accY += dy / density * gain * 1.6f;
            int ix = (int) accX, iy = (int) accY;
            if (ix != 0 || iy != 0) {
                client.move(ix, iy);
                accX -= ix;
                accY -= iy;
            }
        }

        // ------------------------------------------------ mouse físico (captura del puntero)

        @Override
        public void onPointerCaptureChange(boolean hasCapture) {
            android.util.Log.i("MwbClient", "captura del mouse " + (hasCapture ? "activa" : "liberada"));
        }

        @Override
        public boolean onCapturedPointerEvent(MotionEvent e) {
            if (client == null) return false;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_SCROLL) {
                float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL), h = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
                if (v != 0) client.event(Mwb.WM_MOUSEWHEEL, Math.round(v * 120));
                if (h != 0) client.event(Mwb.WM_MOUSEHWHEEL, Math.round(h * 120));
                return true;
            }
            float dx = 0, dy = 0;
            for (int i = 0; i < e.getHistorySize(); i++) { dx += e.getHistoricalX(i); dy += e.getHistoricalY(i); }
            dx += e.getX(); dy += e.getY();
            accX += dx; accY += dy;
            int ix = (int) accX, iy = (int) accY;
            if (ix != 0 || iy != 0) { client.move(ix, iy); accX -= ix; accY -= iy; }
            int b = e.getButtonState();
            int changed = b ^ buttons;
            if ((changed & MotionEvent.BUTTON_PRIMARY) != 0)
                client.event((b & MotionEvent.BUTTON_PRIMARY) != 0 ? Mwb.WM_LBUTTONDOWN : Mwb.WM_LBUTTONUP, 0);
            if ((changed & MotionEvent.BUTTON_SECONDARY) != 0)
                client.event((b & MotionEvent.BUTTON_SECONDARY) != 0 ? Mwb.WM_RBUTTONDOWN : Mwb.WM_RBUTTONUP, 0);
            if ((changed & MotionEvent.BUTTON_TERTIARY) != 0)
                client.event((b & MotionEvent.BUTTON_TERTIARY) != 0 ? Mwb.WM_MBUTTONDOWN : Mwb.WM_MBUTTONUP, 0);
            if ((changed & MotionEvent.BUTTON_BACK) != 0)
                client.event((b & MotionEvent.BUTTON_BACK) != 0 ? Mwb.WM_XBUTTONDOWN : Mwb.WM_XBUTTONUP, 1);
            if ((changed & MotionEvent.BUTTON_FORWARD) != 0)
                client.event((b & MotionEvent.BUTTON_FORWARD) != 0 ? Mwb.WM_XBUTTONDOWN : Mwb.WM_XBUTTONUP, 2);
            buttons = b;
            return true;
        }

        // ------------------------------------------------ teclado en pantalla

        /**
         * Sólo con el botón Teclado el touchpad recibe el teclado en pantalla. Si no, el teclado de
         * Android se quedaría con las teclas físicas y las mandaría luego como texto, desordenadas.
         */
        private boolean imeEnabled;

        void setImeEnabled(boolean on) {
            if (imeEnabled == on) return;
            imeEnabled = on;
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            imm.restartInput(this);
            if (!on) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }

        @Override
        public boolean onCheckIsTextEditor() { return imeEnabled; }

        @Override
        public InputConnection onCreateInputConnection(EditorInfo out) {
            if (!imeEnabled) return null;
            out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_NONE;
            return new BaseInputConnection(this, false) {
                @Override public boolean commitText(CharSequence text, int pos) {
                    if (keys != null) keys.typeText(text);
                    return true;
                }
                @Override public boolean setComposingText(CharSequence text, int pos) {
                    // sin sugerencias no debería haber composición; si la hay, se escribe al confirmar
                    return true;
                }
                @Override public boolean finishComposingText() { return true; }
                @Override public boolean deleteSurroundingText(int before, int after) {
                    if (keys != null) { for (int i = 0; i < before; i++) keys.tap(0x08, false); for (int i = 0; i < after; i++) keys.tap(0x2E, true); }
                    return true;
                }
                @Override public boolean sendKeyEvent(KeyEvent ev) {
                    if (keys == null) return true;
                    int vk = KeyForwarder.specialVk(ev.getKeyCode());
                    if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                        if (vk != 0) keys.tap(vk, false);
                        else if (ev.getUnicodeChar() != 0) keys.typeChar(ev.getUnicodeChar());
                    }
                    return true;
                }
            };
        }
    }
}
