package com.jesusmzb.puentemouse;

import android.util.SparseArray;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Control inverso: convierte el teclado del tablet (físico o en pantalla) en pulsaciones de Windows
 * (códigos VK) para el PC. El PC traduce cada VK con SU distribución de teclado, así que cada carácter
 * se busca al revés en la tabla de la distribución del PC (Keymaps): «ñ» en Latinoamérica es VK_OEM_3,
 * «@» es AltGr+Q, «á» es la tecla muerta ´ y luego A…
 */
final class KeyForwarder {
    private static final int VK_SHIFT = 0xA0, VK_LCTRL = 0xA2, VK_RCTRL = 0xA3, VK_LALT = 0xA4, VK_RALT = 0xA5;
    private static final int VK_LWIN = 0x5B, VK_RWIN = 0x5C;

    private final MwbClient client;
    private final Map<Integer, int[]> charToKey = new HashMap<>();    // carácter → {vk, estado}
    private final Map<Integer, int[]> composed = new HashMap<>();     // carácter compuesto → {muerta, base}
    private final SparseArray<Boolean> forwardedDown = new SparseArray<>();
    private int pendingAccent;

    // Repetición al mantener una tecla (como Windows: 500 ms y luego ~30 por segundo). Android no
    // repite las teclas físicas que intercepta el servicio de accesibilidad, así que se hace aquí.
    private final android.os.Handler repeatHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private int repeatCode = -1;
    private Runnable repeatTask;

    private void startRepeat(int code, Runnable press) {
        stopRepeat();
        repeatCode = code;
        repeatTask = new Runnable() {
            @Override public void run() {
                if (repeatCode != code) return;
                press.run();
                repeatHandler.postDelayed(this, 33);
            }
        };
        repeatHandler.postDelayed(repeatTask, 500);
    }

    private void stopRepeat(int code) { if (code == repeatCode) stopRepeat(); }

    private void stopRepeat() {
        if (repeatTask != null) repeatHandler.removeCallbacks(repeatTask);
        repeatTask = null;
        repeatCode = -1;
    }

    KeyForwarder(MwbClient client, String pcLayout) {
        this.client = client;
        int[] t, d;
        switch (pcLayout == null ? "LATAM" : pcLayout) {
            case "SPAIN": t = Keymaps.SPAIN; d = Keymaps.SPAIN_DEAD; break;
            case "US": t = Keymaps.US; d = Keymaps.US_DEAD; break;
            default: t = Keymaps.LATAM; d = Keymaps.LATAM_DEAD; break;
        }
        // se prefiere la combinación más simple: sin modificadores, luego Shift, luego AltGr
        for (int st = 0; st < 4; st++) {
            for (int i = 0; i + 3 < t.length; i += 4) {
                if (t[i + 1] != st) continue;
                int c = t[i + 2];
                if (!charToKey.containsKey(c)) charToKey.put(c, new int[] {t[i], st, t[i + 3]});
            }
        }
        for (int i = 0; i + 2 < d.length; i += 3) {
            if (d[i + 1] == ' ') continue;
            composed.putIfAbsent(d[i + 2], new int[] {d[i], d[i + 1]});
        }
    }

    // ---------------------------------------------------------------- texto

    /** Escribe texto en el PC (teclado en pantalla, o caracteres del teclado físico). */
    void typeText(CharSequence text) {
        for (int i = 0; i < text.length(); ) {
            int c = Character.codePointAt(text, i);
            i += Character.charCount(c);
            typeChar(c);
        }
    }

    /** @return false si el carácter no existe en la distribución del PC. */
    boolean typeChar(int c) {
        if (c == '\n') { tap(0x0D, false); return true; }
        if (c == '\t') { tap(0x09, false); return true; }
        int[] k = charToKey.get(c);
        if (k != null && k[2] == 0) { stroke(k[0], k[1]); return true; }
        if (k != null && k[2] == 1) {           // la tecla muerta sola: muerta + espacio
            stroke(k[0], k[1]);
            tap(0x20, false);
            return true;
        }
        int[] comp = composed.get(c);
        if (comp != null) {
            int[] dead = charToKey.get(comp[0]), base = charToKey.get(comp[1]);
            if (dead != null && base != null) {
                stroke(dead[0], dead[1]);
                stroke(base[0], base[1]);
                return true;
            }
        }
        return false;
    }

    /** Pulsa vk con Shift (estado 1) y/o AltGr (estado 2). */
    private void stroke(int vk, int state) {
        boolean shift = (state & 1) != 0, altGr = (state & 2) != 0;
        if (altGr) { client.sendKey(VK_LCTRL, false, false); client.sendKey(VK_RALT, false, true); }
        if (shift) client.sendKey(VK_SHIFT, false, false);
        tap(vk, false);
        if (shift) client.sendKey(VK_SHIFT, true, false);
        if (altGr) { client.sendKey(VK_RALT, true, true); client.sendKey(VK_LCTRL, true, false); }
    }

    void tap(int vk, boolean ext) {
        client.sendKey(vk, false, ext);
        client.sendKey(vk, true, ext);
    }

    // ---------------------------------------------------------------- teclado físico

    /**
     * Tecla física del tablet. Ctrl, Alt izquierda y Win pasan tal cual (para atajos: Ctrl+C, Alt+Tab…);
     * Shift y AltGr no, porque los caracteres se envían ya con sus modificadores según el PC.
     * @return true si la tecla se envió al PC.
     */
    boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (BuildConfig.DEBUG) android.util.Log.i("MwbKeys", "onKey " + KeyEvent.keyCodeToString(code) + " down=" + down + " rep=" + e.getRepeatCount() + " client=" + client.isConnected());
        if (down && e.getRepeatCount() > 0) return true;   // la repetición la hacemos nosotros
        if (e.getAction() == KeyEvent.ACTION_MULTIPLE) {
            if (e.getCharacters() != null) typeText(e.getCharacters());
            return true;
        }
        int mod = modifierVk(code);
        if (mod != 0) {
            if (mod == VK_SHIFT || mod == -1) return true;     // Shift / AltGr: sólo para calcular caracteres
            client.sendKey(mod, !down, mod == VK_RCTRL || mod == VK_RWIN || mod == VK_LWIN);
            return true;
        }
        boolean shortcut = e.isCtrlPressed() || e.isMetaPressed() || (e.isAltPressed() && (e.getMetaState() & KeyEvent.META_ALT_RIGHT_ON) == 0);
        int special = specialVk(code);
        if (special != 0) {
            boolean ext = isExtended(code);
            boolean withShift = e.isShiftPressed();
            if (down) {
                if (withShift) client.sendKey(VK_SHIFT, false, false);
                Runnable press = () -> client.sendKey(special, false, ext);
                press.run();
                if (special != 0x14 && special != 0x90 && special != 0x91) startRepeat(code, press); // no repetir los Bloq
            } else {
                stopRepeat(code);
                client.sendKey(special, true, ext);
                if (withShift) client.sendKey(VK_SHIFT, true, false);
            }
            return true;
        }
        if (shortcut) {
            int vk = letterOrDigitVk(code);
            if (vk != 0) {
                boolean withShift = e.isShiftPressed();
                if (down) {
                    if (withShift) client.sendKey(VK_SHIFT, false, false);
                    Runnable press = () -> client.sendKey(vk, false, false);
                    press.run();
                    startRepeat(code, press);
                } else {
                    stopRepeat(code);
                    client.sendKey(vk, true, false);
                    if (withShift) client.sendKey(VK_SHIFT, true, false);
                }
                return true;
            }
        }
        if (!down) { stopRepeat(code); return true; }
        int uc = e.getUnicodeChar(e.getMetaState());
        if (uc == 0) return false;
        if ((uc & KeyCharacterMap.COMBINING_ACCENT) != 0) {   // tecla muerta del teclado del tablet
            pendingAccent = uc & KeyCharacterMap.COMBINING_ACCENT_MASK;
            return true;
        }
        if (pendingAccent != 0) {
            int c = KeyEvent.getDeadChar(pendingAccent, uc);
            pendingAccent = 0;
            if (c != 0) uc = c;
        }
        final int ch = uc;
        typeChar(ch);
        startRepeat(code, () -> typeChar(ch));
        return true;
    }

    /** Suelta los modificadores que pudieran quedar pulsados en el PC. */
    void releaseAll() {
        stopRepeat();
        for (int vk : new int[] {VK_LCTRL, VK_RCTRL, VK_LALT, VK_RALT, VK_SHIFT, 0xA1, VK_LWIN, VK_RWIN})
            client.sendKey(vk, true, vk == VK_RCTRL || vk == VK_RALT || vk == VK_LWIN || vk == VK_RWIN);
        pendingAccent = 0;
    }

    /** VK del modificador; VK_SHIFT para Shift; -1 para AltGr (Alt derecha); 0 si no es modificador. */
    private static int modifierVk(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_SHIFT_LEFT: case KeyEvent.KEYCODE_SHIFT_RIGHT: return VK_SHIFT;
            case KeyEvent.KEYCODE_CTRL_LEFT: return VK_LCTRL;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return VK_RCTRL;
            case KeyEvent.KEYCODE_ALT_LEFT: return VK_LALT;
            case KeyEvent.KEYCODE_ALT_RIGHT: return -1;
            case KeyEvent.KEYCODE_META_LEFT: return VK_LWIN;
            case KeyEvent.KEYCODE_META_RIGHT: return VK_RWIN;
            default: return 0;
        }
    }

    private static int letterOrDigitVk(int code) {
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) return 0x41 + (code - KeyEvent.KEYCODE_A);
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) return 0x30 + (code - KeyEvent.KEYCODE_0);
        if (code == KeyEvent.KEYCODE_SPACE) return 0x20;
        return 0;
    }

    static int specialVk(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: return 0x0D;
            case KeyEvent.KEYCODE_DEL: return 0x08;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0x2E;
            case KeyEvent.KEYCODE_TAB: return 0x09;
            case KeyEvent.KEYCODE_ESCAPE: return 0x1B;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x25;
            case KeyEvent.KEYCODE_DPAD_UP: return 0x26;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x27;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x28;
            case KeyEvent.KEYCODE_MOVE_HOME: return 0x24;
            case KeyEvent.KEYCODE_MOVE_END: return 0x23;
            case KeyEvent.KEYCODE_PAGE_UP: return 0x21;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 0x22;
            case KeyEvent.KEYCODE_INSERT: return 0x2D;
            case KeyEvent.KEYCODE_CAPS_LOCK: return 0x14;
            case KeyEvent.KEYCODE_SYSRQ: return 0x2C;
            case KeyEvent.KEYCODE_MENU: return 0x5D;
            case KeyEvent.KEYCODE_BREAK: return 0x13;
            case KeyEvent.KEYCODE_NUM_LOCK: return 0x90;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return 0x91;
            case KeyEvent.KEYCODE_VOLUME_MUTE: return 0xAD;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return 0xB3;
            case KeyEvent.KEYCODE_MEDIA_NEXT: return 0xB0;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: return 0xB1;
            default:
                if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) return 0x70 + (code - KeyEvent.KEYCODE_F1);
                return 0;
        }
    }

    private static boolean isExtended(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_MOVE_HOME: case KeyEvent.KEYCODE_MOVE_END:
            case KeyEvent.KEYCODE_PAGE_UP: case KeyEvent.KEYCODE_PAGE_DOWN: case KeyEvent.KEYCODE_INSERT:
            case KeyEvent.KEYCODE_FORWARD_DEL: case KeyEvent.KEYCODE_NUMPAD_ENTER: case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SYSRQ:
                return true;
            default:
                return false;
        }
    }
}
