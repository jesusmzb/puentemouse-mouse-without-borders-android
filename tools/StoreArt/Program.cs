// Genera los gráficos de Google Play (icono 512x512 y gráfico de funciones 1024x500)
// con la misma figura que el icono adaptativo (android/app/src/main/res/drawable/ic_launcher_foreground.xml).
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Text;

var outDir = args.Length > 0 ? args[0] : Path.Combine("..", "..", "play");
Directory.CreateDirectory(outDir);
var brand = Color.FromArgb(0x1E, 0x5B, 0xD8);
var dark = Color.FromArgb(0x0B, 0x1F, 0x4A);

// Dibuja el símbolo en coordenadas del icono (108x108) escalado a 'size' con origen (ox, oy).
void Symbol(Graphics g, float ox, float oy, float size)
{
    float k = size / 108f;
    PointF P(float x, float y) => new(ox + x * k, oy + y * k);
    using var white = new SolidBrush(Color.White);
    // tablet: rectángulo redondeado con hueco
    using (var path = RoundRect(ox + 36 * k, oy + 34 * k, 42 * k, 40 * k, 6 * k))
    {
        path.AddRectangle(new RectangleF(ox + 43 * k, oy + 40 * k, 28 * k, 28 * k));
        path.FillMode = FillMode.Alternate;
        g.FillPath(white, path);
    }
    // puntero
    var arrow = new[] { P(30, 44), P(30, 70), P(36.5f, 64), P(41, 74), P(45.5f, 72), P(41, 62.5f), P(50, 62.5f) };
    g.FillPolygon(white, arrow);
    using var pen = new Pen(dark, 1.6f * k) { LineJoin = LineJoin.Round };
    g.DrawPolygon(pen, arrow);
}

GraphicsPath RoundRect(float x, float y, float w, float h, float r)
{
    var p = new GraphicsPath();
    p.AddArc(x, y, 2 * r, 2 * r, 180, 90);
    p.AddArc(x + w - 2 * r, y, 2 * r, 2 * r, 270, 90);
    p.AddArc(x + w - 2 * r, y + h - 2 * r, 2 * r, 2 * r, 0, 90);
    p.AddArc(x, y + h - 2 * r, 2 * r, 2 * r, 90, 90);
    p.CloseFigure();
    return p;
}

Graphics Prep(Bitmap b)
{
    var g = Graphics.FromImage(b);
    g.SmoothingMode = SmoothingMode.AntiAlias;
    g.TextRenderingHint = TextRenderingHint.AntiAliasGridFit;
    g.PixelOffsetMode = PixelOffsetMode.HighQuality;
    return g;
}

// icono 512: Google Play aplica su propia máscara; fondo completo, sin transparencia
using (var b = new Bitmap(512, 512))
using (var g = Prep(b))
{
    g.Clear(brand);
    // el símbolo ocupa la zona central (como en el icono adaptativo, algo más grande)
    Symbol(g, -60, -60, 632);
    b.Save(Path.Combine(outDir, "icon-512.png"), System.Drawing.Imaging.ImageFormat.Png);
}

// gráfico de funciones 1024x500
using (var b = new Bitmap(1024, 500))
using (var g = Prep(b))
{
    using (var bg = new LinearGradientBrush(new Rectangle(0, 0, 1024, 500), brand, Color.FromArgb(0x12, 0x3C, 0x9C), 20f))
        g.FillRectangle(bg, 0, 0, 1024, 500);
    Symbol(g, 600, 40, 420);
    using var white = new SolidBrush(Color.White);
    using var soft = new SolidBrush(Color.FromArgb(225, 255, 255, 255));
    using var title = new Font("Segoe UI Semibold", 64, FontStyle.Bold, GraphicsUnit.Pixel);
    using var sub = new Font("Segoe UI", 30, GraphicsUnit.Pixel);
    using var small = new Font("Segoe UI", 20, GraphicsUnit.Pixel);
    g.DrawString("PuenteMouse", title, white, 60, 140);
    g.DrawString("El mouse y el teclado de tu PC,\nahora en tu tablet", sub, soft, 64, 235);
    g.DrawString("Compatible con Mouse Without Borders de PowerToys", small, soft, 66, 360);
    b.Save(Path.Combine(outDir, "feature-graphic.png"), System.Drawing.Imaging.ImageFormat.Png);
}
Console.WriteLine("gráficos en " + Path.GetFullPath(outDir));
