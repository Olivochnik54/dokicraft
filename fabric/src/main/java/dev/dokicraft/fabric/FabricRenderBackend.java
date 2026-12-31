package dev.dokicraft.fabric;

import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.FontSpacing;
import dev.dokicraft.renderer.TtfGlyphAtlas;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.platform.NativeImage;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

final class FabricRenderBackend implements RenderBackend, AutoCloseable {
    private static final String ALLER_REGULAR_FONT = "gui/font/aller_rg.ttf";
    private static final String ALLER_BOLD_FONT = "gui/font/aller_bd.ttf";
    private static final String RIFFIC_BOLD_FONT = "gui/font/rifficfree-bold.ttf";
    private static final String HALOGEN_FONT = "gui/font/halogen.ttf";
    private static final int MAX_UI_TEXT_CODE_POINTS = 256;
    private static final int MAX_TEXT_RASTER_WIDTH = 16_384;
    private static final int MAX_TEXT_RASTER_HEIGHT = 4_096;
    private static final long MAX_TEXT_RASTER_PIXELS = 16_777_216L;
    private record TextKey(String font, String text, int size10, int pixelScale100,
                            int argb, boolean bold, boolean italic, boolean shadow) {}
    private record TextEntry(Identifier id, float drawWidth, float drawHeight,
                              int textureWidth, int textureHeight, float advance,
                              float topOffset, long bytes) {}
    private record GlyphAtlasKey(String font, int style, int pixelSize) {}
    private static final class UploadedGlyphAtlas implements AutoCloseable {
        final TtfGlyphAtlas atlas;
        final java.util.List<Identifier> textures = new java.util.ArrayList<>();
        final java.util.List<Integer> pageRevisions = new java.util.ArrayList<>();
        int uploadedRevision;
        UploadedGlyphAtlas(TtfGlyphAtlas atlas) { this.atlas = atlas; }
        @Override public void close() {
            atlas.close();
            for (Identifier id : textures) Minecraft.getInstance().getTextureManager().release(id);
        }
    }

    private GuiGraphicsExtractor g;
    private Font font;
    private String defaultFontKey;
    private final Set<String> warnedMissingFonts = new HashSet<>();
    private int w, h;
    private float pixelScale = 1f;
    private long textCacheBytes;
    private final TextureCache tex;
    private final Map<String, java.awt.Font> fontFaces = new LinkedHashMap<>();
    private final Map<TextKey, TextEntry> textCache = new LinkedHashMap<>(128, 0.75f, true);
    private final Map<GlyphAtlasKey, UploadedGlyphAtlas> glyphAtlases = new LinkedHashMap<>(8, 0.75f, true);
    private int textTextureCounter;
    private boolean uiGlyphAtlasesWarmed;
    private static final int MAX_TEXT_TEXTURES = 128;
    private static final long MAX_TEXT_TEXTURE_BYTES = 48L * 1024L * 1024L;
    private static final int TEXT_SUPERSAMPLE = 4;

    FabricRenderBackend(TextureCache tex) { this.tex = tex; }

    void prewarm(String defaultFontKey) {
        this.defaultFontKey = defaultFontKey;
        refreshPixelScale();
        warmUiGlyphAtlases();
    }

    private final java.util.List<Identifier> retiredTextures = new java.util.ArrayList<>();
    private record DynamicTextureEntry(Identifier id, long version) {}
    private final java.util.Map<String, DynamicTextureEntry> dynamicTextures = new java.util.HashMap<>();

    private static final int DYNAMIC_WIDTH = 160, DYNAMIC_HEIGHT = 90;
    private record PendingImage(long version, java.util.concurrent.CompletableFuture<NativeImage> image) {}
    private final java.util.Map<String, PendingImage> pendingImages = new java.util.HashMap<>();
    private final java.util.concurrent.ExecutorService imageWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "dokicraft-image-worker");
                thread.setDaemon(true);
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                return thread;
            });

    @Override public boolean dynamicImage(String key, long version, java.util.function.Supplier<byte[]> png,
                                          float x, float y, float width, float height) {
        DynamicTextureEntry entry = dynamicTextures.get(key);
        PendingImage pending = pendingImages.get(key);
        if (pending != null && pending.image().isDone()) {
            pendingImages.remove(key);
            if (!pending.image().isCompletedExceptionally()) {
                Identifier id = Identifier.fromNamespaceAndPath("dokicraft", "font/dynamic_" + (textTextureCounter++));
                SmoothDynamicTexture texture = new SmoothDynamicTexture(() -> "dokicraft dynamic image",
                        pending.image().join());
                Minecraft.getInstance().getTextureManager().register(id, texture);
                if (entry != null) retiredTextures.add(entry.id());
                entry = new DynamicTextureEntry(id, pending.version());
                dynamicTextures.put(key, entry);
            }
            pending = null;
        }
        if (pending == null && (entry == null || entry.version() != version)) {
            pendingImages.put(key, new PendingImage(version, java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return NativeImage.read(new ByteArrayInputStream(png.get()));
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }, imageWorker)));
        }
        if (entry == null) return true;
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(entry.id());
        if (texture == null || texture.getTextureView() == null || texture.getSampler() == null) return false;
        g.pose().pushMatrix();
        try {
            g.pose().translate(x, y);
            g.pose().scale(width / DYNAMIC_WIDTH, height / DYNAMIC_HEIGHT);
            g.blit(texture.getTextureView(), texture.getSampler(), 0, 0, DYNAMIC_WIDTH, DYNAMIC_HEIGHT,
                    0f, 1f, 0f, 1f);
        } finally {
            g.pose().popMatrix();
        }
        return true;
    }

    private void releaseRetiredTextures() {
        if (retiredTextures.isEmpty()) return;
        for (Identifier id : retiredTextures) Minecraft.getInstance().getTextureManager().release(id);
        retiredTextures.clear();
    }

    void begin(GuiGraphicsExtractor g, Font font, int w, int h, String defaultFontKey) {
        releaseRetiredTextures();
        this.g = g; this.font = font; this.w = w; this.h = h;
        this.defaultFontKey = defaultFontKey;
        refreshPixelScale();
        warmUiGlyphAtlases();
    }

    private void refreshPixelScale() {
        var window = Minecraft.getInstance().getWindow();
        float measured = window.getPixelDensity() * Math.max(1, window.getGuiScale());
        this.pixelScale = Float.isFinite(measured) ? Math.max(1f, Math.min(16f, measured)) : 1f;
    }

    @Override public int width() { return w; }
    @Override public int height() { return h; }

    @Override public void nextLayer() { g.nextStratum(); }

    @Override public void pushRotation(float degrees, float centerX, float centerY) {
        g.pose().pushMatrix();
        g.pose().translate(centerX, centerY);
        g.pose().rotate((float) Math.toRadians(degrees));
        g.pose().translate(-centerX, -centerY);
    }

    @Override public void popRotation() { g.pose().popMatrix(); }

    @Override public void fill(int x1, int y1, int x2, int y2, int argb) { g.fill(x1, y1, x2, y2, argb); }

    @Override public void clip(int x0, int y0, int x1, int y1) { g.enableScissor(x0, y0, x1, y1); }

    @Override public void unclip() { g.disableScissor(); }

    private static final Object INVERT_PIPELINE = findInvertPipeline();

    private static Object findInvertPipeline() {
        try {
            return Class.forName("net.minecraft.client.renderer.RenderPipelines").getField("GUI_INVERT").get(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    @Override public void invert(int x0, int y0, int x1, int y1) {
        if (INVERT_PIPELINE == null) return;
        try {
            for (java.lang.reflect.Method method : g.getClass().getMethods()) {
                if (!method.getName().equals("fill")) continue;
                Class<?>[] types = method.getParameterTypes();
                if (types.length != 6 || !types[0].isInstance(INVERT_PIPELINE)
                        || !java.util.Arrays.stream(types, 1, 6).allMatch(type -> type == int.class)) continue;
                method.invoke(g, INVERT_PIPELINE, x0, y0, x1, y1, -1);
                return;
            }
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            return;
        }
    }

    @Override public boolean image(String key, float x, float y, float width, float height, float alpha) {
        if (alpha <= 0f) return true;
        return drawEntry(tex.get(key), x, y, width, height, Math.min(1f, alpha));
    }

    @Override public boolean imageMirrored(String key, float x, float y, float width, float height, float alpha) {
        if (alpha <= 0f) return true;
        TextureCache.Entry entry = tex.get(key);
        if (entry == null || width <= 0f || height <= 0f) return false;
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(entry.id());
        if (texture == null || texture.getTextureView() == null || texture.getSampler() == null) return false;
        g.pose().pushMatrix();
        try {
            g.pose().translate(x, y);
            g.pose().scale(width / Math.max(1f, entry.w()), height / Math.max(1f, entry.h()));
            g.blit(texture.getTextureView(), texture.getSampler(), 0, 0, entry.w(), entry.h(), 1f, 0f, 0f, 1f);
        } finally {
            g.pose().popMatrix();
        }
        return true;
    }

    @Override public boolean imageTransformed(String key, float x, float y, float width, float height,
                                              float alpha, float rotationDegrees, int xTiles, int yTiles,
                                              float additive) {
        TextureCache.Entry entry = tex.getTransformed(key, rotationDegrees, xTiles, yTiles, additive);
        return drawEntry(entry, x, y, width, height, alpha);
    }

    @Override public boolean imageCompositeTransformed(java.util.List<dev.dokicraft.renderer.scene.ImageSource.Layer> layers,
                                                       int canvasWidth, int canvasHeight, float x, float y,
                                                       float width, float height, float alpha, float rotationDegrees,
                                                       int xTiles, int yTiles, float additive) {
        TextureCache.Entry entry = tex.getCompositeTransformed(layers, canvasWidth, canvasHeight,
                rotationDegrees, xTiles, yTiles, additive);
        return drawEntry(entry, x, y, width, height, alpha);
    }

    private boolean drawEntry(TextureCache.Entry entry, float x, float y, float width, float height, float alpha) {
        if (entry == null || alpha <= 0f) return entry != null;
        if (alpha >= 0.999f) return drawSmoothEntry(entry, x, y, width, height);
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        return blitTintedEntry(entry, x, y, width, height, (a << 24) | 0xFFFFFF);
    }

    private boolean drawSmoothEntry(TextureCache.Entry entry, float x, float y, float width, float height) {
        if (entry == null || width <= 0f || height <= 0f) return false;
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(entry.id());
        if (texture == null || texture.getTextureView() == null || texture.getSampler() == null) return false;
        g.pose().pushMatrix();
        try {
            g.pose().translate(x, y);
            g.pose().scale(width / Math.max(1f, entry.w()), height / Math.max(1f, entry.h()));
            g.blit(texture.getTextureView(), texture.getSampler(), 0, 0, entry.w(), entry.h(),
                    0f, 1f, 0f, 1f);
        } finally {
            g.pose().popMatrix();
        }
        return true;
    }

    private boolean blitTintedEntry(TextureCache.Entry entry, float x, float y, float width, float height, int tint) {
        if (entry == null || width <= 0f || height <= 0f) return false;
        g.pose().pushMatrix();
        try {
            g.pose().translate(x, y);
            g.pose().scale(width / Math.max(1f, entry.w()), height / Math.max(1f, entry.h()));
            g.blit(RenderPipelines.GUI_TEXTURED, entry.id(), 0, 0, 0f, 0f,
                    entry.w(), entry.h(), entry.w(), entry.h(), tint);
        } finally {
            g.pose().popMatrix();
        }
        return true;
    }

    @Override public boolean imageComposite(java.util.List<dev.dokicraft.renderer.scene.ImageSource.Layer> layers,
                                            int canvasWidth, int canvasHeight, float x, float y,
                                            float width, float height, float alpha) {
        TextureCache.Entry entry = tex.getComposite(layers, canvasWidth, canvasHeight);
        return drawEntry(entry, x, y, width, height, alpha);
    }

    @Override public boolean imageWithAlphaTexture(String key, float x, float y, float width, float height, float alpha) {
        return image(key, x, y, width, height, alpha);
    }

    @Override public int[] imageSize(String key) {
        TextureCache.Entry e = tex.get(key);
        return e == null ? null : new int[]{e.w(), e.h()};
    }

    private boolean blitTextTexture(TextEntry entry, float x, float y) {
        AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(entry.id());
        if (texture == null || texture.getTextureView() == null || texture.getSampler() == null) return false;
        float dx = Math.round(x * pixelScale) / pixelScale;
        float dy = Math.round((y - entry.topOffset()) * pixelScale) / pixelScale;
        g.pose().pushMatrix();
        try {
            g.pose().translate(dx, dy);
            g.pose().scale(1f / pixelScale, 1f / pixelScale);
            g.blit(texture.getTextureView(), texture.getSampler(),
                    0, 0, entry.textureWidth(), entry.textureHeight(), 0f, 1f, 0f, 1f);
        } finally {
            g.pose().popMatrix();
        }
        return true;
    }

    private static Component styled(String s, boolean bold, boolean italic) {
        return Component.literal(s).withStyle(Style.EMPTY.withBold(bold).withItalic(italic));
    }

    @Override public void text(String s, float x, float y, float sizePx, int argb, boolean bold, boolean italic, boolean shadow) {
        s = safeUiText(s);
        if (defaultFontKey != null && !defaultFontKey.isBlank()) {
            if (!drawWithFont(defaultFontKey, s, x, y, sizePx, argb, bold, italic, shadow)) {
                warnMissingFont(defaultFontKey);
            }
            return;
        }
        drawMinecraftText(s, x, y, sizePx, argb, bold, italic, shadow);
    }

    private void drawMinecraftText(String s, float x, float y, float sizePx, int argb,
                                   boolean bold, boolean italic, boolean shadow) {
        float scale = sizePx / font.lineHeight;
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        g.pose().scale(scale, scale);
        g.text(font, styled(s, bold, italic), 0, 0, argb, shadow);
        g.pose().popMatrix();
    }

    @Override public float textWidth(String s, float sizePx, boolean bold, boolean italic) {
        s = safeUiText(s);
        if (defaultFontKey != null && !defaultFontKey.isBlank()) {
            java.awt.Font face = fontFace(defaultFontKey);
            if (face == null) { warnMissingFont(defaultFontKey); return 0f; }
            return measureFont(face, s, sizePx, bold, italic, FontSpacing.compactAllerSpaces(defaultFontKey));
        }
        return font.width(styled(s, bold, italic)) * (sizePx / font.lineHeight);
    }

    @Override public void textWithFont(String fontKey, String s, float x, float y, float sizePx,
                                       int argb, boolean bold, boolean italic, boolean shadow) {
        s = safeUiText(s);
        String selected = fontKey == null || fontKey.isBlank() ? defaultFontKey : fontKey;
        if (selected != null && !selected.isBlank()) {
            if (!drawWithFont(selected, s, x, y, sizePx, argb, bold, italic, shadow)) {
                warnMissingFont(selected);
                if (defaultFontKey != null && !defaultFontKey.isBlank()) return;
            } else return;
        }
        drawMinecraftText(s, x, y, sizePx, argb, bold, italic, shadow);
    }

    private boolean drawWithFont(String fontKey, String s, float x, float y, float sizePx,
                                 int argb, boolean bold, boolean italic, boolean shadow) {
        if (s == null || s.isEmpty() || sizePx <= 0) return true;
        if (shadow) {
            int alpha = Math.min(80, (argb >>> 24) & 255);
            int shadowArgb = (alpha << 24);
            drawGlyphRun(fontKey, s, x + Math.max(0.55f, sizePx * 0.035f),
                    y + Math.max(0.55f, sizePx * 0.035f), sizePx, shadowArgb, bold, italic, 0, 0f);
        }
        return drawGlyphRun(fontKey, s, x, y, sizePx, argb, bold, italic, 0, 0f);
    }

    @Override public void textOutlinedWithFont(String fontKey, String s, float x, float y, float sizePx,
                                               int fillArgb, int outlineArgb, boolean bold, boolean italic,
                                               float alpha, float outlineWidthPx) {
        String safe = safeUiText(s);
        String selected = fontKey == null || fontKey.isBlank() ? defaultFontKey : fontKey;
        if (selected == null || selected.isBlank() || safe.isEmpty() || sizePx <= 0) return;
        int fill = multiplyAlpha(fillArgb, alpha);
        int outline = multiplyAlpha(outlineArgb, alpha);
        if (!drawGlyphRun(selected, safe, x, y, sizePx, fill, bold, italic, outline,
                Math.max(0f, outlineWidthPx))) warnMissingFont(selected);
    }

    private static int multiplyAlpha(int color, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(((color >>> 24) & 255) * Math.max(0f, Math.min(1f, alpha)))));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private final java.util.Set<String> primedOutlines = new java.util.HashSet<>();

    @Override public void prepareText(String fontKey, String s, float sizePx, boolean bold, boolean italic,
                                      float outlineWidthPx) {
        String selected = fontKey == null || fontKey.isBlank() ? defaultFontKey : fontKey;
        if (selected == null || selected.isBlank() || sizePx <= 0) return;
        int atlasPx = atlasPixelSize(sizePx);
        UploadedGlyphAtlas uploaded = glyphAtlas(selected, bold, italic, atlasPx);
        if (uploaded == null) return;
        float radius = outlineWidthPx * pixelScale / ((sizePx * pixelScale) / atlasPx);
        String text = safeUiText(s);
        if (primedOutlines.add(selected + '|' + bold + italic + atlasPx + '|' + radius)) {
            StringBuilder ascii = new StringBuilder(text);
            for (char c = 32; c < 127; c++) ascii.append(c);
            text = ascii.toString();
            if (outlineWidthPx > 0.001f)
                for (int i = 0; i < TtfGlyphAtlas.GLITCH_POOL_SIZE; i++)
                    uploaded.atlas.outlineGlyph(uploaded.atlas.glitchGlyph(i), radius);
        }
        for (TtfGlyphAtlas.Placement p : uploaded.atlas.layout(text))
            if (outlineWidthPx > 0.001f) uploaded.atlas.outlineGlyph(p.glyph(), radius);
        refreshGlyphAtlasTextures(uploaded);
    }

    private boolean drawGlyphRun(String fontKey, String text, float x, float y, float sizePx,
                                 int argb, boolean bold, boolean italic, int outlineArgb,
                                 float outlineWidthPx) {
        int atlasPx = atlasPixelSize(sizePx);
        float scale = (sizePx * pixelScale) / atlasPx;
        boolean outlined = outlineWidthPx > 0.001f && ((outlineArgb >>> 24) & 255) > 0;
        UploadedGlyphAtlas uploaded = glyphAtlas(fontKey, bold, italic, atlasPx);
        if (uploaded == null) return false;
        java.util.List<TtfGlyphAtlas.Placement> placements = uploaded.atlas.layout(text);
        java.util.List<TtfGlyphAtlas.Placement> rims = new java.util.ArrayList<>();
        if (outlined) {
            float radius = outlineWidthPx * pixelScale / scale;
            for (TtfGlyphAtlas.Placement p : placements) {
                TtfGlyphAtlas.Glyph rim = uploaded.atlas.outlineGlyph(p.glyph(), radius);
                if (rim != null) rims.add(new TtfGlyphAtlas.Placement(rim, p.x(), p.y(), p.advance()));
            }
        }
        refreshGlyphAtlasTextures(uploaded);
        float baseline = y * pixelScale + uploaded.atlas.ascent() * scale;
        drawGlyphQuads(uploaded, rims, x, baseline, scale, 0f, 0f, outlineArgb);
        drawGlyphQuads(uploaded, placements, x, baseline, scale, 0f, 0f, argb);
        return true;
    }

    private void drawGlyphQuads(UploadedGlyphAtlas uploaded, java.util.List<TtfGlyphAtlas.Placement> placements,
                                float x, float baseline, float scale, float dx, float dy, int tint) {
        for (TtfGlyphAtlas.Placement placement : placements) {
            TtfGlyphAtlas.Glyph glyph = placement.glyph();
            if (glyph.page() < 0 || glyph.width() <= 0 || glyph.height() <= 0
                    || glyph.page() >= uploaded.textures.size()) continue;
            float glyphX = x * pixelScale + (placement.x() + glyph.bearingX()) * scale + dx;
            float glyphY = baseline + (placement.y() + glyph.bearingY()) * scale + dy;
            TtfGlyphAtlas.Region region = uploaded.atlas.region(glyph);
            AbstractTexture texture = Minecraft.getInstance().getTextureManager()
                    .getTexture(uploaded.textures.get(glyph.page()));
            if (texture == null || texture.getTextureView() == null || texture.getSampler() == null) continue;
            g.pose().pushMatrix();
            try {
                g.pose().translate(glyphX / pixelScale, glyphY / pixelScale);
                float quad = scale / pixelScale / uploaded.atlas.bakeScale();
                g.pose().scale(quad, quad);
                g.blit(RenderPipelines.GUI_TEXTURED, uploaded.textures.get(glyph.page()),
                        0, 0, region.x(), region.y(), region.width(), region.height(),
                        TtfGlyphAtlas.PAGE_SIZE, TtfGlyphAtlas.PAGE_SIZE, tint);
            } finally {
                g.pose().popMatrix();
            }
        }
    }

    private void warmUiGlyphAtlases() {
        if (uiGlyphAtlasesWarmed) return;
        uiGlyphAtlasesWarmed = true;
        String regular = defaultFontKey == null || defaultFontKey.isBlank()
                ? ALLER_REGULAR_FONT : defaultFontKey;
        warmGlyphAtlas(regular, false, 24f, 0xFFFFFFFF, 0, 0f);
        warmGlyphAtlas(regular, true, 24f, 0xFFFFFFFF, 0, 0f);
        warmGlyphAtlas(ALLER_REGULAR_FONT, false, 24f, 0xFFFFFFFF, 0xFF1A1A1A, 2.25f);
        warmGlyphAtlas(RIFFIC_BOLD_FONT, true, 24f, 0xFFFFFFFF, 0xFFBB5599, 3.25f);
        warmGlyphAtlas(RIFFIC_BOLD_FONT, true, 30f, 0xFFFFFFFF, 0xFFBB5599, 3.5f);
        warmGlyphAtlas(RIFFIC_BOLD_FONT, true, 31f, 0xFFFFFFFF, 0xFFBB5599, 3.5f);
        warmGlyphAtlas(RIFFIC_BOLD_FONT, true, 38f, 0xFFFFFFFF, 0xFFBB5599, 3.5f);
        warmGlyphAtlas(RIFFIC_BOLD_FONT, true, 42f, 0xFFFFFFFF, 0xFFBB5599, 2.5f);
        warmGlyphAtlas(RIFFIC_BOLD_FONT, true, 18f, 0xFFFFFFFF, 0xFFBB5599, 1.2f);
        warmGlyphAtlas(HALOGEN_FONT, false, 19f, 0xFFFFFFFF, 0, 0f);
        warmGlyphAtlas(ALLER_REGULAR_FONT, false, 17f, 0xFFFFFFFF, 0xFF1A1A1A, 1.35f);
    }

    private void warmGlyphAtlas(String fontKey, boolean bold, float sizePx,
                                int fill, int outline, float outlineWidthPx) {
        glyphAtlas(fontKey, bold, false, atlasPixelSize(sizePx));
    }

    private int atlasPixelSize(float sizePx) {
        return Math.max(4, Math.min(256, Math.round(sizePx * pixelScale)));
    }

    private UploadedGlyphAtlas glyphAtlas(String fontKey, boolean bold, boolean italic, int pixelSize) {
        String normalized = fontKey == null ? "" : fontKey.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        int style = ((bold || isAllerBoldKey(normalized) || isRifficBoldKey(normalized)) ? java.awt.Font.BOLD : java.awt.Font.PLAIN)
                | (italic ? java.awt.Font.ITALIC : java.awt.Font.PLAIN);
        GlyphAtlasKey key = new GlyphAtlasKey(normalized, style, pixelSize);
        UploadedGlyphAtlas cached = glyphAtlases.get(key);
        if (cached != null) {
            refreshGlyphAtlasTextures(cached);
            return cached;
        }
        java.awt.Font face = fontFace(normalized);
        if (face == null) return null;
        TtfGlyphAtlas.setFallbackFaces(java.util.stream.Stream.of(ALLER_BOLD_FONT, ALLER_REGULAR_FONT)
                .map(this::fontFace).filter(java.util.Objects::nonNull).toList());
        TtfGlyphAtlas atlas = null;
        java.util.List<Identifier> ids = new java.util.ArrayList<>();
        try {
            atlas = new TtfGlyphAtlas(face, (style & java.awt.Font.BOLD) != 0,
                    (style & java.awt.Font.ITALIC) != 0, (float) pixelSize);
            UploadedGlyphAtlas result = new UploadedGlyphAtlas(atlas);
            refreshGlyphAtlasTextures(result);
            ids.addAll(result.textures);
            glyphAtlases.put(key, result);
            trimGlyphAtlasCache();
            return glyphAtlases.get(key) == result ? result : null;
        } catch (Exception ex) {
            for (Identifier id : ids) Minecraft.getInstance().getTextureManager().release(id);
            if (atlas != null) atlas.close();
            System.err.println("[DokiCraft] Failed to build TTF glyph atlas for '" + normalized + "': " + ex.getMessage());
            return null;
        }
    }

    private void refreshGlyphAtlasTextures(UploadedGlyphAtlas uploaded) {
        if (uploaded.uploadedRevision == uploaded.atlas.revision() && !uploaded.textures.isEmpty()) return;
        try {
            java.util.List<TtfGlyphAtlas.Page> pages = uploaded.atlas.pages();
            for (int index = 0; index < pages.size(); index++) {
                int revision = uploaded.atlas.pageRevision(index);
                boolean present = index < uploaded.textures.size();
                if (present && uploaded.pageRevisions.get(index) == revision) continue;
                NativeImage nativeImage = NativeImage.read(new ByteArrayInputStream(TtfGlyphAtlas.fastPng(pages.get(index).image())));
                Identifier id = Identifier.fromNamespaceAndPath("dokicraft", "font/atlas_" + (textTextureCounter++));
                SmoothDynamicTexture texture = new SmoothDynamicTexture(() -> "dokicraft TTF glyph atlas", nativeImage);
                Minecraft.getInstance().getTextureManager().register(id, texture);
                if (present) {
                    retiredTextures.add(uploaded.textures.set(index, id));
                    uploaded.pageRevisions.set(index, revision);
                } else {
                    uploaded.textures.add(id);
                    uploaded.pageRevisions.add(revision);
                }
            }
            uploaded.uploadedRevision = uploaded.atlas.revision();
        } catch (Exception ex) {
            for (Identifier id : uploaded.textures) Minecraft.getInstance().getTextureManager().release(id);
            uploaded.textures.clear();
            uploaded.pageRevisions.clear();
            throw new IllegalStateException("Failed to refresh lazy TTF glyph atlas", ex);
        }
    }

    private void trimGlyphAtlasCache() {
        while (glyphAtlases.size() > 64) {
            GlyphAtlasKey oldest = glyphAtlases.keySet().iterator().next();
            UploadedGlyphAtlas removed = glyphAtlases.remove(oldest);
            if (removed != null) {
                removed.atlas.close();
                retiredTextures.addAll(removed.textures);
                removed.textures.clear();
            }
        }
    }

    @Override public float textWidthWithFont(String fontKey, String s, float sizePx, boolean bold, boolean italic) {
        s = safeUiText(s);
        String selected = fontKey == null || fontKey.isBlank() ? defaultFontKey : fontKey;
        if (selected == null || selected.isBlank()) return textWidth(s, sizePx, bold, italic);
        java.awt.Font face = fontFace(selected);
        if (face == null) { warnMissingFont(selected); return 0f; }
        return measureFont(face, s, sizePx, bold || isAllerBoldKey(selected), italic,
                FontSpacing.compactAllerSpaces(selected));
    }

    private record WidthKey(java.awt.Font face, String text, int sizeBits,
                            boolean bold, boolean italic, boolean compactSpaces) {}
    private static final int MAX_WIDTH_CACHE = 4096;
    private final Map<WidthKey, Float> widthCache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<WidthKey, Float> eldest) {
            return size() > MAX_WIDTH_CACHE;
        }
    };

    private float measureFont(java.awt.Font face, String s, float sizePx,
                              boolean bold, boolean italic, boolean compactSpaces) {
        if (s == null || sizePx <= 0) return 0f;
        WidthKey key = new WidthKey(face, s, Float.floatToIntBits(sizePx), bold, italic, compactSpaces);
        Float cached = widthCache.get(key);
        if (cached != null) return cached;
        float width = computeWidth(face, s, sizePx, bold, italic, compactSpaces);
        widthCache.put(key, width);
        return width;
    }

    private static float computeWidth(java.awt.Font face, String s, float sizePx,
                                     boolean bold, boolean italic, boolean compactSpaces) {
        if (s == null || sizePx <= 0) return 0f;
        java.awt.Font f = face.deriveFont(style(bold, italic), sizePx);
        BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = scratch.createGraphics();
        try {
            float width = 0f;
            for (TtfGlyphAtlas.FaceRun run : TtfGlyphAtlas.runs(f, s)) {
                g2.setFont(run.face());
                width += FontSpacing.measure(g2, run.text(), compactSpaces);
            }
            return width;
        } finally { g2.dispose(); scratch.flush(); }
    }

    private void warnMissingFont(String key) {
        if (warnedMissingFonts.add(key)) {
            System.err.println("[DokiCraft] Local font could not be loaded from DDLC resources: " + key
                    + ". Minecraft font fallback is disabled while a local DDLC font is selected.");
        }
    }

    private TextEntry textTexture(String fontKey, String text, float sizePx, int argb,
                                  boolean bold, boolean italic, boolean shadow) {
        int scaleKey = Math.round(pixelScale * 100f);
        TextKey key = new TextKey(fontKey, text, Math.round(sizePx * 10f), scaleKey,
                argb, bold, italic, shadow);
        TextEntry cached = textCache.get(key);
        if (cached != null) return cached;
        java.awt.Font face = fontFace(fontKey);
        if (face == null) return null;

        float rasterScale = pixelScale * TEXT_SUPERSAMPLE;
        float rasterSize = Math.max(1f, sizePx) * rasterScale;
        java.awt.Font drawFont = face.deriveFont(style(bold || isAllerBoldKey(fontKey), italic), rasterSize);
        BufferedImage scratch = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        Graphics2D measure = scratch.createGraphics();
        int width, height, ascent; float advance, topOffset;
        boolean compactSpaces = FontSpacing.compactAllerSpaces(fontKey);
        try {
            measure.setFont(drawFont);
            java.awt.FontMetrics fm = measure.getFontMetrics();
            advance = FontSpacing.measure(measure, text, compactSpaces);
            int horizontalPad = 3 * (int) Math.ceil(rasterScale);
            int verticalPad = Math.min(256, (int) Math.ceil(rasterSize * 0.62f)
                    + (int) Math.ceil(rasterScale));
            topOffset = verticalPad / rasterScale;
            width = roundUpToScale(Math.max(1, (int) Math.ceil(advance) + 2 * horizontalPad));
            height = roundUpToScale(Math.max(1, fm.getHeight() + 2 * verticalPad));
            ascent = fm.getAscent() + verticalPad;
        } finally { measure.dispose(); scratch.flush(); }
        if (width > MAX_TEXT_RASTER_WIDTH || height > MAX_TEXT_RASTER_HEIGHT
                || (long) width * height > MAX_TEXT_RASTER_PIXELS) return null;

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D draw = image.createGraphics();
        try {
            draw.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
            draw.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            draw.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            draw.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            draw.setFont(drawFont);
            int inset = (int) Math.ceil(rasterScale);
            if (shadow) {
                draw.setColor(new Color(0, 0, 0, Math.min(80, (argb >>> 24) & 255)));
                FontSpacing.draw(draw, text, inset, ascent + inset, compactSpaces);
            }
            draw.setColor(new Color(argb, true));
            FontSpacing.draw(draw, text, inset, ascent, compactSpaces);
        } finally { draw.dispose(); }

        BufferedImage physicalPixels = null;
        try {
            physicalPixels = GlyphCoverageFilter.downsample(image, TEXT_SUPERSAMPLE);
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write(physicalPixels, "png", png);
            NativeImage nativeImage = NativeImage.read(new ByteArrayInputStream(png.toByteArray()));
            Identifier id = Identifier.fromNamespaceAndPath("dokicraft", "font/text_" + (textTextureCounter++));
            CrispTextTexture texture = new CrispTextTexture(() -> "dokicraft local font glyph", nativeImage);
            Minecraft.getInstance().getTextureManager().register(id, texture);
            float drawWidth = physicalPixels.getWidth() / pixelScale;
            float drawHeight = physicalPixels.getHeight() / pixelScale;
            long bytes = (long) physicalPixels.getWidth() * physicalPixels.getHeight() * 4L;
            TextEntry entry = new TextEntry(id, drawWidth, drawHeight,
                    physicalPixels.getWidth(), physicalPixels.getHeight(), advance / rasterScale,
                    topOffset, bytes);
            if (bytes > MAX_TEXT_TEXTURE_BYTES) {
                Minecraft.getInstance().getTextureManager().release(id);
                return null;
            }
            textCache.put(key, entry);
            textCacheBytes += bytes;
            trimTextCache();
            return textCache.get(key) == entry ? entry : null;
        } catch (Exception ex) {
            System.err.println("[DokiCraft] Failed to rasterize local font '" + fontKey + "': " + ex.getMessage());
            return null;
        } finally {
            image.flush();
            if (physicalPixels != null) physicalPixels.flush();
        }
    }

    private static String safeUiText(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder safe = new StringBuilder(Math.min(value.length(), MAX_UI_TEXT_CODE_POINTS));
        int count = 0;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) {
                if (cp == '\n' || cp == '\r' || cp == '\t') cp = ' ';
                else continue;
            }
            if (count++ >= MAX_UI_TEXT_CODE_POINTS) { safe.append('…'); break; }
            safe.appendCodePoint(cp);
        }
        return safe.toString();
    }

    private static int roundUpToScale(int value) {
        int scale = TEXT_SUPERSAMPLE;
        return Math.max(scale, ((value + scale - 1) / scale) * scale);
    }

    private java.awt.Font fontFace(String key) {
        if (key == null || key.isBlank()) return null;
        String cacheKey = key.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        if (fontFaces.containsKey(cacheKey)) return fontFaces.get(cacheKey);
        byte[] bytes = tex.readBytes(cacheKey);
        if (bytes == null && isRifficBoldKey(cacheKey)) bytes = tex.readBytes(ALLER_BOLD_FONT);
        if (bytes == null && (isAllerBoldKey(cacheKey) || isRifficBoldKey(cacheKey)))
            bytes = tex.readBytes(ALLER_REGULAR_FONT);
        if (bytes == null && cacheKey.endsWith("halogen.ttf")) bytes = tex.readBytes(ALLER_REGULAR_FONT);
        java.awt.Font found = null;
        if (bytes != null) {
            try { found = java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, new ByteArrayInputStream(bytes)); }
            catch (Exception ignored) {
                try { found = java.awt.Font.createFont(java.awt.Font.TYPE1_FONT, new ByteArrayInputStream(bytes)); }
                catch (Exception ignoredAgain) { }
            }
        }
        fontFaces.put(cacheKey, found);
        return found;
    }

    private static boolean isAllerBoldKey(String key) {
        return key != null && key.replace('\\', '/').toLowerCase(java.util.Locale.ROOT).endsWith("aller_bd.ttf");
    }

    private static boolean isRifficBoldKey(String key) {
        return key != null && key.replace('\\', '/').toLowerCase(java.util.Locale.ROOT).endsWith("rifficfree-bold.ttf");
    }

    private static int style(boolean bold, boolean italic) {
        return (bold ? java.awt.Font.BOLD : java.awt.Font.PLAIN) | (italic ? java.awt.Font.ITALIC : java.awt.Font.PLAIN);
    }

    private void trimTextCache() {
        while (textCache.size() > MAX_TEXT_TEXTURES || textCacheBytes > MAX_TEXT_TEXTURE_BYTES) {
            TextKey first = textCache.keySet().iterator().next();
            TextEntry removed = textCache.remove(first);
            if (removed != null) {
                textCacheBytes = Math.max(0L, textCacheBytes - removed.bytes());
                Minecraft.getInstance().getTextureManager().release(removed.id());
            }
        }
    }

    @Override public void close() {
        for (TextEntry e : textCache.values()) Minecraft.getInstance().getTextureManager().release(e.id());
        textCache.clear();
        for (DynamicTextureEntry e : dynamicTextures.values()) Minecraft.getInstance().getTextureManager().release(e.id());
        dynamicTextures.clear();
        for (PendingImage pending : pendingImages.values()) pending.image().thenAccept(NativeImage::close);
        pendingImages.clear();
        for (UploadedGlyphAtlas atlas : glyphAtlases.values()) atlas.close();
        glyphAtlases.clear();
        releaseRetiredTextures();
        uiGlyphAtlasesWarmed = false;
        textCacheBytes = 0L;
        fontFaces.clear();
        widthCache.clear();
        primedOutlines.clear();
    }
}
