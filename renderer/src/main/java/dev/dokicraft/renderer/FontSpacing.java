package dev.dokicraft.renderer;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.font.GlyphVector;
import java.awt.font.FontRenderContext;
import java.util.Locale;

/** Float-precision typography helpers for local DDLC fonts. */
public final class FontSpacing {
    private FontSpacing() {}

    /**
     * The single FontRenderContext used for measuring AND laying out text: anti-aliased with fractional
     * metrics, so advanceX of every glyph and space is an unrounded float. Measuring with a default
     * Graphics2D (integer metrics) while drawing with fractional advances is what doubled/glued spaces.
     */
    public static final FontRenderContext FRC = new FontRenderContext(null,
            java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);

    /** The bundled Aller Regular font is rendered with its exact fractional GlyphVector advances. */
    public static boolean compactAllerSpaces(String fontKey) {
        if (fontKey == null) return false;
        String normalized = fontKey.replace('\\', '/').toLowerCase(Locale.ROOT);
        return normalized.endsWith("aller_rg.ttf") || normalized.endsWith("aller_bd.ttf");
    }

    /** Measures with the active FontRenderContext and retains fractional glyph advances. */
    public static float measure(Graphics2D graphics, String text, boolean compactSpaces) {
        if (text == null || text.isEmpty()) return 0f;
        Font font = graphics.getFont();
        // A single GlyphVector already exposes each glyph's exact advanceWidth.
        // Splitting runs and manually inserting a space previously changed that width.
        return advance(font, FRC, text);
    }

    /** Draws the same float-advance glyph runs used by measure(Graphics2D,...). */
    public static void draw(Graphics2D graphics, String text, float x, float baseline,
                            boolean compactSpaces) {
        if (text == null || text.isEmpty()) return;
        Font font = graphics.getFont();
        // Draw the complete run so AWT applies the same unrounded glyph positions
        // that measure() used, including the actual advanceWidth of each blank.
        drawRun(graphics, font, text, x, baseline);
    }

    /** Backward-compatible integer-metrics overloads for older tests/callers. */
    public static float measure(FontMetrics metrics, String text, boolean compactSpaces) {
        if (text == null || text.isEmpty()) return 0f;
        // Keep this compatibility overload consistent with the float-precision API.
        return advance(metrics.getFont(), FRC, text);
    }

    public static void draw(Graphics2D graphics, FontMetrics metrics, String text,
                            int x, int baseline, boolean compactSpaces) {
        draw(graphics, text, x, baseline, compactSpaces);
    }

    private static float advance(Font font, Graphics2D graphics, String text) {
        return advance(font, graphics.getFontRenderContext(), text);
    }

    private static float advance(Font font, FontRenderContext context, String text) {
        if (text.isEmpty()) return 0f;
        GlyphVector glyphs = font.createGlyphVector(context, text);
        return (float) glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX();
    }

    private static void drawRun(Graphics2D graphics, Font font, String text, float x, float baseline) {
        if (text.isEmpty()) return;
        GlyphVector glyphs = font.createGlyphVector(FRC, text);
        graphics.drawGlyphVector(glyphs, x, baseline);
    }
}
