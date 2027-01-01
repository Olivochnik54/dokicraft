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

final class ColorMatrixBaker {
    private final ResourceProvider source;
    private final MemoryProvider output;
    private final Map<String, String> bakedKeys = new HashMap<>();

    ColorMatrixBaker(ResourceProvider source, MemoryProvider output) {
        this.source = source;
        this.output = output;
    }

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

    String block(int width, int height, int argb, int[] cluster) {
        String id = width + "x" + height + "-" + Integer.toHexString(argb)
                + (cluster == null ? "" : "-" + cluster[0] + "-" + cluster[1] + "-" + cluster[2] + "-" + cluster[3]);
        String key = "derived/block/" + id + ".png";
        if (bakedKeys.containsKey(key)) return key;
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        g.setColor(new java.awt.Color(argb, true));
        if (cluster == null) g.fillRect(0, 0, width, height);
        else {
            java.util.SplittableRandom random = new java.util.SplittableRandom(id.hashCode());
            int areaW = cluster[1] / 10000, areaH = cluster[1] % 10000;
            for (int i = 0; i < cluster[0]; i++)
                g.fillRect(areaW + (int) ((random.nextDouble() - 0.5) * areaW * 2),
                        areaH + (int) ((random.nextDouble() - 0.5) * areaH * 2), cluster[2], cluster[3]);
        }
        g.dispose();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (!ImageIO.write(canvas, "png", out)) return null;
            output.put(key, out.toByteArray());
            bakedKeys.put(key, key);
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
