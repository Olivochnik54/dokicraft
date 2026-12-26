package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.TtfGlyphAtlas;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Step V1.0.0: screens transforms, rising opacity, "Just Monika.", poem paper, RGBA colors, edited text. */
public final class Step1295SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String what) {
        if (ok) passed++; else { failed++; System.out.println("FAIL: " + what); }
    }
    private static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    public static void main(String[] args) throws Exception {
        check(Py.parseColor("#000000e4") == 0xE4000000, "dark is nearly opaque black");
        check(Py.parseColor("#110000c8") == 0xC8110000, "darkred is translucent red");
        check(Py.parseThemeColor("#80224466") == 0x80224466, "theme files keep AARRGGBB");

        MemoryProvider res = new MemoryProvider("t");
        res.put("images/monika/1l.png", PngWriter.encode(4, 4, new int[16]));
        RenPyVariables vars = new RenPyVariables();
        vars.vars.put("ac", 1.0);
        var mgr = Step1287SelfTest.scene(res, """
                transform malpha(a=1.00):
                    alpha a
                label start:
                    show expression "images/monika/1l.png" as monika at malpha(ac / 40.0)
                    return
                """, vars);
        mgr.showExpression("images/monika/1l.png", "monika", List.of("malpha(ac / 40.0)"), null);
        double first = alpha(mgr.scene.find("monika"));
        vars.vars.put("ac", 3.0);
        mgr.showExpression("images/monika/1l.png", "monika", List.of("malpha(ac / 40.0)"), null);
        double later = alpha(mgr.scene.find("monika"));
        check(later > first * 2.5, "same transform text, new argument: " + first + " -> " + later);

        mgr.installStartupImageFallbacks("content warning");
        mgr.show(List.of("splash_warning", "\"Just Monika.\""), null, null, null);
        Sprite warning = mgr.scene.find("splash_warning");
        check(warning != null && String.valueOf(warning.source.text()).contains("Just Monika."),
                "splash_warning shows its own line");

        session();
        atlas();
        System.out.println("Step1295SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static double alpha(Sprite s) {
        return ((Number) s.transform.at(0).props.getOrDefault("alpha", 1.0)).doubleValue();
    }

    private static void session() throws Exception {
        Path install = Files.createTempDirectory("s1295");
        Path game = Files.createDirectories(install.resolve("game/images/bg")).getParent().getParent();
        Files.write(game.resolve("images/bg/poem_y2.jpg"), PngWriter.encode(4, 4, new int[16]));
        Files.writeString(game.resolve("script.rpy"), """
                init python:
                    class Poem:
                        def __init__(self, author="", title="", text=""):
                            self.author = author
                            self.title = title
                            self.text = text
                    p = Poem("yuri", "t", "x")
                style edited is default:
                    size 24
                label start:
                    $ style.say_dialogue = style.edited
                    "possessed"
                    $ style.say_dialogue = style.normal
                    call showpoem (p, paper="images/bg/poem_y2.jpg")
                    return
                label showpoem(poem=None, paper=None):
                    $ renpy.ui.interact()
                    return
                """);
        VnSession s = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1295-data"), null, new NullAudioBackend(), () -> { }, x -> { });
        s.newGame();
        Object dialogue = field(s, "dialogue");
        check(String.valueOf(field(dialogue, "raw")).startsWith("{=edited}"), "style.edited reaches the textbox");
        var rec = new Step1287SelfTest.Rec(new MemoryProvider("x"));
        s.render(rec, 0.1);
        Object layout = field(dialogue, "cacheLines");
        s.render(rec, 0.1);
        check(layout != null && layout == field(dialogue, "cacheLines"), "line layout is reused while typing");
        s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE);
        s.render(rec, 0.5);
        for (int i = 0; i < 6 && field(s, "poemPage") == null; i++) { s.render(rec, 0.5); s.key(VnKey.ADVANCE); }
        Object page = field(s, "poemPage");
        check(page != null && String.valueOf(page).contains("poem_y2.jpg"), "custom poem paper: " + page);
        Method edited = VnSession.class.getDeclaredMethod("editedSayStyle");
        edited.setAccessible(true);
        check(!(Boolean) edited.invoke(s), "normal style restored");
    }

    private static void atlas() throws Exception {
        var image = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(3, 4, 0x80FFFFFF);
        var back = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(TtfGlyphAtlas.fastPng(image)));
        check(back.getRGB(3, 4) == 0x80FFFFFF, "fast PNG is lossless");
    }
}
