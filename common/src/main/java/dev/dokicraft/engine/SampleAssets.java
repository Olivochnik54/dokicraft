package dev.dokicraft.engine;

import dev.dokicraft.engine.audio.WavDecoder;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Полностью процедурные тестовые ресурсы (оригинальные): фоны, два персонажа, музыка и звук. Без AWT. */
public final class SampleAssets {
    public static final String SCRIPT_PATH = "sample/script.rpy";

    public static MemoryProvider provider() {
        MemoryProvider p = new MemoryProvider("sample");
        p.put("images/bg classroom.png", classroom());
        p.put("images/bg garden.png", garden());
        p.put("images/hana happy.png", character(0xFFFF8FBE, 0xFFFFE0CC, 0xFFFFC8E0, true, true));
        p.put("images/hana sad.png", character(0xFFFF8FBE, 0xFFFFE0CC, 0xFFFFC8E0, false, false));
        p.put("images/ren normal.png", character(0xFF4A86D8, 0xFFF6D7BC, 0xFF3B3355, true, false));
        p.put("images/ren smile.png", character(0xFF4A86D8, 0xFFF6D7BC, 0xFF3B3355, true, true));
        p.put("audio/theme.wav", WavDecoder.encode(theme(), 22050));
        p.put("audio/chime.wav", WavDecoder.encode(chime(), 22050));
        try (InputStream in = SampleAssets.class.getResourceAsStream("/dokicraft/sample/script.rpy")) {
            if (in != null) p.put(SCRIPT_PATH, in.readAllBytes());
        } catch (IOException ignored) { }
        return p;
    }

    public static String script() {
        return provider().read(SCRIPT_PATH).map(b -> new String(b, StandardCharsets.UTF_8)).orElse("label start:\n    \"Sample script missing.\"\n    return\n");
    }

    // ----------------------------------------------------------- холст
    private static final class C {
        final int w, h; final int[] px;
        C(int w, int h) { this.w = w; this.h = h; px = new int[w * h]; }
        void set(int x, int y, int c) { if (x >= 0 && y >= 0 && x < w && y < h) px[y * w + x] = c; }
        void rect(int x0, int y0, int x1, int y1, int c) { for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) set(x, y, c); }
        void ellipse(double cx, double cy, double rx, double ry, int c) {
            for (int y = (int) (cy - ry); y <= cy + ry; y++) for (int x = (int) (cx - rx); x <= cx + rx; x++) {
                double dx = (x - cx) / rx, dy = (y - cy) / ry; if (dx * dx + dy * dy <= 1) set(x, y, c);
            }
        }
        void arc(double cx, double cy, double r, double a0, double a1, int th, int c) {
            for (double a = a0; a <= a1; a += 0.5 / r) { int x = (int) (cx + Math.cos(Math.toRadians(a)) * r), y = (int) (cy + Math.sin(Math.toRadians(a)) * r); rect(x, y, x + th, y + th, c); }
        }
        void vgrad(int top, int bottom, int y0, int y1) {
            for (int y = y0; y < y1; y++) { float t = (y - y0) / (float) Math.max(1, y1 - y0 - 1); int c = mix(top, bottom, t); for (int x = 0; x < w; x++) set(x, y, c); }
        }
        byte[] png() { return PngWriter.encode(w, h, px); }
    }
    private static int mix(int a, int b, float t) {
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t), g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t), bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private static byte[] classroom() {
        C c = new C(1280, 720);
        c.vgrad(0xFFFDEBD0, 0xFFF2C9A0, 0, 520);
        c.rect(0, 520, 1280, 720, 0xFFB98863);
        for (int i = 0; i < 1280; i += 160) c.rect(i, 520, i + 3, 720, 0xFF9C6E4D);
        c.rect(120, 90, 520, 360, 0xFF7A5A3E); c.rect(132, 102, 508, 348, 0xFF9BD3F5);   // окно
        c.ellipse(420, 200, 60, 38, 0xFFFFFFFF); c.ellipse(350, 220, 45, 28, 0xFFFFFFFF);
        c.rect(318, 102, 324, 348, 0xFF7A5A3E);
        c.rect(780, 120, 1180, 330, 0xFF3F6B54); c.rect(780, 120, 1180, 128, 0xFFD2B48C); // доска
        for (int i = 0; i < 4; i++) c.rect(160 + i * 280, 560, 360 + i * 280, 590, 0xFF8A5C3B);
        return c.png();
    }

    private static byte[] garden() {
        C c = new C(1280, 720);
        c.vgrad(0xFF3B2F6B, 0xFFFFA97A, 0, 470);
        c.ellipse(900, 390, 70, 70, 0xFFFFE9A8);
        c.rect(0, 470, 1280, 720, 0xFF3F8F5A);
        c.vgrad(0xFF3F8F5A, 0xFF2A6B42, 470, 720);
        for (int i = 0; i < 5; i++) { int x = 120 + i * 260; c.rect(x - 14, 330, x + 14, 500, 0xFF5B3A29); c.ellipse(x, 300, 95, 90, 0xFF2F7D4F); c.ellipse(x - 40, 340, 60, 55, 0xFF39935C); }
        for (int i = 0; i < 40; i++) { int x = (i * 97) % 1280, y = 520 + (i * 53) % 180; c.ellipse(x, y, 6, 6, i % 2 == 0 ? 0xFFFF9EC8 : 0xFFFFF0A0); }
        return c.png();
    }

    private static byte[] character(int outfit, int skin, int hair, boolean eyesOpen, boolean smile) {
        C c = new C(360, 640);
        int dark = 0xFF3A2A3F;
        c.ellipse(180, 190, 112, 118, hair);                               // волосы сзади
        c.rect(130, 270, 230, 320, skin);                                  // шея
        c.ellipse(180, 460, 130, 190, outfit);                             // тело
        c.rect(50, 640 - 140, 310, 640, outfit);
        c.ellipse(180, 205, 92, 100, skin);                                // лицо
        c.ellipse(180, 120, 100, 62, hair); c.rect(88, 105, 272, 150, hair); // чёлка
        for (int i = 0; i < 5; i++) c.ellipse(100 + i * 40, 150, 24, 30, hair);
        if (eyesOpen) { c.ellipse(138, 215, 13, 18, dark); c.ellipse(222, 215, 13, 18, dark); c.ellipse(142, 209, 5, 6, 0xFFFFFFFF); c.ellipse(226, 209, 5, 6, 0xFFFFFFFF); }
        else { c.arc(138, 205, 16, 20, 160, 4, dark); c.arc(222, 205, 16, 20, 160, 4, dark); c.ellipse(150, 245, 5, 9, 0xFF8FD0FF); }
        c.ellipse(112, 250, 16, 9, mix(skin, 0xFFFF7B9C, 0.5f)); c.ellipse(248, 250, 16, 9, mix(skin, 0xFFFF7B9C, 0.5f));
        if (smile) c.arc(180, 262, 26, 20, 160, 4, dark); else c.arc(180, 300, 24, 200, 340, 4, dark);
        return c.png();
    }

    // ----------------------------------------------------------- звук
    private static short[] theme() {
        int rate = 22050; double[] notes = {261.63, 329.63, 392.00, 523.25, 392.00, 329.63, 293.66, 392.00};
        int per = rate / 2; short[] s = new short[per * notes.length];
        for (int n = 0; n < notes.length; n++) for (int i = 0; i < per; i++) {
            double t = i / (double) rate, env = Math.min(1, i / 400.0) * Math.exp(-2.2 * t) * Math.min(1, (per - i) / 400.0);
            double v = Math.sin(2 * Math.PI * notes[n] * t) * 0.6 + Math.sin(2 * Math.PI * notes[n] * 2 * t) * 0.2;
            s[n * per + i] = (short) (v * env * 9000);
        }
        return s;
    }
    private static short[] chime() {
        int rate = 22050; short[] s = new short[rate / 2];
        for (int i = 0; i < s.length; i++) { double t = i / (double) rate; s[i] = (short) (Math.sin(2 * Math.PI * 988 * t) * Math.exp(-7 * t) * 12000); }
        return s;
    }
    private SampleAssets() {}
}
