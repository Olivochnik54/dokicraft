package dev.dokicraft.renderer;

import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;
import dev.dokicraft.resources.PngWriter;
import dev.dokicraft.resources.ResourceProvider;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;

final class NebulaWindow {
    private static final int PIXELS_X = 160, PIXELS_Y = 90, FRAMES_PER_SECOND = 30, SHRINK = 8;
    private static final float WIDTH = 1280f, HEIGHT = 720f;

    private record Plane(int width, int height, byte[] value) {
        float at(int x, int y) {
            return x < 0 || y < 0 || x >= width * 3 || y >= height ? 0f
                    : (value[y * width + x % width] & 255) / 255f;
        }

        float smooth(float x, float y) {
            float px = x - 0.5f, py = y - 0.5f;
            int left = (int) Math.floor(px), top = (int) Math.floor(py);
            float fx = px - left, fy = py - top;
            float upper = at(left, top) * (1f - fx) + at(left + 1, top) * fx;
            float lower = at(left, top + 1) * (1f - fx) + at(left + 1, top + 1) * fx;
            return upper * (1f - fy) + lower * fy;
        }
    }

    private ResourceProvider resources;
    private Plane mask, maskb;

    void setResources(ResourceProvider next) {
        if (next == resources) return;
        resources = next;
        mask = null;
        maskb = null;
    }

    private Plane load(String path) {
        if (resources == null) return null;
        var bytes = resources.read(path);
        if (bytes.isEmpty()) return null;
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes.get()));
            if (image == null) return null;
            int w = image.getWidth() / SHRINK, h = image.getHeight() / SHRINK;
            if (w == 0 || h == 0) return null;
            int shift = image.getColorModel().hasAlpha() ? 24 : 16;
            byte[] value = new byte[w * h];
            int[] block = new int[SHRINK * SHRINK];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    image.getRGB(x * SHRINK, y * SHRINK, SHRINK, SHRINK, block, 0, SHRINK);
                    int sum = 0;
                    for (int pixel : block) sum += (pixel >>> shift) & 255;
                    value[y * w + x] = (byte) (sum / block.length);
                }
            return new Plane(w, h, value);
        } catch (IOException e) {
            return null;
        }
    }

    static float dissolve(float control, double complete, int ramp) {
        double multiplier = 256.0 / ramp;
        return (float) Math.max(0.0, Math.min(1.0, (control + complete * (1.0 + 1.0 / multiplier) - 1.0) * multiplier));
    }

    boolean draw(RenderBackend b, Stage st, Sprite s, double clock) {
        String name = s.name == null || s.name.isEmpty() ? "" : s.name.get(0);
        boolean flipped = name.equals("room_mask2");
        if (!flipped && !name.equals("room_mask")) return false;
        if (mask == null) mask = load("images/cg/monika/mask.png");
        if (maskb == null) maskb = load("images/cg/monika/maskb.png");
        if (mask == null || maskb == null) return true;
        double age = Math.max(0.0, clock - s.atlStart);
        Transform effective = s.transform.at(age);
        Transform.Placement place = effective.place(st.vw(), st.vh(), (int) WIDTH, (int) HEIGHT, false);
        float width = number(effective.props.get("xsize"), 320f);
        float height = number(effective.props.get("ysize"), 180f);
        float opacity = s.alpha(clock) * place.alpha();
        if (opacity <= 0f) return true;
        double pulse = Math.pow(Math.sin(age / 8.0), 64) * 0.5;
        long frame = (long) Math.floor(age * FRAMES_PER_SECOND + (flipped ? 0.5 : 0.0));
        double time = frame / (double) FRAMES_PER_SECOND;
        long version = frame * 512L + Math.round(opacity * 255f);
        Plane under = mask, over = maskb;
        b.dynamicImage("nebula/" + s.tag, version, () -> paint(under, over, time, flipped, opacity),
                st.x(place.x()), st.y(place.y()), width * st.scale(), height * st.scale());
        return true;
    }

    private static byte[] paint(Plane mask, Plane maskb, double age, boolean flipped, float opacity) {
        double pulse = Math.pow(Math.sin(age / 8.0), 64) * 0.5;
        float shift = (float) (((-age * 50.0) % (WIDTH * 2) + WIDTH * 2) % (WIDTH * 2) - WIDTH * 2);
        int[] pixels = new int[PIXELS_X * PIXELS_Y];
        float travel = shift / SHRINK;
        for (int row = 0; row < PIXELS_Y; row++) {
            for (int column = 0; column < PIXELS_X; column++) {
                float x = column + 0.5f;
                if (flipped) x = PIXELS_X - x;
                float under = mask.smooth(x - travel, row + 0.5f);
                float over = maskb.smooth(x + PIXELS_X / 2f, row + 0.5f);
                float control = over + under * (1f - over);
                float orange = dissolve(control, 0.10 + pulse, 32);
                float white = dissolve(control, 0.03 + pulse, 16);
                float alpha = white + orange * (1f - white);
                if (alpha <= 0f) continue;
                float share = Math.min(1f, white / alpha);
                int a = Math.round(Math.min(1f, alpha * opacity) * 255f);
                pixels[row * PIXELS_X + column] = a << 24 | 0xFF0000
                        | Math.round(96 + 159 * share) << 8 | Math.round(255 * share);
            }
        }
        return PngWriter.encode(PIXELS_X, PIXELS_Y, pixels, 0);
    }

    private static float number(Object value, float fallback) {
        return value instanceof Number n ? n.floatValue() : fallback;
    }
}
