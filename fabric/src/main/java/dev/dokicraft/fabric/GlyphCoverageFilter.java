package dev.dokicraft.fabric;

import java.awt.image.BufferedImage;

/**
 * Converts a supersampled text mask into one coverage-aware GUI pixel per sample block.
 * Accumulation uses premultiplied alpha, avoiding the dark/bright fringes that straight-alpha
 * interpolation can create around transparent glyph edges.
 */
final class GlyphCoverageFilter {
    static BufferedImage downsample(BufferedImage source, int scale) {
        if (source == null) throw new IllegalArgumentException("source image is required");
        if (scale < 1 || source.getWidth() % scale != 0 || source.getHeight() % scale != 0) {
            throw new IllegalArgumentException("image dimensions must be divisible by a positive scale");
        }
        int outW = source.getWidth() / scale;
        int outH = source.getHeight() / scale;
        BufferedImage out = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB);
        int[] src = source.getRGB(0, 0, source.getWidth(), source.getHeight(), null, 0, source.getWidth());
        int[] dst = new int[outW * outH];
        int area = scale * scale;
        for (int oy = 0; oy < outH; oy++) {
            for (int ox = 0; ox < outW; ox++) {
                long sumA = 0, sumR = 0, sumG = 0, sumB = 0;
                int sy0 = oy * scale, sx0 = ox * scale;
                for (int sy = 0; sy < scale; sy++) {
                    int row = (sy0 + sy) * source.getWidth() + sx0;
                    for (int sx = 0; sx < scale; sx++) {
                        int argb = src[row + sx];
                        int a = (argb >>> 24) & 255;
                        sumA += a;
                        sumR += (long) ((argb >>> 16) & 255) * a;
                        sumG += (long) ((argb >>> 8) & 255) * a;
                        sumB += (long) (argb & 255) * a;
                    }
                }
                int a = (int) ((sumA + area / 2) / area);
                if (sumA == 0 || a == 0) {
                    dst[oy * outW + ox] = 0;
                } else {
                    int r = (int) ((sumR + sumA / 2) / sumA);
                    int g = (int) ((sumG + sumA / 2) / sumA);
                    int b = (int) ((sumB + sumA / 2) / sumA);
                    dst[oy * outW + ox] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
        }
        out.setRGB(0, 0, outW, outH, dst, 0, outW);
        return out;
    }

    private GlyphCoverageFilter() {}
}
