package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.DDLCCharacterRenderer;
import dev.dokicraft.renderer.Stage;
import dev.dokicraft.renpy.Interaction;
import dev.dokicraft.renpy.RenPyVariables;
import dev.dokicraft.resources.MemoryProvider;

import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.*;

/** Step 12.92: lyric font, AFM delay, {nw}, quick_menu, RigMouse scope, cosmos flash, letterbox. */
public final class Step1292SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }
    private static final List<double[]> warps = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        lyricFont();
        autoAndNoWait();
        quickMenu();
        rigMouse();
        cosmosAndLetterbox();
        System.out.println("Step1292SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static VnSession session(String source) throws Exception {
        Path install = Files.createTempDirectory("s1292");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), source);
        VnSession.Host host = new VnSession.Host() {
            @Override public void quit() { }
            @Override public void setMousePosition(double x, double y) { warps.add(new double[]{x, y}); }
        };
        return new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1292-data"), null, new NullAudioBackend(), host, x -> { });
    }

    private static Step1287SelfTest.Rec frames(VnSession s, double seconds) {
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(new MemoryProvider("x"));
        for (double t = 0; t < seconds - 1e-9; t += 0.05) { r = new Step1287SelfTest.Rec(new MemoryProvider("x")); s.render(r, 0.05); }
        return r;
    }

    private static boolean says(VnSession s, String text) {
        return s.currentInteraction() instanceof Interaction.Say say && say.text().equals(text);
    }

    private static boolean quickMenu(VnSession s) throws Exception {
        Method m = VnSession.class.getDeclaredMethod("quickMenuVisible");
        m.setAccessible(true);
        return (boolean) m.invoke(s);
    }

    private static void lyricFont() {
        MemoryProvider res = new MemoryProvider("m1");
        res.put("gui/font/m1.ttf", new byte[]{1});
        var mgr = Step1287SelfTest.scene(res, "label start:\n    show mcredits_1a\n    show mcredits_1b\n    pause\n", new RenPyVariables());
        var line = mgr.scene.find("mcredits_1a");
        check("gui/font/m1.ttf".equals(line.source.font()) && line.source.textSize() == 40f,
                "lyrics use monika_credits_text: " + line.source.font() + " " + line.source.textSize());
        // a font far wider than m1 must still not collide
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(res);
        mgr.scene.tick(40);
        new DDLCCharacterRenderer().renderAboveUi(r, Stage.fit(1280, 720, 1280, 720), mgr.scene);
        new DDLCCharacterRenderer().renderBeforeUi(r, Stage.fit(1280, 720, 1280, 720), mgr.scene, null, 0.016);
        check(r.texts.contains("Every day,"), "lyric drawn: " + r.texts);
    }

    private static void autoAndNoWait() throws Exception {
        VnSession s = session("label start:\n    \"So{space=50}{w=0.75}{nw}\"\n    \"It hurts--{nw}\"\n    \"Hi.\"\n    \""
                + "a".repeat(100) + "\"\n    menu:\n        \"go\":\n            pass\n");
        s.newGame();
        frames(s, 4.0);
        check(says(s, "Hi."), "{nw} lines advance without a click: " + s.currentInteraction());
        float x = (1280 - (58 + 42 * 4 + 66 + 12 * 5)) / 2f + 58 + 12 + 42 + 12 + 21;
        s.mousePressed(x, 690, 0);
        check(s.isAutoForward(), "Auto clicked");
        frames(s, 2.5);                 // 1.5 * (25 + 3) / 25 = 1.68 s
        check(!says(s, "Hi."), "a short line advances quickly");
        frames(s, 6.0);                 // 2 s typing + 7.5 s
        check(says(s, "a".repeat(100)), "a long line waits longer: " + s.currentInteraction());
        frames(s, 5.0);
        check(s.currentInteraction() instanceof Interaction.Menu, "stops at the choice");
    }

    private static void quickMenu() throws Exception {
        VnSession s = session("default quick_menu = True\nlabel start:\n    \"a\"\n    $ quick_menu = False\n    \"b\"\n"
                + "    $ quick_menu = True\n    window hide\n    pause\n");
        s.newGame();
        frames(s, 0.1);
        check(quickMenu(s), "shown with quick_menu True");
        s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE);
        frames(s, 0.1);
        check(!quickMenu(s), "hidden while quick_menu is False");
        s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE);
        frames(s, 0.1);
        check(!quickMenu(s), "hidden after window hide: " + s.currentInteraction());
    }

    private static void rigMouse() throws Exception {
        String three = "label start:\n    menu:\n        \"Natsuki.\":\n            pass\n        \"Yuri.\":\n            pass\n"
                + "        \"Monika.\":\n            pass\n";
        VnSession s = session(three);
        s.newGame();
        frames(s, 0.1);
        warps.clear();
        s.mouseMoved(640, 100);
        frames(s, 0.2);
        check(!warps.isEmpty() && warps.get(0)[1] > 100, "3-choice menu pulls the cursor down");
        s = session("label start:\n    menu:\n" + "        \"Monika\":\n            pass\n".repeat(11));
        s.newGame();
        frames(s, 0.1);
        warps.clear();
        s.mouseMoved(640, 100);
        frames(s, 0.5);
        check(warps.isEmpty(), "the 11 Monika answers are not rigged");
    }

    private static void cosmosAndLetterbox() throws Exception {
        VnSession s = session("label start:\n    \"hi\"\n");
        s.newGame();
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(new MemoryProvider("x")) {
            @Override public int width() { return 1280; }
            @Override public int height() { return 960; }
        };
        s.render(r, 0.05);
        check(r.fills.stream().anyMatch(f -> f.startsWith("0,0,1280,120:"))
                && r.fills.stream().anyMatch(f -> f.startsWith("0,840,1280,960:")), "4:3 window gets black bars: " + r.fills);
    }
}
