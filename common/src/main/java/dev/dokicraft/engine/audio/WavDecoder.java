package dev.dokicraft.engine.audio;

import java.io.IOException;

/** Разбор PCM16 WAV без javax.sound. */
public final class WavDecoder {
    public record Pcm(short[] samples, int channels, int sampleRate) {}

    public static Pcm decode(byte[] b) throws IOException {
        if (b.length < 44 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F') throw new IOException("Not a RIFF/WAV file");
        int p = 12, ch = 0, rate = 0, bits = 0;
        while (p + 8 <= b.length) {
            String id = new String(b, p, 4, java.nio.charset.StandardCharsets.US_ASCII);
            int len = le32(b, p + 4); int body = p + 8;
            if (id.equals("fmt ")) { int fmt = le16(b, body); ch = le16(b, body + 2); rate = le32(b, body + 4); bits = le16(b, body + 14);
                if (fmt != 1 && fmt != 0xFFFE) throw new IOException("Only PCM WAV is supported"); }
            else if (id.equals("data")) {
                if (bits != 16) throw new IOException("Only 16-bit WAV is supported");
                int n = Math.min(len, b.length - body) / 2; short[] s = new short[n];
                for (int i = 0; i < n; i++) s[i] = (short) le16(b, body + i * 2);
                return new Pcm(s, ch, rate);
            }
            p = body + len + (len & 1);
        }
        throw new IOException("WAV without data chunk");
    }
    private static int le16(byte[] b, int o) { return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8; }
    private static int le32(byte[] b, int o) { return le16(b, o) | le16(b, o + 2) << 16; }

    /** Кодирование (для процедурных тестовых звуков). */
    public static byte[] encode(short[] s, int rate) {
        byte[] out = new byte[44 + s.length * 2];
        put(out, 0, "RIFF"); le(out, 4, 36 + s.length * 2); put(out, 8, "WAVE"); put(out, 12, "fmt "); le(out, 16, 16);
        out[20] = 1; out[22] = 1; le(out, 24, rate); le(out, 28, rate * 2); out[32] = 2; out[34] = 16;
        put(out, 36, "data"); le(out, 40, s.length * 2);
        for (int i = 0; i < s.length; i++) { out[44 + i * 2] = (byte) s[i]; out[45 + i * 2] = (byte) (s[i] >> 8); }
        return out;
    }
    private static void put(byte[] b, int o, String s) { for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i); }
    private static void le(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }
    private WavDecoder() {}
}
