import java.nio.*; import java.nio.file.*; import java.util.zip.CRC32;
public class Pool {
    static long crc(byte[] b, int off, int len) { CRC32 c = new CRC32(); c.update(b, off, len); return c.getValue(); }
    public static void main(String[] a) throws Exception {
        byte[] p = Files.readAllBytes(Paths.get(a[0]));
        ByteBuffer bb = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN);
        int tableEnd = 0x118;
        for (int i = 0; i + 12 <= 0x114; i += 12) {
            long off = bb.getInt(i) & 0xffffffffL, len = bb.getInt(i + 4) & 0xffffffffL, c = bb.getInt(i + 8) & 0xffffffffL;
            String ok = len > 0 && off + len <= p.length ? (crc(p, (int) off, (int) len) == c ? "CRC OK" : String.format("crc32=%08x", crc(p, (int) off, (int) len))) : "";
            System.out.printf("%3x: off=%6x len=%6x crc=%08x %s%n", i, off, len, c, ok);
        }
        long tc = bb.getInt(0x114) & 0xffffffffL;
        System.out.printf("table word @114 = %08x, crc32(0..114)=%08x crc32(0..110)=%08x%n", tc, crc(p, 0, 0x114), crc(p, 0, 0x110));
    }
}
