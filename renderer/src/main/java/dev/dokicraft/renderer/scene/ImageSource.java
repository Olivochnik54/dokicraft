package dev.dokicraft.renderer.scene;

import java.util.List;

/** Что рисовать: файл ресурса, сплошной цвет, композиция слоёв, анимированные кадры или текст. */
public record ImageSource(String path, boolean solid, int argb, List<Layer> layers, int w, int h,
                          String text, String font, float textSize, int textColor,
                          boolean bold, boolean italic, List<String> frames, double frameDuration,
                          float opacity, String style, List<Cue> cues, boolean cueLoop) {
    public record Layer(int x, int y, String path) {}

    /** One step of an Image.atl timeline: show {@code image}, dissolve it in over {@code fade}, then hold. */
    public record Cue(ImageSource image, double hold, double fade) {}

    /** What to draw at a given time: the active cue, the cue it is dissolving over, and the mix 0..1. */
    public record CueState(ImageSource current, ImageSource previous, float mix) {}

    /** Canonical-compatible constructor (no cue timeline). */
    public ImageSource(String path, boolean solid, int argb, List<Layer> layers, int w, int h,
                       String text, String font, float textSize, int textColor,
                       boolean bold, boolean italic, List<String> frames, double frameDuration,
                       float opacity, String style) {
        this(path, solid, argb, layers, w, h, text, font, textSize, textColor, bold, italic,
                frames, frameDuration, opacity, style, null, false);
    }

    /** Animated Image.atl: a timeline of dissolving, timed frames (e.g. Yuri's weekend stages). */
    public static ImageSource cues(List<Cue> cues, boolean loop) {
        ImageSource first = cues.get(0).image();
        return new ImageSource(first.path(), first.solid(), first.argb(), first.layers(), first.w(), first.h(),
                null, null, 24f, 0xFFFFFFFF, false, false, null, 0.0, 1f, null, List.copyOf(cues), loop);
    }

    public boolean hasCues() { return cues != null && cues.size() > 1; }

    /** Timeline position -> active/previous frame and dissolve mix. */
    public CueState cueAt(double elapsed) {
        if (!hasCues()) return new CueState(this, null, 1f);
        double total = 0;
        for (Cue c : cues) total += Math.max(0, c.fade()) + Math.max(0, c.hold());
        double t = Math.max(0.0, elapsed);
        if (cueLoop && total > 0) t %= total;
        double start = 0;
        for (int i = 0; i < cues.size(); i++) {
            Cue c = cues.get(i);
            double fade = Math.max(0, c.fade()), span = fade + Math.max(0, c.hold());
            boolean last = i == cues.size() - 1;
            if (t < start + span || last) {
                ImageSource prev = i == 0 ? (cueLoop ? cues.get(cues.size() - 1).image() : null) : cues.get(i - 1).image();
                float mix = fade <= 0 || t >= start + fade ? 1f : (float) ((t - start) / fade);
                return new CueState(c.image(), mix >= 1f ? null : prev, Math.max(0f, Math.min(1f, mix)));
            }
            start += span;
        }
        return new CueState(cues.get(cues.size() - 1).image(), null, 1f);
    }

    /** Source-compatible constructor for the original file/solid/composite representation. */
    public ImageSource(String path, boolean solid, int argb, List<Layer> layers, int w, int h) {
        this(path, solid, argb, layers, w, h, null, null, 24f, 0xFFFFFFFF, false, false,
                null, 0.0, 1f, null, null, false);
    }

    /** Source-compatible constructor for fixed text displayables. */
    public ImageSource(String path, boolean solid, int argb, List<Layer> layers, int w, int h,
                       String text, String font, float textSize, int textColor,
                       boolean bold, boolean italic) {
        this(path, solid, argb, layers, w, h, text, font, textSize, textColor, bold, italic,
                null, 0.0, 1f, null, null, false);
    }

    public static ImageSource file(String path) { return new ImageSource(path, false, 0, null, 0, 0); }
    public static ImageSource solid(int argb) { return new ImageSource(null, true, argb, null, 0, 0); }
    public static ImageSource composite(int w, int h, List<Layer> layers) {
        return new ImageSource(null, false, 0, List.copyOf(layers), w, h);
    }
    public static ImageSource text(String text, String font, float size, int color, boolean bold, boolean italic) {
        return text(text, font, size, color, bold, italic, "default");
    }
    public static ImageSource text(String text, String font, float size, int color, boolean bold, boolean italic, String style) {
        return new ImageSource(null, false, 0, null, 0, 0,
                text == null ? "" : text, font, size, color, bold, italic,
                null, 0.0, 1f, style == null ? "default" : style);
    }
    public static ImageSource animatedFrames(List<String> paths, double frameDuration, float alpha) {
        return new ImageSource(null, false, 0, null, 0, 0, null, null, 24f, 0xFFFFFFFF,
                false, false, List.copyOf(paths), frameDuration, Math.max(0f, Math.min(1f, alpha)), null);
    }

    public boolean composite() { return layers != null; }
    public boolean isText() { return text != null; }
    public boolean animatedFrames() { return frames != null && !frames.isEmpty(); }
    public String frameAt(double elapsed) {
        if (!animatedFrames()) return path;
        double safeElapsed = Math.max(0.0, elapsed);
        long frame = (long) Math.floor(safeElapsed / frameDuration);
        return frames.get((int) (frame % frames.size()));
    }
}
