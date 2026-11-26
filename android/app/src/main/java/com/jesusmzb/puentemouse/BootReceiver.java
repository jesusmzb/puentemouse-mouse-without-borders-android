package com.jesusmzb.puentemouse;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * Al encender el tablet o actualizar la app, Android vuelve a arrancar el servicio de accesibilidad.
 * Algunos fabricantes (TCL, Xiaomi, Huawei…) lo bloquean: si a los pocos segundos no está en marcha,
 * se avisa con una notificación para reactivarlo con un toque.
 */
public class BootReceiver extends BroadcastReceiver {
    static final int NOTIF_PAUSED = 1;
    private static final String CHANNEL = "estado";

    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(a)) return;
        Context app = context.getApplicationContext();
        PendingResult pending = goAsync();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                if (isPaused(app)) showPaused(app);
            } finally {
                pending.finish();
            }
        }, 12000);
    }

    /** Configurado y con el permiso activado en Ajustes, pero el sistema no ha arrancado el servicio. */
    static boolean isPaused(Context c) {
        return MwbService.instance == null && Settings.onboarded(c) && Settings.consent(c)
                && OnboardingActivity.accessibilityEnabled(c);
    }

    static void showPaused(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, c.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_DEFAULT));
        }
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(c.getString(R.string.notif_paused_title))
                .setContentText(c.getString(R.string.notif_paused_text))
                .setStyle(new Notification.BigTextStyle().bigText(c.getString(R.string.notif_paused_text)))
                .setContentIntent(open)
                .setAutoCancel(true);
        try { nm.notify(NOTIF_PAUSED, b.build()); } catch (SecurityException ignored) { } // sin permiso de notificaciones
    }

    static void clear(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_PAUSED);
    }
}
