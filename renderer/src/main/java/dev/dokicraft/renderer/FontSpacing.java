package dev.dokicraft.renderer;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.font.GlyphVector;
import java.awt.font.FontRenderContext;
import java.util.Locale;

public final class FontSpacing {
    private FontSpacing() {}

    public static final FontRenderContext FRC = new FontRenderContext(null,
            java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);

    public static boolean compactAllerSpaces(String fontKey) {
        if (fontKey == null) return false;
        String normalized = fontKey.replace('\\', '/').toLowerCase(Locale.ROOT);
        return normalized.endsWith("aller_rg.ttf") || normalized.endsWith("aller_bd.ttf");
    }

    public static float measure(Graphics2D graphics, String text, boolean compactSpaces) {
        if (text == null || text.isEmpty()) return 0f;
        Font font = graphics.getFont();
        return advance(font, FRC, text);
    }

    public static void draw(Graphics2D graphics, String text, float x, float baseline,
                            boolean compactSpaces) {
        if (text == null || text.isEmpty()) return;
        Font font = graphics.getFont();
        drawRun(graphics, font, text, x, baseline);
    }

    public static float measure(FontMetrics metrics, String text, boolean compactSpaces) {
        if (text == null || text.isEmpty()) return 0f;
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
