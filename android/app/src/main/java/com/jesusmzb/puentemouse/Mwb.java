package com.jesusmzb.puentemouse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Protocolo de Mouse Without Borders (PowerToys 0.102), sacado del código abierto de
 * src/modules/MouseWithoutBorders: Core/Encryption.cs, Core/DATA.cs, Class/SocketStuff.cs.
 *
 * - TCP al puerto base+1 (15101 por defecto) del otro equipo.
 * - Cada sentido de la conexión empieza con 16 bytes de sal + 16 de IV en claro; la clave AES-256
 *   sale de PBKDF2-HMAC-SHA512(clave de seguridad, sal, 100000 iteraciones). AES-CBC sin relleno
 *   (los paquetes ya son múltiplos de 16) y un primer bloque aleatorio que se descarta.
 * - Paquetes de 32 bytes (o 64 los "grandes"), little-endian; byte 1 = suma de control de los bytes
 *   2..31, bytes 2-3 = parte alta del "número mágico" que se calcula de la clave.
 */
final class Mwb {
    private Mwb() { }

    // ---------------------------------------------------------------- tipos de paquete (PackageType.cs)
    static final int HI = 2, HELLO = 3, BYEBYE = 4;
    static final int HEARTBEAT = 20, AWAKE = 21, HIDE_MOUSE = 50, HEARTBEAT_EX = 51, HEARTBEAT_EX_L2 = 52, HEARTBEAT_EX_L3 = 53;
    static final int CLIPBOARD = 69, CLIPBOARD_DRAGDROP = 70, CLIPBOARD_DRAGDROP_END = 71, EXPLORER_DRAGDROP = 72;
    static final int CLIPBOARD_CAPTURE = 73, CAPTURE_SCREEN = 74, CLIPBOARD_DRAGDROP_OP = 75, CLIPBOARD_DATA_END = 76;
    static final int MACHINE_SWITCHED = 77, CLIPBOARD_ASK = 78, CLIPBOARD_PUSH = 79;
    static final int NEXT_MACHINE = 121, KEYBOARD = 122, MOUSE = 123, CLIPBOARD_TEXT = 124, CLIPBOARD_IMAGE = 125;
    static final int HANDSHAKE = 126, HANDSHAKE_ACK = 127, MATRIX = 128, MATRIX_SWAP = 2, MATRIX_TWO_ROW = 4;
    static final int ERROR = 0xFE, INVALID = 0xFF;

    static final int ID_ALL = 255;
    static final int SMALL = 32, BIG = 64;
    static final int DEFAULT_BASE_PORT = 15100;

    // mensajes de ratón (WM_*) y teclado (LLKHF_*)
    static final int WM_MOUSEMOVE = 0x200, WM_LBUTTONDOWN = 0x201, WM_LBUTTONUP = 0x202;
    static final int WM_RBUTTONDOWN = 0x204, WM_RBUTTONUP = 0x205, WM_MBUTTONDOWN = 0x207, WM_MBUTTONUP = 0x208;
    static final int WM_MOUSEWHEEL = 0x20A, WM_XBUTTONDOWN = 0x20B, WM_XBUTTONUP = 0x20C, WM_MOUSEHWHEEL = 0x20E;
    static final int LLKHF_EXTENDED = 0x01, LLKHF_UP = 0x80;
    static final int MOVE_MOUSE_RELATIVE = 100000;

    static boolean isBig(int type) {
        switch (type) {
            case HELLO: case AWAKE: case HEARTBEAT: case HEARTBEAT_EX: case HANDSHAKE: case HANDSHAKE_ACK:
            case CLIPBOARD_PUSH: case CLIPBOARD: case CLIPBOARD_ASK: case CLIPBOARD_IMAGE: case CLIPBOARD_TEXT:
            case CLIPBOARD_DATA_END:
                return true;
            default:
                return (type & MATRIX) == MATRIX;
        }
    }

    // ---------------------------------------------------------------- paquete (DATA.cs)

    static final class Packet {
        final byte[] b = new byte[BIG];

        Packet() { }

        Packet(int type, int des) { type(type); des(des); }

        int getInt(int off) {
            return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8 | (b[off + 2] & 0xFF) << 16 | (b[off + 3] & 0xFF) << 24;
        }

        void putInt(int off, int v) {
            b[off] = (byte) v; b[off + 1] = (byte) (v >> 8); b[off + 2] = (byte) (v >> 16); b[off + 3] = (byte) (v >> 24);
        }

        int type() { return b[0] & 0xFF; }
        void type(int t) { putInt(0, t); }
        int id() { return getInt(4); }
        void id(int v) { putInt(4, v); }
        int src() { return getInt(8); }
        void src(int v) { putInt(8, v); }
        int des() { return getInt(12); }
        void des(int v) { putInt(12, v); }
        // MOUSEDATA en 16
        int x() { return getInt(16); }
        int y() { return getInt(20); }
        int wheel() { return getInt(24); }
        int mouseFlags() { return getInt(28); }
        void x(int v) { putInt(16, v); }
        void y(int v) { putInt(20, v); }
        void wheel(int v) { putInt(24, v); }
        // KEYBDDATA en 24
        int vk() { return getInt(24); }
        int keyFlags() { return getInt(28); }
        // Machine1..4 en 16
        int machine(int i) { return getInt(16 + 4 * i); }
        void machine(int i, int v) { putInt(16 + 4 * i, v); }

        String name() {
            return new String(b, 32, 32, StandardCharsets.US_ASCII).trim();
        }

        void name(String n) {
            String s = (n + "                                ").substring(0, 32);
            for (int i = 0; i < 32; i++) {
                char c = s.charAt(i);
                b[32 + i] = (byte) (c < 128 ? c : '?');
            }
        }

        int size() { return isBig(type()) ? BIG : SMALL; }
    }

    // ---------------------------------------------------------------- número mágico y suma de control

    /** Encryption.Get24BitHash: SHA-512 de los 32 primeros caracteres y 50000 vueltas más. */
    static int magicNumber(String key) throws GeneralSecurityException {
        if (key == null || key.isEmpty()) return 0;
        byte[] bytes = new byte[SMALL];
        for (int i = 0; i < SMALL && i < key.length(); i++) bytes[i] = (byte) key.charAt(i);
        MessageDigest sha = MessageDigest.getInstance("SHA-512");
        byte[] h = sha.digest(bytes);
        for (int i = 0; i < 50000; i++) h = sha.digest(h);
        return ((h[0] & 0xFF) << 23) + ((h[1] & 0xFF) << 16) + ((h[63] & 0xFF) << 8) + (h[2] & 0xFF);
    }

    static void seal(byte[] p, int magic) {
        p[3] = (byte) ((magic >> 24) & 0xFF);
        p[2] = (byte) ((magic >> 16) & 0xFF);
        p[1] = 0;
        int sum = 0;
        for (int i = 2; i < SMALL; i++) sum += p[i] & 0xFF;
        p[1] = (byte) sum;
    }

    /** Comprueba número mágico y suma de control; deja a cero los bytes 1..3 como hace el PC. */
    static boolean check(byte[] p, int magic) {
        int m = ((p[3] & 0xFF) << 24) + ((p[2] & 0xFF) << 16);
        boolean ok = m == (magic & 0xFFFF0000);
        int sum = 0;
        for (int i = 2; i < SMALL; i++) sum += p[i] & 0xFF;
        if ((byte) sum != p[1]) ok = false;
        p[1] = p[2] = p[3] = 0;
        return ok;
    }

    // ---------------------------------------------------------------- cifrado

    static final int SALT = 16, BLOCK = 16, ITERATIONS = 100000, KEY_LEN = 32;

    /** Rfc2898DeriveBytes.Pbkdf2(clave, sal, 100000, SHA512, 32). La clave se codifica en UTF-8. */
    static byte[] deriveKey(String key, byte[] salt) throws GeneralSecurityException {
        boolean ascii = true;
        for (int i = 0; i < key.length(); i++) if (key.charAt(i) > 127) { ascii = false; break; }
        if (ascii) {
            try {
                SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512");
                return f.generateSecret(new PBEKeySpec(key.toCharArray(), salt, ITERATIONS, KEY_LEN * 8)).getEncoded();
            } catch (GeneralSecurityException e) {
                // se hace a mano abajo
            }
        }
        return pbkdf2Manual(key.getBytes(StandardCharsets.UTF_8), salt);
    }

    static byte[] pbkdf2Manual(byte[] pwd, byte[] salt) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(pwd.length == 0 ? new byte[1] : pwd, "HmacSHA512"));
        mac.update(salt);
        mac.update(new byte[] {0, 0, 0, 1});
        byte[] u = mac.doFinal();
        byte[] t = u.clone();
        for (int i = 1; i < ITERATIONS; i++) {
            u = mac.doFinal(u);
            for (int j = 0; j < t.length; j++) t[j] ^= u[j];
        }
        byte[] out = new byte[KEY_LEN];
        System.arraycopy(t, 0, out, 0, KEY_LEN);
        return out;
    }

    /** AES-256-CBC hacia el socket, bloque a bloque (equivale a CryptoStream con PaddingMode.Zeros). */
    static final class CbcWriter {
        private final OutputStream os;
        private final Cipher aes;
        private final byte[] prev;

        CbcWriter(OutputStream os, byte[] key, byte[] iv) throws GeneralSecurityException {
            this.os = os;
            aes = Cipher.getInstance("AES/ECB/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            prev = iv.clone();
        }

        synchronized void write(byte[] data, int len) throws IOException {
            if (len % BLOCK != 0) throw new IllegalArgumentException("longitud " + len);
            byte[] out = new byte[len];
            byte[] blk = new byte[BLOCK];
            try {
                for (int off = 0; off < len; off += BLOCK) {
                    for (int i = 0; i < BLOCK; i++) blk[i] = (byte) (data[off + i] ^ prev[i]);
                    aes.doFinal(blk, 0, BLOCK, out, off);
                    System.arraycopy(out, off, prev, 0, BLOCK);
                }
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
            os.write(out);
            os.flush();
        }
    }

    static final class CbcReader {
        private final InputStream is;
        private final Cipher aes;
        private final byte[] prev;

        CbcReader(InputStream is, byte[] key, byte[] iv) throws GeneralSecurityException {
            this.is = is;
            aes = Cipher.getInstance("AES/ECB/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            prev = iv.clone();
        }

        /** Lee y descifra 'len' bytes (múltiplo de 16) en dst[off..]. */
        void read(byte[] dst, int off, int len) throws IOException {
            byte[] enc = new byte[len];
            readFully(is, enc, 0, len);
            byte[] blk = new byte[BLOCK];
            try {
                for (int o = 0; o < len; o += BLOCK) {
                    aes.doFinal(enc, o, BLOCK, blk, 0);
                    for (int i = 0; i < BLOCK; i++) dst[off + o + i] = (byte) (blk[i] ^ prev[i]);
                    System.arraycopy(enc, o, prev, 0, BLOCK);
                }
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
        }
    }

    static void readFully(InputStream is, byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int n = is.read(b, off, len);
            if (n < 0) throw new IOException("conexión cerrada por el PC");
            off += n;
            len -= n;
        }
    }

    // ---------------------------------------------------------------- portapapeles de texto (Clipboard.cs)

    static final String TEXT_TYPE_SEP = "{4CFF57F7-BEDD-43d5-AE8F-27A61E886F2F}";
    static final int CLIP_DATA_START = BIG - 48, CLIP_DATA_SIZE = 48;
    static final int MAX_CLIP_BYTES = 1024 * 1024;

    /** "TXT"+texto+separador en UTF-16LE, comprimido con Deflate sin cabecera (DeflateStream de .NET). */
    static byte[] encodeClipText(String text) {
        byte[] raw = ("TXT" + text + TEXT_TYPE_SEP).getBytes(StandardCharsets.UTF_16LE);
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length / 2 + 64);
        byte[] buf = new byte[8192];
        while (!d.finished()) {
            int n = d.deflate(buf);
            bos.write(buf, 0, n);
        }
        d.end();
        return bos.toByteArray();
    }

    /** Devuelve el texto plano (parte "TXT") o null. */
    static String decodeClipText(byte[] data, int len) {
        Inflater inf = new Inflater(true);
        inf.setInput(data, 0, len);
        ByteArrayOutputStream bos = new ByteArrayOutputStream(len * 4);
        byte[] buf = new byte[16384];
        try {
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                }
                bos.write(buf, 0, n);
                if (bos.size() > 64 * 1024 * 1024) break;
            }
        } catch (DataFormatException e) {
            if (bos.size() == 0) return null;
        } finally {
            inf.end();
        }
        byte[] out = bos.toByteArray();
        String all = new String(out, 0, out.length & ~1, StandardCharsets.UTF_16LE);
        String fallback = null;
        for (String part : all.split(java.util.regex.Pattern.quote(TEXT_TYPE_SEP))) {
            String p = part.replace("\u0000", "");
            if (p.isEmpty()) continue;
            if (p.regionMatches(true, 0, "TXT", 0, 3)) return p.substring(3);
            if (!p.regionMatches(true, 0, "RTF", 0, 3) && !p.regionMatches(true, 0, "HTM", 0, 3) && fallback == null) fallback = p;
        }
        return fallback;
    }
}
