package dev.dokicraft.test;

import dev.dokicraft.engine.DDLCStorage;
import dev.dokicraft.engine.ThumbnailRenderer;
import dev.dokicraft.renderer.DDLCMenu;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.MemoryProvider;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Step 12.79: window auto parsing, colour matrices, slot thumbnails. */
public final class Step1279SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    private static byte[] solidPng(int w, int h, int rgb) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) img.setRGB(x, y, rgb);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        // 1. `window auto` family parses instead of being skipped.
        Script script = new Script();
        String src = "label t:\n    window auto\n    window auto hide\n    window auto show\n"
                + "    window hide(Dissolve(0.5))\n    window show\n    window hide\n    \"done\"\n";
        try {
            new RenPyParser(script).parse("t.rpy", src); script.finish();
            check(true, "window auto / auto hide / auto show / hide(transition) parse");
        } catch (RuntimeException e) { check(false, "window forms parse: " + e.getMessage()); }

        // 2. Colour matrices.
        ColorMatrix gray = ColorMatrix.saturation(0, 0.2126, 0.7152, 0.0722);
        int red = gray.apply(0xFFFF0000);
        int r = (red >> 16) & 255, g = (red >> 8) & 255, b = red & 255;
        check(r == g && g == b && Math.abs(r - 54) <= 1, "SaturationMatrix(0) turns pure red into luminance grey, got " + r);
        int dark = ColorMatrix.tint(0.5, 0.5, 0.5).apply(0xFFFFFFFF);
        check(((dark >> 16) & 255) == 128 && (dark >>> 24) == 255, "TintMatrix(0.5) halves the colour and keeps alpha");
        ColorMatrix both = ColorMatrix.tint(1, 0, 0).multiply(ColorMatrix.saturation(0, 0.2126, 0.7152, 0.0722));
        int combo = both.apply(0xFFFFFFFF);
        check(((combo >> 8) & 255) == 0 && ((combo >> 16) & 255) == 255, "matrix product applies the right-hand matrix first");
        check((ColorMatrix.opacity(0.5).apply(0xFFFFFFFF) >>> 24) == 128, "OpacityMatrix scales alpha");

        RenPyVariables vars = new RenPyVariables();
        Object m = vars.eval("im.matrix.tint(0.5, 0.5, 0.5) * im.matrix.saturation(0.5)");
        check(m instanceof ColorMatrix, "im.matrix.tint * im.matrix.saturation evaluates in scripts");
        Object img = vars.eval("im.MatrixColor(\"images/cg/y_cg3_base.png\", im.matrix.brightness(-0.3))");
        check(img instanceof ImageValue.ColorMatrixImage, "im.MatrixColor builds a colour-matrix displayable");
        Object comp = vars.eval("LiveComposite((1280, 720), (0, 0), im.MatrixColor(\"a.png\", im.matrix.invert()), (0, 0), \"b.png\")");
        check(comp instanceof ImageValue.Composite c && ColorMatrix.isDerivedPath(c.layers().get(0).path()),
                "a colour-matrix child inside LiveComposite is accepted");
        check(vars.eval("TintMatrix(\"#ff8800\")") instanceof ColorMatrix, "TintMatrix(color) is available");

        // 3. Thumbnail renderer: 256x144 PNG, scene pixels only.
        MemoryProvider res = new MemoryProvider("t").put("images/bg/red.png", solidPng(1280, 720, 0xFF0000));
        ThumbnailRenderer thumb = new ThumbnailRenderer(res);
        thumb.image("images/bg/red.png", 0, 0, 256, 144, 1f);
        thumb.text("textbox must not appear", 10, 10, 20, 0xFFFFFFFF, false, false, false);
        BufferedImage out = ImageIO.read(new ByteArrayInputStream(thumb.toPng()));
        check(out.getWidth() == 256 && out.getHeight() == 144, "thumbnail is 256x144");
        check((out.getRGB(128, 72) & 0xFFFFFF) == 0xFF0000, "thumbnail contains the scene image");

        // 4. Thumbnail storage beside slot-N.json.
        Path dir = Files.createTempDirectory("doki1279");
        DDLCStorage storage = new DDLCStorage(dir);
        byte[] png = solidPng(256, 144, 0x00FF00);
        storage.writeThumbnail(3, png);
        check(storage.readThumbnail(3).isPresent() && Files.exists(dir.resolve("saves").resolve("slot-3.png")),
                "slot-3.png is written next to the save");
        storage.unlinkSave("slot-3");
        check(storage.readThumbnail(3).isEmpty(), "unlinking a save removes its thumbnail");

        check(new DDLCMenu.SlotInfo(false, "t", "2026-12-17 09:00", "k").thumbnail().equals("k"), "SlotInfo carries the thumbnail key");

        System.out.println("Step1279SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
