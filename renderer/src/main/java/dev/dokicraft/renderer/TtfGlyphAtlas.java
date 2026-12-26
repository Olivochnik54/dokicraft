package dev.dokicraft.renderer;

import java.awt.Color;
import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.font.LineMetrics;
import java.awt.geom.Rectangle2D;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CPU-side TTF glyph atlas shared by dialogue, menu and history rendering.
 * Glyphs are packed into RGBA pages once per (font face, weight, tint). Layout uses
 * GlyphVector positions so fractional advances and kerning are retained.
 */
public final class TtfGlyphAtlas implements AutoCloseable {
    public static final float BASE_SIZE = 112f;
    public static final int PAGE_SIZE = 1024;
    /** Each glyph is rasterized at 2x and downsampled once into the atlas. */
    public static final int RASTER_SUPERSAMPLE = 2;
    private static final int PADDING = 14;
    /** Real-size atlases bake the white alpha glyph at this multiple of the on-screen size. */
    public static final int REAL_SIZE_BAKE = 2;

    public record Glyph(int page, int x, int y, int width, int height,
                        float bearingX, float bearingY, float advance) {}
    public record Page(BufferedImage image) {}
    public record Placement(Glyph glyph, float x, float y, float advance) {}

    /** Exact source rectangle plus normalized UVs and destination size at a requested scale. */
    public record Region(int x, int y, int width, int height, int pageSize) {
        public float u0() { return x / (float) pageSize; }
        public float v0() { return y / (float) pageSize; }
        public float u1() { return (x + width) / (float) pageSize; }
        public float v1() { return (y + height) / (float) pageSize; }
        public float uWidthPixels() { return (u1() - u0()) * pageSize; }
        public float vHeightPixels() { return (v1() - v0()) * pageSize; }
        public float drawWidth(float scale) { return width * scale; }
        public float drawHeight(float scale) { return height * scale; }
    }

    private static final class MutablePage {
        final BufferedImage image = new BufferedImage(PAGE_SIZE, PAGE_SIZE, BufferedImage.TYPE_INT_ARGB);
        int cursorX = PADDING, cursorY = PADDING, rowHeight;
        Graphics2D graphics;
        MutablePage() {
            graphics = image.createGraphics();
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        }
        int[] allocate(int width, int height) {
            if (width <= 0 || height <= 0 || width + PADDING * 2 > PAGE_SIZE || height + PADDING * 2 > PAGE_SIZE)
                return null;
            if (cursorX + width + PADDING > PAGE_SIZE) {
                cursorX = PADDING;
                cursorY += rowHeight + PADDING;
                rowHeight = 0;
            }
            if (cursorY + height + PADDING > PAGE_SIZE) return null;
            int x = cursorX, y = cursorY;
            cursorX += width + PADDING;
            rowHeight = Math.max(rowHeight, height);
            return new int[]{x, y};
        }
        void closeGraphics() { if (graphics != null) { graphics.dispose(); graphics = null; } }
    }

    private final Font baseFace;
    private final Font drawFont;
    /** Pixel size the glyphs are baked at: BASE_SIZE (legacy 112 px atlas) or the real on-screen size. */
    private final float rasterSize;
    /** 1 for real-size 1x alpha atlases, RASTER_SUPERSAMPLE for the legacy hi-res atlas. */
    private final int ss;
    /** Real-size atlases add a soft, translucent outer edge so text has no pixel stairs under GL_LINEAR. */
    private final boolean softEdge;
    /**
     * Real-size atlases keep ONE white alpha glyph per character, rasterized at 2x (no per-colour copies, no
     * blur on the fill). The GPU minifies it 2x -> 1x with GL_LINEAR: razor sharp and smooth. Glyph bitmaps are
     * in 2x pixels; bearings, advances and layout stay in 1x units.
     */
    private final int bake;
    /** Common advanceX of every glitch-pool glyph (fixed cell, so glitch text never jitters). */
    private float glitchAdvance;
    private final FontRenderContext context;
    private final float ascent;
    private final int tintArgb;
    private final int outlineArgb;
    private final float outlineWidth;
    private final Map<Integer, Glyph> glyphs = new HashMap<>();
    private final Map<Integer, Integer> codePointGlyphs = new HashMap<>();
    private final List<MutablePage> mutablePages = new ArrayList<>();
    private boolean closed;
    private int revision;
    /** Fixed pool of glitch glyphs baked once at startup (no per-frame baking or atlas re-uploads). */
    public static final int GLITCH_POOL_SIZE = 64;
    private final Glyph[] glitchPool = new Glyph[GLITCH_POOL_SIZE];

    public TtfGlyphAtlas(Font face, boolean bold, boolean italic, int tintArgb) {
        this(face, bold, italic, tintArgb, 0x00000000, 0f);
    }

    /** Build fill and optional outline into one cached glyph page (no per-character multi-pass draw calls). */
    public TtfGlyphAtlas(Font face, boolean bold, boolean italic, int tintArgb,
                         int outlineArgb, float outlineWidth) {
        if (face == null) throw new IllegalArgumentException("TTF face is required");
        this.baseFace = face;
        this.tintArgb = tintArgb;
        this.outlineArgb = outlineArgb;
        this.outlineWidth = Float.isFinite(outlineWidth) ? Math.max(0f, Math.min(20f, outlineWidth)) : 0f;
        this.rasterSize = BASE_SIZE;
        this.ss = RASTER_SUPERSAMPLE;
        this.softEdge = false;
        this.bake = 1;
        int style = (bold ? Font.BOLD : Font.PLAIN) | (italic ? Font.ITALIC : Font.PLAIN);
        this.drawFont = face.deriveFont(style, BASE_SIZE);
        BufferedImage scratch = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = scratch.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            this.context = FontSpacing.FRC;
            LineMetrics metrics = drawFont.getLineMetrics("Ag", context);
            this.ascent = metrics.getAscent();
        } finally {
            graphics.dispose();
            scratch.flush();
        }
        preloadCommonGlyphs();
        bakeGlitchPool();
    }

    /**
     * Real-size 1x white-alpha atlas: glyphs are baked at {@code pixelSize} = fontSize * windowHeight / 720
     * (the true on-screen size), with TEXT_ANTIALIAS_ON, fractional metrics and a soft translucent outer edge.
     * Drawn 1:1 with GL_LINEAR there is no resampling, so text is smooth without pixel stairs.
     */
    public TtfGlyphAtlas(Font face, boolean bold, boolean italic, float pixelSize) {
        if (face == null) throw new IllegalArgumentException("TTF face is required");
        this.baseFace = face;
        this.tintArgb = 0xFFFFFFFF;
        this.outlineArgb = 0;
        this.outlineWidth = 0f;
        this.rasterSize = Float.isFinite(pixelSize) ? Math.max(4f, Math.min(512f, pixelSize)) : 24f;
        this.ss = 1;
        this.softEdge = true;
        this.bake = REAL_SIZE_BAKE;
        int style = (bold ? Font.BOLD : Font.PLAIN) | (italic ? Font.ITALIC : Font.PLAIN);
        this.drawFont = face.deriveFont(style, this.rasterSize);
        BufferedImage scratch = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = scratch.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            this.context = FontSpacing.FRC;
            LineMetrics metrics = drawFont.getLineMetrics("Ag", context);
            this.ascent = metrics.getAscent();
        } finally {
            graphics.dispose();
            scratch.flush();
        }
        preloadCommonGlyphs();
        bakeGlitchPool();
    }

    /** Faces tried, in order, for a letter the styled face lacks (e.g. Cyrillic in RifficFree-Bold). */
    private static volatile List<Font> fallbackFaces = List.of();
    public static void setFallbackFaces(List<Font> faces) { fallbackFaces = List.copyOf(faces); }

    /**
     * Cyrillic, Greek and Latin letters plus punctuation are localized text. Everything else (other scripts,
     * symbols, marks, private use) stays DDLC glitch text, which glitchtext() builds from random code points.
     */
    private static boolean isTextCodePoint(int cp) {
        if (cp == 0x2116) return true;
        Character.UnicodeScript script = Character.UnicodeScript.of(cp);
        if (Character.isLetter(cp)) return script == Character.UnicodeScript.CYRILLIC
                || script == Character.UnicodeScript.GREEK || script == Character.UnicodeScript.LATIN;
        int type = Character.getType(cp);
        return type >= Character.DASH_PUNCTUATION && type <= Character.OTHER_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION;
    }

    /** {@code primary} when it can draw {@code cp}, else the first fallback face (at the same size and style). */
    public static Font faceFor(Font primary, int cp) {
        if (primary.canDisplay(cp) || !isTextCodePoint(cp)) return primary;
        for (Font face : fallbackFaces) if (face.canDisplay(cp)) return face.deriveFont(primary.getStyle(), primary.getSize2D());
        Font dialog = new Font(Font.DIALOG, primary.getStyle(), 1).deriveFont(primary.getSize2D());
        return dialog.canDisplay(cp) ? dialog : primary;
    }

    /** Text split into runs that share one face. */
    public record FaceRun(Font face, String text) {}
    public static List<FaceRun> runs(Font primary, String text) {
        List<FaceRun> out = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        Font current = primary;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            Font face = faceFor(primary, cp);
            if (!face.equals(current) && run.length() > 0) { out.add(new FaceRun(current, run.toString())); run.setLength(0); }
            current = face;
            run.appendCodePoint(cp);
        }
        if (run.length() > 0) out.add(new FaceRun(current, run.toString()));
        return out;
    }

    private final List<Font> usedFallbacks = new ArrayList<>();
    private final Map<Long, Glyph> fallbackGlyphs = new HashMap<>();

    private Glyph fallbackFaceGlyph(Font face, int code) {
        int index = usedFallbacks.indexOf(face);
        if (index < 0) { index = usedFallbacks.size(); usedFallbacks.add(face); }
        long key = ((long) index << 32) | code;
        Glyph glyph = fallbackGlyphs.get(key);
        if (glyph == null) { glyph = rasterizeGlyph(face, code); fallbackGlyphs.put(key, glyph); }
        return glyph;
    }

    private record OutlineKey(Glyph glyph, int radius) {}
    private final Map<OutlineKey, Glyph> outlines = new HashMap<>();

    /**
     * The glyph's silhouette grown by {@code radius} (layout units), baked once as a single white mask.
     * Drawing it once gives an outline with no translucent copies stacked on each other.
     */
    public Glyph outlineGlyph(Glyph glyph, float radius) {
        if (closed || glyph == null || glyph.page() < 0 || glyph.width() <= 0 || glyph.height() <= 0) return null;
        int r = Math.max(1, Math.min(48, Math.round(radius * bake)));
        OutlineKey key = new OutlineKey(glyph, r);
        Glyph cached = outlines.get(key);
        if (cached != null) return cached;
        int pad = r + 1, w = glyph.width() + pad * 2, h = glyph.height() + pad * 2;
        BufferedImage source = mutablePages.get(glyph.page()).image;
        // 8SSEDT: offset to the nearest inked pixel, two passes.
        int far = 4096;
        int[] ox = new int[w * h], oy = new int[w * h];
        java.util.Arrays.fill(ox, far); java.util.Arrays.fill(oy, far);
        for (int y = 0; y < glyph.height(); y++)
            for (int x = 0; x < glyph.width(); x++)
                if ((source.getRGB(glyph.x() + x, glyph.y() + y) >>> 24) >= 128) { int i = (y + pad) * w + x + pad; ox[i] = 0; oy[i] = 0; }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) { near(ox, oy, w, h, x, y, -1, 0); near(ox, oy, w, h, x, y, 0, -1); near(ox, oy, w, h, x, y, -1, -1); near(ox, oy, w, h, x, y, 1, -1); }
            for (int x = w - 1; x >= 0; x--) near(ox, oy, w, h, x, y, 1, 0);
        }
        for (int y = h - 1; y >= 0; y--) {
            for (int x = w - 1; x >= 0; x--) { near(ox, oy, w, h, x, y, 1, 0); near(ox, oy, w, h, x, y, 0, 1); near(ox, oy, w, h, x, y, 1, 1); near(ox, oy, w, h, x, y, -1, 1); }
            for (int x = 0; x < w; x++) near(ox, oy, w, h, x, y, -1, 0);
        }
        BufferedImage mask = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                double d = Math.hypot(ox[y * w + x], oy[y * w + x]);
                int a = (int) Math.round(Math.max(0.0, Math.min(1.0, r + 0.5 - d)) * 255.0);
                a = Math.max(a, x >= pad && y >= pad && x < w - pad && y < h - pad
                        ? source.getRGB(glyph.x() + x - pad, glyph.y() + y - pad) >>> 24 : 0);
                if (a > 0) mask.setRGB(x, y, (a << 24) | 0xFFFFFF);
            }
        MutablePage page = mutablePages.get(mutablePages.size() - 1);
        int[] position = page.allocate(w, h);
        if (position == null) { page = newPage(); position = page.allocate(w, h); }
        if (position == null) return null;
        page.graphics.drawImage(mask, position[0] + PADDING, position[1] + PADDING, null);
        Glyph grown = new Glyph(mutablePages.size() - 1, position[0] + PADDING, position[1] + PADDING, w, h,
                glyph.bearingX() - pad / (float) bake, glyph.bearingY() - pad / (float) bake, glyph.advance());
        revision++;
        outlines.put(key, grown);
        return grown;
    }

    private static void near(int[] ox, int[] oy, int w, int h, int x, int y, int dx, int dy) {
        int nx = x + dx, ny = y + dy;
        if (nx < 0 || ny < 0 || nx >= w || ny >= h) return;
        int i = y * w + x, j = ny * w + nx, cx = ox[j] + dx, cy = oy[j] + dy;
        if (cx * cx + cy * cy < ox[i] * ox[i] + oy[i] * oy[i]) { ox[i] = cx; oy[i] = cy; }
    }

    /** Uncompressed PNG: the texture is decoded again at once, so deflating it only costs frame time. */
    public static byte[] fastPng(BufferedImage image) throws java.io.IOException {
        var writer = javax.imageio.ImageIO.getImageWritersByFormatName("png").next();
        var bytes = new java.io.ByteArrayOutputStream(image.getWidth() * image.getHeight() * 4 + 4096);
        try (var out = javax.imageio.ImageIO.createImageOutputStream(bytes)) {
            var param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(1f);
            }
            writer.setOutput(out);
            writer.write(null, new javax.imageio.IIOImage(image, null, null), param);
        } finally { writer.dispose(); }
        return bytes.toByteArray();
    }

    public Font font() { return drawFont; }
    /** Size in pixels at which this atlas's glyph bitmaps and metrics are expressed. */
    public float rasterSize() { return rasterSize; }
    public boolean realSize() { return softEdge; }
    /** Bitmap pixels per layout unit (2 for real-size atlases; quads must be drawn at 1/bakeScale). */
    public int bakeScale() { return bake; }
    public float glitchAdvance() { return glitchAdvance; }
    /** One of the GLITCH_POOL_SIZE baked glitch glyphs (all share the same advanceX). */
    public Glyph glitchGlyph(int index) {
        if (glitchPool[0] == null) bakeGlitchPool();
        return glitchPool[Math.floorMod(index, GLITCH_POOL_SIZE)];
    }
    public FontRenderContext context() { return context; }
    public float ascent() { return ascent; }
    public int pageCount() { return mutablePages.size(); }
    public int glyphCount() { return glyphs.size(); }
    public int revision() { return revision; }
    public static int rasterSupersampleFactor() { return RASTER_SUPERSAMPLE; }

    /**
     * Returns the exact source rectangle for a prewarmed glyph. Pixel coordinates are
     * intentionally kept alongside normalized UVs: Minecraft's Identifier blit overload
     * consumes source pixel coordinates, while the TextureView/Sampler overload consumes
     * normalized UVs. Mixing the two contracts samples only a 1px sliver of the glyph.
     */
    public Region region(Glyph glyph) {
        if (glyph == null || glyph.page() < 0 || glyph.width() <= 0 || glyph.height() <= 0)
            throw new IllegalArgumentException("Glyph has no atlas region");
        return new Region(glyph.x(), glyph.y(), glyph.width(), glyph.height(), PAGE_SIZE);
    }
    public List<Page> pages() {
        List<Page> result = new ArrayList<>(mutablePages.size());
        for (MutablePage page : mutablePages) result.add(new Page(page.image));
        return Collections.unmodifiableList(result);
    }

    /** A code point the font cannot draw, a combining mark, or a private-use/control symbol = glitch text. */
    private boolean isGlitchCodePoint(int cp) {
        if (cp < 0x80) return false;     // all ASCII (0x20..0x7E, 'O' included) is ordinary text, never glitch
        int type = Character.getType(cp);
        if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK || type == Character.PRIVATE_USE
                || type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED) return true;
        return faceFor(drawFont, cp) == drawFont && !drawFont.canDisplay(cp);
    }

    private static boolean isCombining(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK;
    }

    private boolean hasGlitchCodePoints(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isGlitchCodePoint(cp)) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    private Glyph poolGlyph(int cp) {
        int index = Math.floorMod(cp * 0x9E3779B1, GLITCH_POOL_SIZE);
        Glyph glyph = glitchPool[index];
        return glyph != null ? glyph : fallbackGlyph();
    }

    public List<Placement> layout(String text) {
        if (closed || text == null || text.isEmpty()) return List.of();
        if (!hasGlitchCodePoints(text)) return layoutPlain(text, 0f);
        // Normal runs keep GlyphVector kerning; glitch code points map onto the baked pool.
        List<Placement> result = new ArrayList<>(text.length());
        StringBuilder run = new StringBuilder();
        float x = 0f;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!isGlitchCodePoint(cp)) { run.appendCodePoint(cp); continue; }
            if (run.length() > 0) { x = appendRun(result, run.toString(), x); run.setLength(0); }
            Glyph glyph = poolGlyph(cp);
            float advance = isCombining(cp) ? 0f : glyph.advance();
            result.add(new Placement(glyph, x, 0f, advance));
            x += advance;
        }
        if (run.length() > 0) appendRun(result, run.toString(), x);
        return result;
    }

    private float appendRun(List<Placement> out, String run, float x) {
        List<Placement> placed = layoutPlain(run, x);
        out.addAll(placed);
        return placed.isEmpty() ? x : x + measurePlain(run);
    }

    private List<Placement> layoutPlain(String text, float offsetX) {
        List<Placement> result = new ArrayList<>(text.length());
        float penX = offsetX;
        for (FaceRun part : runs(drawFont, text)) {
            GlyphVector run = part.face().createGlyphVector(context, part.text());
            for (int i = 0; i < run.getNumGlyphs(); i++) {
                int code = run.getGlyphCode(i);
                Glyph glyph;
                if (part.face().equals(drawFont)) {
                    glyph = glyphs.get(code);
                    // Compact startup atlas: non-ASCII glyphs are rasterized on first use.
                    if (glyph == null) glyph = ensureGlyph(code);
                } else glyph = fallbackFaceGlyph(part.face(), code);
                var position = run.getGlyphPosition(i);
                var next = run.getGlyphPosition(i + 1);
                result.add(new Placement(glyph, (float) position.getX() + penX, (float) position.getY(),
                        (float) (next.getX() - position.getX())));
            }
            penX += (float) run.getGlyphPosition(run.getNumGlyphs()).getX();
        }
        return result;
    }

    public float measure(String text) {
        if (text == null || text.isEmpty()) return 0f;
        if (!hasGlitchCodePoints(text)) return measurePlain(text);
        float width = 0f;
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!isGlitchCodePoint(cp)) { run.appendCodePoint(cp); continue; }
            if (run.length() > 0) { width += measurePlain(run.toString()); run.setLength(0); }
            if (!isCombining(cp)) width += poolGlyph(cp).advance();
        }
        if (run.length() > 0) width += measurePlain(run.toString());
        return width;
    }

    private float measurePlain(String text) {
        float width = 0f;
        for (FaceRun part : runs(drawFont, text)) {
            GlyphVector run = part.face().createGlyphVector(context, part.text());
            width += (float) run.getGlyphPosition(run.getNumGlyphs()).getX();
        }
        return width;
    }

    /** Bakes exactly GLITCH_POOL_SIZE glitch glyphs (blocks, shades, symbols) once, up front. */
    private void bakeGlitchPool() {
        List<Integer> candidates = new ArrayList<>();
        for (int cp = 0x2580; cp <= 0x259F; cp++) candidates.add(cp);          // block elements
        for (int cp = 0x25A0; cp <= 0x25BF; cp++) candidates.add(cp);          // geometric shapes
        for (char c : "!@#$%^&*()?<>/\\|~[]{}=+;:0123456789".toCharArray()) candidates.add((int) c);
        Font fallback = new Font(Font.DIALOG, drawFont.getStyle(), Math.round(rasterSize)).deriveFont(rasterSize);
        int filled = 0;
        glitchAdvance = rasterSize * 0.62f;      // one fixed advanceX for all 64 glitch glyphs
        for (int cp : candidates) {
            if (filled >= GLITCH_POOL_SIZE) break;
            Font source = drawFont.canDisplay(cp) ? drawFont : fallback.canDisplay(cp) ? fallback : null;
            if (source == null) continue;
            GlyphVector vector = source.createGlyphVector(context, new String(Character.toChars(cp)));
            if (vector.getNumGlyphs() == 0) continue;
            Glyph baked = rasterizeGlyph(source, vector.getGlyphCode(0));
            // Centre the bitmap inside the fixed cell and give every glitch glyph the same advanceX.
            glitchPool[filled++] = new Glyph(baked.page(), baked.x(), baked.y(), baked.width(), baked.height(),
                    (glitchAdvance - baked.width() / (float) bake) * 0.5f, baked.bearingY(), glitchAdvance);
        }
        // Extremely small fonts: repeat what exists so the pool is always full.
        for (int i = filled; i < GLITCH_POOL_SIZE; i++) glitchPool[i] = filled > 0 ? glitchPool[i % filled] : null;
    }

    private void preloadCommonGlyphs() {
        // Keep startup warm-up deliberately compact. Latin ASCII includes digits,
        // punctuation and the glyphs used by the Team Salvato disclaimer.
        LinkedHashSet<Integer> compact = new LinkedHashSet<>();
        addRange(compact, 32, 126);       // ASCII letters, digits and punctuation
        addRange(compact, 0x2000, 0x206F); // compact general punctuation block
        for (int cp : compact) {
            // Printable ASCII is baked unconditionally, even when canDisplay() says no: such a code point
            // resolves to the font's missing-glyph code, and baking that lazily during the first frame
            // would re-upload the atlas while earlier glyphs of the same frame were already queued.
            boolean ascii = cp >= 0x20 && cp <= 0x7E;
            if (!ascii && !drawFont.canDisplay(cp)) continue;
            GlyphVector vector = drawFont.createGlyphVector(context, new String(Character.toChars(cp)));
            if (vector.getNumGlyphs() == 0) continue;
            int glyphCode = vector.getGlyphCode(0);
            codePointGlyphs.put(cp, glyphCode);
            ensureGlyph(glyphCode);
        }
        int replacement = drawFont.createGlyphVector(context, "?").getGlyphCode(0);
        ensureGlyph(replacement);
        ensureGlyph(0);   // the font's .notdef glyph, so no stray code point ever bakes mid-frame
    }

    /** True when every printable ASCII character (0x20..0x7E, including 'O') already has its glyph baked. */
    public boolean asciiWarm() {
        for (int cp = 0x20; cp <= 0x7E; cp++) {
            GlyphVector vector = drawFont.createGlyphVector(context, new String(Character.toChars(cp)));
            if (vector.getNumGlyphs() == 0 || !glyphs.containsKey(vector.getGlyphCode(0))) return false;
        }
        return true;
    }

    private static void addRange(Set<Integer> target, int first, int last) {
        for (int cp = first; cp <= last; cp++) target.add(cp);
    }

    private Glyph ensureGlyph(int glyphCode) {
        Glyph existing = glyphs.get(glyphCode);
        if (existing != null) return existing;
        Glyph baked = rasterizeGlyph(drawFont, glyphCode);
        glyphs.put(glyphCode, baked);
        return baked;
    }

    /** Rasterizes one glyph of {@code font} into the atlas without registering it under a glyph code. */
    private Glyph rasterizeGlyph(Font font, int glyphCode) {
        GlyphVector vector = font.createGlyphVector(context, new int[]{glyphCode});
        Shape glyphShape = vector.getGlyphOutline(0);
        Rectangle2D bounds = glyphShape.getBounds2D();
        float advance = (float) vector.getGlyphMetrics(0).getAdvanceX();
        if (softEdge) {
            bounds = new Rectangle2D.Double(bounds.getX() - 1.0, bounds.getY() - 1.0,
                    bounds.getWidth() + 2.0, bounds.getHeight() + 2.0);
        } else if (outlineWidth > 0.001f && ((outlineArgb >>> 24) & 255) > 0) {
            float pad = outlineWidth * 0.5f + 1.5f;
            bounds = new Rectangle2D.Double(bounds.getX() - pad, bounds.getY() - pad,
                    bounds.getWidth() + pad * 2.0, bounds.getHeight() + pad * 2.0);
        }
        int width = Math.max(0, (int) Math.ceil(bounds.getWidth() * bake));
        int height = Math.max(0, (int) Math.ceil(bounds.getHeight() * bake));
        if (width == 0 || height == 0) {
            return new Glyph(-1, 0, 0, 0, 0, (float) bounds.getX(), (float) bounds.getY(), advance);
        }
        MutablePage page = mutablePages.isEmpty() ? newPage() : mutablePages.get(mutablePages.size() - 1);
        int[] position = page.allocate(width, height);
        if (position == null) {
            page = newPage();
            position = page.allocate(width, height);
        }
        if (position == null) {
            return new Glyph(-1, 0, 0, 0, 0, (float) bounds.getX(), (float) bounds.getY(), advance);
        }
        // Rasterize the glyph and its outline into a 2x scratch image, then reduce
        // exactly once with bicubic filtering. Metrics/bearings/advance remain in
        // BASE_SIZE coordinates, so text layout is unchanged by the higher quality.
        if (softEdge) {
            // One plain white alpha fill at 2x: no rim, no blur, no colour. Copied 1:1 into the page.
            BufferedImage mask = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D mg = mask.createGraphics();
            try {
                mg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                mg.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                mg.scale(bake, bake);
                mg.setColor(Color.WHITE);
                mg.fill(AffineTransform.getTranslateInstance(-bounds.getX(), -bounds.getY()).createTransformedShape(glyphShape));
            } finally { mg.dispose(); }
            page.graphics.drawImage(mask, position[0] + PADDING, position[1] + PADDING, null);
            mask.flush();
            Glyph baked = new Glyph(mutablePages.size() - 1, position[0] + PADDING, position[1] + PADDING, width, height,
                    (float) bounds.getX(), (float) bounds.getY(), advance);
            revision++;
            return baked;
        }
        BufferedImage highResolution = new BufferedImage(width * ss, height * ss, BufferedImage.TYPE_INT_ARGB);
        Graphics2D high = highResolution.createGraphics();
        try {
            high.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            high.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            high.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            high.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            high.scale(ss, ss);
            Shape placedGlyph = AffineTransform.getTranslateInstance(-bounds.getX(), -bounds.getY())
                    .createTransformedShape(glyphShape);
            if (outlineWidth > 0.001f && ((outlineArgb >>> 24) & 255) > 0) {
                high.setColor(new Color(outlineArgb, true));
                // The Graphics2D scale also doubles this stroke in the hi-res buffer.
                high.setStroke(new BasicStroke(outlineWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                high.draw(placedGlyph);
            }
            if (softEdge) {
                // Soft, semi-transparent rim just outside the glyph edge (coverage ramp ~1.2 px).
                high.setColor(new Color(1f, 1f, 1f, 0.28f));
                high.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                high.draw(placedGlyph);
            }
            high.setColor(new Color(tintArgb, true));
            high.fill(placedGlyph);
        } finally {
            high.dispose();
        }
        page.graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        page.graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        page.graphics.drawImage(highResolution, position[0] + PADDING, position[1] + PADDING,
                width, height, null);
        highResolution.flush();
        Glyph result = new Glyph(mutablePages.size() - 1, position[0] + PADDING, position[1] + PADDING, width, height,
                (float) bounds.getX(), (float) bounds.getY(), advance);
        revision++;
        return result;
    }

    private MutablePage newPage() {
        MutablePage page = new MutablePage();
        mutablePages.add(page);
        return page;
    }

    private Glyph fallbackGlyph() {
        int replacement = drawFont.createGlyphVector(context, "?").getGlyphCode(0);
        Glyph glyph = glyphs.get(replacement);
        return glyph == null ? ensureGlyph(replacement) : glyph;
    }

    private void closePageGraphics() {
        for (MutablePage page : mutablePages) page.closeGraphics();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        closePageGraphics();
        for (MutablePage page : mutablePages) page.image.flush();
        mutablePages.clear(); outlines.clear(); glyphs.clear(); fallbackGlyphs.clear(); usedFallbacks.clear(); codePointGlyphs.clear();
    }
}
