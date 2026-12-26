package dev.dokicraft.engine;

import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.resources.ResourceProvider;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CPU-only RenderBackend used to bake the Save/Load slot thumbnail (256x144). It draws the
 * scene layers exactly as the GL backend would be asked to, but text is skipped so the
 * textbox, names and menus can never appear even if a renderer emits them.
 */
public final class ThumbnailRenderer implements RenderBackend {
    public static final int WIDTH = 256, HEIGHT = 144;

    private final ResourceProvider resources;
    private final BufferedImage target = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
    private final Graphics2D g = target.createGraphics();
    private final Map<String, BufferedImage> decoded = new HashMap<>();

    public ThumbnailRenderer(ResourceProvider resources) {
        this.resources = resources;
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    }

    /** Encodes the finished frame as PNG, or null when encoding fails. */
    public byte[] toPng() {
        g.dispose();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            // Opaque base so transparent regions of a short scene never produce an invisible card.
            BufferedImage opaque = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
            Graphics2D og = opaque.createGraphics();
            og.setColor(Color.BLACK); og.fillRect(0, 0, WIDTH, HEIGHT);
            og.drawImage(target, 0, 0, null); og.dispose();
            return ImageIO.write(opaque, "png", out) ? out.toByteArray() : null;
        } catch (IOException e) { return null; }
    }

    private BufferedImage load(String key) {
        if (key == null) return null;
        return decoded.computeIfAbsent(key, k -> {
            try {
                var bytes = resources.read(k);
                return bytes.isPresent() ? ImageIO.read(new ByteArrayInputStream(bytes.get())) : null;
            } catch (IOException | RuntimeException e) { return null; }
        });
    }

    @Override public int width() { return WIDTH; }
    @Override public int height() { return HEIGHT; }

    @Override public void fill(int x1, int y1, int x2, int y2, int argb) {
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(new Color(argb, true));
        g.fillRect(x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1));
    }

    @Override public boolean image(String key, float x, float y, float w, float h, float alpha) {
        return drawImage(load(key), x, y, w, h, alpha, 0f);
    }

    @Override public boolean imageTransformed(String key, float x, float y, float w, float h, float alpha,
                                              float rotationDegrees, int xTiles, int yTiles, float additive) {
        return drawImage(load(key), x, y, w, h, alpha, rotationDegrees);
    }

    @Override public int[] imageSize(String key) {
        BufferedImage img = load(key);
        return img == null ? null : new int[]{img.getWidth(), img.getHeight()};
    }

    @Override public boolean imageComposite(List<ImageSource.Layer> layers, int cw, int ch,
                                            float x, float y, float w, float h, float alpha) {
        return drawImage(composeLayers(layers, cw, ch), x, y, w, h, alpha, 0f);
    }

    @Override public boolean imageCompositeTransformed(List<ImageSource.Layer> layers, int cw, int ch,
                                                       float x, float y, float w, float h, float alpha,
                                                       float rotationDegrees, int xTiles, int yTiles, float additive) {
        return drawImage(composeLayers(layers, cw, ch), x, y, w, h, alpha, rotationDegrees);
    }

    private BufferedImage composeLayers(List<ImageSource.Layer> layers, int cw, int ch) {
        if (layers == null || cw <= 0 || ch <= 0) return null;
        BufferedImage canvas = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB);
        Graphics2D cg = canvas.createGraphics();
        for (ImageSource.Layer layer : layers) {
            BufferedImage img = load(layer.path());
            if (img != null) cg.drawImage(img, layer.x(), layer.y(), null);
        }
        cg.dispose();
        return canvas;
    }

    private boolean drawImage(BufferedImage img, float x, float y, float w, float h, float alpha, float rotation) {
        if (img == null || w <= 0 || h <= 0) return false;
        AffineTransform saved = g.getTransform();
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, Math.max(0f, Math.min(1f, alpha))));
        if (rotation != 0f) g.rotate(Math.toRadians(rotation), x + w / 2.0, y + h / 2.0);
        g.drawImage(img, Math.round(x), Math.round(y), Math.round(w), Math.round(h), null);
        g.setTransform(saved);
        g.setComposite(AlphaComposite.SrcOver);
        return true;
    }

    // Text is intentionally not drawn into thumbnails.
    @Override public void text(String s, float x, float y, float sizePx, int argb, boolean bold, boolean italic, boolean shadow) { }
    @Override public float textWidth(String s, float sizePx, boolean bold, boolean italic) { return s == null ? 0f : s.length() * sizePx * 0.5f; }
}
