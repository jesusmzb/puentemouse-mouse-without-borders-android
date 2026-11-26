// "PC falso" de Mouse Without Borders para probar el APK de extremo a extremo con una clave de prueba.
// El cifrado, el hash mágico, la suma de control y el formato de paquetes se hacen con las mismas
// llamadas de .NET que usa PowerToys (Core/Encryption.cs, Class/SocketStuff.cs, Core/DATA.cs), así que
// si el tablet se entiende con esto, se entiende con Mouse Without Borders.
//
// Uso: MwbFakeHost [serial-adb]   (usa "adb reverse" para que el tablet llegue a 127.0.0.1:25101)
using System.Diagnostics;
using System.IO.Compression;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

const string TestKey = "PruebaMwb1234567";   // clave de prueba, sólo para este PC falso
const int BasePort = 25100;
Console.OutputEncoding = Encoding.UTF8;

string serial = args.Length > 0 ? args[0] : Adb("devices").Split('\n').Skip(1).Select(l => l.Split('\t')).First(p => p.Length == 2 && p[1].Trim() == "device")[0];
string Shell(string c) => Adb($"-s {serial} shell {c}");
int pass = 0, fail = 0;
void Check(string n, bool ok, string d = "") { if (ok) pass++; else fail++; Console.WriteLine($"  [{(ok ? "OK " : "FALLO")}] {n}{(d.Length > 0 ? "  — " + d : "")}"); }

// Cada fase usa otro puerto para que los reintentos del tablet con la configuración anterior no se cuelen.
TcpListener Listen(int basePort)
{
    Adb($"-s {serial} reverse tcp:{basePort + 1} tcp:{basePort + 1}");
    var l = new TcpListener(IPAddress.Loopback, basePort + 1);
    l.Start();
    return l;
}
Shell("logcat -c");
// tamaño de pantalla según el servicio; de paso se aparca la conexión en un puerto sin nadie
Shell($"am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity --es host 127.0.0.1 --ei port 25900 --es key {TestKey} --es name TABLET-PRUEBA");
Match size = Match.Empty;
for (int i = 0; i < 20 && !size.Success; i++) { Thread.Sleep(500); size = Regex.Matches(Log(), @"pantalla=(\d+)x(\d+)").LastOrDefault() ?? Match.Empty; }
if (!size.Success) { Console.WriteLine("¿Está activo el servicio de accesibilidad MWB Client?"); return 2; }
var field = FindNode("campo_prueba");
int sw = int.Parse(size.Groups[1].Value), sh = int.Parse(size.Groups[2].Value);
Console.WriteLine($"tablet {serial}, pantalla {sw}x{sh}");

// ---------------------------------------------------------------- 1. clave equivocada
Console.WriteLine("1) clave equivocada");
var l1 = Listen(BasePort);
Shell($"am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity --es host 127.0.0.1 --ei port {BasePort} --es key WrongKey12345678 --es name TABLET-PRUEBA --es layout LATAM");
using (var bad = new Session(l1.AcceptTcpClient(), TestKey))
{
    bad.Start();
    var got = bad.WaitFor(p => p.Type == 127, 8000);
    Check("el PC no acepta un tablet con otra clave", got == null && !bad.TrustedByUs);
    Thread.Sleep(1500);
    Check("el tablet avisa de clave incorrecta", LogHas("La clave no coincide") || LogHas("handshake inválida"), LastLog("estado"));
}
l1.Stop();

// ---------------------------------------------------------------- 2. clave buena
Console.WriteLine("2) handshake con la clave buena");
Shell("logcat -c");
var listener = Listen(BasePort + 100);
Shell($"am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity --es host 127.0.0.1 --ei port {BasePort + 100} --es key {TestKey} --es name TABLET-PRUEBA --es layout LATAM");
var s = new Session(listener.AcceptTcpClient(), TestKey);
s.Start();
var ack = s.WaitFor(p => p.Type == 127, 15000);
Check("HandshakeAck correcto (valores negados)", ack != null && s.TrustedByUs, ack == null ? "sin respuesta" : $"nombre={ack.Name} id={ack.Src}");
var hb = s.WaitFor(p => p.Type is 20 or 3, 5000);
Check("latido/hello con el nombre del tablet", hb?.Name == "TABLET-PRUEBA", hb?.Name ?? "nada");
uint tabletId = ack?.Src ?? 0;
Thread.Sleep(800);
Check("el tablet dice conectado", LogHas("Conectado con FAKEHOST"));

// matriz: FAKEHOST | TABLET-PRUEBA
string[] matrix = { "FAKEHOST", "TABLET-PRUEBA", "", "" };
for (int i = 0; i < 4; i++) s.Send(new Pkt { Type = 128, Src = (uint)(i + 1), Des = 255, Name = matrix[i] });
s.Send(new Pkt { Type = 20, Des = 255, Name = "FAKEHOST" });

// ---------------------------------------------------------------- 3. mouse
Console.WriteLine("3) mouse: tocar el campo de prueba de la app");
Shell("am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity");
s.Send(new Pkt { Type = 77, Des = tabletId }); // MachineSwitched: el tablet oculta el teclado en pantalla
Thread.Sleep(1500);                              // y la ventana se reacomoda
field = FindNode("campo_prueba");
Check("campo de prueba visible", field != null, field?.ToString() ?? "");
if (field != null)
{
    var (fx, fy) = field.Value;
    Shell("logcat -c");
    void Mouse(int flags, int x, int y, int wheel = 0) => s.Send(new Pkt { Type = 123, Des = tabletId, X = x * 65535 / (sw - 1), Y = y * 65535 / (sh - 1), Wheel = wheel, Flags = flags });
    // toque sobre el título (zona sin texto editable), para comparar
    Mouse(0x200, 300, 130); Thread.Sleep(30); Mouse(0x201, 300, 130); Thread.Sleep(80); Mouse(0x202, 300, 130);
    Thread.Sleep(600);
    Check("clic en zona sin campo de texto", !LogHas("cancelado") && LogHas("ACTION_UP"), LastLog("toque"));
    Shell("logcat -c");
    for (int i = 0; i <= 10; i++) { Mouse(0x200, sw / 2 + (fx - sw / 2) * i / 10, sh / 2 + (fy - sh / 2) * i / 10); Thread.Sleep(15); }
    Mouse(0x201, fx, fy); Thread.Sleep(80); Mouse(0x202, fx, fy);
    Thread.Sleep(800);
    var tap = LastLog("toque");
    var tm = Regex.Match(tap, @"toque (\d+),(\d+)");
    Check("clic → toque en el campo", tm.Success && Math.Abs(int.Parse(tm.Groups[1].Value) - fx) <= 2 && Math.Abs(int.Parse(tm.Groups[2].Value) - fy) <= 2, tap);
    Check("la app vio el toque (ACTION_DOWN/UP)", LogHas("ACTION_DOWN") && LogHas("ACTION_UP"));
    if (Environment.GetEnvironmentVariable("MWB_TAPLOG") is string tapLog) File.WriteAllText(tapLog, Shell("logcat -d -v time"));

    // arrastre en tiempo real sobre el texto de ayuda (desplaza la página)
    Shell("logcat -c");
    Mouse(0x200, 1200, 1300); Thread.Sleep(30);
    Mouse(0x201, 1200, 1300);
    for (int i = 1; i <= 20; i++) { Mouse(0x200, 1200, 1300 - i * 20); Thread.Sleep(16); }
    Thread.Sleep(100);
    Mouse(0x202, 1200, 900);
    Thread.Sleep(700);
    int moves = Regex.Matches(Log(), "ACTION_MOVE").Count;
    Check("arrastre en tiempo real", LogHas("arrastre ") && moves >= 5 && LogHas("ACTION_UP") && !LogHas("cancelado por el sistema\n"), $"{moves} ACTION_MOVE · {LastLog("arrastre")} · {LastLog("toque")} · {LastLog("cancelado")}");
    if (Environment.GetEnvironmentVariable("MWB_DRAGLOG") is string dragLog) File.WriteAllText(dragLog, Shell("logcat -d -v time"));
    Shell("am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity");
    Thread.Sleep(800);
    Mouse(0x200, fx, fy); Mouse(0x201, fx, fy); Thread.Sleep(60); Mouse(0x202, fx, fy);
    Thread.Sleep(600);

    // ---------------------------------------------------------------- 4. teclado
    Console.WriteLine("4) teclado latinoamericano");
    void Key(int vk, bool up) => s.Send(new Pkt { Type = 122, Des = tabletId, Vk = vk, KFlags = up ? 0x80 : 0 });
    void Tap(int vk) { Key(vk, false); Key(vk, true); Thread.Sleep(25); }
    void Shifted(int vk) { Key(0xA0, false); Tap(vk); Key(0xA0, true); }
    void AltGr(int vk) { Key(0xA2, false); Key(0xA5, false); Tap(vk); Key(0xA5, true); Key(0xA2, true); }
    Key(0xA2, false); Tap(0x41); Key(0xA2, true); Tap(0x08);             // vaciar el campo: Ctrl+A, retroceso
    Thread.Sleep(200);
    Shifted(0x48); Tap(0x4F); Tap(0x4C); Tap(0x41); Tap(0x20);          // "Hola "
    Tap(0xC0);                                                            // ñ (VK_OEM_3 en latinoamericano)
    Tap(0x20);
    Tap(0xBA); Tap(0x41);                                                 // ´ + a = á (VK_OEM_1 en latinoamericano)
    Tap(0x20);
    AltGr(0x51);                                                          // AltGr+Q = @
    Tap(0x08); AltGr(0x51);                                               // retroceso y otra vez @
    Thread.Sleep(800);
    var text = FieldText("campo_prueba");
    Check("texto escrito: \"Hola ñ á @\"", text == "Hola ñ á @", $"\"{text}\"");
    if (text != "Hola ñ á @" && Environment.GetEnvironmentVariable("MWB_KEYLOG") is string keyLog) File.WriteAllText(keyLog, Shell("logcat -d -v time"));

    // ---------------------------------------------------------------- 5. portapapeles PC → tablet
    Console.WriteLine("5) portapapeles");
    Shell("logcat -c");
    s.SendClipboardText("Desde el PC ✓ ñandú");
    Thread.Sleep(800);
    Check("texto del PC llega al portapapeles del tablet", LogHas("portapapeles desde el PC (19 caracteres)"), LastLog("portapapeles"));
    Key(0xA2, false); Tap(0x56); Key(0xA2, true);                         // Ctrl+V
    Thread.Sleep(800);
    text = FieldText("campo_prueba");
    Check("Ctrl+V pega en el tablet", text?.EndsWith("Desde el PC ✓ ñandú") == true, $"\"{text}\"");

    // tablet → PC: Ctrl+A, Ctrl+C
    s.ClearClip();
    Key(0xA2, false); Tap(0x41); Tap(0x43); Key(0xA2, true);
    var clip = s.WaitClip(5000);
    Check("Ctrl+C en el tablet llega al PC", clip != null && clip == text, $"\"{clip}\"");

    // ---------------------------------------------------------------- 6. rueda y salida
    Console.WriteLine("6) rueda y vuelta al PC");
    Shell("logcat -c");
    Mouse(0x20A, sw / 2, sh / 2, -240);
    Thread.Sleep(600);
    Check("rueda → desplazamiento", LogHas("scroll v=-2.00"), LastLog("scroll"));
    // touchpad: dos dedos = muchos WM_MOUSEWHEEL pequeños; el dedo virtual debe seguirlos en tiempo real
    Shell("logcat -c");
    for (int i = 0; i < 30; i++) { Mouse(0x20A, sw / 2, sh / 2, -24); Thread.Sleep(16); }
    var duringScroll = Log();
    Thread.Sleep(700);
    int scrollMoves = Regex.Matches(duringScroll, "ACTION_MOVE").Count;
    Check("touchpad: desplazamiento suave en tiempo real", scrollMoves >= 8 && LogHas("scroll v=-6.00") && !LogHas("cancelado"), $"{scrollMoves} movimientos mientras desplaza · {LastLog("scroll")}");
    // ---------------------------------------------------------------- 7. atajos de sistema (efecto real)
    Console.WriteLine("7) atajos del sistema");
    int Volume() { var m = Regex.Match(Shell("cmd media_session volume --stream 3 --get"), @"volume is (\d+)"); return m.Success ? int.Parse(m.Groups[1].Value) : -1; }
    string Top() => Regex.Match(Shell("dumpsys activity activities"), @"topResumedActivity=ActivityRecord\{\S+ \S+ (\S+)").Groups[1].Value;
    string Focus() => Regex.Match(Shell("dumpsys window"), @"mCurrentFocus=Window\{\S+ \S+ ([^}]+)\}").Groups[1].Value;
    void Combo(params int[] vks) { foreach (var v in vks) Key(v, false); for (int i = vks.Length - 1; i >= 0; i--) Key(vks[i], true); }

    int v0 = Volume();
    Tap(0xAF); Thread.Sleep(600);
    int v1 = Volume();
    Tap(0xAE); Thread.Sleep(600);
    int v2 = Volume();
    Check("Subir volumen (tecla multimedia)", v1 == v0 + 1 || (v0 == v1 && v0 >= 15), $"{v0} → {v1}");
    Check("Bajar volumen (tecla multimedia)", v2 == v1 - 1 || (v1 == v2 && v1 == 0), $"{v1} → {v2}");
    Shell("input keyevent KEYCODE_BACK"); Thread.Sleep(300); // cierra el panel de volumen si quedó abierto

    Shell("am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity"); Thread.Sleep(1000);
    Tap(0x5B); Thread.Sleep(1200);                                 // Win sola
    var afterWin = Top();
    Check("Win = Inicio", !afterWin.Contains("puentemouse"), afterWin);
    Combo(0xA4, 0x09); Thread.Sleep(2000);                         // Alt+Tab
    Check("Alt+Tab = Recientes", LogHas("Alt+Tab → Recientes"), Focus());
    Tap(0x1B); Thread.Sleep(800);
    Combo(0x5B, 0x09); Thread.Sleep(1500);                         // Win+Tab
    var recents = Focus() + " " + Top();
    Check("Win+Tab = Recientes", LogHas("Win+Tab → Recientes") && !Top().Contains("puentemouse"), recents);
    Tap(0x1B); Thread.Sleep(1000);                                 // Esc
    Check("Esc = Atrás", LogHas("Esc → Atrás"));
    Shell("am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity"); Thread.Sleep(1000);
    Tap(0x70); Thread.Sleep(1200);                                 // F1
    var shade = Focus();
    Check("F1 = Notificaciones", shade.Contains("NotificationShade") || shade.Contains("StatusBar"), shade);
    Tap(0x1B); Thread.Sleep(800);
    Combo(0x5B, 0x41); Thread.Sleep(1200);                         // Win+A
    shade = Focus();
    Check("Win+A = Ajustes rápidos", LogHas("Win+A → Ajustes rápidos") && (shade.Contains("NotificationShade") || shade.Contains("StatusBar")), shade);
    Tap(0x1B); Thread.Sleep(800);
    Combo(0x5B, 0x45); Thread.Sleep(300);                          // Win+E: no debe escribir nada
    Check("Win+otra tecla no escribe en el campo", FieldText("campo_prueba")?.EndsWith("e") != true, FieldText("campo_prueba") ?? "");
    Tap(0xB3); Thread.Sleep(300);                                  // Reproducir/pausa
    Shell("am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity"); Thread.Sleep(800);

    s.Send(new Pkt { Type = 50, Des = tabletId }); // HideMouse
    Thread.Sleep(500);
    Check("HideMouse → el control vuelve al PC", LogHas("el control volvió al PC"));

    // ---------------------------------------------------------------- 8. control inverso: tablet → PC
    Console.WriteLine("8) el tablet controla el PC");
    s.Clear();
    Shell("am start --activity-clear-top --activity-single-top -n com.jesusmzb.puentemouse/.MainActivity --ez open_control true");
    Thread.Sleep(1500);
    Shell($"input swipe {sw / 2} {sh / 2} {sw / 2 + 300} {sh / 2 + 100} 300");
    Thread.Sleep(500);
    var pcMoves = s.Drain(p => p.Type == 123 && p.Flags == 0x200);
    long sumX = pcMoves.Sum(p => (long)(p.X < 0 ? p.X + 100000 : p.X - 100000));
    long sumY = pcMoves.Sum(p => (long)(p.Y < 0 ? p.Y + 100000 : p.Y - 100000));
    Check("touchpad: el dedo mueve el puntero del PC (relativo)", pcMoves.Count >= 3 && sumX > 100 && sumY > 20 && pcMoves.All(p => p.Des == HostIdPublic),
        $"{pcMoves.Count} paquetes, total {sumX},{sumY}");
    Thread.Sleep(400);
    Shell($"input tap {sw / 2} {sh / 2}");
    Thread.Sleep(600);
    var clicks = s.Drain(p => p.Type == 123 && (p.Flags == 0x201 || p.Flags == 0x202));
    Check("tocar = clic izquierdo en el PC", clicks.Count == 2 && clicks[0].Flags == 0x201 && clicks[1].Flags == 0x202, string.Join(",", clicks.Select(p => p.Flags.ToString("X"))));
    s.Clear();
    Shell("input text Hola@");
    Thread.Sleep(800);
    var ks = s.Drain(p => p.Type == 122);
    string seq = string.Join(" ", ks.Select(p => (p.KFlags & 0x80) != 0 ? "-" + p.Vk.ToString("X2") : "+" + p.Vk.ToString("X2")));
    // H mayúscula = Shift+H; @ en latinoamericano = Ctrl izq + Alt der + Q (AltGr)
    Check("teclado del tablet → teclas de Windows según el teclado del PC",
        seq.Contains("+A0 +48 -48 -A0") && seq.Contains("+4F -4F") && seq.Contains("+A2 +A5 +51 -51 -A5 -A2"), seq);
    s.Clear();
    Shell("input keyevent --duration 1300 KEYCODE_DEL");                 // mantener Borrar
    Thread.Sleep(600);
    var allKeys = s.Drain(p => p.Type == 122);
    var backs = allKeys.Where(p => p.Vk == 0x08 && (p.KFlags & 0x80) == 0).ToList();
    Check("mantener una tecla la repite en el PC", backs.Count >= 8, $"{backs.Count} pulsaciones de Retroceso; teclas: " + string.Join(" ", allKeys.Take(12).Select(p => p.Vk.ToString("X2") + ((p.KFlags & 0x80) != 0 ? "↑" : "↓"))));
    s.Send(new Pkt { Type = 121, Des = tabletId, X = 300, Y = 30000, Wheel = (int)tabletId }); // NextMachine → tablet
    Thread.Sleep(1200);
    Check("el PC devuelve el control al tablet (borde)", LogHas("el PC devuelve el control al tablet") && !Top().Contains("ControlActivity"), LastLog("devuelve"));
    Shell("input keycombination KEYCODE_CTRL_LEFT KEYCODE_ALT_LEFT KEYCODE_P");
    Thread.Sleep(1500);
    // Android no pasa las teclas inyectadas por adb al filtro de accesibilidad: el atajo se prueba con un teclado físico.
    Console.WriteLine("  [MANUAL] Ctrl+Alt+P con un teclado físico conectado al tablet" + (LogHas("Ctrl+Alt+P") ? " — funcionó" : ""));
    Shell("input keyevent KEYCODE_BACK");
    Thread.Sleep(500);
}

s.Dispose();
listener.Stop();
Console.WriteLine($"\nResultado: {pass} OK, {fail} fallos");
return fail == 0 ? 0 : 1;

// ================================================================= utilidades

string Log() => Shell("logcat -d -s MwbClient:* MwbTouch:*");
bool LogHas(string t) => Log().Contains(t);
string LastLog(string t) => Log().Split('\n').LastOrDefault(l => l.Contains(t))?.Trim() ?? "(nada)";

// La app registra la posición y el texto de su campo de prueba (uiautomator desconectaría el servicio).
(int, int)? FindNode(string desc)
{
    var m = Regex.Matches(Log(), @"campo_centro=(\d+),(\d+)").LastOrDefault();
    return m == null ? null : (int.Parse(m.Groups[1].Value), int.Parse(m.Groups[2].Value));
}

string? FieldText(string desc)
{
    var m = Regex.Matches(Log(), @"campo=\[(.*)\]").LastOrDefault();
    return m?.Groups[1].Value.TrimEnd((char)13);
}

static string Adb(string a)
{
    var sdk = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Android", "Sdk", "platform-tools", "adb.exe");
    var psi = new ProcessStartInfo(File.Exists(sdk) ? sdk : "adb", a) { RedirectStandardOutput = true, RedirectStandardError = true, StandardOutputEncoding = Encoding.UTF8 };
    using var p = Process.Start(psi)!;
    string o = p.StandardOutput.ReadToEnd();
    p.WaitForExit();
    return o;
}

// ================================================================= protocolo (como PowerToys)

static partial class Program { public const uint HostIdPublic = 424242; }

sealed class Pkt
{
    public byte[] B = new byte[64];
    int I(int o) => BitConverter.ToInt32(B, o);
    void I(int o, int v) => BitConverter.GetBytes(v).CopyTo(B, o);
    public int Type { get => B[0]; set => I(0, value); }
    public int Id { get => I(4); set => I(4, value); }
    public uint Src { get => (uint)I(8); set => I(8, (int)value); }
    public uint Des { get => (uint)I(12); set => I(12, (int)value); }
    public int X { get => I(16); set => I(16, value); }
    public int Y { get => I(20); set => I(20, value); }
    public int Wheel { get => I(24); set => I(24, value); }
    public int Flags { get => I(28); set => I(28, value); }
    public int Vk { get => I(24); set => I(24, value); }
    public int KFlags { get => I(28); set => I(28, value); }
    public uint M(int i) => (uint)I(16 + 4 * i);
    public void M(int i, uint v) => I(16 + 4 * i, (int)v);
    public string Name { get => Encoding.ASCII.GetString(B, 32, 32).Trim(); set => Encoding.ASCII.GetBytes(value.PadRight(32, ' ')[..32]).CopyTo(B, 32); }
    public bool Big => Type is 3 or 21 or 20 or 51 or 126 or 127 or 79 or 69 or 78 or 125 or 124 or 76 || (Type & 128) == 128;
}

sealed class Session : IDisposable
{
    const string HostName = "FAKEHOST";
    const uint HostId = 424242;
    readonly TcpClient c;
    readonly string key;
    readonly uint magic;
    Stream? enc, dec;
    readonly object sendLock = new();
    readonly List<Pkt> received = new();
    readonly uint[] challenge = new uint[4];
    int id = 1000;
    public volatile bool TrustedByUs;
    string? clip;
    readonly MemoryStream clipBuf = new();
    bool inClip;

    public Session(TcpClient c, string key)
    {
        this.c = c;
        this.key = key;
        magic = Get24BitHash(key);
    }

    public void Start()
    {
        c.NoDelay = true;
        var ns = c.GetStream();
        enc = GetEncryptedStream(ns);
        var r = RandomNumberGenerator.GetBytes(16);
        enc.Write(r, 0, r.Length);                      // SendOrReceiveARandomDataBlockPerInitialIV
        var hs = new Pkt { B = RandomNumberGenerator.GetBytes(64) };
        hs.Type = 126; hs.Name = HostName;
        for (int i = 0; i < 4; i++) challenge[i] = ~hs.M(i);
        for (int i = 0; i < 10; i++) Send(hs, raw: true);
        new Thread(Reader) { IsBackground = true }.Start();
    }

    void Reader()
    {
        try
        {
            dec = GetDecryptedStream(c.GetStream());
            var skip = new byte[16];
            ReadEx(dec, skip, 0, 16);
            while (true)
            {
                var buf = new byte[64];
                if (ReadEx(dec, buf, 0, 32) != 32) break;
                bool ok = Check(buf);
                if (!ok) buf[0] = 0xFF;
                var p = new Pkt { B = buf };
                if (p.Big && ReadEx(dec, buf, 32, 32) != 32) break;
                if (!ok) continue;
                if (p.Type == 126)
                {
                    var a = new Pkt { B = (byte[])buf.Clone() };
                    a.Type = 127; a.Src = 0; a.Name = HostName;
                    for (int i = 0; i < 4; i++) a.M(i, ~p.M(i));
                    Send(a, raw: true);
                    continue;
                }
                if (p.Type == 127)
                {
                    bool match = true;
                    for (int i = 0; i < 4; i++) if (p.M(i) != challenge[i]) match = false;
                    if (match) TrustedByUs = true;
                }
                if (p.Type is 124) { if (!inClip) { clipBuf.SetLength(0); inClip = true; } clipBuf.Write(buf, 16, 48); continue; }
                if (p.Type is 76 && inClip) { inClip = false; lock (received) { clip = DecodeClip(clipBuf.ToArray()); Monitor.PulseAll(received); } continue; }
                lock (received) { received.Add(p); Monitor.PulseAll(received); }
            }
        }
        catch (Exception) { }
    }

    public Pkt? WaitFor(Func<Pkt, bool> f, int ms)
    {
        var end = DateTime.Now.AddMilliseconds(ms);
        lock (received)
        {
            while (true)
            {
                var p = received.FirstOrDefault(f);
                if (p != null) { received.Remove(p); return p; }
                var left = end - DateTime.Now;
                if (left <= TimeSpan.Zero) return null;
                Monitor.Wait(received, left);
            }
        }
    }

    public void ClearClip() { lock (received) clip = null; }

    public void Clear() { lock (received) received.Clear(); }

    public List<Pkt> Drain(Func<Pkt, bool> f)
    {
        lock (received)
        {
            var l = received.Where(f).ToList();
            received.RemoveAll(p => f(p));
            return l;
        }
    }

    public string? WaitClip(int ms)
    {
        var end = DateTime.Now.AddMilliseconds(ms);
        lock (received)
        {
            while (clip == null)
            {
                var left = end - DateTime.Now;
                if (left <= TimeSpan.Zero) return null;
                Monitor.Wait(received, left);
            }
            return clip;
        }
    }

    public void Send(Pkt p, bool raw = false)
    {
        lock (sendLock)
        {
            if (!raw) p.Id = ++id;
            if (p.Src == 0) p.Src = HostId;
            var bytes = (byte[])p.B.Clone();
            bytes[3] = (byte)((magic >> 24) & 0xFF);
            bytes[2] = (byte)((magic >> 16) & 0xFF);
            bytes[1] = 0;
            for (int i = 2; i < 32; i++) bytes[1] = (byte)(bytes[1] + bytes[i]);
            enc!.Write(bytes, 0, p.Big ? 64 : 32);
        }
    }

    /** Como Clipboard.SendClipboardDataUsingTCP con el texto que arma FormHelper. */
    public void SendClipboardText(string text)
    {
        byte[] texts = Encoding.Unicode.GetBytes("TXT" + text + "{4CFF57F7-BEDD-43d5-AE8F-27A61E886F2F}");
        using var ms = new MemoryStream();
        using (var ds = new DeflateStream(ms, CompressionMode.Compress, true)) ds.Write(texts, 0, texts.Length);
        byte[] bytes = ms.GetBuffer();
        int l = bytes.Length, index = 0;
        var buf = new byte[64];
        while (true)
        {
            int len;
            if (index + 48 > l) { len = l - index; Array.Clear(buf); } else len = 48;
            Array.Copy(bytes, index, buf, 16, len);
            var p = new Pkt { B = (byte[])buf.Clone() };
            p.Type = 124; p.Des = 255; p.Src = 0;
            Send(p);
            index += 48;
            if (index >= l) break;
        }
        Send(new Pkt { Type = 76, Des = 255 });
    }

    static string? DecodeClip(byte[] data)
    {
        try
        {
            using var ms = new MemoryStream(data);
            using var ds = new DeflateStream(ms, CompressionMode.Decompress);
            using var outMs = new MemoryStream();
            ds.CopyTo(outMs);
            string st = Encoding.Unicode.GetString(outMs.ToArray());
            foreach (var t in st.Split("{4CFF57F7-BEDD-43d5-AE8F-27A61E886F2F}", StringSplitOptions.RemoveEmptyEntries))
                if (t.StartsWith("TXT")) return t[3..];
        }
        catch (Exception e) { return "ERROR " + e.Message; }
        return null;
    }

    bool Check(byte[] buf)
    {
        int m = (buf[3] << 24) + (buf[2] << 16);
        bool ok = m == (int)(magic & 0xFFFF0000);
        byte sum = 0;
        for (int i = 2; i < 32; i++) sum = (byte)(sum + buf[i]);
        if (buf[1] != sum) ok = false;
        buf[3] = buf[2] = buf[1] = 0;
        return ok;
    }

    static int ReadEx(Stream s, byte[] b, int off, int len)
    {
        int got = 0;
        while (got < len) { int n = s.Read(b, off + got, len - got); if (n <= 0) break; got += n; }
        return got;
    }

    // --- como Core/Encryption.cs (PowerToys, licencia MIT)
    static AesCryptoServiceProvider Aes()
    {
        var a = new AesCryptoServiceProvider { KeySize = 256, BlockSize = 128, Padding = PaddingMode.Zeros, Mode = CipherMode.CBC };
        a.GenerateIV();
        return a;
    }

    byte[] GenLegalKey(byte[] salt) => Rfc2898DeriveBytes.Pbkdf2(key, salt, 100000, HashAlgorithmName.SHA512, 32);

    Stream GetEncryptedStream(Stream s)
    {
        byte[] header = RandomNumberGenerator.GetBytes(32);
        s.Write(header, 0, header.Length);
        return new CryptoStream(s, Aes().CreateEncryptor(GenLegalKey(header[..16]), header[16..]), CryptoStreamMode.Write);
    }

    Stream GetDecryptedStream(Stream s)
    {
        byte[] header = new byte[32];
        s.ReadExactly(header);
        return new CryptoStream(s, Aes().CreateDecryptor(GenLegalKey(header[..16]), header[16..]), CryptoStreamMode.Read);
    }

    static uint Get24BitHash(string st)
    {
        byte[] bytes = new byte[32];
        for (int i = 0; i < 32; i++) if (i < st.Length) bytes[i] = (byte)st[i];
        var hash = SHA512.Create();
        byte[] h = hash.ComputeHash(bytes);
        for (int i = 0; i < 50000; i++) h = hash.ComputeHash(h);
        return (uint)((h[0] << 23) + (h[1] << 16) + (h[^1] << 8) + h[2]);
    }

    public void Dispose() { try { c.Close(); } catch { } }
}
