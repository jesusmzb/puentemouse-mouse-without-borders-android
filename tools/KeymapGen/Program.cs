// Genera android/app/src/main/java/com/jesusmzb/puentemouse/Keymaps.java a partir de las
// distribuciones de teclado de Windows (ToUnicodeEx), para traducir los códigos VK que
// manda Mouse Without Borders a caracteres en el tablet.
using System.Runtime.InteropServices;
using System.Text;

var layouts = new (string Name, string Klid)[] { ("LATAM", "0000080A"), ("SPAIN", "0000040A"), ("US", "00000409") };
var outPath = args.Length > 0 ? args[0] : Path.Combine("..", "..", "android", "app", "src", "main", "java", "com", "jesusmzb", "puentemouse", "Keymaps.java");

var before = new HashSet<IntPtr>(GetLayouts());
var sb = new StringBuilder();
sb.AppendLine("package com.jesusmzb.puentemouse;");
sb.AppendLine();
sb.AppendLine("// GENERADO por tools/KeymapGen (ToUnicodeEx de Windows). No editar a mano.");
sb.AppendLine("final class Keymaps {");
sb.AppendLine("    private Keymaps() { }");
sb.AppendLine();
sb.AppendLine("    /** Entradas: vk, estado (0 normal, 1 shift, 2 altgr, 3 shift+altgr), carácter, 1 si es tecla muerta. */");
foreach (var (name, klid) in layouts)
{
    IntPtr hkl = LoadKeyboardLayout(klid, 0x80 /* KLF_NOTELLSHELL */);
    var entries = new List<string>();
    var deadChars = new List<(int vk, int st, char c)>();
    for (int vk = 0x20; vk <= 0xFE; vk++)
    {
        if (vk is >= 0x60 and <= 0x6F) continue; // teclado numérico: se trata aparte
        for (int st = 0; st < 4; st++)
        {
            var (s, dead) = Translate(hkl, (uint)vk, st);
            if (s == null || s.Length != 1) continue;
            char c = s[0];
            if (c < 0x20 || c == 0x7F) continue;
            entries.Add($"0x{vk:X2},{st},0x{(int)c:X4},{(dead ? 1 : 0)}");
            if (dead) deadChars.Add((vk, st, c));
        }
    }
    sb.AppendLine($"    static final int[] {name} = {{");
    for (int i = 0; i < entries.Count; i += 6)
        sb.AppendLine("        " + string.Join(", ", entries.Skip(i).Take(6)) + ",");
    sb.AppendLine("    };");

    // composiciones: tecla muerta + letra
    var comps = new List<string>();
    string bases = "aeiouAEIOUnNyYcC ";
    foreach (var (dvk, dst, dc) in deadChars)
    {
        foreach (char b in bases)
        {
            short vks = VkKeyScanEx(b, hkl);
            if (vks == -1) continue;
            int bvk = vks & 0xFF, bst = (vks >> 8) & 1; // sólo shift
            Translate(hkl, (uint)dvk, dst, keepDead: true);
            var (r, _) = Translate(hkl, (uint)bvk, bst);
            if (r != null && r.Length == 1 && r[0] != b && r[0] >= 0x20)
                comps.Add($"0x{(int)dc:X4},0x{(int)b:X4},0x{(int)r[0]:X4}");
        }
    }
    sb.AppendLine($"    static final int[] {name}_DEAD = {{");
    for (int i = 0; i < comps.Count; i += 6)
        sb.AppendLine("        " + string.Join(", ", comps.Skip(i).Take(6)) + ",");
    sb.AppendLine("    };");
    sb.AppendLine();
    Console.WriteLine($"{name}: {entries.Count} teclas, {deadChars.Count} muertas, {comps.Count} composiciones");
    if (!before.Contains(hkl)) UnloadKeyboardLayout(hkl);
}
sb.AppendLine("}");
File.WriteAllText(outPath, sb.ToString().Replace("\r\n", "\n"));
Console.WriteLine("escrito " + Path.GetFullPath(outPath));

static (string? s, bool dead) Translate(IntPtr hkl, uint vk, int st, bool keepDead = false)
{
    var ks = new byte[256];
    if ((st & 1) != 0) { ks[0x10] = 0x80; ks[0xA0] = 0x80; }
    if ((st & 2) != 0) { ks[0x11] = 0x80; ks[0xA2] = 0x80; ks[0x12] = 0x80; ks[0xA5] = 0x80; }
    var buf = new char[8];
    uint sc = MapVirtualKeyEx(vk, 0, hkl);
    int n = ToUnicodeEx(vk, sc, ks, buf, buf.Length, 0, hkl);
    if (n < 0)
    {
        string d = new string(buf, 0, 1);
        if (!keepDead) ClearDead(hkl);
        return (d, true);
    }
    return n == 1 ? (new string(buf, 0, 1), false) : (null, false);
}

static void ClearDead(IntPtr hkl)
{
    var ks = new byte[256];
    var buf = new char[8];
    uint sc = MapVirtualKeyEx(0x20, 0, hkl);
    for (int i = 0; i < 2; i++) ToUnicodeEx(0x20, sc, ks, buf, buf.Length, 0, hkl);
}

static IntPtr[] GetLayouts()
{
    var a = new IntPtr[32];
    int n = GetKeyboardLayoutList(a.Length, a);
    return a.Take(n).ToArray();
}

[DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr LoadKeyboardLayout(string klid, uint flags);
[DllImport("user32.dll")] static extern bool UnloadKeyboardLayout(IntPtr hkl);
[DllImport("user32.dll")] static extern int GetKeyboardLayoutList(int n, IntPtr[] list);
[DllImport("user32.dll")] static extern uint MapVirtualKeyEx(uint code, uint type, IntPtr hkl);
[DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern short VkKeyScanEx(char c, IntPtr hkl);
[DllImport("user32.dll", CharSet = CharSet.Unicode)]
static extern int ToUnicodeEx(uint vk, uint sc, byte[] state, [Out] char[] buf, int cap, uint flags, IntPtr hkl);
