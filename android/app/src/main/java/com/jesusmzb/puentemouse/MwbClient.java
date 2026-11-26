package com.jesusmzb.puentemouse;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Una conexión con el PC que ejecuta Mouse Without Borders. El tablet hace de cliente: se conecta
 * al puerto de mensajes del PC (base+1), hace el "handshake" con la clave común y a partir de ahí
 * recibe mouse/teclado/portapapeles. El PC lo añade solo a su matriz al recibir su latido.
 */
final class MwbClient {
    static final String TAG = "MwbClient";

    static final int ST_OFF = 0, ST_CONNECTING = 1, ST_CONNECTED = 2, ST_BAD_KEY = 3, ST_ERROR = 4;

    interface Listener {
        void onState(int state, String text);
        void onMouse(Mwb.Packet p);
        void onKeyboard(int vk, int flags);
        void onHideMouse();
        void onMachineSwitched();
        void onClipboardText(String text);
        /** El PC pide pasar el control a la máquina nextId (al tablet cuando el puntero sale por su borde). */
        default void onNextMachine(int nextId, int x, int y) { }
        /** Llegó la matriz de equipos (el PC sólo la manda cuando cambia). */
        default void onMatrix(String[] matrix, boolean oneRow, boolean circle) { }
    }

    private final String host;
    private final int basePort;
    private final String key;
    private final String name;
    private final int machineId;
    private final Listener listener;
    private final Context ctx;
    private final SecureRandom rnd = new SecureRandom();

    private volatile boolean running;
    private volatile Socket socket;
    private volatile Mwb.CbcWriter writer;
    private volatile boolean trusted;
    private int magic;
    private int packageId;
    private Thread thread;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> beat;

    /** Nombre e ID de los equipos de la red (aprendidos de sus paquetes) y la matriz que manda el PC. */
    final Map<Integer, String> machines = new HashMap<>();
    final String[] matrix = new String[] {"", "", "", ""};
    volatile boolean matrixCircle, matrixOneRow = true;
    volatile String pcName = "";
    volatile int pcId;

    MwbClient(Context ctx, String host, int basePort, String key, String name, int machineId, Listener l) {
        this.ctx = ctx.getApplicationContext();
        this.host = host;
        this.basePort = basePort;
        this.key = key.replaceAll("\\s+", "");
        this.name = name;
        this.machineId = machineId;
        this.listener = l;
        this.packageId = rnd.nextInt(1 << 20) + 1;
    }

    String name() { return name; }
    int machineId() { return machineId; }
    boolean isConnected() { return trusted; }

    void start() {
        running = true;
        thread = new Thread(this::loop, "mwb-client");
        thread.start();
        beat = timer.scheduleWithFixedDelay(() -> {
            if (trusted) send(heartbeat(Mwb.HEARTBEAT));
        }, 15, 15, TimeUnit.SECONDS);
    }

    void stop() {
        running = false;
        if (trusted) {
            try { send(heartbeat(Mwb.BYEBYE)); } catch (Exception ignored) { }
        }
        closeSocket();
        if (beat != null) beat.cancel(true);
        out.shutdown();
        timer.shutdownNow();
        if (thread != null) thread.interrupt();
    }

    private void closeSocket() {
        Socket s = socket;
        if (s != null) { try { s.close(); } catch (IOException ignored) { } }
    }

    // ---------------------------------------------------------------- bucle de conexión

    private void loop() {
        try {
            listener.onState(ST_CONNECTING, ctx.getString(R.string.st_preparing));
            magic = Mwb.magicNumber(key);
        } catch (Exception e) {
            listener.onState(ST_ERROR, ctx.getString(R.string.st_offline, host));
            return;
        }
        int wait;
        int failures = 0;
        while (running) {
            int result = session();
            if (!running) break;
            // espera creciente para no gastar batería si el PC está apagado: 3 s, 6 s, 12 s… hasta 60 s
            failures = result == ST_CONNECTED ? 0 : failures + 1;
            wait = result == ST_BAD_KEY ? 30000 : (int) Math.min(60000, 3000L << Math.min(5, Math.max(0, failures - 1)));
            try { Thread.sleep(wait); } catch (InterruptedException e) { break; }
        }
        listener.onState(ST_OFF, ctx.getString(R.string.st_stopped));
    }

    /** Una sesión completa; devuelve el estado con el que terminó. */
    private int session() {
        trusted = false;
        Socket s = new Socket();
        socket = s;
        int end = ST_ERROR;
        try {
            listener.onState(ST_CONNECTING, ctx.getString(R.string.st_connecting, host));
            s.connect(new InetSocketAddress(host, basePort + 1), 5000);
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoTimeout(0);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            // cabecera en claro de cada sentido: sal + IV
            byte[] myHeader = new byte[Mwb.SALT + Mwb.BLOCK];
            rnd.nextBytes(myHeader);
            out.write(myHeader);
            out.flush();
            byte[] theirHeader = new byte[Mwb.SALT + Mwb.BLOCK];
            Mwb.readFully(in, theirHeader, 0, theirHeader.length);

            listener.onState(ST_CONNECTING, ctx.getString(R.string.st_checking));
            byte[] myKey = Mwb.deriveKey(key, slice(myHeader, 0, Mwb.SALT));
            Mwb.CbcWriter w = new Mwb.CbcWriter(out, myKey, slice(myHeader, Mwb.SALT, Mwb.BLOCK));
            byte[] first = new byte[Mwb.BLOCK];
            rnd.nextBytes(first);
            w.write(first, first.length); // bloque aleatorio inicial (SendOrReceiveARandomDataBlockPerInitialIV)
            writer = w;

            byte[] theirKey = Mwb.deriveKey(key, slice(theirHeader, 0, Mwb.SALT));
            Mwb.CbcReader r = new Mwb.CbcReader(in, theirKey, slice(theirHeader, Mwb.SALT, Mwb.BLOCK));
            byte[] skip = new byte[Mwb.BLOCK];
            r.read(skip, 0, Mwb.BLOCK);

            // handshake: 10 desafíos; el PC responde con los valores negados
            Mwb.Packet hs = new Mwb.Packet();
            rnd.nextBytes(hs.b);
            hs.type(Mwb.HANDSHAKE);
            hs.src(machineId);
            hs.des(Mwb.ID_ALL);
            hs.name(name);
            int[] expect = new int[4];
            for (int i = 0; i < 4; i++) expect[i] = ~hs.machine(i);
            for (int i = 0; i < 10; i++) sendRaw(hs);

            int bad = 0, untrustedCount = 0;
            ClipAssembler clip = null;
            byte[] buf = new byte[Mwb.BIG];
            while (running) {
                r.read(buf, 0, Mwb.SMALL);
                boolean ok = Mwb.check(buf, magic);
                if (!ok) buf[0] = (byte) Mwb.INVALID;
                if (Mwb.isBig(buf[0] & 0xFF)) r.read(buf, Mwb.SMALL, Mwb.SMALL);
                Mwb.Packet p = new Mwb.Packet();
                System.arraycopy(buf, 0, p.b, 0, Mwb.BIG);
                int t = p.type();
                if (t == Mwb.INVALID) {
                    bad++;
                    if (!trusted && bad >= 3) {
                        listener.onState(ST_BAD_KEY, ctx.getString(R.string.st_bad_key));
                        end = ST_BAD_KEY;
                        break;
                    }
                    continue;
                }
                bad = 0;
                if (t == Mwb.HANDSHAKE) {
                    Mwb.Packet ack = new Mwb.Packet();
                    System.arraycopy(p.b, 0, ack.b, 0, Mwb.BIG);
                    ack.type(Mwb.HANDSHAKE_ACK);
                    ack.src(machineId);
                    ack.name(name);
                    for (int i = 0; i < 4; i++) ack.machine(i, ~p.machine(i));
                    sendRaw(ack);
                    if (!trusted) { pcName = p.name(); }
                    continue;
                }
                if (t == Mwb.HANDSHAKE_ACK) {
                    if (trusted) continue;
                    boolean match = true;
                    for (int i = 0; i < 4; i++) if (p.machine(i) != expect[i]) match = false;
                    if (!match) {
                        listener.onState(ST_BAD_KEY, ctx.getString(R.string.st_bad_key));
                        end = ST_BAD_KEY;
                        break;
                    }
                    trusted = true;
                    pcName = p.name();
                    pcId = p.src();
                    synchronized (machines) { machines.put(pcId, pcName); }
                    Log.i(TAG, "conectado con " + pcName + " id=" + pcId);
                    send(heartbeat(Mwb.HELLO));
                    send(heartbeat(Mwb.HEARTBEAT));
                    end = ST_CONNECTED;
                    listener.onState(ST_CONNECTED, ctx.getString(R.string.st_connected, pcName));
                    continue;
                }
                if (!trusted) {
                    if (++untrustedCount > 20) break;
                    continue;
                }
                if (clip != null) {
                    if (t == Mwb.CLIPBOARD_TEXT || t == Mwb.CLIPBOARD_IMAGE) { clip.add(p); continue; }
                    if (t == Mwb.CLIPBOARD_DATA_END) {
                        ClipAssembler c = clip;
                        clip = null;
                        if (!c.image) {
                            String text = Mwb.decodeClipText(c.data.toByteArray(), c.data.size());
                            if (text != null) listener.onClipboardText(text);
                        } else {
                            Log.i(TAG, "imagen en el portapapeles del PC: no se admite (" + c.data.size() + " bytes)");
                        }
                        continue;
                    }
                }
                if (t == Mwb.CLIPBOARD_TEXT || t == Mwb.CLIPBOARD_IMAGE) {
                    clip = new ClipAssembler(t == Mwb.CLIPBOARD_IMAGE);
                    clip.add(p);
                    continue;
                }
                handle(p);
            }
        } catch (IOException e) {
            if (running) {
                Log.i(TAG, "conexión terminada: " + e);
                listener.onState(ST_ERROR, ctx.getString(R.string.st_offline, host));
            }
        } catch (Exception e) {
            Log.w(TAG, "error", e);
            listener.onState(ST_ERROR, ctx.getString(R.string.st_offline, host));
        } finally {
            boolean was = trusted;
            trusted = false;
            writer = null;
            try { s.close(); } catch (IOException ignored) { }
            if (was) listener.onHideMouse();
        }
        return end;
    }

    private static final class ClipAssembler {
        final boolean image;
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        ClipAssembler(boolean image) { this.image = image; }
        void add(Mwb.Packet p) {
            if (data.size() < Mwb.MAX_CLIP_BYTES + 4096) data.write(p.b, Mwb.CLIP_DATA_START, Mwb.CLIP_DATA_SIZE);
        }
    }

    private void handle(Mwb.Packet p) {
        int t = p.type();
        int des = p.des();
        boolean forMe = des == machineId || des == Mwb.ID_ALL;
        switch (t) {
            case Mwb.MOUSE:
                if (forMe) listener.onMouse(p);
                break;
            case Mwb.KEYBOARD:
                if (forMe) listener.onKeyboard(p.vk(), p.keyFlags());
                break;
            case Mwb.NEXT_MACHINE:
                if (des == machineId) listener.onNextMachine(p.wheel(), p.x(), p.y());
                break;
            case Mwb.HIDE_MOUSE:
                listener.onHideMouse();
                break;
            case Mwb.MACHINE_SWITCHED:
                if (des == machineId) listener.onMachineSwitched();
                break;
            case Mwb.HELLO:
                learn(p);
                send(heartbeat(Mwb.HEARTBEAT));
                break;
            case Mwb.HEARTBEAT:
            case Mwb.HEARTBEAT_EX:
            case Mwb.AWAKE:
                learn(p);
                break;
            case Mwb.BYEBYE:
                synchronized (machines) { machines.remove(p.src()); }
                break;
            default:
                if ((t & Mwb.MATRIX) == Mwb.MATRIX) {
                    int i = p.src();
                    if (i >= 1 && i <= 4) {
                        matrix[i - 1] = p.name();
                        if (i == 4) {
                            matrixCircle = (t & Mwb.MATRIX_SWAP) != 0;
                            matrixOneRow = (t & Mwb.MATRIX_TWO_ROW) == 0;
                            Log.i(TAG, "matriz: " + String.join(" | ", matrix) + (matrixCircle ? " (circular)" : ""));
                            listener.onMatrix(matrix.clone(), matrixOneRow, matrixCircle);
                        }
                    }
                }
                break;
        }
    }

    private void learn(Mwb.Packet p) {
        String n = p.name();
        if (n.isEmpty() || p.src() == 0 || p.src() == Mwb.ID_ALL) return;
        synchronized (machines) {
            machines.values().remove(n);
            machines.put(p.src(), n);
        }
    }

    int idOf(String machineName) {
        if (machineName == null || machineName.isEmpty()) return 0;
        if (machineName.equalsIgnoreCase(name)) return machineId;
        synchronized (machines) {
            for (Map.Entry<Integer, String> e : machines.entrySet())
                if (e.getValue().equalsIgnoreCase(machineName)) return e.getKey();
        }
        return 0;
    }

    // ---------------------------------------------------------------- envío

    private Mwb.Packet heartbeat(int type) {
        Mwb.Packet p = new Mwb.Packet(type, Mwb.ID_ALL);
        p.name(name);
        return p;
    }

    /** Asigna ID de paquete y origen y lo envía (como Common.SkSend + TcpSend). */
    boolean send(Mwb.Packet p) {
        synchronized (this) { p.id(++packageId); }
        if (p.src() == 0) p.src(machineId);
        return sendRaw(p);
    }

    private boolean sendRaw(Mwb.Packet p) {
        Mwb.CbcWriter w = writer;
        if (w == null) return false;
        byte[] bytes = p.b.clone();
        Mwb.seal(bytes, magic);
        try {
            w.write(bytes, p.size());
            return true;
        } catch (IOException e) {
            Log.i(TAG, "no se pudo enviar: " + e);
            closeSocket();
            return false;
        }
    }

    // ---------------------------------------------------------------- control inverso: tablet → PC

    private final java.util.concurrent.ExecutorService out = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Envía en segundo plano (desde la interfaz no se puede usar la red). */
    private void post(Mwb.Packet p) {
        if (!trusted || pcId == 0) { if (BuildConfig.DEBUG) Log.i(TAG, "descartado tipo " + p.type() + " trusted=" + trusted + " pc=" + pcId); return; }
        try { out.execute(() -> send(p)); } catch (Exception ignored) { }
    }

    private static int rel(int d) { return d >= 0 ? d + Mwb.MOVE_MOUSE_RELATIVE : d - Mwb.MOVE_MOUSE_RELATIVE; }

    /**
     * Movimiento relativo del puntero del PC (como el modo "mover el mouse de forma relativa"):
     * el PC mueve su puntero y, si sale por un borde con vecino, devuelve NextMachine.
     */
    void sendMouseMove(int dx, int dy) {
        Mwb.Packet p = new Mwb.Packet(Mwb.MOUSE, pcId);
        p.x(rel(dx));
        p.y(rel(dy));
        p.putInt(28, Mwb.WM_MOUSEMOVE);
        post(p);
    }

    /** Coloca el puntero del PC en x,y (0..65535 de su pantalla principal). */
    void sendMouseAbsolute(int x, int y) {
        Mwb.Packet p = new Mwb.Packet(Mwb.MOUSE, pcId);
        p.x(x);
        p.y(y);
        p.putInt(28, Mwb.WM_MOUSEMOVE);
        post(p);
    }

    /** Botón o rueda en la posición actual del puntero del PC. */
    void sendMouseEvent(int wm, int wheel) {
        Mwb.Packet p = new Mwb.Packet(Mwb.MOUSE, pcId);
        p.x(Mwb.MOVE_MOUSE_RELATIVE);
        p.y(Mwb.MOVE_MOUSE_RELATIVE);
        p.wheel(wheel);
        p.putInt(28, wm);
        post(p);
    }

    void sendKey(int vk, boolean up, boolean extended) {
        Mwb.Packet p = new Mwb.Packet(Mwb.KEYBOARD, pcId);
        p.putInt(24, vk);
        p.putInt(28, (up ? Mwb.LLKHF_UP : 0) | (extended ? Mwb.LLKHF_EXTENDED : 0));
        post(p);
    }

    /** Envía texto al portapapeles del PC (paquetes ClipboardText + ClipboardDataEnd). */
    boolean sendClipboardText(String text) {
        if (!trusted) return false;
        byte[] data = Mwb.encodeClipText(text);
        if (data.length > Mwb.MAX_CLIP_BYTES) {
            Log.w(TAG, "texto demasiado grande para el portapapeles (" + data.length + " bytes)");
            return false;
        }
        synchronized (this) {
            for (int off = 0; off < data.length; off += Mwb.CLIP_DATA_SIZE) {
                Mwb.Packet p = new Mwb.Packet(Mwb.CLIPBOARD_TEXT, Mwb.ID_ALL);
                System.arraycopy(data, off, p.b, Mwb.CLIP_DATA_START, Math.min(Mwb.CLIP_DATA_SIZE, data.length - off));
                if (!send(p)) return false;
            }
            return send(new Mwb.Packet(Mwb.CLIPBOARD_DATA_END, Mwb.ID_ALL));
        }
    }

    /**
     * En modo "mover el mouse de forma relativa" es el equipo controlado quien detecta el borde:
     * pide al equipo que manda (host) que pase el control a nextId, con el punto en 0..65535.
     */
    void sendNextMachine(int hostId, int nextId, int x, int y) {
        Mwb.Packet p = new Mwb.Packet(Mwb.NEXT_MACHINE, hostId);
        p.x(x);
        p.y(y);
        p.wheel(nextId);
        send(p);
    }

    /** Vecino en la matriz hacia 'dir' (L, R, U, D) siguiendo MachineStuff.Move*; null si no hay. */
    String neighbour(char dir) {
        String[] mc = matrix.clone();
        int me = -1;
        for (int i = 0; i < 4; i++) if (name.equalsIgnoreCase(mc[i])) me = i;
        if (me < 0) return null;
        if (matrixOneRow) {
            if (dir == 'R') {
                for (int j = me + 1; j < 4; j++) if (idOf(mc[j]) != 0) return mc[j];
                if (matrixCircle) for (int j = 0; j < me; j++) if (idOf(mc[j]) != 0) return mc[j];
            } else if (dir == 'L') {
                for (int j = me - 1; j >= 0; j--) if (idOf(mc[j]) != 0) return mc[j];
                if (matrixCircle) for (int j = 3; j > me; j--) if (idOf(mc[j]) != 0) return mc[j];
            }
            return null;
        }
        // dos filas: 0 1 / 2 3
        int col = me % 2, row = me / 2, target = -1;
        if (dir == 'R') target = col == 0 ? me + 1 : (matrixCircle ? me - 1 : -1);
        else if (dir == 'L') target = col == 1 ? me - 1 : (matrixCircle ? me + 1 : -1);
        else if (dir == 'D') target = row == 0 ? me + 2 : (matrixCircle ? me - 2 : -1);
        else if (dir == 'U') target = row == 1 ? me - 2 : (matrixCircle ? me + 2 : -1);
        if (target < 0 || idOf(mc[target]) == 0) return null;
        return mc[target];
    }

    /** Matriz guardada de una conexión anterior. */
    void restoreMatrix(String[] m, boolean oneRow, boolean circle) {
        for (int i = 0; i < 4 && i < m.length; i++) matrix[i] = m[i];
        matrixOneRow = oneRow;
        matrixCircle = circle;
    }

    /**
     * Borde de la pantalla del PC por el que se llega al tablet: 'L', 'R', 'U', 'D' o 0 si no se sabe.
     * Sigue la matriz que manda Mouse Without Borders (una fila 0..3, o dos filas 0 1 / 2 3).
     */
    char sideFromPc() {
        String[] mc = matrix.clone();
        int me = -1, pc = -1;
        for (int i = 0; i < 4; i++) {
            if (name.equalsIgnoreCase(mc[i])) me = i;
            if (pcName != null && pcName.equalsIgnoreCase(mc[i])) pc = i;
        }
        if (me < 0 || pc < 0) return 0;
        if (matrixOneRow) return me > pc ? 'R' : 'L';
        if (me / 2 == pc / 2) return me % 2 > pc % 2 ? 'R' : 'L';
        if (me % 2 == pc % 2) return me / 2 > pc / 2 ? 'D' : 'U';
        return 0;
    }

    private static byte[] slice(byte[] a, int off, int len) {
        byte[] r = new byte[len];
        System.arraycopy(a, off, r, 0, len);
        return r;
    }
}
