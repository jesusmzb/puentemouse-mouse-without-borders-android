package com.jesusmzb.puentemouse;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Busca PCs con Mouse Without Borders en la red local. Mouse Without Borders no se anuncia en la
 * red, así que se prueba el puerto de mensajes (15101) en las direcciones de la subred del tablet
 * y se pregunta el nombre del equipo por NetBIOS (el mismo nombre que usa Mouse Without Borders).
 */
final class Discovery {
    private static final String TAG = "MwbDiscovery";

    static final class Host {
        final String ip;
        volatile String name;   // nombre de Windows, o null si no se pudo saber

        Host(String ip, String name) { this.ip = ip; this.name = name; }

        String label(Context c) { return name != null ? name : c.getString(R.string.find_pc_unnamed); }
    }

    interface Callback {
        void onFound(Host h);
        void onDone(List<Host> all, boolean hadNetwork);
    }

    private final AtomicBoolean cancelled = new AtomicBoolean();

    void cancel() { cancelled.set(true); }

    /** Escanea en segundo plano. Los callbacks llegan desde hilos de fondo. */
    static Discovery start(Context ctx, int port, Callback cb) {
        Discovery d = new Discovery();
        Thread t = new Thread(() -> d.run(ctx.getApplicationContext(), port, cb), "mwb-discovery");
        t.start();
        return d;
    }

    private void run(Context ctx, int port, Callback cb) {
        List<int[]> ranges = localRanges(ctx);
        List<Host> found = new ArrayList<>();
        if (ranges.isEmpty()) { cb.onDone(found, false); return; }
        ExecutorService ex = Executors.newFixedThreadPool(64);
        Set<Integer> seen = new LinkedHashSet<>();
        for (int[] r : ranges) {
            for (int a = r[0]; a <= r[1] && !cancelled.get(); a++) {
                if (a == r[2] || !seen.add(a)) continue;
                final int addr = a;
                ex.execute(() -> {
                    if (cancelled.get()) return;
                    String ip = toIp(addr);
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(ip, port), 600);
                    } catch (Exception e) {
                        return;
                    }
                    Host h = new Host(ip, netbiosName(ip, 800));
                    if (h.name == null) h.name = reverseDns(ip);
                    synchronized (found) { found.add(h); }
                    Log.i(TAG, "encontrado " + ip + " " + h.name);
                    if (!cancelled.get()) cb.onFound(h);
                });
            }
        }
        ex.shutdown();
        try { ex.awaitTermination(30, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        if (!cancelled.get()) {
            synchronized (found) { cb.onDone(new ArrayList<>(found), true); }
        }
    }

    /** Rangos {primera, última, propia} (direcciones como int) de las redes WiFi/Ethernet activas. */
    static List<int[]> localRanges(Context ctx) {
        List<int[]> out = new ArrayList<>();
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        if (cm == null) return out;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc == null) continue;
            boolean lan = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
            if (!lan || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp == null) continue;
            for (LinkAddress la : lp.getLinkAddresses()) {
                InetAddress a = la.getAddress();
                if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                int ip = toInt(a.getAddress());
                int prefix = la.getPrefixLength();
                if (prefix < 22 || prefix > 30) prefix = 24; // redes muy grandes: sólo la /24 propia
                int mask = prefix == 0 ? 0 : -1 << (32 - prefix);
                int net = ip & mask;
                out.add(new int[] {net + 1, (net | ~mask) - 1, ip});
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- nombre del equipo

    /** Consulta NBSTAT (UDP 137): devuelve el nombre de equipo de Windows o null. */
    static String netbiosName(String ip, int timeoutMs) {
        byte[] q = new byte[50];
        int id = new SecureRandom().nextInt(0xFFFF);
        q[0] = (byte) (id >> 8); q[1] = (byte) id;
        q[5] = 1;                       // una pregunta
        q[12] = 0x20;                   // nombre codificado de 32 bytes: "*" y 15 ceros
        q[13] = 'C'; q[14] = 'K';
        for (int i = 15; i < 45; i++) q[i] = 'A';
        q[45] = 0;
        q[46] = 0; q[47] = 0x21;        // NBSTAT
        q[48] = 0; q[49] = 1;           // IN
        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setSoTimeout(timeoutMs);
            InetAddress addr = InetAddress.getByName(ip);
            ds.send(new DatagramPacket(q, q.length, addr, 137));
            byte[] r = new byte[1024];
            DatagramPacket rp = new DatagramPacket(r, r.length);
            ds.receive(rp);
            int len = rp.getLength();
            int off = 12;
            if (off >= len) return null;
            if ((r[off] & 0xC0) == 0xC0) off += 2;
            else { while (off < len && r[off] != 0) off += (r[off] & 0xFF) + 1; off++; }
            off += 10;                  // tipo, clase, TTL, longitud
            if (off >= len) return null;
            int count = r[off++] & 0xFF;
            for (int i = 0; i < count && off + 18 <= len; i++, off += 18) {
                int suffix = r[off + 15] & 0xFF;
                boolean group = (r[off + 16] & 0x80) != 0;
                if (suffix == 0 && !group) {
                    String n = new String(r, off, 15, StandardCharsets.US_ASCII).trim();
                    if (!n.isEmpty()) return n.toUpperCase(Locale.ROOT);
                }
            }
        } catch (Exception e) {
            // NetBIOS bloqueado o desactivado: no pasa nada
        }
        return null;
    }

    private static String reverseDns(String ip) {
        final String[] out = new String[1];
        Thread t = new Thread(() -> {
            try {
                String h = InetAddress.getByName(ip).getCanonicalHostName();
                if (h != null && !h.equals(ip)) {
                    int dot = h.indexOf('.');
                    out[0] = (dot > 0 ? h.substring(0, dot) : h).toUpperCase(Locale.ROOT);
                }
            } catch (Exception ignored) { }
        });
        t.start();
        try { t.join(1500); } catch (InterruptedException ignored) { }
        return out[0];
    }

    private static int toInt(byte[] b) {
        return (b[0] & 0xFF) << 24 | (b[1] & 0xFF) << 16 | (b[2] & 0xFF) << 8 | (b[3] & 0xFF);
    }

    private static String toIp(int a) {
        return ((a >>> 24) & 0xFF) + "." + ((a >>> 16) & 0xFF) + "." + ((a >>> 8) & 0xFF) + "." + (a & 0xFF);
    }
}
