package com.jesusmzb.puentemouse;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.InputMethod;
import android.annotation.TargetApi;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;

import java.util.Locale;

/**
 * Servicio de accesibilidad que se une a Mouse Without Borders como un equipo más y convierte
 * lo que manda el PC en cursor + gestos táctiles + texto + portapapeles.
 * La parte de gestos, teclado y portapapeles viene de Share Mouse Jesus (RemoteControlService).
 */
public class MwbService extends AccessibilityService implements MwbClient.Listener, KeyTranslator.Sink {
    public static final String TAG = "MwbClient";

    static volatile MwbService instance;
    static volatile String status = "";
    static volatile int state = MwbClient.ST_OFF;
    static volatile String lastEvent = "";
    /** Momento (uptime) en que el PC tomó el control por última vez; lo usa la prueba del asistente. */
    static volatile long controlledAt;
    static volatile boolean controlled;
    static volatile String pcName = "";

    private FloatingPad floating;
    private View edgeView;
    private char edgeSide;
    private boolean edgeArmed = true;
    private long lastEdge;
    private int offlineCount;
    private long lastRediscovery;

    private Handler main;
    private WindowManager wm;
    private CursorView cursor;
    private WindowManager.LayoutParams lp;
    private boolean cursorAdded;
    private boolean active;
    private float cx, cy;
    private int sw = 1, sh = 1;
    private float density = 1f;

    private MwbClient client;
    private KeyTranslator keys;

    // arrastre con botón izquierdo
    private boolean leftDown, moved;
    private long downTime;
    private float downX, downY;

    // acumuladores de scroll / zoom
    private float wheelV, wheelH, zoomAcc;
    private boolean wheelPending, zoomPending;

    // modo relativo: empuje contra el borde
    private float edgePush;

    // portapapeles compartido
    private ClipboardManager clipboard;
    private String lastClip;
    private static final int MAX_CLIP_CHARS = 400_000;

    // ---------------------------------------------------------------- ciclo de vida

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        main = new Handler(Looper.getMainLooper());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        density = getResources().getDisplayMetrics().density;
        refreshBounds();
        cx = sw / 2f;
        cy = sh / 2f;
        cursor = new CursorView(this);
        lp = new WindowManager.LayoutParams(cursor.sizePx, cursor.sizePx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.addPrimaryClipChangedListener(this::onLocalClipChanged);
        keys = new KeyTranslator(this, Settings.layout(this));
        floating = new FloatingPad(this, wm);
        BootReceiver.clear(this);
        reconnect();
        main.post(edgeTick);
        Log.i(TAG, "servicio conectado " + sw + "x" + sh);
    }

    /** (Re)crea la conexión con los ajustes guardados. Se llama también desde MainActivity. */
    void reconnect() {
        if (client != null) { client.stop(); client = null; }
        keys.setLayout(Settings.layout(this));
        String host = Settings.host(this);
        String key = Settings.securityKey(this);
        // Sin la divulgación aceptada (requisito de Google Play) el servicio no hace nada.
        if (!Settings.consent(this) || host.isEmpty() || key.length() < 16) {
            setStatus(MwbClient.ST_OFF, getString(R.string.st_not_configured));
            return;
        }
        offlineCount = 0;
        client = new MwbClient(this, host, Settings.port(this), key,
                Settings.deviceName(this), Settings.machineId(this), this);
        String savedMatrix = Settings.prefs(this).getString(Settings.MATRIX, null);
        if (savedMatrix != null) {
            client.restoreMatrix(savedMatrix.split("\\|", -1), Settings.prefs(this).getBoolean(Settings.MATRIX_ONE_ROW, true),
                    Settings.prefs(this).getBoolean(Settings.MATRIX_CIRCLE, false));
        }
        client.start();
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        shutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void shutdown() {
        instance = null;
        if (main != null) main.removeCallbacks(edgeTick);
        removeEdge();
        if (floating != null) floating.hide();
        if (client != null) { client.stop(); client = null; }
        setSoftKeyboardHidden(false);
        hideCursor();
        setStatus(MwbClient.ST_OFF, getString(R.string.st_stopped));
    }

    private void setStatus(int st, String text) {
        state = st;
        status = text;
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshBounds();
        cx = clamp(cx, 0, sw - 1);
        cy = clamp(cy, 0, sh - 1);
        updateCursor();
    }

    private void refreshBounds() {
        if (Build.VERSION.SDK_INT >= 30) {
            Rect b = wm.getMaximumWindowMetrics().getBounds();
            sw = b.width();
            sh = b.height();
        } else {
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            sw = dm.widthPixels;
            sh = dm.heightPixels;
        }
    }

    // ---------------------------------------------------------------- eventos de la red (hilo de red)

    @Override
    public void onState(int st, String text) {
        setStatus(st, text);
        Log.i(TAG, "estado: " + text);
        MwbClient c = client;
        if (st == MwbClient.ST_CONNECTED && c != null) {
            offlineCount = 0;
            pcName = c.pcName;
            if (!pcName.isEmpty()) Settings.prefs(this).edit().putString(Settings.PC_NAME, pcName).apply();
        } else if (st == MwbClient.ST_ERROR && ++offlineCount >= 3) {
            rediscover();
        }
    }

    /** Cliente conectado, para el modo "Controlar el PC" (o null). */
    static MwbClient connectedClient() {
        MwbService s = instance;
        MwbClient c = s == null ? null : s.client;
        return c != null && c.isConnected() ? c : null;
    }

    /** Al empezar a controlar el PC, el tablet deja de estar controlado. */
    static void onControlStarted() {
        MwbService s = instance;
        if (s != null) s.main.post(s::deactivate);
    }

    // ---------------------------------------------------------------- mouse del tablet → PC por el borde

    /** Revisa cada 2 s dónde debe estar la franja del borde (depende de la matriz del PC). */
    private final Runnable edgeTick = new Runnable() {
        @Override public void run() { updateEdge(); main.postDelayed(this, 2000); }
    };

    static void onControlEnded() {
        MwbService s = instance;
        if (s != null) s.main.post(s::updateEdge);
    }

    private void updateEdge() {
        MwbClient c = client;
        char side = c != null && c.isConnected() ? currentSide() : 0;
        char tabletEdge = side == 'R' ? 'L' : side == 'L' ? 'R' : side == 'D' ? 'U' : side == 'U' ? 'D' : 0;
        boolean want = tabletEdge != 0 && ControlActivity.active == null
                && Settings.prefs(this).getBoolean(Settings.EDGE_SWITCH, true);
        if (!want) { removeEdge(); return; }
        if (edgeView != null && edgeSide == tabletEdge) return;
        removeEdge();
        edgeSide = tabletEdge;
        boolean vertical = tabletEdge == 'L' || tabletEdge == 'R';
        int thick = 2;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                vertical ? thick : WindowManager.LayoutParams.MATCH_PARENT,
                vertical ? WindowManager.LayoutParams.MATCH_PARENT : thick,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSPARENT);
        p.gravity = tabletEdge == 'L' ? Gravity.LEFT | Gravity.TOP : tabletEdge == 'R' ? Gravity.RIGHT | Gravity.TOP
                : tabletEdge == 'U' ? Gravity.TOP | Gravity.LEFT : Gravity.BOTTOM | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 30) p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        View v = new View(this);
        v.setOnHoverListener((view, e) -> onEdgeHover(e));
        try { wm.addView(v, p); edgeView = v; } catch (Exception e) { Log.w(TAG, "sin franja de borde: " + e); }
    }

    private void removeEdge() {
        if (edgeView != null) { try { wm.removeView(edgeView); } catch (Exception ignored) { } edgeView = null; }
    }

    /** El puntero de un mouse del tablet tocó el borde que da al PC. */
    private boolean onEdgeHover(MotionEvent e) {
        if (!e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) return false;
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_HOVER_EXIT) { edgeArmed = true; return true; }
        long now = SystemClock.uptimeMillis();
        if (!edgeArmed || now - lastEdge < 800 || ControlActivity.active != null) return true;
        MwbClient c = client;
        if (c == null || !c.isConnected()) return true;
        edgeArmed = false;
        lastEdge = now;
        boolean vertical = edgeSide == 'L' || edgeSide == 'R';
        float frac = vertical ? e.getRawY() / Math.max(1, sh - 1) : e.getRawX() / Math.max(1, sw - 1);
        int along = Math.round(clamp(frac, 0, 1) * 65535);
        int inset = 400; // un poco dentro del borde del PC, para no rebotar
        int x, y;
        switch (edgeSide) {
            case 'L': x = 65535 - inset; y = along; break;   // tablet a la derecha del PC
            case 'R': x = inset; y = along; break;
            case 'U': x = along; y = 65535 - inset; break;   // tablet debajo del PC
            default: x = along; y = inset; break;
        }
        deactivate();
        c.sendMouseAbsolute(x, y);
        startActivity(new android.content.Intent(this, CaptureActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION));
        event("mouse del tablet → PC por el borde");
        return true;
    }

    // ---------------------------------------------------------------- touchpad flotante

    static boolean toggleFloatingPad() {
        MwbService s = instance;
        MwbClient c = connectedClient();
        if (s == null || c == null) return false;
        s.main.post(() -> { if (s.floating.isShown()) s.floating.hide(); else s.floating.show(c); });
        return true;
    }

    @Override
    public void onNextMachine(int nextId, int x, int y) {
        MwbClient c = client;
        if (c != null && nextId == c.machineId()) {
            Log.i(TAG, "el PC devuelve el control al tablet");
            ControlActivity.backToTablet();
            // touchpad flotante: ahora mueve el puntero del tablet, entrando por el borde que da al PC
            if (floating != null && floating.isShown() && floating.targetPc()) {
                main.post(() -> enterTabletFromPc(x, y));
            }
        }
    }

    // ---------------------------------------------------------------- touchpad flotante sobre el tablet

    /** Lado del tablet que da al PC ('L','R','U','D') o 0. */
    private char tabletEdgeTowardPc() {
        MwbClient c = client;
        char side = c != null && c.isConnected() ? currentSide() : 0;
        return side == 'R' ? 'L' : side == 'L' ? 'R' : side == 'D' ? 'U' : side == 'U' ? 'D' : 0;
    }

    private void enterTabletFromPc(int ux, int uy) {
        learnSide(clamp(ux / 65535f, 0, 1), clamp(uy / 65535f, 0, 1));
        char e = tabletEdgeTowardPc();
        float fx = clamp(ux / 65535f, 0, 1), fy = clamp(uy / 65535f, 0, 1);
        cx = e == 'L' ? 2 : e == 'R' ? sw - 3 : fx * (sw - 1);
        cy = e == 'U' ? 2 : e == 'D' ? sh - 3 : fy * (sh - 1);
        floating.setTargetPc(false);
        edgePush = 0;
        active = true;
        controlled = false;
        showCursor();
        padCursorUsed();
        event("touchpad flotante → tablet");
    }

    private final Runnable padCursorIdle = () -> { if (floating != null && floating.isShown() && !floating.targetPc() && !leftDown) hideCursor(); };

    private void padCursorUsed() {
        main.removeCallbacks(padCursorIdle);
        main.postDelayed(padCursorIdle, 3000);
    }

    /** Movimiento del touchpad flotante sobre el tablet; al empujar el borde que da al PC, vuelve al PC. */
    void padTabletMove(int dx, int dy) {
        main.post(() -> {
            padCursorUsed();
            if (!cursorAdded) { active = true; showCursor(); }
            float nx = cx + dx, ny = cy + dy;
            char e = tabletEdgeTowardPc();
            float over = e == 'L' ? -nx : e == 'R' ? nx - (sw - 1) : e == 'U' ? -ny : e == 'D' ? ny - (sh - 1) : 0;
            cx = clamp(nx, 0, sw - 1);
            cy = clamp(ny, 0, sh - 1);
            if (over > 0 && !leftDown) {
                edgePush += over;
                if (edgePush > 6 * density) { edgePush = 0; padBackToPc(e); return; }
            } else {
                edgePush = 0;
            }
            afterMove();
        });
    }

    private void padBackToPc(char e) {
        MwbClient c = client;
        if (c == null) return;
        boolean vertical = e == 'L' || e == 'R';
        int along = Math.round((vertical ? cy / Math.max(1, sh - 1) : cx / Math.max(1, sw - 1)) * 65535);
        int inset = 400;
        int x = e == 'L' ? 65535 - inset : e == 'R' ? inset : along;
        int y = e == 'U' ? 65535 - inset : e == 'D' ? inset : along;
        if (vertical) y = along; else x = along;
        c.sendMouseAbsolute(x, y);
        active = false;
        hideCursor();
        floating.setTargetPc(true);
        event("touchpad flotante → PC");
    }

    /** Clic o rueda del touchpad flotante sobre el tablet (se hacen al levantar el dedo del touchpad). */
    void padTabletEvent(int wm, int wheel) {
        main.post(() -> {
            padCursorUsed();
            switch (wm) {
                case Mwb.WM_LBUTTONDOWN: touchDown(); break;
                case Mwb.WM_LBUTTONUP: if (leftDown) touchUp(); break;
                case Mwb.WM_RBUTTONDOWN: performGlobalAction(GLOBAL_ACTION_BACK); break;
                case Mwb.WM_MBUTTONDOWN: performGlobalAction(GLOBAL_ACTION_HOME); break;
                case Mwb.WM_MOUSEWHEEL: wheel(wheel, 0); break;
                case Mwb.WM_MOUSEHWHEEL: wheel(0, wheel); break;
                default: break;
            }
        });
    }

    /**
     * Teclado físico: Ctrl + Alt + P abre "Controlar el PC" desde cualquier app; con esa pantalla
     * abierta, las teclas van al PC antes de que Android aplique sus propios atajos.
     */
    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        if (BuildConfig.DEBUG) Log.i(TAG, "onKeyEvent " + e);
        ControlActivity ca = ControlActivity.active;
        if (ca != null) return ca.onFilteredKey(e);
        // touchpad flotante: el teclado físico escribe donde está el puntero (PC o tablet)
        if (floating != null && floating.keyboardToPc() && floating.keys() != null) return floating.keys().onKey(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getKeyCode() == KeyEvent.KEYCODE_P
                && e.isCtrlPressed() && e.isAltPressed() && connectedClient() != null) {
            startActivity(new android.content.Intent(this, ControlActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            event("Ctrl+Alt+P → controlar el PC");
            return true;
        }
        return false;
    }

    /** No hay conexión en marcha (p. ej. faltaba el consentimiento cuando arrancó el servicio). */
    boolean isIdle() { return client == null; }

    /** Cambió la distribución de teclado elegida. */
    void applyLayout() { main.post(() -> keys.setLayout(Settings.layout(this))); }

    @Override
    public void onMatrix(String[] matrix, boolean oneRow, boolean circle) {
        Settings.prefs(this).edit().putString(Settings.MATRIX, String.join("|", matrix))
                .putBoolean(Settings.MATRIX_ONE_ROW, oneRow).putBoolean(Settings.MATRIX_CIRCLE, circle).apply();
    }

    /** Borde del PC por el que se llega al tablet ('L','R','U','D') o 0. */
    static char sideFromPc() {
        MwbService s = instance;
        return s == null ? 0 : s.currentSide();
    }

    /** Ajuste manual > matriz de Mouse Without Borders > lo aprendido al entrar el puntero del PC. */
    char currentSide() {
        String manual = Settings.prefs(this).getString(Settings.SIDE, "A");
        if (manual.length() == 1 && "LRUD".contains(manual)) return manual.charAt(0);
        MwbClient c = client;
        char side = c != null ? c.sideFromPc() : 0;
        if (side != 0) return side;
        String learned = Settings.prefs(this).getString(Settings.LEARNED_SIDE, "");
        return learned.length() == 1 ? learned.charAt(0) : 0;
    }

    /** El puntero del PC entró al tablet: por dónde entró dice de qué lado está el tablet. */
    private void learnSide(float fx, float fy) {
        char side = fx <= 0.03f ? 'R' : fx >= 0.97f ? 'L' : fy <= 0.03f ? 'D' : fy >= 0.97f ? 'U' : 0;
        if (side == 0) return;
        String old = Settings.prefs(this).getString(Settings.LEARNED_SIDE, "");
        if (!old.equals(String.valueOf(side))) {
            Settings.prefs(this).edit().putString(Settings.LEARNED_SIDE, String.valueOf(side)).apply();
            Log.i(TAG, "lado aprendido: el tablet está en el borde " + side + " del PC");
        }
    }

    /**
     * Si el PC cambió de IP (DHCP), se busca en la red por su nombre y se actualiza la dirección.
     * Como mucho una vez cada 2 minutos.
     */
    private void rediscover() {
        String name = Settings.prefs(this).getString(Settings.PC_NAME, "");
        long now = SystemClock.elapsedRealtime();
        if (name.isEmpty() || now - lastRediscovery < 120_000) return;
        lastRediscovery = now;
        Log.i(TAG, "buscando de nuevo a " + name + " en la red");
        Discovery.start(this, Settings.port(this) + 1, new Discovery.Callback() {
            @Override public void onFound(Discovery.Host h) {
                if (name.equalsIgnoreCase(h.name) && !h.ip.equals(Settings.host(MwbService.this))) {
                    Log.i(TAG, name + " ahora está en " + h.ip);
                    Settings.prefs(MwbService.this).edit().putString(Settings.HOST, h.ip).apply();
                    main.post(MwbService.this::reconnect);
                }
            }
            @Override public void onDone(java.util.List<Discovery.Host> all, boolean hadNetwork) { }
        });
    }

    @Override
    public void onMouse(Mwb.Packet p) {
        final int x = p.x(), y = p.y(), flags = p.mouseFlags(), wheel = p.wheel(), src = p.src();
        main.post(() -> mouse(x, y, flags, wheel, src));
    }

    @Override
    public void onKeyboard(int vk, int flags) {
        main.post(() -> {
            if (!active) activate();
            keys.onKey(vk, flags);
        });
    }

    @Override
    public void onHideMouse() {
        main.post(this::deactivate);
    }

    @Override
    public void onMachineSwitched() {
        main.post(this::activate);
    }

    @Override
    public void onClipboardText(String text) {
        main.post(() -> setClipFromPc(text));
    }

    // ---------------------------------------------------------------- activo / inactivo

    private void activate() {
        if (active) return;
        active = true;
        edgePush = 0;
        showCursor();
        setSoftKeyboardHidden(true);
        controlled = true;
        controlledAt = SystemClock.uptimeMillis();
        Log.i(TAG, "control recibido del PC");
    }

    private void deactivate() {
        if (!active && !cursorAdded) return;
        active = false;
        releaseLeftIfDown();
        keys.reset();
        hideCursor();
        setSoftKeyboardHidden(false);
        controlled = false;
        Log.i(TAG, "el control volvió al PC");
    }

    /** Mientras se escribe con el teclado del PC no hace falta el teclado en pantalla. */
    private void setSoftKeyboardHidden(boolean hidden) {
        try {
            getSoftKeyboardController().setShowMode(hidden ? SHOW_MODE_HIDDEN : SHOW_MODE_AUTO);
        } catch (Exception e) {
            Log.w(TAG, "no se pudo cambiar el teclado en pantalla: " + e);
        }
    }

    // ---------------------------------------------------------------- mouse

    private void mouse(int x, int y, int flags, int wheel, int src) {
        boolean first = !active;
        if (!active) activate();
        if (first && Math.abs(x) < Mwb.MOVE_MOUSE_RELATIVE) learnSide(x / 65535f, y / 65535f);
        if (Math.abs(x) >= Mwb.MOVE_MOUSE_RELATIVE && Math.abs(y) >= Mwb.MOVE_MOUSE_RELATIVE) {
            if (flags == Mwb.WM_MOUSEMOVE) {
                float dx = x < 0 ? x + Mwb.MOVE_MOUSE_RELATIVE : x - Mwb.MOVE_MOUSE_RELATIVE;
                float dy = y < 0 ? y + Mwb.MOVE_MOUSE_RELATIVE : y - Mwb.MOVE_MOUSE_RELATIVE;
                moveRelative(dx, dy, src);
            }
        } else {
            moveTo(x * (sw - 1) / 65535f, y * (sh - 1) / 65535f);
        }
        switch (flags) {
            case Mwb.WM_MOUSEMOVE: break;
            case Mwb.WM_LBUTTONDOWN: touchDown(); break;
            case Mwb.WM_LBUTTONUP: if (leftDown) touchUp(); break;
            case Mwb.WM_RBUTTONDOWN: performGlobalAction(GLOBAL_ACTION_BACK); event("clic derecho → Atrás"); break;
            case Mwb.WM_MBUTTONDOWN: performGlobalAction(GLOBAL_ACTION_HOME); event("clic central → Inicio"); break;
            case Mwb.WM_XBUTTONDOWN:
                performGlobalAction(wheel == 2 ? GLOBAL_ACTION_RECENTS : GLOBAL_ACTION_BACK);
                break;
            case Mwb.WM_MOUSEWHEEL:
                if (keys.ctrlDown()) zoom(wheel); else wheel(wheel, 0);
                break;
            case Mwb.WM_MOUSEHWHEEL: wheel(0, wheel); break;
            default: break;
        }
    }

    private void moveTo(float nx, float ny) {
        cx = clamp(nx, 0, sw - 1);
        cy = clamp(ny, 0, sh - 1);
        afterMove();
    }

    /**
     * Modo relativo de Mouse Without Borders: el tablet mueve su cursor y, al empujar contra un borde
     * que tiene vecino en la matriz, pide al PC que pase el control (como MoveToMyNeighbourIfNeeded).
     */
    private void moveRelative(float dx, float dy, int src) {
        float nx = cx + dx, ny = cy + dy;
        char dir = 0;
        float over = 0;
        if (nx < 0) { dir = 'L'; over = -nx; }
        else if (nx > sw - 1) { dir = 'R'; over = nx - (sw - 1); }
        else if (ny < 0) { dir = 'U'; over = -ny; }
        else if (ny > sh - 1) { dir = 'D'; over = ny - (sh - 1); }
        cx = clamp(nx, 0, sw - 1);
        cy = clamp(ny, 0, sh - 1);
        if (dir != 0 && !leftDown && client != null) {
            edgePush += over;
            String next = client.neighbour(dir);
            if (next != null && edgePush > 4 * density) {
                edgePush = 0;
                int nextId = client.idOf(next);
                int ux = Math.round(cx * 65535f / (sw - 1)), uy = Math.round(cy * 65535f / (sh - 1));
                switch (dir) {
                    case 'L': ux = 65535 - 300; break;
                    case 'R': ux = 300; break;
                    case 'U': uy = 65535 - 300; break;
                    default: uy = 300; break;
                }
                client.sendNextMachine(src, nextId, ux, uy);
                event("borde " + dir + " → " + next);
            }
        } else {
            edgePush = 0;
        }
        afterMove();
    }

    private void afterMove() {
        if (leftDown) {
            if (!moved && Math.hypot(cx - downX, cy - downY) > 8 * density) moved = true;
            if (moved && liveStroke == null && !segInFlight) startLive(downX, downY);
            else pumpTouch();
        }
        updateCursor();
    }

    private void event(String s) {
        lastEvent = s;
        Log.i(TAG, s);
    }

    // ---------------------------------------------------------------- cursor

    private void showCursor() {
        if (!cursorAdded) {
            try {
                positionParams();
                wm.addView(cursor, lp);
                cursorAdded = true;
            } catch (Exception e) {
                Log.w(TAG, "no se pudo mostrar el cursor: " + e);
            }
        } else {
            updateCursor();
        }
    }

    private void hideCursor() {
        if (cursorAdded) {
            try { wm.removeView(cursor); } catch (Exception ignored) { }
            cursorAdded = false;
        }
    }

    private void positionParams() {
        lp.x = Math.round(cx) - cursor.pad;
        lp.y = Math.round(cy) - cursor.pad;
    }

    private void updateCursor() {
        if (!cursorAdded) return;
        positionParams();
        try { wm.updateViewLayout(cursor, lp); } catch (Exception ignored) { }
    }

    private void releaseLeftIfDown() {
        if (!leftDown) return;
        if (liveStroke == null && !segInFlight) { leftDown = false; cursor.setPressed2(false); return; } // sin dedo apoyado: nada que soltar
        touchUp();
    }

    // ---------------------------------------------------------------- toque en tiempo real
    //
    // El dedo virtual se apoya al pulsar el botón, sigue al cursor mientras se mueve y se
    // levanta al soltar. Se hace encadenando trazos cortos con continueStroke(): cada trozo
    // empieza donde terminó el anterior y sólo hay uno en vuelo a la vez.

    private static final long SEG_MOVE_MS = 16;   // duración de un trozo con movimiento
    private static final long SEG_HOLD_MS = 60;   // duración de un trozo quieto (dedo apoyado)

    private GestureDescription.StrokeDescription liveStroke;
    private boolean segInFlight;
    private boolean liveEnding;
    private float segX, segY;
    private int touchGen;

    private int retries;
    private static final long HOLD_TO_LIVE_MS = 450;

    /**
     * Botón pulsado. Un clic normal se envía como toque simple al soltar (más fiable: Android a
     * veces cancela los trazos continuados). Sólo si se arrastra o se mantiene se apoya el dedo
     * "en vivo" con continueStroke().
     */
    private void touchDown() {
        if (leftDown || liveStroke != null) return;
        // un clic termina el desplazamiento en curso
        scrGen++;
        scrStroke = null;
        scrInFlight = false;
        pendX = pendY = 0;
        leftDown = true;
        moved = false;
        retries = 0;
        downTime = SystemClock.uptimeMillis();
        downX = cx;
        downY = cy;
        cursor.setPressed2(true);
        final long t = downTime;
        main.postDelayed(() -> {
            if (leftDown && downTime == t && liveStroke == null) startLive(downX, downY);
        }, HOLD_TO_LIVE_MS);
    }

    private void startLive(float x, float y) {
        leftDown = true;
        liveEnding = false;
        segX = x;
        segY = y;
        cursor.setPressed2(true);
        touchGen++;
        Path p = new Path();
        p.moveTo(x, y);
        liveStroke = new GestureDescription.StrokeDescription(p, 0, SEG_HOLD_MS, true);
        dispatchSegment();
    }

    /** Toque simple (para recuperar uno que el sistema canceló). */
    private void quickTap(float x, float y, long ms) {
        Path p = new Path();
        p.moveTo(x, y);
        dispatch(new GestureDescription.StrokeDescription(p, 0, ms));
        event("toque (repetido) " + (int) x + "," + (int) y);
    }

    private void touchUp() {
        leftDown = false;
        cursor.setPressed2(false);
        long held = SystemClock.uptimeMillis() - downTime;
        if (liveStroke == null && !segInFlight) {
            // clic sin arrastre: toque simple con la duración real (mantener = pulsación larga)
            Path p = new Path();
            p.moveTo(downX, downY);
            dispatch(new GestureDescription.StrokeDescription(p, 0, Math.max(40, Math.min(held, 1500))));
            event((held >= 500 ? "pulsación larga " : "toque ") + (int) downX + "," + (int) downY);
            return;
        }
        liveEnding = true;
        if (!moved) event((held >= 500 ? "pulsación larga " : "toque ") + (int) downX + "," + (int) downY);
        else event("arrastre " + (int) downX + "," + (int) downY + " → " + (int) cx + "," + (int) cy + " " + held + "ms");
        pumpTouch();
    }

    private void dispatchSegment() {
        segInFlight = true;
        final int gen = touchGen;
        final GestureDescription.StrokeDescription s = liveStroke;
        boolean ok = dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                if (gen != touchGen) return;
                segInFlight = false;
                if (!s.willContinue()) { liveStroke = null; return; }
                pumpTouch();
            }
            @Override public void onCancelled(GestureDescription g) {
                if (gen != touchGen) return;
                segInFlight = false;
                liveStroke = null;
                // Al tocar un campo de texto nuevo, Android reinicia la entrada de los servicios de
                // accesibilidad y puede cancelar el gesto en curso. Si no hubo arrastre se recupera.
                if (retries < 3 && (leftDown || !moved)) {
                    retries++;
                    Log.w(TAG, "toque cancelado por el sistema; se repite");
                    if (leftDown) {
                        // se vuelve a apoyar el dedo donde está ahora (o donde se pulsó si no se movió)
                        main.postDelayed(() -> { if (liveStroke == null && leftDown) startLive(moved ? cx : downX, moved ? cy : downY); }, 30);
                    } else {
                        long held = Math.max(40, Math.min(700, SystemClock.uptimeMillis() - downTime));
                        main.postDelayed(() -> quickTap(downX, downY, held), 30);
                    }
                    return;
                }
                Log.w(TAG, "toque cancelado por el sistema");
                leftDown = false;
                cursor.setPressed2(false);
            }
        }, main);
        if (!ok) { segInFlight = false; liveStroke = null; }
    }

    /** Lanza el siguiente trozo del toque (si no hay otro en vuelo). */
    private void pumpTouch() {
        if (segInFlight || liveStroke == null) return;
        float tx = cx, ty = cy;
        boolean moving = Math.abs(tx - segX) >= 1f || Math.abs(ty - segY) >= 1f;
        if (!moving) {
            // Android rechaza continuar con un trazo de un solo punto (y en Android 16 también
            // los de medio píxel): se mueve un píxel, muy por debajo del umbral de arrastre,
            // alternando a un lado y otro del cursor.
            tx = segX + (segX > cx - 0.5f ? -1f : 1f);
            ty = segY;
        }
        Path p = new Path();
        p.moveTo(segX, segY);
        p.lineTo(tx, ty);
        boolean last = liveEnding;
        try {
            liveStroke = liveStroke.continueStroke(p, 0, moving ? SEG_MOVE_MS : (last ? 1 : SEG_HOLD_MS), !last);
        } catch (IllegalStateException | IllegalArgumentException e) {
            Log.w(TAG, "no se pudo continuar el toque: " + e);
            liveStroke = null;
            return;
        }
        segX = tx;
        segY = ty;
        dispatchSegment();
    }

    private void dispatch(GestureDescription.StrokeDescription s) {
        dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), null, null);
    }

    // ---------------------------------------------------------------- desplazamiento en tiempo real
    //
    // La rueda y el desplazamiento con dos dedos del touchpad llegan como muchos WM_MOUSEWHEEL
    // pequeños. Un "dedo de desplazamiento" virtual los sigue en tiempo real (trozos encadenados con
    // continueStroke) y se levanta quieto cuando dejan de llegar: así no hay doble inercia, porque
    // Windows ya envía la del touchpad.

    private static final long SCROLL_IDLE_MS = 120;
    private GestureDescription.StrokeDescription scrStroke;
    private boolean scrInFlight;
    private float scrX, scrY, pendX, pendY;
    private float logV, logH;
    private long lastWheel;
    private int scrGen;

    /** dy/dx en unidades de rueda de Windows (120 = una muesca). Positivo = arriba / derecha. */
    private void wheel(float dy, float dx) {
        if (leftDown) return;
        float unit = 40 * density / 120f;   // una muesca = 40 dp
        pendY += dy * unit;                 // rueda arriba: el dedo baja (el contenido sube)
        pendX -= dx * unit;                 // rueda a la derecha: el dedo va a la izquierda
        logV += dy / 120f;
        logH += dx / 120f;
        lastWheel = SystemClock.uptimeMillis();
        if (scrStroke == null && !scrInFlight) startScroll();
        else pumpScroll();
    }

    private void startScroll() {
        float m = 0.3f;
        float x = cx, y = cy;
        // que haya sitio en la dirección del movimiento
        if (pendY > 0 && y > sh * (1 - m)) y = sh * m;
        if (pendY < 0 && y < sh * m) y = sh * (1 - m);
        if (pendX > 0 && x > sw * (1 - m)) x = sw * m;
        if (pendX < 0 && x < sw * m) x = sw * (1 - m);
        scrX = x;
        scrY = y;
        scrGen++;
        Path p = new Path();
        p.moveTo(x, y);
        p.lineTo(x + 1, y);
        scrX = x + 1;
        scrStroke = new GestureDescription.StrokeDescription(p, 0, SEG_MOVE_MS, true);
        dispatchScroll();
        main.postDelayed(this::pumpScroll, SCROLL_IDLE_MS + 10);
    }

    private void dispatchScroll() {
        scrInFlight = true;
        final int gen = scrGen;
        final GestureDescription.StrokeDescription s = scrStroke;
        boolean ok = dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                if (gen != scrGen) return;
                scrInFlight = false;
                if (!s.willContinue()) {
                    scrStroke = null;
                    if (Math.abs(pendX) >= 1 || Math.abs(pendY) >= 1) startScroll(); // quedaba recorrido
                    return;
                }
                pumpScroll();
            }
            @Override public void onCancelled(GestureDescription g) {
                if (gen != scrGen) return;
                scrInFlight = false;
                scrStroke = null;
            }
        }, main);
        if (!ok) { scrInFlight = false; scrStroke = null; }
    }

    private void pumpScroll() {
        if (scrInFlight || scrStroke == null) return;
        long idle = SystemClock.uptimeMillis() - lastWheel;
        float max = 0.12f * Math.min(sw, sh);          // velocidad máxima por trozo de 16 ms
        float stepX = clamp(pendX, -max, max), stepY = clamp(pendY, -max, max);
        float tx = clamp(scrX + stepX, 2, sw - 3), ty = clamp(scrY + stepY, 2, sh - 3);
        boolean blocked = (Math.abs(stepX) >= 1 && Math.abs(tx - scrX) < 1) || (Math.abs(stepY) >= 1 && Math.abs(ty - scrY) < 1);
        pendX -= tx - scrX;
        pendY -= ty - scrY;
        boolean moving = Math.abs(tx - scrX) >= 1 || Math.abs(ty - scrY) >= 1;
        boolean end = blocked || (!moving && idle >= SCROLL_IDLE_MS);
        if (!moving) tx = scrX + (scrX > cx ? -1f : 1f);  // trozo quieto: un píxel
        Path p = new Path();
        p.moveTo(scrX, scrY);
        p.lineTo(tx, ty);
        long dur = moving ? SEG_MOVE_MS : (end ? 80 : 30);  // al final, quieto 80 ms: sin efecto fling
        try {
            scrStroke = scrStroke.continueStroke(p, 0, dur, !end);
        } catch (IllegalStateException | IllegalArgumentException e) {
            scrStroke = null;
            return;
        }
        scrX = tx;
        scrY = ty;
        dispatchScroll();
        if (end) {
            event(String.format(Locale.US, "scroll v=%.2f h=%.2f", logV, logH));
            logV = logH = 0;
            if (!blocked) { pendX = pendY = 0; }
        }
    }

    /** Pellizco: delta > 0 acerca (separa dedos), < 0 aleja. Unidades de rueda. */
    private void zoom(float delta) {
        zoomAcc += delta / 120f;
        if (!zoomPending) {
            zoomPending = true;
            main.postDelayed(this::flushZoom, 70);
        }
    }

    private void flushZoom() {
        zoomPending = false;
        float z = clamp(zoomAcc, -4, 4);
        zoomAcc = 0;
        if (Math.abs(z) < 0.05f) return;
        float base = 40 * density;
        float span = 45 * density * Math.abs(z);
        float r0 = z > 0 ? base : base + span;
        float r1 = z > 0 ? base + span : base;
        float maxR = Math.min(Math.min(cx, sw - 1 - cx), Math.min(cy, sh - 1 - cy));
        float fx = cx, fy = cy;
        if (maxR < Math.max(r0, r1)) { fx = sw / 2f; fy = sh / 2f; }
        Path a = new Path();
        a.moveTo(fx - r0, fy);
        a.lineTo(fx - r1, fy);
        Path b = new Path();
        b.moveTo(fx + r0, fy);
        b.lineTo(fx + r1, fy);
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(a, 0, 250))
                .addStroke(new GestureDescription.StrokeDescription(b, 0, 250))
                .build(), null, null);
        event("zoom " + z);
    }

    // ---------------------------------------------------------------- teclado (KeyTranslator.Sink)

    private boolean imeAvailable() {
        return Build.VERSION.SDK_INT >= 33 && imeConnection() != null;
    }

    @TargetApi(33)
    private InputMethod.AccessibilityInputConnection imeConnection() {
        InputMethod im = getInputMethod();
        if (im == null || !im.getCurrentInputStarted()) return null;
        return im.getCurrentInputConnection();
    }

    @Override
    public void text(String text) {
        if (text.isEmpty()) return;
        if (Build.VERSION.SDK_INT >= 33) {
            InputMethod.AccessibilityInputConnection ic = imeConnection();
            if (ic != null) {
                ic.commitText(text, 1, null);
                event("texto: " + text);
                return;
            }
        }
        fallbackEdit(text, 0);
        event("texto(nodo): " + text);
    }

    @Override
    public void system(int vk) {
        switch (vk) {
            case 0x1B: performGlobalAction(GLOBAL_ACTION_BACK); event("Esc → Atrás"); return;
            case 0x5B: performGlobalAction(GLOBAL_ACTION_HOME); event("Win → Inicio"); return;
            default: break;
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        switch (vk) {
            case 0xAD: am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI); break;
            case 0xAE: am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); break;
            case 0xAF: am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); break;
            case 0xB0: media(am, KeyEvent.KEYCODE_MEDIA_NEXT); break;
            case 0xB1: media(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS); break;
            case 0xB2: media(am, KeyEvent.KEYCODE_MEDIA_STOP); break;
            case 0xB3: media(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); break;
            default: break;
        }
    }

    /** Alt+Tab: abre Recientes para elegir la app con el mouse (no hay forma estándar de saltar a la anterior). */
    private void switchToPreviousApp() {
        performGlobalAction(GLOBAL_ACTION_RECENTS);
        event("Alt+Tab → Recientes");
    }

    private static void media(AudioManager am, int code) {
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    private static int meta(String mods) {
        int m = 0;
        if (mods.contains("s")) m |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        if (mods.contains("c")) m |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        if (mods.contains("a")) m |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        return m;
    }

    private static int[] modifierKeys(String mods) {
        java.util.ArrayList<Integer> l = new java.util.ArrayList<>();
        if (mods.contains("c")) l.add(KeyEvent.KEYCODE_CTRL_LEFT);
        if (mods.contains("a")) l.add(KeyEvent.KEYCODE_ALT_LEFT);
        if (mods.contains("s")) l.add(KeyEvent.KEYCODE_SHIFT_LEFT);
        int[] r = new int[l.size()];
        for (int i = 0; i < r.length; i++) r[i] = l.get(i);
        return r;
    }

    private static int metaFor(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_CTRL_LEFT: return KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
            case KeyEvent.KEYCODE_ALT_LEFT: return KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
            default: return 0;
        }
    }

    @Override
    public void key(int code, String mods) {
        String name = KeyEvent.keyCodeToString(code).replace("KEYCODE_", "");
        // atajos de sistema (como en Share Mouse Jesus)
        if (code == KeyEvent.KEYCODE_TAB && mods.contains("a") && !mods.contains("w")) { switchToPreviousApp(); return; }
        if (mods.contains("w")) {
            // atajos de Windows con la tecla Win
            switch (code) {
                case KeyEvent.KEYCODE_TAB: performGlobalAction(GLOBAL_ACTION_RECENTS); event("Win+Tab → Recientes"); break;
                case KeyEvent.KEYCODE_D: performGlobalAction(GLOBAL_ACTION_HOME); event("Win+D → Inicio"); break;
                case KeyEvent.KEYCODE_N: performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); event("Win+N → Notificaciones"); break;
                case KeyEvent.KEYCODE_A: performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS); event("Win+A → Ajustes rápidos"); break;
                case KeyEvent.KEYCODE_S:
                    if (mods.contains("s") && Build.VERSION.SDK_INT >= 28) { performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT); event("Win+Shift+S → Captura"); }
                    break;
                default: break;   // el resto de Win+tecla no escribe nada
            }
            return;
        }
        if (mods.isEmpty()) {
            if (code == KeyEvent.KEYCODE_F1) { performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); event("F1 → Notificaciones"); return; }
            if (code == KeyEvent.KEYCODE_F2) { performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS); event("F2 → Ajustes rápidos"); return; }
            if (code == KeyEvent.KEYCODE_SYSRQ && Build.VERSION.SDK_INT >= 28) { performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT); event("ImprPant → Captura"); return; }
        }
        boolean ctrl = mods.contains("c");
        if (Build.VERSION.SDK_INT >= 33) {
            InputMethod.AccessibilityInputConnection ic = imeConnection();
            if (ic != null) {
                if (ctrl && !mods.contains("a")) {
                    int menu = -1;
                    switch (code) {
                        case KeyEvent.KEYCODE_C: menu = android.R.id.copy; break;
                        case KeyEvent.KEYCODE_X: menu = android.R.id.cut; break;
                        case KeyEvent.KEYCODE_V: menu = android.R.id.paste; break;
                        case KeyEvent.KEYCODE_A: menu = android.R.id.selectAll; break;
                        default: break;
                    }
                    if (menu != -1) {
                        String selected = (menu == android.R.id.copy || menu == android.R.id.cut) ? selectedText(ic) : null;
                        ic.performContextMenuAction(menu);
                        if (selected != null && !selected.isEmpty()) sendClipToPc(selected);
                        event("atajo Ctrl+" + name);
                        return;
                    }
                }
                if (code == KeyEvent.KEYCODE_ENTER && mods.isEmpty()) {
                    EditorInfo ei = getInputMethod().getCurrentInputEditorInfo();
                    int action = ei != null ? (ei.imeOptions & EditorInfo.IME_MASK_ACTION) : 0;
                    boolean multi = ei != null && (ei.inputType & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
                    boolean noEnter = ei != null && (ei.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
                    if (!multi && !noEnter && action != EditorInfo.IME_ACTION_NONE
                            && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                        ic.performEditorAction(action);
                        event("Enter → acción " + action);
                        return;
                    }
                }
                long t = SystemClock.uptimeMillis();
                int m = meta(mods);
                int flags = KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE;
                // Los campos de texto de Android sólo seleccionan con Shift+flechas si reciben
                // también la pulsación de la tecla modificadora, así que se envía alrededor.
                int[] modKeys = modifierKeys(mods);
                int acc = 0;
                for (int mk : modKeys) {
                    acc |= metaFor(mk);
                    ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, mk, 0, acc,
                            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
                }
                ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, m,
                        KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
                ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, m,
                        KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
                for (int i = modKeys.length - 1; i >= 0; i--) {
                    acc &= ~metaFor(modKeys[i]);
                    ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, modKeys[i], 0, acc,
                            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
                }
                event("tecla " + name + (mods.isEmpty() ? "" : " +" + mods));
                return;
            }
        }
        // sin conexión de teclado: lo mínimo mediante el nodo enfocado
        if (code == KeyEvent.KEYCODE_DEL) fallbackEdit("", 1);
        else if (code == KeyEvent.KEYCODE_ENTER && Build.VERSION.SDK_INT >= 30) {
            AccessibilityNodeInfo n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (n != null) n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        }
        event("tecla(nodo) " + name);
    }

    /** Inserta texto o borra 'deleteBefore' caracteres en el campo enfocado (respaldo). */
    private void fallbackEdit(String insert, int deleteBefore) {
        AccessibilityNodeInfo n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (n == null || !n.isEditable()) return;
        CharSequence cur = n.getText();
        String s = cur == null ? "" : cur.toString();
        if (n.isShowingHintText()) s = "";
        int a = n.getTextSelectionStart(), b = n.getTextSelectionEnd();
        if (a < 0 || a > s.length()) a = s.length();
        if (b < 0 || b > s.length()) b = a;
        int start = Math.min(a, b), end = Math.max(a, b);
        if (start == end && deleteBefore > 0) start = Math.max(0, start - deleteBefore);
        String ns = s.substring(0, start) + insert + s.substring(end);
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, ns);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        int pos = start + insert.length();
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, pos);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, pos);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    // ---------------------------------------------------------------- portapapeles

    private String lastSelection;

    /**
     * Android no deja leer el portapapeles en segundo plano, así que para las copias hechas con el
     * menú del propio tablet se recuerda el último texto seleccionado y se envía al pulsar Copiar/Cortar.
     */
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            int a = Math.min(event.getFromIndex(), event.getToIndex());
            int b = Math.max(event.getFromIndex(), event.getToIndex());
            CharSequence full = event.getText().isEmpty() ? null : event.getText().get(0);
            AccessibilityNodeInfo src = event.getSource();
            if (src != null && src.getText() != null) full = src.getText();
            if (full != null && a >= 0 && b <= full.length() && a < b) lastSelection = full.subSequence(a, b).toString();
        } else if (type == AccessibilityEvent.TYPE_VIEW_CLICKED && lastSelection != null) {
            StringBuilder label = new StringBuilder();
            for (CharSequence t : event.getText()) label.append(t).append(' ');
            if (event.getContentDescription() != null) label.append(event.getContentDescription());
            AccessibilityNodeInfo src = event.getSource();
            if (src != null && src.getViewIdResourceName() != null) label.append(' ').append(src.getViewIdResourceName());
            String l = label.toString().toLowerCase(Locale.ROOT);
            if (l.matches("(?s).*\\b(copiar|copy|cortar|cut)\\b.*") || l.contains("id/copy") || l.contains("id/cut")) {
                sendClipToPc(lastSelection);
            }
        }
    }

    private void setClipFromPc(String text) {
        if (text.equals(lastClip)) return;
        lastClip = text;
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("PC", text));
            event("portapapeles desde el PC (" + text.length() + " caracteres)");
        } catch (Exception e) {
            Log.w(TAG, "no se pudo escribir el portapapeles: " + e);
        }
    }

    /** También la usa MainActivity (botón de prueba). */
    void sendClipToPc(String text) {
        if (text == null || text.equals(lastClip) || text.length() > MAX_CLIP_CHARS) return;
        lastClip = text;
        final MwbClient c = client;
        if (c == null) return;
        new Thread(() -> {
            boolean ok = c.sendClipboardText(text);
            event("portapapeles hacia el PC (" + text.length() + " caracteres)" + (ok ? "" : " — sin conexión"));
        }, "mwb-clip").start();
    }

    /** Cambió el portapapeles del tablet. Android puede no dejar leerlo en segundo plano. */
    private void onLocalClipChanged() {
        main.postDelayed(() -> {
            try {
                ClipData c = clipboard.getPrimaryClip();
                if (c == null || c.getItemCount() == 0) return;
                CharSequence t = c.getItemAt(0).coerceToText(this);
                if (t != null) sendClipToPc(t.toString());
            } catch (Exception e) {
                Log.w(TAG, "no se pudo leer el portapapeles: " + e);
            }
        }, 50);
    }

    @TargetApi(33)
    private String selectedText(InputMethod.AccessibilityInputConnection ic) {
        try {
            SurroundingText st = ic.getSurroundingText(MAX_CLIP_CHARS, MAX_CLIP_CHARS, 0);
            if (st != null) {
                CharSequence t = st.getText();
                int a = Math.min(st.getSelectionStart(), st.getSelectionEnd());
                int b = Math.max(st.getSelectionStart(), st.getSelectionEnd());
                if (t != null && a >= 0 && b <= t.length() && a < b) return t.subSequence(a, b).toString();
            }
        } catch (Exception e) {
            Log.w(TAG, "sin texto seleccionado: " + e);
        }
        AccessibilityNodeInfo n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (n != null && n.getText() != null) {
            String t = n.getText().toString();
            int a = Math.min(n.getTextSelectionStart(), n.getTextSelectionEnd());
            int b = Math.max(n.getTextSelectionStart(), n.getTextSelectionEnd());
            if (a >= 0 && b <= t.length() && a < b) return t.substring(a, b);
        }
        return null;
    }

    // ---------------------------------------------------------------- utilidades

    String screenInfo() {
        return sw + "x" + sh + (active ? " · controlado por el PC" : "") + (imeAvailable() ? "" : "");
    }

    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
}
