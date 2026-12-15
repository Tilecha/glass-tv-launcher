import javax.imageio.*; import javax.imageio.stream.*; import java.awt.*; import java.awt.image.*; import java.io.*;
/** A plain 1920x1080 frame in the boot animation's colour (#0B0D12) for the bootloader logo; the installer pads it to the slot size. */
public class DarkLogo { public static void main(String[] a) throws Exception {
    BufferedImage img = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics(); g.setColor(new Color(0x0B, 0x0D, 0x12)); g.fillRect(0, 0, 1920, 1080); g.dispose();
    ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next(); ImageWriteParam wp = w.getDefaultWriteParam();
    wp.setCompressionMode(ImageWriteParam.MODE_EXPLICIT); wp.setCompressionQuality(0.95f);
    try (ImageOutputStream io = ImageIO.createImageOutputStream(new File(a[0]))) { w.setOutput(io); w.write(null, new IIOImage(img, null, null), wp); }
    System.out.println(new File(a[0]).length());
} }
