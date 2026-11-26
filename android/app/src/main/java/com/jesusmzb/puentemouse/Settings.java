package com.jesusmzb.puentemouse;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Ajustes guardados. La clave de seguridad se guarda cifrada con el almacén de claves de Android. */
final class Settings {
    private Settings() { }

    static final String HOST = "host", PC_NAME = "pc_name", PORT = "port", LAYOUT = "layout", NAME = "name",
            MACHINE_ID = "machine_id", ONBOARDED = "onboarded", CONSENT = "a11y_consent", EDGE_SWITCH = "edge_switch",
            MATRIX = "matrix", MATRIX_ONE_ROW = "matrix_one_row", MATRIX_CIRCLE = "matrix_circle",
            LEARNED_SIDE = "learned_side", SIDE = "tablet_side", PAD_ALPHA = "pad_alpha";
    private static final String KEY_ENC = "key_enc", KEY_PLAIN_OLD = "key";
    private static final String KS_ALIAS = "mwb_security_key";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("mwb", Context.MODE_PRIVATE);
    }

    static boolean onboarded(Context c) { return prefs(c).getBoolean(ONBOARDED, false); }

    /** El usuario aceptó la divulgación de accesibilidad (requisito de Google Play). */
    static boolean consent(Context c) { return prefs(c).getBoolean(CONSENT, false); }

    static String host(Context c) { return prefs(c).getString(HOST, "").trim(); }

    static int port(Context c) { return prefs(c).getInt(PORT, Mwb.DEFAULT_BASE_PORT); }

    static String layout(Context c) {
        String l = prefs(c).getString(LAYOUT, null);
        if (l != null) return l;
        // primera vez: se adivina por el idioma del tablet
        Locale loc = Locale.getDefault();
        if ("es".equals(loc.getLanguage())) return "ES".equals(loc.getCountry()) ? "SPAIN" : "LATAM";
        return "US";
    }

    /** Nombre con el que aparece en Mouse Without Borders: sólo letras, números y guiones, máx. 15. */
    static String sanitizeName(String n) {
        String s = n == null ? "" : n.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9-]", "");
        if (s.length() > 15) s = s.substring(0, 15);
        return s;
    }

    static String defaultName() {
        String s = sanitizeName("TABLET-" + Build.MODEL);
        return s.length() < 3 ? "TABLET-ANDROID" : s;
    }

    static String deviceName(Context c) {
        String n = sanitizeName(prefs(c).getString(NAME, ""));
        return n.isEmpty() ? defaultName() : n;
    }

    /** Quita espacios: Mouse Without Borders los descarta. */
    static String normalizeKey(String k) { return k == null ? "" : k.replaceAll("\\s+", ""); }

    // ---------------------------------------------------------------- clave de seguridad cifrada

    static String securityKey(Context c) {
        SharedPreferences p = prefs(c);
        String old = p.getString(KEY_PLAIN_OLD, null);
        if (old != null) {                   // versiones anteriores la guardaban sin cifrar
            setSecurityKey(c, old);
            p.edit().remove(KEY_PLAIN_OLD).apply();
            return normalizeKey(old);
        }
        String enc = p.getString(KEY_ENC, null);
        if (enc == null) return "";
        try {
            byte[] all = Base64.decode(enc, Base64.NO_WRAP);
            Cipher c2 = Cipher.getInstance("AES/GCM/NoPadding");
            c2.init(Cipher.DECRYPT_MODE, ksKey(), new GCMParameterSpec(128, all, 0, 12));
            return new String(c2.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    static void setSecurityKey(Context c, String key) {
        String k = normalizeKey(key);
        try {
            Cipher c2 = Cipher.getInstance("AES/GCM/NoPadding");
            c2.init(Cipher.ENCRYPT_MODE, ksKey());
            byte[] iv = c2.getIV();
            byte[] ct = c2.doFinal(k.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            prefs(c).edit().putString(KEY_ENC, Base64.encodeToString(all, Base64.NO_WRAP)).remove(KEY_PLAIN_OLD).apply();
        } catch (Exception e) {
            throw new IllegalStateException("no se pudo guardar la clave", e);
        }
    }

    private static SecretKey ksKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KS_ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(KS_ALIAS, null)).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(KS_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }

    /** ID de equipo fijo (como Setting.Values.MachineId: un entero positivo aleatorio). */
    static int machineId(Context c) {
        SharedPreferences p = prefs(c);
        int id = p.getInt(MACHINE_ID, 0);
        if (id == 0) {
            SecureRandom r = new SecureRandom();
            do { id = r.nextInt(Integer.MAX_VALUE); } while (id <= 255);
            p.edit().putInt(MACHINE_ID, id).apply();
        }
        return id;
    }
}
