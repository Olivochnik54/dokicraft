package dev.dokicraft.renderer;

/** Рисование в виртуальных координатах. */
public final class Draw {
    public static void rect(RenderBackend b, Stage st, float x, float y, float w, float h, int argb) {
        b.fill(Math.round(st.x(x)), Math.round(st.y(y)), Math.round(st.x(x + w)), Math.round(st.y(y + h)), argb);
    }
    public static void box(RenderBackend b, Stage st, float x, float y, float w, float h, int fill, int border, float bw) {
        rect(b, st, x, y, w, h, border);
        rect(b, st, x + bw, y + bw, w - 2 * bw, h - 2 * bw, fill);
    }
    public static void text(RenderBackend b, Stage st, String s, float x, float y, float size, int argb, boolean bold, boolean italic, boolean shadow) {
        b.text(s, st.x(x), st.y(y), size * st.scale(), argb, bold, italic, shadow);
    }
    public static void textWithFont(RenderBackend b, Stage st, String fontKey, String s, float x, float y,
                                    float size, int argb, boolean bold, boolean italic, boolean shadow) {
        b.textWithFont(fontKey, s, st.x(x), st.y(y), size * st.scale(), argb, bold, italic, shadow);
    }
    public static float width(RenderBackend b, Stage st, String s, float size, boolean bold, boolean italic) {
        return b.textWidth(s, size * st.scale(), bold, italic) / st.scale();
    }
    public static float widthWithFont(RenderBackend b, Stage st, String fontKey, String s,
                                       float size, boolean bold, boolean italic) {
        return b.textWidthWithFont(fontKey, s, size * st.scale(), bold, italic) / st.scale();
    }
    public static void centered(RenderBackend b, Stage st, String s, float cx, float y, float size, int argb, boolean bold, boolean shadow) {
        float w = width(b, st, s, size, bold, false);
        text(b, st, s, cx - w / 2f, y, size, argb, bold, false, shadow);
    }
    public static void centeredWithFont(RenderBackend b, Stage st, String fontKey, String s,
                                        float cx, float y, float size, int argb, boolean bold, boolean shadow) {
        float w = widthWithFont(b, st, fontKey, s, size, bold, false);
        textWithFont(b, st, fontKey, s, cx - w / 2f, y, size, argb, bold, false, shadow);
    }
    public static int withAlpha(int argb, float a) {
        int al = Math.round(((argb >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, a)));
        return (al << 24) | (argb & 0xFFFFFF);
    }
    public static int lerp(int c0, int c1, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int a = (int) (((c0 >>> 24) & 255) * (1 - t) + ((c1 >>> 24) & 255) * t);
        int r = (int) (((c0 >> 16) & 255) * (1 - t) + ((c1 >> 16) & 255) * t);
        int g = (int) (((c0 >> 8) & 255) * (1 - t) + ((c1 >> 8) & 255) * t);
        int bl = (int) ((c0 & 255) * (1 - t) + (c1 & 255) * t);
        return a << 24 | r << 16 | g << 8 | bl;
    }
    public static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }
    public static float easeOutCubic(float t) { t = clamp01(t); return 1f - (float) Math.pow(1f - t, 3); }
    private Draw() {}
}
