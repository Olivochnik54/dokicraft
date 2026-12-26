package dev.dokicraft.fabric;

import com.mojang.blaze3d.platform.NativeImage;
import dev.dokicraft.resources.ImageCodec;
import dev.dokicraft.resources.ResourceProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Загружает исходные изображения из ResourceProvider в динамические текстуры Minecraft (LRU, до 64 штук).
 * Файлы пользователя остаются на его диске — в ресурспак/JAR ничего не копируется.
 */
final class TextureCache {
    record Entry(Identifier id, int w, int h) {}

    private static final int MAX = 64;
    private final ResourceProvider res; private final Consumer<String> warn;
    private int counter;
    private final Map<String, Entry> map = new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, TextureCache.Entry> e) {
            if (size() > MAX) { if (e.getValue() != null) release(e.getValue()); return true; }
            return false;
        }
    };

    TextureCache(ResourceProvider res, Consumer<String> warn) { this.res = res; this.warn = warn; }

    Entry get(String key) {
        if (map.containsKey(key)) return map.get(key);
        Entry e = load(key);
        map.put(key, e);              // null тоже кэшируется, чтобы не читать файл каждый кадр
        return e;
    }

    /**
     * Bakes one character's split layers into a single 960x960 RGBA image on the CPU.
     * Offsets are applied at native integer-pixel coordinates, then the combined texture
     * is uploaded once and scaled by Minecraft, avoiding independent layer resampling seams.
     */
    Entry getComposite(List<dev.dokicraft.renderer.scene.ImageSource.Layer> layers,
                       int canvasWidth, int canvasHeight) {
        if (layers == null || layers.isEmpty() || canvasWidth <= 0 || canvasHeight <= 0) return null;
        StringBuilder keyBuilder = new StringBuilder("composite:").append(canvasWidth).append('x').append(canvasHeight);
        for (var layer : layers) keyBuilder.append('|').append(layer.x()).append(',').append(layer.y())
                .append(':').append(layer.path());
        String cacheKey = keyBuilder.toString();
        if (map.containsKey(cacheKey)) return map.get(cacheKey);

        BufferedImage canvas = new BufferedImage(canvasWidth, canvasHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = canvas.createGraphics();
        List<BufferedImage> decodedImages = new java.util.ArrayList<>();
        try {
            graphics.setComposite(AlphaComposite.SrcOver);
            for (var layer : layers) {
                Optional<byte[]> bytes = res.read(layer.path());
                if (bytes.isEmpty()) throw new IllegalStateException("missing composite layer " + layer.path());
                BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(bytes.get()));
                if (decoded == null) throw new IllegalArgumentException("unsupported image " + layer.path());
                decodedImages.add(decoded);
                String normalizedLayerPath = layer.path().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
                if (normalizedLayerPath.contains("/images/yuri/oneeye.png")
                        || normalizedLayerPath.endsWith("images/yuri/oneeye.png")
                        || normalizedLayerPath.contains("/images/yuri/oneeye2.png")
                        || normalizedLayerPath.endsWith("images/yuri/oneeye2.png")) {
                    // The one-eye Yuri face artwork meets the split body at the neck.
                    // Extend its lower edge by two native pixels before upload so the
                    // CPU composite has a real overlap (no post-scale transparent seam).
                    graphics.drawImage(decoded, layer.x(), layer.y(), layer.x() + decoded.getWidth(),
                            layer.y() + decoded.getHeight() + 2, 0, 0, decoded.getWidth(), decoded.getHeight(), null);
                } else {
                    graphics.drawImage(decoded, layer.x(), layer.y(), null);
                }
            }
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            if (!ImageIO.write(canvas, "png", png)) throw new IllegalStateException("PNG encoder unavailable");
            NativeImage image = NativeImage.read(new ByteArrayInputStream(png.toByteArray()));
            Identifier id = Identifier.fromNamespaceAndPath("dokicraft", "dyn/composite_"
                    + Integer.toHexString(cacheKey.hashCode()) + "_" + (counter++));
            SmoothDynamicTexture texture = new SmoothDynamicTexture(() -> "dokicraft composite character", image);
            Minecraft.getInstance().getTextureManager().register(id, texture);
            Entry entry = new Entry(id, canvasWidth, canvasHeight);
            map.put(cacheKey, entry);
            return entry;
        } catch (Exception ex) {
            warn.accept("Cannot bake character composite: " + ex.getMessage());
            map.put(cacheKey, null);
            return null;
        } finally {
            graphics.dispose();
            canvas.flush();
            decodedImages.forEach(BufferedImage::flush);
        }
    }

    /**
     * Creates a cached transform texture for rotation, tiling and additive ATL. The source
     * remains in the user's RPA provider; only the derived GPU texture is held in memory.
     * Rotation is baked around the texture centre so it works with GuiGraphicsExtractor,
     * whose API intentionally exposes no stable matrix rotation call across MC 26.x.
     */
    Entry getTransformed(String key, float rotationDegrees, int xTiles, int yTiles, float additive) {
        if (key == null) return null;
        int tx = Math.max(1, Math.min(32, xTiles));
        int ty = Math.max(1, Math.min(32, yTiles));
        float angle = Float.isFinite(rotationDegrees) ? rotationDegrees : 0f;
        float add = Float.isFinite(additive) ? Math.max(0f, Math.min(4f, additive)) : 0f;
        if (Math.abs(angle % 360f) < 0.001f && tx == 1 && ty == 1 && add <= 0.001f) return get(key);
        String cacheKey = "atl:" + key + "|r=" + Math.round(angle * 10f)
                + "|t=" + tx + "x" + ty + "|a=" + Math.round(add * 100f);
        if (map.containsKey(cacheKey)) return map.get(cacheKey);
        Optional<byte[]> bytes = res.read(key);
        if (bytes.isEmpty()) { warn.accept("Image not found: " + key); map.put(cacheKey, null); return null; }
        BufferedImage decoded = null;
        BufferedImage effected = null;
        try {
            decoded = ImageIO.read(new ByteArrayInputStream(bytes.get()));
            if (decoded == null) throw new IllegalArgumentException("unsupported image format");
            effected = bakeEffects(decoded, angle, tx, ty, add);
            Entry entry = registerGenerated(cacheKey, effected, "dokicraft ATL texture " + key);
            map.put(cacheKey, entry);
            return entry;
        } catch (Exception ex) {
            warn.accept("Cannot bake ATL transform for " + key + ": " + ex.getMessage());
            map.put(cacheKey, null);
            return null;
        } finally {
            if (decoded != null) decoded.flush();
            if (effected != null) effected.flush();
        }
    }

    /** Transform a character/CG composite after its native integer-pixel layers have been merged. */
    Entry getCompositeTransformed(List<dev.dokicraft.renderer.scene.ImageSource.Layer> layers,
                                  int canvasWidth, int canvasHeight, float rotationDegrees,
                                  int xTiles, int yTiles, float additive) {
        int tx = Math.max(1, Math.min(32, xTiles));
        int ty = Math.max(1, Math.min(32, yTiles));
        float angle = Float.isFinite(rotationDegrees) ? rotationDegrees : 0f;
        float add = Float.isFinite(additive) ? Math.max(0f, Math.min(4f, additive)) : 0f;
        if (Math.abs(angle % 360f) < 0.001f && tx == 1 && ty == 1 && add <= 0.001f)
            return getComposite(layers, canvasWidth, canvasHeight);
        StringBuilder builder = new StringBuilder("atl-composite:").append(canvasWidth).append('x').append(canvasHeight)
                .append("|r=").append(Math.round(angle * 10f)).append("|t=").append(tx).append('x').append(ty)
                .append("|a=").append(Math.round(add * 100f));
        for (var layer : layers) builder.append('|').append(layer.x()).append(',').append(layer.y()).append(':').append(layer.path());
        String cacheKey = builder.toString();
        if (map.containsKey(cacheKey)) return map.get(cacheKey);
        BufferedImage canvas = new BufferedImage(canvasWidth, canvasHeight, BufferedImage.TYPE_INT_ARGB);
        BufferedImage effected = null;
        Graphics2D graphics = canvas.createGraphics();
        List<BufferedImage> decodedImages = new java.util.ArrayList<>();
        try {
            graphics.setComposite(AlphaComposite.SrcOver);
            for (var layer : layers) {
                Optional<byte[]> bytes = res.read(layer.path());
                if (bytes.isEmpty()) throw new IllegalStateException("missing composite layer " + layer.path());
                BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(bytes.get()));
                if (decoded == null) throw new IllegalArgumentException("unsupported image " + layer.path());
                decodedImages.add(decoded);
                String normalized = layer.path().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
                int overlap = normalized.contains("/images/yuri/oneeye.png")
                        || normalized.endsWith("images/yuri/oneeye.png")
                        || normalized.contains("/images/yuri/oneeye2.png")
                        || normalized.endsWith("images/yuri/oneeye2.png") ? 2 : 0;
                graphics.drawImage(decoded, layer.x(), layer.y(), layer.x() + decoded.getWidth(),
                        layer.y() + decoded.getHeight() + overlap, 0, 0, decoded.getWidth(), decoded.getHeight(), null);
            }
            graphics.dispose();
            effected = bakeEffects(canvas, angle, tx, ty, add);
            Entry entry = registerGenerated(cacheKey, effected, "dokicraft transformed composite");
            map.put(cacheKey, entry);
            return entry;
        } catch (Exception ex) {
            warn.accept("Cannot bake transformed composite: " + ex.getMessage());
            map.put(cacheKey, null);
            return null;
        } finally {
            graphics.dispose();
            canvas.flush();
            if (effected != null) effected.flush();
            decodedImages.forEach(BufferedImage::flush);
        }
    }

    private static BufferedImage bakeEffects(BufferedImage source, float rotation, int xTiles, int yTiles, float additive) {
        int tiledW = Math.max(1, source.getWidth() * Math.max(1, xTiles));
        int tiledH = Math.max(1, source.getHeight() * Math.max(1, yTiles));
        if ((long) tiledW * tiledH > 16_777_216L)
            throw new IllegalArgumentException("ATL tile texture exceeds the 16M pixel safety limit");
        BufferedImage tiled = new BufferedImage(tiledW, tiledH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = tiled.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            for (int y = 0; y < yTiles; y++) for (int x = 0; x < xTiles; x++)
                g.drawImage(source, x * source.getWidth(), y * source.getHeight(), null);
        } finally { g.dispose(); }

        if (additive > 0f) {
            float lift = Math.min(1f, additive) * 0.28f;
            for (int y = 0; y < tiled.getHeight(); y++) for (int x = 0; x < tiled.getWidth(); x++) {
                int pixel = tiled.getRGB(x, y);
                int a = (pixel >>> 24) & 255;
                if (a == 0) continue;
                int r = (pixel >>> 16) & 255, green = (pixel >>> 8) & 255, blue = pixel & 255;
                r = Math.min(255, Math.round(r + (255 - r) * lift));
                green = Math.min(255, Math.round(green + (255 - green) * lift));
                blue = Math.min(255, Math.round(blue + (255 - blue) * lift));
                tiled.setRGB(x, y, (a << 24) | (r << 16) | (green << 8) | blue);
            }
        }
        if (Math.abs(rotation % 360f) < 0.001f) return tiled;
        double radians = Math.toRadians(rotation);
        int outW = Math.max(1, (int) Math.ceil(Math.abs(tiled.getWidth() * Math.cos(radians))
                + Math.abs(tiled.getHeight() * Math.sin(radians))));
        int outH = Math.max(1, (int) Math.ceil(Math.abs(tiled.getWidth() * Math.sin(radians))
                + Math.abs(tiled.getHeight() * Math.cos(radians))));
        if ((long) outW * outH > 16_777_216L) { tiled.flush(); throw new IllegalArgumentException("rotated ATL texture exceeds the 16M pixel safety limit"); }
        BufferedImage rotated = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D rg = rotated.createGraphics();
        try {
            rg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            java.awt.geom.AffineTransform transform = new java.awt.geom.AffineTransform();
            transform.translate(outW / 2.0, outH / 2.0);
            transform.rotate(radians);
            transform.translate(-tiled.getWidth() / 2.0, -tiled.getHeight() / 2.0);
            rg.drawImage(tiled, transform, null);
        } finally { rg.dispose(); tiled.flush(); }
        return rotated;
    }

    private Entry registerGenerated(String cacheKey, BufferedImage image, String description) throws Exception {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", png)) throw new IllegalStateException("PNG encoder unavailable");
        NativeImage nativeImage = NativeImage.read(new ByteArrayInputStream(png.toByteArray()));
        int width = nativeImage.getWidth(), height = nativeImage.getHeight();
        Identifier id = Identifier.fromNamespaceAndPath("dokicraft", "dyn/atl_"
                + Integer.toHexString(cacheKey.hashCode()) + "_" + (counter++));
        SmoothDynamicTexture texture = new SmoothDynamicTexture(() -> description, nativeImage);
        Minecraft.getInstance().getTextureManager().register(id, texture);
        return new Entry(id, width, height);
    }

    /**
     * Keep the original decoded image on the GPU. The previous CPU-side resize/re-encode path
     * repeatedly quantized animated sprites, added a second resampling pass and made the result
     * softer/jaggier depending on the animation frame. Filtering is now performed by the texture
     * sampler selected by SmoothDynamicTexture.
     */
    Entry getForSize(String key, int requestedWidth, int requestedHeight) {
        return get(key);
    }

    private Entry load(String key) {
        Optional<byte[]> data = res.read(key);
        if (data.isEmpty()) { warn.accept("Image not found: " + key); return null; }
        try {
            byte[] png = ImageCodec.toPng(data.get());        // NativeImage читает только PNG
            NativeImage img = NativeImage.read(new ByteArrayInputStream(png));
            int width = img.getWidth();
            int height = img.getHeight();
            Identifier id = Identifier.fromNamespaceAndPath("dokicraft", "dyn/" + Integer.toHexString(key.hashCode()) + "_" + (counter++));
            SmoothDynamicTexture tex = new SmoothDynamicTexture(() -> "dokicraft:" + key, img);
            Minecraft.getInstance().getTextureManager().register(id, tex);
            return new Entry(id, width, height);
        } catch (Exception ex) {
            warn.accept("Cannot decode image " + key + ": " + ex.getMessage());
            return null;
        }
    }

    byte[] readBytes(String key) { return res.read(key).orElse(null); }

    private void release(Entry e) { Minecraft.getInstance().getTextureManager().release(e.id()); }

    void clear() { map.values().forEach(e -> { if (e != null) release(e); }); map.clear(); }
}
