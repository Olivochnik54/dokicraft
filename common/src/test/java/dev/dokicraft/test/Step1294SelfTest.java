package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Step 12.94: bare colors, poem leak, ATL positions, front layer, moves, splash menu, Act 1 save rejection. */
public final class Step1294SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String what) {
        if (ok) passed++; else { failed++; System.out.println("FAIL: " + what); }
    }

    private static VnSession session(String source) throws Exception {
        Path install = Files.createTempDirectory("s1294");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), source);
        return new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1294-data"), null, new NullAudioBackend(), () -> { }, x -> { });
    }
    private static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }
    private static boolean says(VnSession s, String text) {
        return s.currentInteraction() instanceof Interaction.Say say && say.text().equals(text);
    }
    private static void frame(VnSession s, double dt) { s.render(new Step1287SelfTest.Rec(new MemoryProvider("x")), dt); }
    private static void next(VnSession s) { frame(s, 0.5); s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE); frame(s, 0.5); }

    public static void main(String[] args) throws Exception {
        check(Py.parseColor("ff0000") == Py.parseColor("#ff0000"), "bare rrggbb");
        check(Py.parseColor("80224466") == Py.parseColor("#80224466"), "bare 8-digit");
        boolean rejected = false;
        try { Py.parseColor("red"); } catch (RuntimeException e) { rejected = true; }
        check(rejected, "names are still rejected");

        scene();
        motion();
        poemLeak();
        splashMenu();
        staleSave();

        System.out.println("Step1294SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void scene() {
        MemoryProvider res = new MemoryProvider("t");
        byte[] png = PngWriter.encode(4, 4, new int[16]);
        for (String p : new String[]{"images/monika/1l.png", "images/cg/s_kill.png", "images/cg/s_kill_bg.png"}) res.put(p, png);
        var mgr = Step1287SelfTest.scene(res, """
                label start:
                    show expression "images/monika/1l.png" as monika onlayer front
                    show black zorder 4
                    show black as bar zorder 9:
                        size (1280,500)
                    show layer master:
                        truecenter
                        zoom 1.3 rotate 8
                    return
                """, new RenPyVariables());
        check(mgr.scene.find("monika").front, "onlayer front is kept");
        Sprite black = mgr.scene.find("black"), bar = mgr.scene.find("bar");
        check(black.background && black.source.solid() && !black.front, "raised black is a cover");
        check(!(bar.background && bar.source.solid()), "the sized credits bar is not treated as a cover");
        check(Math.abs(mgr.layerRotation("master") - 8f) < 0.01f, "layer rotation: " + mgr.layerRotation("master"));
        check(AtlProgram.BUILTIN_POSITIONS.containsKey("truecenter")
                && AtlProgram.BUILTIN_POSITIONS.containsKey("topleft"), "built-in positions");
    }

    private static void motion() {
        var move = new Sprite.Motion(400f, Float.NaN, false, 0f, false, 0);
        check(move.x(640f, 0) == 400f && move.x(640f, 0.125) > 500f && move.x(640f, 0.125) < 640f
                && move.x(640f, 0.3) == 640f, "0.25 s ease between positions");
        var hop = new Sprite.Motion(Float.NaN, Float.NaN, false, 20f, false, 0);
        check(Math.abs(hop.yoffset(0.1) + 20f) < 0.1f && Math.abs(hop.yoffset(0.25)) < 0.1f, "hop up and back");
    }

    private static void poemLeak() throws Exception {
        VnSession s = session("""
                default persistent.playthrough = 2
                init python:
                    class Poem:
                        def __init__(self, author="", title="", text=""):
                            self.author = author
                            self.title = title
                            self.text = text
                    poem_y = Poem("yuri", "Wheel", "A wheel")
                label start:
                    call showpoem (poem_y)
                    call poem_special_1
                    "after"
                label showpoem(poem=None):
                    $ renpy.ui.interact()
                    return
                label poem_special_1:
                    $ renpy.ui.interact()
                    return
                """);
        s.newGame();
        check(field(s, "poemPage") != null, "regular poem opens");
        next(s);
        check(field(s, "poemPage") == null, "special poem does not reopen the regular poem");

        Method allow = VnSession.class.getDeclaredMethod("allowSkippingAfterPoem");
        allow.setAccessible(true);
        RenPyVariables vars = (RenPyVariables) field(s, "vars");
        vars.vars.put("allow_skipping", Boolean.FALSE);
        allow.invoke(s);
        check(Boolean.TRUE.equals(vars.vars.get("allow_skipping")), "poem minigame restores skipping");
    }

    private static void splashMenu() throws Exception {
        VnSession s = session("""
                label splashscreen:
                    "warning"
                    return
                label start:
                    "story"
                    return
                """);
        s.newGame();
        Method visible = VnSession.class.getDeclaredMethod("quickMenuVisible");
        visible.setAccessible(true);
        frame(s, 0.5);
        check(says(s, "story") && (Boolean) visible.invoke(s), "quick menu in the story: " + s.currentInteraction());
    }

    private static void staleSave() throws Exception {
        VnSession s = session("""
                default persistent.playthrough = 0
                label start:
                    "one"
                    "two"
                    return
                """);
        s.newGame();
        frame(s, 0.5);
        s.save(1);
        RenPyVariables vars = (RenPyVariables) field(s, "vars");
        s.load(1);
        check(!s.confirmOpen(), "same act loads normally");
        vars.persistent.map.put("playthrough", 2L);
        s.load(1);
        check(s.confirmOpen() && String.valueOf(field(s, "confirmMessage")).contains("sayori.chr"),
                "Act 1 save in Act 2 reports the missing file");
        s.key(VnKey.MENU);
        check(s.confirmOpen(), "the OK box cannot be cancelled");
        s.key(VnKey.ADVANCE);
        check(s.confirmOpen() && String.valueOf(field(s, "confirmMessage")).contains("corrupt"), "second box");
        s.key(VnKey.ADVANCE);
        check(!s.confirmOpen() && says(s, "one"), "a new game starts: " + s.currentInteraction());
    }
}
