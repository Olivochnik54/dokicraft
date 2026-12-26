package dev.dokicraft.resources;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Приведение изображений к PNG (Minecraft NativeImage читает только PNG) и определение размера. */
public final class ImageCodec {
    public static boolean isPng(byte[] d) {
        return d.length > 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G';
    }

    /** PNG возвращается как есть; JPEG и др. перекодируются через ImageIO (java.desktop). */
    public static byte[] toPng(byte[] data) throws IOException {
        if (isPng(data)) return data;
        java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new ByteArrayInputStream(data));
        if (img == null) throw new IOException("Unsupported image format (supported: PNG, JPEG)");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /** Размер PNG без декодирования — из заголовка IHDR. */
    public static int[] pngSize(byte[] png) {
        if (!isPng(png) || png.length < 24) return null;
        int w = (png[16] & 0xFF) << 24 | (png[17] & 0xFF) << 16 | (png[18] & 0xFF) << 8 | (png[19] & 0xFF);
        int h = (png[20] & 0xFF) << 24 | (png[21] & 0xFF) << 16 | (png[22] & 0xFF) << 8 | (png[23] & 0xFF);
        return new int[]{w, h};
    }
    private ImageCodec() {}
}
