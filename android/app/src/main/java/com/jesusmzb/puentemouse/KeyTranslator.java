package com.jesusmzb.puentemouse;

import android.util.SparseArray;
import android.view.KeyEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * Convierte las pulsaciones que manda Mouse Without Borders (código VK de Windows + LLKHF_UP)
 * en texto o en teclas de Android, según la distribución de teclado del PC.
 * Los caracteres salen de tablas generadas con ToUnicodeEx (Keymaps.java), así funcionan la ñ,
 * AltGr (@, #, [ …) y los acentos de tecla muerta.
 */
final class KeyTranslator {

    interface Sink {
        /** Texto a escribir en el campo con foco. */
        void text(String s);
        /** Tecla de Android con modificadores ("s" shift, "c" ctrl, "a" alt). */
        void key(int keyCode, String mods);
        /** Teclas que no van al campo de texto (volumen, multimedia, Esc sin campo, Win…). */
        void system(int vk);
    }

    static final String[] LAYOUT_NAMES = {"Latinoamericano", "Español (España)", "Inglés (EE. UU.)"};
    static final String[] LAYOUT_IDS = {"LATAM", "SPAIN", "US"};

    private final Sink sink;
    private final SparseArray<int[]> table = new SparseArray<>(); // vk*4+estado -> {char, muerta}
    private final Map<Long, Integer> dead = new HashMap<>();
    private int pendingDead;

    private boolean lShift, rShift, lCtrl, rCtrl, lAlt, rAlt, lWin, rWin, caps;
    private boolean usesAltGr;
    private boolean winOther;

    KeyTranslator(Sink sink, String layout) {
        this.sink = sink;
        setLayout(layout);
    }

    void setLayout(String layout) {
        int[] t, d;
        switch (layout == null ? "LATAM" : layout) {
            case "SPAIN": t = Keymaps.SPAIN; d = Keymaps.SPAIN_DEAD; usesAltGr = true; break;
            case "US": t = Keymaps.US; d = Keymaps.US_DEAD; usesAltGr = false; break;
            default: t = Keymaps.LATAM; d = Keymaps.LATAM_DEAD; usesAltGr = true; break;
        }
        table.clear();
        for (int i = 0; i + 3 < t.length; i += 4) table.put(t[i] * 4 + t[i + 1], new int[] {t[i + 2], t[i + 3]});
        dead.clear();
        for (int i = 0; i + 2 < d.length; i += 3) dead.put(((long) d[i] << 32) | d[i + 1], d[i + 2]);
        pendingDead = 0;
    }

    boolean ctrlDown() { return (lCtrl || rCtrl) && !altGr(); }

    private boolean shift() { return lShift || rShift; }
    private boolean altGr() { return usesAltGr && rAlt; }
    private boolean alt() { return lAlt || (rAlt && !usesAltGr); }
    private boolean win() { return lWin || rWin; }

    /** Suelta todo (al perder el control o la conexión). */
    void reset() {
        lShift = rShift = lCtrl = rCtrl = lAlt = rAlt = lWin = rWin = false;
        pendingDead = 0;
    }

    void onKey(int vk, int flags) {
        boolean up = (flags & Mwb.LLKHF_UP) != 0;
        boolean ext = (flags & Mwb.LLKHF_EXTENDED) != 0;
        switch (vk) {
            case 0x10: lShift = !up; return;          // VK_SHIFT genérico
            case 0xA0: lShift = !up; return;
            case 0xA1: rShift = !up; return;
            case 0x11: if (ext) rCtrl = !up; else lCtrl = !up; return;
            case 0xA2: lCtrl = !up; return;
            case 0xA3: rCtrl = !up; return;
            case 0x12: if (ext) rAlt = !up; else lAlt = !up; return;
            case 0xA4: lAlt = !up; return;
            case 0xA5: rAlt = !up; return;
            case 0x5B: case 0x5C:
                if (!up && !win()) winOther = false;
                if (vk == 0x5B) lWin = !up; else rWin = !up;
                if (up && !win() && !winOther) sink.system(0x5B); // Win sola
                return;
            case 0x14: if (!up) caps = !caps; return;
            default: break;
        }
        if (up) return;
        if (win()) winOther = true;

        // teclas de sistema / multimedia
        if ((vk >= 0xAD && vk <= 0xB3)) { sink.system(vk); return; }

        String mods = (shift() ? "s" : "") + (ctrlDown() ? "c" : "") + (alt() ? "a" : "") + (win() ? "w" : "");
        boolean shortcut = ctrlDown() || alt() || win();

        int special = specialKey(vk, ext);
        if (special != 0) {
            if (pendingDead != 0 && special != KeyEvent.KEYCODE_SHIFT_LEFT) flushDead();
            if (vk == 0x1B && !shortcut) { sink.system(vk); return; }
            sink.key(special, mods);
            return;
        }

        if (shortcut) {
            int code = letterOrDigit(vk);
            if (code != 0) { sink.key(code, mods); return; }
        }

        // teclado numérico
        if (vk >= 0x60 && vk <= 0x6F) {
            String s = numpad(vk);
            if (s != null) { flushDead(); sink.text(s); }
            return;
        }

        int state = (shift() ? 1 : 0) | (altGr() ? 2 : 0);
        int[] e = table.get(vk * 4 + state);
        if (e == null && state >= 2) e = table.get(vk * 4 + (state & 1)); // AltGr sin carácter
        if (e == null) return;
        int c = e[0];
        if (caps && Character.isLetter(c) && (state & 2) == 0) {
            int other = table.get(vk * 4 + (state ^ 1)) != null ? table.get(vk * 4 + (state ^ 1))[0] : c;
            if (Character.isLetter(other)) c = other;
        }
        if (e[1] == 1) { // tecla muerta
            if (pendingDead != 0) { int d = pendingDead; pendingDead = 0; sink.text(new String(Character.toChars(d))); }
            pendingDead = c;
            return;
        }
        if (pendingDead != 0) {
            Integer comp = dead.get(((long) pendingDead << 32) | c);
            int d = pendingDead;
            pendingDead = 0;
            if (comp != null) { sink.text(new String(Character.toChars(comp))); return; }
            sink.text(new String(Character.toChars(d)) + new String(Character.toChars(c)));
            return;
        }
        sink.text(new String(Character.toChars(c)));
    }

    private void flushDead() {
        if (pendingDead != 0) {
            int d = pendingDead;
            pendingDead = 0;
            sink.text(new String(Character.toChars(d)));
        }
    }

    private static int letterOrDigit(int vk) {
        if (vk >= 0x41 && vk <= 0x5A) return KeyEvent.KEYCODE_A + (vk - 0x41);
        if (vk >= 0x30 && vk <= 0x39) return KeyEvent.KEYCODE_0 + (vk - 0x30);
        if (vk == 0x20) return KeyEvent.KEYCODE_SPACE;
        return 0;
    }

    private static String numpad(int vk) {
        if (vk >= 0x60 && vk <= 0x69) return String.valueOf((char) ('0' + vk - 0x60));
        switch (vk) {
            case 0x6A: return "*";
            case 0x6B: return "+";
            case 0x6D: return "-";
            case 0x6E: return ".";
            case 0x6F: return "/";
            default: return null;
        }
    }

    private static int specialKey(int vk, boolean ext) {
        switch (vk) {
            case 0x08: return KeyEvent.KEYCODE_DEL;
            case 0x09: return KeyEvent.KEYCODE_TAB;
            case 0x0D: return KeyEvent.KEYCODE_ENTER;
            case 0x13: return KeyEvent.KEYCODE_BREAK;
            case 0x1B: return KeyEvent.KEYCODE_ESCAPE;
            case 0x21: return KeyEvent.KEYCODE_PAGE_UP;
            case 0x22: return KeyEvent.KEYCODE_PAGE_DOWN;
            case 0x23: return KeyEvent.KEYCODE_MOVE_END;
            case 0x24: return KeyEvent.KEYCODE_MOVE_HOME;
            case 0x25: return KeyEvent.KEYCODE_DPAD_LEFT;
            case 0x26: return KeyEvent.KEYCODE_DPAD_UP;
            case 0x27: return KeyEvent.KEYCODE_DPAD_RIGHT;
            case 0x28: return KeyEvent.KEYCODE_DPAD_DOWN;
            case 0x2C: return KeyEvent.KEYCODE_SYSRQ;
            case 0x2D: return KeyEvent.KEYCODE_INSERT;
            case 0x2E: return KeyEvent.KEYCODE_FORWARD_DEL;
            case 0x5D: return KeyEvent.KEYCODE_MENU;
            case 0x90: return KeyEvent.KEYCODE_NUM_LOCK;
            case 0x91: return KeyEvent.KEYCODE_SCROLL_LOCK;
            default:
                if (vk >= 0x70 && vk <= 0x7B) return KeyEvent.KEYCODE_F1 + (vk - 0x70);
                return 0;
        }
    }
}
