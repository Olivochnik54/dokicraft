package dev.dokicraft.renderer;

import dev.dokicraft.renderer.scene.ImageSource;

public final class Composite {
    public static int[] size(RenderBackend b, ImageSource src) {
        if (isCharacterComposition(src)) return new int[]{960, 960};
        if (src.w() > 0 && src.h() > 0) return new int[]{src.w(), src.h()};
        for (ImageSource.Layer l : src.layers()) { int[] s = b.imageSize(l.path()); if (s != null) return s; }
        return null;
    }

    public static void draw(RenderBackend b, ImageSource src, float x, float y, float w, float h, float alpha) {
        draw(b, src, x, y, w, h, alpha, 0f);
    }

    public static void draw(RenderBackend b, ImageSource src, float x, float y, float w, float h,
                            float alpha, float layerOverlapPx) {
        draw(b, src, x, y, w, h, alpha, layerOverlapPx, System.nanoTime() / 1e9);
    }

    static boolean hasPupils(ImageSource src) {
        return src.layers() != null && src.layers().stream()
                .anyMatch(l -> dev.dokicraft.renpy.AtlFunctions.isPupilLayer(l.path())
                        || l.path().endsWith("yuri/oneeye2.png"));
    }

    static void draw(RenderBackend b, ImageSource src, float x, float y, float w, float h,
                     float alpha, float layerOverlapPx, double time) {
        int[] size = size(b, src);
        if (size == null) return;
        if (hasPupils(src)) {
            float sx = w / size[0], sy = h / size[1];
            float overlap = Math.max(0f, layerOverlapPx);
            for (ImageSource.Layer l : src.layers()) {
                int[] ls = b.imageSize(l.path());
                if (ls == null) continue;
                float dx = 0f, dy = 0f;
                if (dev.dokicraft.renpy.AtlFunctions.isPupilLayer(l.path())) {
                    double[] drift = l.path().endsWith("yuri/eyes2.png")
                            ? dev.dokicraft.renpy.AtlFunctions.yuripupilsJitter(time)
                            : dev.dokicraft.renpy.AtlFunctions.pupilDrift(time);
                    dx = (float) drift[0];
                    if (l.path().endsWith("yuri/eyes2.png")) dy = (float) drift[1];
                    if (l.path().replace('\\', '/').endsWith("stab/6-eyes.png"))
                        dy = (float) dev.dokicraft.renpy.AtlFunctions.stab6EyesYOffset(time);
                }
                if (l.path().endsWith("yuri/oneeye2.png")) {
                    float f = (float) Math.max(0, Math.min(1, (time - 5.0) / 60.0));
                    dx = -50f * f; dy = 20f * f;
                }
                b.image(l.path(), x + (l.x() + dx) * sx - overlap * 0.5f, y + (l.y() + dy) * sy - overlap * 0.5f,
                        ls[0] * sx + overlap, ls[1] * sy + overlap, alpha);
            }
            return;
        }
        if (isCharacterComposition(src) && b.imageComposite(src.layers(), 960, 960,
                x, y, w, h, alpha)) return;
        float sx = w / size[0], sy = h / size[1];
        float overlap = Math.max(0f, layerOverlapPx);
        for (ImageSource.Layer l : src.layers()) {
            int[] ls = b.imageSize(l.path());
            if (ls == null) continue;
            float lx = x + l.x() * sx;
            float ly = y + l.y() * sy;
            float lw = ls[0] * sx;
            float lh = ls[1] * sy;
            if (overlap > 0f) {
                lx -= overlap * 0.5f;
                ly -= overlap * 0.5f;
                lw += overlap;
                lh += overlap;
            }
            b.image(l.path(), lx, ly, lw, lh, alpha);
        }
    }
    private static boolean isCharacterComposition(ImageSource src) {
        if (src == null || src.layers() == null || src.layers().isEmpty()) return false;
        if (src.w() > 960) return false;
        String folder = null;
        for (ImageSource.Layer layer : src.layers()) {
            String path = "/" + (layer.path() == null ? "" : layer.path().replace('\\', '/').toLowerCase(java.util.Locale.ROOT));
            String current = null;
            for (String character : new String[]{"sayori", "natsuki", "yuri", "monika"}) {
                if (path.contains("/images/" + character + "/")) { current = character; break; }
            }
            if (current == null) return false;
            if (folder == null) folder = current;
            else if (!folder.equals(current)) return false;
        }
        return true;
    }

    private Composite() {}
}
