import javax.imageio.*;
import javax.imageio.stream.*;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.*;
import java.io.*;
import java.util.zip.*;

/**
 * Glass boot screens: bootanimation.zip (1280x720, centre frames + trim.txt, solid background around) and
 * boot0.jpg (1920x1080 static logo for the bootloader, same picture as frame 0).
 * Usage: java BootGen.java <outDir>
 */
public class BootGen {
    static final Color BG = new Color(0x0B, 0x0D, 0x12);
    static final int W = 1280, H = 720;
    static final int RX = 200, RY = 110, RW = 880, RH = 500;   // animated region (multiple of 2)
    static final int FPS = 20, FRAMES = 60, CONV = 26;          // 3 s loop, 1.3 s finale

    public static void main(String[] a) throws Exception {
        File out = new File(a.length > 0 ? a[0] : "out"); out.mkdirs();
        // frames: full-screen JPEG (the lights roam the whole screen), part0 = loop, part1 = the lights meet in one point and fade
        ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(zipBytes);
        // c: a part plays to the end of its loop even when boot is done, so part1 always starts where part0 ends
        put(z, "desc.txt", (W + " " + H + " " + FPS + "\nc 0 0 part0 #0B0D12\nc 1 0 part1 #0B0D12\n").getBytes("UTF-8"));
        for (int f = 0; f < FRAMES; f++) {
            BufferedImage full = render(1f, f / (float) FRAMES, 0f);
            put(z, String.format("part0/g%03d.jpg", f), jpg(full));
            if (f == 0) ImageIO.write(full, "png", new File(out, "preview0.png"));
            if (f == 30) ImageIO.write(full, "png", new File(out, "preview30.png"));
        }
        for (int f = 0; f < CONV; f++) {
            BufferedImage full = render(1f, 0f, (f + 1) / (float) CONV);
            put(z, String.format("part1/c%03d.jpg", f), jpg(full));
            if (f == CONV / 2) ImageIO.write(full, "png", new File(out, "previewC.png"));
        }
        z.close();
        try (FileOutputStream fo = new FileOutputStream(new File(out, "bootanimation.zip"))) { zipBytes.writeTo(fo); }
        if (true) { System.out.println("zip " + zipBytes.size() / 1024 + " KB"); return; }   // the bootloader logo is now a plain dark frame (tools/PoolPatch.java)
        // bootloader logo: 1920x1080 baseline JPEG
        BufferedImage logo = render(1.5f, 0f, 0f);
        BufferedImage rgb = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
        rgb.getGraphics().drawImage(logo, 0, 0, null);
        ImageWriter jw = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam p = jw.getDefaultWriteParam(); p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); p.setCompressionQuality(0.92f);
        try (ImageOutputStream io = ImageIO.createImageOutputStream(new File(out, "boot0.jpg"))) { jw.setOutput(io); jw.write(null, new IIOImage(rgb, null, null), p); }
        System.out.println("zip " + zipBytes.size() / 1024 + " KB");
    }

    static void put(ZipOutputStream z, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name); e.setMethod(ZipEntry.STORED); e.setSize(data.length); e.setCompressedSize(data.length);
        CRC32 c = new CRC32(); c.update(data); e.setCrc(c.getValue());
        z.putNextEntry(e); z.write(data); z.closeEntry();
    }

    static byte[] jpg(BufferedImage img) throws IOException {
        BufferedImage rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        rgb.getGraphics().drawImage(img, 0, 0, null);
        ImageWriter jw = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam p = jw.getDefaultWriteParam(); p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); p.setCompressionQuality(0.9f);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ImageOutputStream io = ImageIO.createImageOutputStream(o)) { jw.setOutput(io); jw.write(null, new IIOImage(rgb, null, null), p); }
        return o.toByteArray();
    }

    static float ease(float x) { return x < .5f ? 4 * x * x * x : 1 - (float) Math.pow(-2 * x + 2, 3) / 2; }

    /** One frame at loop phase t (0..1), in 1280x720 units scaled by s. */
    static BufferedImage render(float s, float t, float conv) {
        int w = Math.round(W * s), h = Math.round(H * s);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        hints(g);
        g.setColor(BG); g.fillRect(0, 0, w, h);
        g.scale(s, s);
        double T = t * 2 * Math.PI;
        // coloured lights roaming over the whole screen (periodic paths, so the loop is seamless);
        // in the finale they fly to the centre, shrink and melt into one bright point that fades out
        float e = ease(Math.min(1f, conv / .75f));
        double[][] path = {
            {640 + 520 * Math.cos(T), 360 + 240 * Math.sin(2 * T)},
            {640 + 520 * Math.cos(T + 2.1), 360 + 240 * Math.sin(2 * T + 3.1)},
            {640 + 520 * Math.cos(T + 4.2), 360 + 240 * Math.sin(2 * T + 6.2)},
            {640 + 420 * Math.cos(-T + 1.0), 360 + 200 * Math.sin(-3 * T + 1.5)}};
        Color[] col = {new Color(0xFF, 0x7A, 0x4D), new Color(0x6B, 0x8C, 0xFF), new Color(0xF0, 0xB4, 0x8A), new Color(0xB3, 0x6B, 0xFF)};
        float[] rad = {230, 210, 180, 150};
        for (int i = 0; i < 4; i++) {
            double x = path[i][0] + (640 - path[i][0]) * e, y = path[i][1] + (360 - path[i][1]) * e;
            float r = rad[i] * (1 - .8f * e);
            int al = Math.round(150 + 60 * e);
            if (conv > .75f) al = Math.round(al * (1 - (conv - .75f) / .25f));
            blob(g, x, y, r, col[i], al);
        }
        if (conv > .5f) {   // the point where they meet
            float k = conv < .8f ? (conv - .5f) / .3f : 1 - (conv - .8f) / .2f;
            blob(g, 640, 360, 40 + 30 * k, new Color(255, 240, 225), Math.round(255 * Math.max(0, k)));
        }
        g.dispose();

        // no card: a thin wordmark that the light passes through, and a hairline with a gliding spark
        float cx = 640, cy = 360;
        g = img.createGraphics(); hints(g);
        g.scale(s, s);
        g.setComposite(AlphaComposite.SrcOver.derive(Math.max(0f, 1f - conv * 2.2f)));
        Font font;
        try { font = Font.createFont(Font.TRUETYPE_FONT, new File("fonts/Manrope-200.ttf")).deriveFont(132f); }
        catch (Exception ex) { throw new RuntimeException(ex); }
        java.util.Map<java.awt.font.TextAttribute, Object> at = new java.util.HashMap<>();
        at.put(java.awt.font.TextAttribute.TRACKING, 0.06f);
        font = font.deriveFont(at);
        java.awt.font.GlyphVector gv = font.createGlyphVector(g.getFontRenderContext(), "Glass");
        Rectangle2D vb = gv.getVisualBounds();
        float tx = (float) (cx - vb.getWidth() / 2 - vb.getX()), ty = (float) (cy - 10 - vb.getHeight() / 2 - vb.getY());
        Shape text = gv.getOutline(tx, ty);
        // soft glow behind the letters
        for (int k = 0; k < 6; k++) { g.setColor(new Color(255, 236, 214, 7)); g.setStroke(new BasicStroke(18 - k * 3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)); g.draw(text); }
        g.setPaint(new GradientPaint(0, ty - 120, new Color(255, 255, 255, 250), 0, ty + 10, new Color(226, 232, 245, 225)));
        g.fill(text);
        // light sweep through the letters once per loop
        float sw = -260 + ease(t) * 1800;
        g.setClip(text);
        AffineTransform keep = g.getTransform();
        g.rotate(Math.toRadians(18), cx, cy);
        g.setPaint(new LinearGradientPaint(new Point2D.Float(sw - 70, 0), new Point2D.Float(sw + 70, 0),
            new float[]{0f, .5f, 1f}, new Color[]{new Color(255, 214, 170, 0), new Color(255, 214, 170, 255), new Color(255, 214, 170, 0)}));
        g.fillRect(-400, -400, 2200, 1600);
        g.setTransform(keep);
        g.setClip(null);

        // hairline loader
        float lx = cx - 130, ly = cy + 84, lw = 260;
        g.setColor(new Color(255, 255, 255, 34));
        g.fill(new Rectangle2D.Float(lx, ly - 0.75f, lw, 1.5f));
        float bx = lx + ease(t) * lw, tail = 90;
        g.setPaint(new LinearGradientPaint(new Point2D.Float(bx - tail, 0), new Point2D.Float(bx + .1f, 0),
            new float[]{0f, 1f}, new Color[]{new Color(255, 255, 255, 0), new Color(255, 255, 255, 235)}));
        g.setClip(new Rectangle2D.Float(lx, ly - 2, lw, 4));
        g.fill(new Rectangle2D.Float(bx - tail, ly - 0.75f, tail, 1.5f));
        g.setClip(null);
        float glow = 1f - Math.abs(2 * t - 1) * .7f;
        g.setPaint(new RadialGradientPaint(new Point2D.Float(bx, ly), 12, new float[]{0f, 1f},
            new Color[]{new Color(255, 230, 200, Math.round(220 * glow)), new Color(255, 230, 200, 0)}));
        g.fill(new Ellipse2D.Float(bx - 12, ly - 12, 24, 24));
        g.dispose();

        return img;
    }

    static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
    }

    static void blob(Graphics2D g, double x, double y, float r, Color c, int a) {
        g.setPaint(new RadialGradientPaint(new Point2D.Double(x, y), r, new float[]{0f, .55f, 1f},
            new Color[]{new Color(c.getRed(), c.getGreen(), c.getBlue(), a), new Color(c.getRed(), c.getGreen(), c.getBlue(), a / 3), new Color(c.getRed(), c.getGreen(), c.getBlue(), 0)}));
        g.fill(new Ellipse2D.Double(x - r, y - r, r * 2, r * 2));
    }

    /** Separable box blur, 3 passes (close to gaussian). */
    static BufferedImage blur(BufferedImage src, int r) {
        int w = src.getWidth(), h = src.getHeight();
        int[] a = src.getRGB(0, 0, w, h, null, 0, w), b = new int[a.length];
        for (int k = 0; k < 3; k++) { box(a, b, w, h, r, true); box(b, a, w, h, r, false); }
        BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        o.setRGB(0, 0, w, h, a, 0, w);
        return o;
    }

    static void box(int[] s, int[] d, int w, int h, int r, boolean hor) {
        int len = hor ? w : h, lines = hor ? h : w;
        for (int l = 0; l < lines; l++) {
            long sr = 0, sg = 0, sb = 0; int n = 2 * r + 1;
            for (int k = -r; k <= r; k++) { int c = s[idx(l, Math.min(len - 1, Math.max(0, k)), w, hor)]; sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255; }
            for (int i = 0; i < len; i++) {
                d[idx(l, i, w, hor)] = 0xFF000000 | ((int) (sr / n) << 16) | ((int) (sg / n) << 8) | (int) (sb / n);
                int out = s[idx(l, Math.max(0, i - r), w, hor)], in = s[idx(l, Math.min(len - 1, i + r + 1), w, hor)];
                sr += ((in >> 16) & 255) - ((out >> 16) & 255); sg += ((in >> 8) & 255) - ((out >> 8) & 255); sb += (in & 255) - (out & 255);
            }
        }
    }

    static int idx(int line, int i, int w, boolean hor) { return hor ? line * w + i : i * w + line; }

    static void feather(BufferedImage img, float s) {
        int w = img.getWidth(), h = img.getHeight();
        float x0 = RX * s, y0 = RY * s, x1 = (RX + RW) * s, y1 = (RY + RH) * s, f = 70 * s;
        int bg = BG.getRGB();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float d = Math.min(Math.min(x - x0, x1 - 1 - x), Math.min(y - y0, y1 - 1 - y));
            float k = Math.max(0f, Math.min(1f, d / f));
            if (k >= 1f) continue;
            k = k * k * (3 - 2 * k);
            int c = img.getRGB(x, y);
            int r = Math.round(((bg >> 16) & 255) * (1 - k) + ((c >> 16) & 255) * k);
            int gg = Math.round(((bg >> 8) & 255) * (1 - k) + ((c >> 8) & 255) * k);
            int b = Math.round((bg & 255) * (1 - k) + (c & 255) * k);
            img.setRGB(x, y, 0xFF000000 | (r << 16) | (gg << 8) | b);
        }
    }
}
