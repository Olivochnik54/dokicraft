package dev.dokicraft.renderer;

import dev.dokicraft.renderer.scene.ImageSource;

import java.util.List;

/**
 * Единственная точка контакта рендерера с платформой. Fabric-модуль реализует этот интерфейс
 * поверх GuiGraphicsExtractor; для NeoForge достаточно написать другую реализацию.
 * Все размеры — в пикселях экрана (GUI-координаты).
 */
public interface RenderBackend {
    int width();
    int height();
    void fill(int x1, int y1, int x2, int y2, int argb);
    /** Рисует изображение по ключу ресурса. Возвращает false, если изображение недоступно. */
    boolean image(String key, float x, float y, float w, float h, float alpha);
    /**
     * Draws a texture after baking the requested opacity into its pixel alpha channel.
     * Used for opaque source formats (notably DDLC's JPG noise frames) where a GPU tint
     * may be unavailable or ignored by a platform extraction pipeline.
     */
    default boolean imageWithAlphaTexture(String key, float x, float y, float w, float h, float alpha) {
        return image(key, x, y, w, h, alpha);
    }
    /** Размер изображения в пикселях или null. */
    int[] imageSize(String key);
    /**
     * Platform hook for CPU-baked sprite-layer groups. Implementations should draw the
     * layers into one transparent canvas before scaling; false requests the legacy fallback.
     */
    default boolean imageComposite(List<ImageSource.Layer> layers, int canvasWidth, int canvasHeight,
                                   float x, float y, float width, float height, float alpha) {
        return false;
    }
    /** Draw a file texture after rotation/tile/additive effects have been baked by the platform. */
    default boolean imageTransformed(String key, float x, float y, float width, float height,
                                     float alpha, float rotationDegrees, int xTiles, int yTiles,
                                     float additive) {
        return image(key, x, y, width, height, alpha);
    }
    /** Same transform pipeline for a CPU-composited character or CG. */
    default boolean imageCompositeTransformed(List<ImageSource.Layer> layers, int canvasWidth, int canvasHeight,
                                              float x, float y, float width, float height, float alpha,
                                              float rotationDegrees, int xTiles, int yTiles, float additive) {
        return imageComposite(layers, canvasWidth, canvasHeight, x, y, width, height, alpha);
    }
    /** y — верх строки; sizePx — желаемая высота шрифта в пикселях экрана. */
    void text(String s, float x, float y, float sizePx, int argb, boolean bold, boolean italic, boolean shadow);
    float textWidth(String s, float sizePx, boolean bold, boolean italic);

    /** Платформа может отрисовать текст локальным TTF/OTF; по умолчанию используется шрифт платформы. */
    default void textWithFont(String fontKey, String s, float x, float y, float sizePx,
                              int argb, boolean bold, boolean italic, boolean shadow) {
        text(s, x, y, sizePx, argb, bold, italic, shadow);
    }

    default void textOutlinedWithFont(String fontKey, String s, float x, float y, float sizePx,
                                      int fillArgb, int outlineArgb, boolean bold, boolean italic,
                                      float alpha) {
        textOutlinedWithFont(fontKey, s, x, y, sizePx, fillArgb, outlineArgb,
                bold, italic, alpha, Math.max(0.75f, sizePx / 22f));
    }

    /** Draws a true multi-ring outline; outlineWidthPx is measured in physical screen pixels. */
    default void textOutlinedWithFont(String fontKey, String s, float x, float y, float sizePx,
                                      int fillArgb, int outlineArgb, boolean bold, boolean italic,
                                      float alpha, float outlineWidthPx) {
        int outline = (Math.max(0, Math.min(255, Math.round(((outlineArgb >>> 24) & 255) * alpha))) << 24)
                | (outlineArgb & 0x00FFFFFF);
        int fill = (Math.max(0, Math.min(255, Math.round(((fillArgb >>> 24) & 255) * alpha))) << 24)
                | (fillArgb & 0x00FFFFFF);
        float thickness = Math.max(0.5f, Math.min(8f, outlineWidthPx));
        int rings = Math.max(1, (int) Math.ceil(thickness / 1.0f));
        int samples = Math.max(12, (int) Math.ceil(2.0 * Math.PI * thickness / 1.25));
        for (int ring = 1; ring <= rings; ring++) {
            float radius = thickness * ring / rings;
            for (int sample = 0; sample < samples; sample++) {
                double angle = 2.0 * Math.PI * sample / samples;
                float dx = (float) (Math.cos(angle) * radius);
                float dy = (float) (Math.sin(angle) * radius);
                textWithFont(fontKey, s, x + dx, y + dy, sizePx, outline, bold, italic, false);
            }
        }
        textWithFont(fontKey, s, x, y, sizePx, fill, bold, italic, false);
    }

    default float textWidthWithFont(String fontKey, String s, float sizePx, boolean bold, boolean italic) {
        return textWidth(s, sizePx, bold, italic);
    }

    /** Everything drawn after this call is composited above everything drawn before it. */
    default void nextLayer() {}

    /** Bakes a whole line's glyphs and outlines at once, so the reveal never re-uploads the font atlas. */
    default void prepareText(String fontKey, String text, float sizePx, boolean bold, boolean italic,
                             float outlineWidthPx) {}

    /** Rotates everything drawn until {@link #popRotation()} around a screen point (`show layer ... rotate`). */
    default void pushRotation(float degrees, float centerX, float centerY) {}
    default void popRotation() {}
}
