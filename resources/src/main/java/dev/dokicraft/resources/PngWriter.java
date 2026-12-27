package dev.dokicraft.resources;

import java.io.ByteArrayOutputStream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

public final class PngWriter {
    public static byte[] encode(int w, int h, int[] argb) {
        return encode(w, h, argb, 6);
    }
    public static byte[] encode(int w, int h, int[] argb, int level) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});
        byte[] ihdr = new byte[13];
        put32(ihdr, 0, w); put32(ihdr, 4, h); ihdr[8] = 8; ihdr[9] = 6;
        chunk(out, "IHDR", ihdr);
        byte[] raw = new byte[h * (1 + w * 4)];
        int k = 0;
        for (int y = 0; y < h; y++) {
            raw[k++] = 0;
            for (int x = 0; x < w; x++) {
                int c = argb[y * w + x];
                raw[k++] = (byte) (c >> 16); raw[k++] = (byte) (c >> 8); raw[k++] = (byte) c; raw[k++] = (byte) (c >>> 24);
            }
        }
        Deflater d = new Deflater(level);
        d.setInput(raw); d.finish();
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        while (!d.finished()) z.write(buf, 0, d.deflate(buf));
        d.end();
        chunk(out, "IDAT", z.toByteArray());
        chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }
    private static void chunk(ByteArrayOutputStream o, String type, byte[] data) {
        byte[] len = new byte[4]; put32(len, 0, data.length); o.writeBytes(len);
        byte[] t = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        o.writeBytes(t); o.writeBytes(data);
        CRC32 c = new CRC32(); c.update(t); c.update(data);
        byte[] crc = new byte[4]; put32(crc, 0, (int) c.getValue()); o.writeBytes(crc);
    }
    private static void put32(byte[] b, int o, int v) { b[o] = (byte) (v >>> 24); b[o + 1] = (byte) (v >>> 16); b[o + 2] = (byte) (v >>> 8); b[o + 3] = (byte) v; }
    private PngWriter() {}
}
