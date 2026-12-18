import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

/**
 * PC side of Glass «Удалённая помощь».
 *   java -cp zxing-core.jar HelpCli.java gen <dir>          new key: <dir>/help.txt + help.png (QR); keep help.txt secret
 *   java HelpCli.java <help.txt> <cmd> [json args] [out.jpg] send a command, print the reply (shot -> saves the JPEG)
 * Commands: info, dump, shot, tool {name,args,with_screen}, tap {x,y}, intent {action,pkg,cls,data,extras},
 *           packages, install {url}, sys {op,...}, help_off.
 */
public class HelpCli {
    static final String[] BROKERS = {"broker.emqx.io", "broker.hivemq.com", "public.cloud.shiftr.io"};
    static final SecureRandom RND = new SecureRandom();

    public static void main(String[] a) throws Exception {
        if (a[0].equals("gen")) { gen(Paths.get(a[1])); return; }
        Map<String, String> kv = new HashMap<>();
        for (String l : Files.readAllLines(Paths.get(a[0]), StandardCharsets.UTF_8)) { int i = l.indexOf('='); if (i > 0) kv.put(l.substring(0, i).trim(), l.substring(i + 1).trim()); }
        String topic = "glass/" + kv.get("help_topic");
        byte[] key = Base64.getUrlDecoder().decode(kv.get("help_key"));
        String cmd = a[1];
        String args = a.length > 2 ? a[2] : "{}";
        String id = Long.toString(System.nanoTime(), 36) + RND.nextInt(1000);
        String json = "{\"from\":\"help\",\"id\":\"" + id + "\",\"ts\":" + System.currentTimeMillis() + ",\"cmd\":\"" + cmd + "\"" + (System.getProperty("dev") != null ? ",\"dev\":\"" + System.getProperty("dev") + "\"" : "") + (args.trim().equals("{}") ? "" : "," + args.trim().substring(1, args.trim().length() - 1)) + "}";
        BlockingQueue<String> q = new LinkedBlockingQueue<>();
        List<Link> links = new ArrayList<>();
        for (String b : BROKERS) { if (System.getProperty("only") != null && !b.contains(System.getProperty("only"))) continue; try { links.add(new Link(b, topic, q)); } catch (Exception e) { System.err.println(b + ": " + e); } }
        Thread.sleep(800);
        String sealed = seal(key, json.getBytes(StandardCharsets.UTF_8));
        for (Link l : links) l.publish(sealed);
        long until = System.currentTimeMillis() + (cmd.equals("install") || cmd.equals("ask") ? 300_000 : cmd.equals("tool") ? 120_000 : 40_000);
        int got = 0; long sentAt = System.currentTimeMillis(), firstAt = sentAt;
        if (System.getProperty("all") != null) until = System.currentTimeMillis() + Long.getLong("all", 40) * 1000;
        while (System.currentTimeMillis() < until) {
            // the same message again every 4 s until answered: a device with a flaky link hears it in one of its live moments (it drops repeats by id)
            if (System.currentTimeMillis() - sentAt > 4000 && (!cmd.equals("install") || System.currentTimeMillis() - firstAt < 25_000)) {   // an updated app restarts and forgets the ids it has seen: do not install twice
                sentAt = System.currentTimeMillis(); for (Link l : links) try { l.publish(sealed); } catch (Exception e) { } }
            String s = q.poll(1, TimeUnit.SECONDS); if (s == null) continue;
            String r = open(key, s); if (r != null && r.contains("\"hello\"")) System.out.println("HELLO " + r); if (System.getProperty("debug") != null) System.err.println("got " + s.length() + " opened=" + (r != null) + " " + (r == null ? "" : r.substring(0, Math.min(160, r.length())))); if (r == null || !r.contains("\"re\":\"" + id + "\"")) continue;
            if (cmd.equals("shot") && r.contains("\"jpeg\":\"")) {
                int i = r.indexOf("\"jpeg\":\"") + 8; String b64 = r.substring(i, r.indexOf('"', i)).replace("\\/", "/");
                String out = a.length > 3 ? a[3] : "shot.jpg";
                Files.write(Paths.get(out), Base64.getDecoder().decode(b64));
                System.out.println("saved " + out + " " + r.replaceAll("\"jpeg\":\"[^\"]*\"", "\"jpeg\":\"…\""));
            } else System.out.println(r);
            if (System.getProperty("all") != null) { got++; continue; }   // several devices on one key: collect every reply until the time is up
            for (Link l : links) l.close();
            System.exit(0);
        }
        if (got > 0) System.exit(0);
        System.out.println("no reply");
        System.exit(1);
    }

    static void gen(Path dir) throws Exception {
        byte[] t = new byte[12], k = new byte[32]; RND.nextBytes(t); RND.nextBytes(k);
        StringBuilder th = new StringBuilder("help-"); for (byte b : t) th.append(String.format("%02x", b));
        String ks = Base64.getUrlEncoder().withoutPadding().encodeToString(k);
        Files.createDirectories(dir);
        Files.write(dir.resolve("help.txt"), ("help_topic=" + th + "\nhelp_key=" + ks + "\n").getBytes(StandardCharsets.UTF_8));
        // the QR picture: Android 11 lets apps read pictures from a stick, not text files
        String payload = "{\"t\":\"" + th + "\",\"k\":\"" + ks + "\"}";
        com.google.zxing.common.BitMatrix m = new com.google.zxing.qrcode.QRCodeWriter().encode(payload, com.google.zxing.BarcodeFormat.QR_CODE, 600, 600);
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(600, 600, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 600; y++) for (int x = 0; x < 600; x++) img.setRGB(x, y, m.get(x, y) ? 0 : 0xFFFFFF);
        javax.imageio.ImageIO.write(img, "png", dir.resolve("help.png").toFile());
        System.out.println("key written to " + dir);
    }

    // ---- crypto: base64url(iv12 + AES-GCM); plaintext JSON, raw-deflated when over 1200 bytes ----
    static String seal(byte[] key, byte[] plain) throws Exception {
        if (plain.length > 1200) { Deflater d = new Deflater(9, true); d.setInput(plain); d.finish(); ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] buf = new byte[4096]; while (!d.finished()) o.write(buf, 0, d.deflate(buf)); plain = o.toByteArray(); }
        byte[] iv = new byte[12]; RND.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain); byte[] all = new byte[12 + ct.length]; System.arraycopy(iv, 0, all, 0, 12); System.arraycopy(ct, 0, all, 12, ct.length);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(all);
    }
    static String open(byte[] key, String s) {
        try {
            byte[] b = Base64.getUrlDecoder().decode(s.trim());
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, b, 0, 12));
            byte[] p = c.doFinal(b, 12, b.length - 12);
            if (p.length > 0 && p[0] != '{') { Inflater inf = new Inflater(true); inf.setInput(p); ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] buf = new byte[65536]; while (!inf.finished()) { int n = inf.inflate(buf); if (n == 0 && inf.needsInput()) break; o.write(buf, 0, n); } p = o.toByteArray(); }
            return new String(p, StandardCharsets.UTF_8);
        } catch (Exception e) { return null; }
    }

    // ---- minimal MQTT 3.1.1 over TLS ----
    static class Link {
        final SSLSocket s; OutputStream o; final String topic; volatile boolean alive = true;
        Link(String host, String topic, BlockingQueue<String> q) throws Exception {
            this.topic = topic;
            boolean ws = host.contains("shiftr");
            s = (SSLSocket) SSLSocketFactory.getDefault().createSocket(); s.connect(new InetSocketAddress(host, ws ? 443 : 8883), 10000);
            javax.net.ssl.SSLParameters sp = s.getSSLParameters(); sp.setEndpointIdentificationAlgorithm("HTTPS"); s.setSSLParameters(sp); s.startHandshake();
            DataInputStream in;
            if (ws) {   // MQTT over a WebSocket on 443
                OutputStream ro = new BufferedOutputStream(s.getOutputStream()); DataInputStream ri = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                ro.write(("GET /mqtt HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: mqtt\r\n\r\n").getBytes()); ro.flush();
                StringBuilder hd = new StringBuilder(); while (!hd.toString().endsWith("\r\n\r\n")) hd.append((char) ri.read());
                if (!hd.toString().contains(" 101")) throw new IOException("ws " + hd);
                o = new OutputStream() { ByteArrayOutputStream b = new ByteArrayOutputStream();
                    public void write(int x) { b.write(x); }
                    public void flush() throws IOException { byte[] d = b.toByteArray(); b.reset(); if (d.length == 0) return; ByteArrayOutputStream f = new ByteArrayOutputStream(); f.write(0x82);
                        if (d.length < 126) f.write(0x80 | d.length); else if (d.length < 65536) { f.write(0x80 | 126); f.write(d.length >> 8); f.write(d.length & 255); } else { f.write(0x80 | 127); for (int k = 7; k >= 0; k--) f.write((int) ((((long) d.length) >> (8 * k)) & 255)); }
                        byte[] m = new byte[4]; RND.nextBytes(m); f.write(m, 0, 4); for (int k = 0; k < d.length; k++) f.write(d[k] ^ m[k & 3]); ro.write(f.toByteArray()); ro.flush(); } };
                in = new DataInputStream(new InputStream() { byte[] cur = new byte[0]; int pos = 0;
                    public int read() throws IOException { while (pos >= cur.length) { int b0 = ri.readUnsignedByte(), b1 = ri.readUnsignedByte(); long len = b1 & 127; if (len == 126) len = ri.readUnsignedShort(); else if (len == 127) len = ri.readLong();
                        byte[] d = new byte[(int) len]; ri.readFully(d); if ((b0 & 15) == 8) return -1; if ((b0 & 15) <= 2) { cur = d; pos = 0; } } return cur[pos++] & 255; } });
            } else { o = new BufferedOutputStream(s.getOutputStream()); in = new DataInputStream(new BufferedInputStream(s.getInputStream())); }
            String cid = "glass-pc-" + Integer.toHexString(RND.nextInt());
            if (ws) packet(0x10, cat(str("MQTT"), new byte[]{4, (byte) 0xC2, 0, 60}, str(cid), str("public"), str("public")));
            else packet(0x10, cat(str("MQTT"), new byte[]{4, 2, 0, 60}, str(cid)));
            packet(0x82, cat(new byte[]{0, 1}, str(topic), new byte[]{0}));
            Thread t = new Thread(() -> { try { while (alive) { int h = in.readUnsignedByte(); int len = 0, mul = 1, d; do { d = in.readUnsignedByte(); len += (d & 127) * mul; mul *= 128; } while ((d & 128) != 0);
                byte[] b = new byte[len]; in.readFully(b);
                if ((h >> 4) == 3) { int tl = ((b[0] & 255) << 8) | (b[1] & 255); int p = 2 + tl + (((h >> 1) & 3) > 0 ? 2 : 0); q.add(new String(b, p, b.length - p, StandardCharsets.UTF_8)); } } } catch (Exception e) { } });
            t.setDaemon(true); t.start();
        }
        synchronized void publish(String payload) throws IOException { packet(0x30, cat(str(topic), payload.getBytes(StandardCharsets.UTF_8))); }
        void close() { alive = false; try { s.close(); } catch (Exception e) { } }
        static byte[] str(String x) { byte[] b = x.getBytes(StandardCharsets.UTF_8); return cat(new byte[]{(byte) (b.length >> 8), (byte) b.length}, b); }
        static byte[] cat(byte[]... a) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] x : a) o.write(x, 0, x.length); return o.toByteArray(); }
        synchronized void packet(int type, byte[] body) throws IOException {
            ByteArrayOutputStream h = new ByteArrayOutputStream(); h.write(type); int n = body.length; do { int d = n % 128; n /= 128; if (n > 0) d |= 128; h.write(d); } while (n > 0);
            o.write(h.toByteArray()); o.write(body); o.flush();
        }
    }
}
