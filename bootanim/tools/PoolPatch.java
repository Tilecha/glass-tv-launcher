import javax.imageio.*; import javax.imageio.stream.*; import java.awt.*; import java.awt.image.*; import java.io.*;
import java.nio.*; import java.nio.file.*; import java.util.zip.CRC32;
/** Replaces the bootloader logo (MPOOL entry 0) with a same-size JPEG: offsets stay, only two CRC32s change. */
public class PoolPatch {
    static long crc(byte[] b, int off, int len) { CRC32 c = new CRC32(); c.update(b, off, len); return c.getValue(); }
    public static void main(String[] a) throws Exception {
        byte[] p = Files.readAllBytes(Paths.get(a[0]));
        ByteBuffer bb = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN);
        int off = bb.getInt(0), len = bb.getInt(4);
        if (off != 0x118 || crc(p, off, len) != (bb.getInt(8) & 0xffffffffL) || crc(p, 0, 0x114) != (bb.getInt(0x114) & 0xffffffffL)) throw new RuntimeException("unexpected pool layout");
        // solid frame in the boot animation's background colour
        BufferedImage img = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics(); g.setColor(new Color(0x0B, 0x0D, 0x12)); g.fillRect(0, 0, 1920, 1080); g.dispose();
        ByteArrayOutputStream jo = new ByteArrayOutputStream();
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next(); ImageWriteParam wp = w.getDefaultWriteParam();
        wp.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); wp.setCompressionQuality(0.95f);
        try (ImageOutputStream io = ImageIO.createImageOutputStream(jo)) { w.setOutput(io); w.write(null, new IIOImage(img, null, null), wp); }
        byte[] j = jo.toByteArray();
        if (j.length + 4 > len) throw new RuntimeException("jpeg too big: " + j.length);
        // pad to the exact size with COM segments right after SOI (valid JPEG, decoders skip comments)
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(j, 0, 2);
        int pad = len - j.length;
        while (pad > 0) {
            int seg = Math.min(pad, 65535 + 2);
            if (pad - seg > 0 && pad - seg < 4) seg -= 4;   // leave room for one more full segment header
            int body = seg - 4;
            o.write(0xFF); o.write(0xFE); o.write(((body + 2) >> 8) & 255); o.write((body + 2) & 255);
            for (int k = 0; k < body; k++) o.write(' ');
            pad -= seg;
        }
        o.write(j, 2, j.length - 2);
        byte[] nj = o.toByteArray();
        if (nj.length != len) throw new RuntimeException("size " + nj.length + " != " + len);
        byte[] q = p.clone();
        System.arraycopy(nj, 0, q, off, len);
        ByteBuffer qb = ByteBuffer.wrap(q).order(ByteOrder.LITTLE_ENDIAN);
        qb.putInt(8, (int) crc(q, off, len));
        qb.putInt(0x114, (int) crc(q, 0, 0x114));
        // self-check: every entry still valid, nothing else changed
        for (int i = 0; i + 12 <= 0x114; i += 12) { int eo = qb.getInt(i), el = qb.getInt(i + 4); if (el > 0 && crc(q, eo, el) != (qb.getInt(i + 8) & 0xffffffffL)) throw new RuntimeException("crc fail at " + i); }
        int diff = 0; for (int i = 0; i < p.length; i++) if (p[i] != q[i] && !(i >= off && i < off + len) && !(i >= 8 && i < 12) && !(i >= 0x114 && i < 0x118)) diff++;
        if (diff != 0) throw new RuntimeException("unexpected changes: " + diff);
        Files.write(Paths.get(a[1]), q);
        Files.write(Paths.get(a[2]), nj);
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(nj));
        System.out.println("ok, logo " + back.getWidth() + "x" + back.getHeight() + ", " + nj.length + " bytes");
    }
}
