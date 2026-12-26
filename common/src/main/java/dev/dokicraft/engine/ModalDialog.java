package dev.dokicraft.engine;

import dev.dokicraft.renderer.Draw;
import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.Stage;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;
import dev.dokicraft.resources.ResourceProvider;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * screens.rpy `screen confirm` / `screen dialog`: gui/overlay/confirm.png, a gui/frame.png Frame (borders and padding
 * 40) sized to its content, a black Aller prompt, and Riffic buttons with a pink outline (vbox spacing 30, hbox 100).
 */
final class ModalDialog {
    record Rect(float x, float y, float w, float h) {
        boolean contains(float px, float py) { return px >= x && px <= x + w && py >= y && py <= y + h; }
    }
    record Layout(Rect frame, List<String> lines, List<Rect> buttons) {}

    static final String PROMPT_FONT = "gui/font/aller_rg.ttf", BUTTON_FONT = "gui/font/RifficFree-Bold.ttf";
    private static final float BORDER = 40f, SPACING = 30f, BUTTON_GAP = 100f, SIZE = 24f, LINE = 29f, BUTTON_H = 34f;

    static Layout layout(RenderBackend b, Stage st, String message, List<String> labels) {
        List<String> lines = new ArrayList<>();
        float textW = 0f;
        for (String paragraph : (message == null ? "" : message).replace("\r", "").split("\n", -1)) {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.split(" ")) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && width(b, st, PROMPT_FONT, candidate) > 1120f) {
                    lines.add(line.toString());
                    line = new StringBuilder(word);
                } else line = new StringBuilder(candidate);
            }
            lines.add(line.toString());
        }
        for (String line : lines) textW = Math.max(textW, width(b, st, PROMPT_FONT, line));
        float[] widths = new float[labels.size()];
        float buttonsW = BUTTON_GAP * Math.max(0, labels.size() - 1);
        for (int i = 0; i < labels.size(); i++) {
            widths[i] = width(b, st, BUTTON_FONT, labels.get(i)) + 16f;
            buttonsW += widths[i];
        }
        float w = Math.max(textW, buttonsW) + 2 * BORDER;
        float h = lines.size() * LINE + SPACING + BUTTON_H + 2 * BORDER;
        Rect frame = new Rect((st.vw() - w) / 2f, (st.vh() - h) / 2f, w, h);
        List<Rect> buttons = new ArrayList<>();
        float x = (st.vw() - buttonsW) / 2f, y = frame.y() + frame.h() - BORDER - BUTTON_H;
        for (float bw : widths) {
            buttons.add(new Rect(x, y, bw, BUTTON_H));
            x += bw + BUTTON_GAP;
        }
        return new Layout(frame, lines, buttons);
    }

    private static float width(RenderBackend b, Stage st, String font, String s) {
        float w = Draw.widthWithFont(b, st, font, s, SIZE, false, false);
        return w > 0f ? w : s.length() * SIZE * 0.55f;
    }

    static void render(RenderBackend b, Stage st, ResourceProvider resources, MemoryProvider derived,
                       Layout layout, List<String> labels, int focused) {
        if (!resources.exists("gui/overlay/confirm.png")
                || !b.image("gui/overlay/confirm.png", st.x(0), st.y(0), st.vw() * st.scale(), st.vh() * st.scale(), 1f))
            Draw.rect(b, st, 0, 0, st.vw(), st.vh(), 0x66FFD9E8);
        Rect f = layout.frame();
        String frame = bakeFrame(resources, derived, Math.round(f.w()), Math.round(f.h()));
        if (frame == null || !b.image(frame, st.x(f.x()), st.y(f.y()), f.w() * st.scale(), f.h() * st.scale(), 1f))
            Draw.box(b, st, f.x(), f.y(), f.w(), f.h(), 0xFFFFE6F4, 0xFFBB5599, 4f);
        b.nextLayer();   // the prompt must never be batched underneath the frame
        float y = f.y() + BORDER;
        // Same draw call as the buttons (which are known to render); Riffic if Aller cannot be loaded.
        String font = Draw.widthWithFont(b, st, PROMPT_FONT, "Aa", SIZE, false, false) > 0f ? PROMPT_FONT : BUTTON_FONT;
        for (String line : layout.lines()) {
            float x = (st.vw() - width(b, st, font, line)) / 2f;
            b.textOutlinedWithFont(font, line, st.x(x), st.y(y), SIZE * st.scale(), 0xFF000000, 0x00FFFFFF,
                    false, false, 1f, 0f);
            y += LINE;
        }
        for (int i = 0; i < labels.size(); i++) {
            Rect r = layout.buttons().get(i);
            b.textOutlinedWithFont(BUTTON_FONT, labels.get(i), st.x(r.x() + 8f), st.y(r.y() + 4f), SIZE * st.scale(),
                    0xFFFFFFFF, i == focused ? 0xFFFFAACC : 0xFFBB5599, false, false, 1f, 4f * st.scale());
        }
    }

    /** Ren'Py Frame(): corners keep their size, edges and centre stretch. Baked once per size. */
    static String bakeFrame(ResourceProvider resources, MemoryProvider derived, int w, int h) {
        String key = "derived/frame/" + w + "x" + h + ".png";
        if (derived.exists(key)) return key;
        byte[] data = resources.read("gui/frame.png").orElse(null);
        if (data == null) return null;
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(data));
            if (src == null) return null;
            int sw = src.getWidth(), sh = src.getHeight();
            int c = Math.min((int) BORDER, Math.min(Math.min(sw, sh), Math.min(w, h)) / 2);
            int[] out = new int[w * h];
            for (int y = 0; y < h; y++) {
                int sy = slice(y, h, sh, c);
                for (int x = 0; x < w; x++) out[y * w + x] = src.getRGB(slice(x, w, sw, c), sy);
            }
            derived.put(key, PngWriter.encode(w, h, out));
            return key;
        } catch (IOException e) { return null; }
    }

    private static int slice(int d, int dst, int src, int c) {
        if (d < c) return d;
        if (d >= dst - c) return src - (dst - d);
        return Math.min(src - 1, c + (int) ((long) (d - c) * Math.max(1, src - 2 * c) / Math.max(1, dst - 2 * c)));
    }

    private ModalDialog() {}
}
