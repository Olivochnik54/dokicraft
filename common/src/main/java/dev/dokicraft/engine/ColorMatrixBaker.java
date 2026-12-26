package dev.dokicraft.engine;

import dev.dokicraft.renpy.ColorMatrix;
import dev.dokicraft.renpy.ImageValue;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.ResourceProvider;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Bakes im.MatrixColor / TintMatrix / SaturationMatrix / nested composite displayables into
 * ordinary PNG resources held in memory, so every render backend draws them like any other file.
 * Used for Act 2's y_cg3 day / sunset / night / darkened-blood / faded-smile stages.
 */
final class ColorMatrixBaker {
    private final ResourceProvider source;
    private final MemoryProvider output;
    private final Map<String, String> bakedKeys = new HashMap<>();

    ColorMatrixBaker(ResourceProvider source, MemoryProvider output) {
        this.source = source;
        this.output = output;
    }

    /** Returns a resource key for the derived pseudo path, or null when a layer could not be read. */
    String bake(String derivedPath) {
        String cached = bakedKeys.get(derivedPath);
        if (cached != null) return cached;
        Object value = ColorMatrix.derived(derivedPath);
        if (value == null) return null;
        BufferedImage image = render(value, 0);
        if (image == null) return null;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", out)) return null;
            String key = "derived/matrix/" + Integer.toHexString(derivedPath.hashCode()) + "-"
                    + derivedPath.substring(derivedPath.indexOf(':') + 1) + ".png";
            output.put(key, out.toByteArray());
            bakedKeys.put(derivedPath, key);
            return key;
        } catch (IOException e) { return null; }
    }

    private BufferedImage render(Object value, int depth) {
        if (depth > 8 || value == null) return null;
        if (value instanceof String path) return renderPath(path, depth);
        if (value instanceof ImageValue.File file) return renderPath(file.path(), depth);
        if (value instanceof ImageValue.ColorMatrixImage tinted) {
            BufferedImage child = render(tinted.child(), depth + 1);
            return child == null ? null : applyMatrix(child, tinted.matrix());
        }
        if (value instanceof ImageValue.Composite composite) {
            int w = composite.w(), h = composite.h();
            java.util.List<BufferedImage> images = new java.util.ArrayList<>();
            for (ImageValue.Layer layer : composite.layers()) images.add(renderPath(layer.path(), depth + 1));
            if ((w <= 0 || h <= 0) && !images.isEmpty() && images.get(0) != null) { w = images.get(0).getWidth(); h = images.get(0).getHeight(); }
            if (w <= 0 || h <= 0) return null;
            BufferedImage canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = canvas.createGraphics();
            for (int i = 0; i < images.size(); i++) {
                // A missing optional layer is skipped, never fatal.
                if (images.get(i) != null) g.drawImage(images.get(i), composite.layers().get(i).x(), composite.layers().get(i).y(), null);
            }
            g.dispose();
            return canvas;
        }
        return null;
    }

    private BufferedImage renderPath(String path, int depth) {
        if (path == null) return null;
        if (ColorMatrix.isDerivedPath(path)) return render(ColorMatrix.derived(path), depth + 1);
        try {
            var bytes = source.read(path);
            if (bytes.isEmpty()) bytes = source.read("images/" + path);
            return bytes.isPresent() ? ImageIO.read(new ByteArrayInputStream(bytes.get())) : null;
        } catch (IOException | RuntimeException e) { return null; }
    }

    static BufferedImage applyMatrix(BufferedImage in, ColorMatrix matrix) {
        BufferedImage out = new BufferedImage(in.getWidth(), in.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < in.getHeight(); y++)
            for (int x = 0; x < in.getWidth(); x++) out.setRGB(x, y, matrix.apply(in.getRGB(x, y)));
        return out;
    }
}
