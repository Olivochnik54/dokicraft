package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.renpy.Interaction;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;

import java.lang.reflect.Field;
import java.nio.file.*;

/** Step 12.91: Skip, Auto-Forward and the "Your Reality" lyric displayables. */
public final class Step1291SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) throws Exception {
        skip();
        auto();
        lyrics();
        System.out.println("Step1291SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static VnSession session(String source) throws Exception {
        Path install = Files.createTempDirectory("s1291");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), source);
        return new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1291-data"), null, new NullAudioBackend(), () -> { }, x -> { });
    }

    private static VnSettings settings(VnSession s) throws Exception {
        Field f = VnSession.class.getDeclaredField("settings");
        f.setAccessible(true);
        return (VnSettings) f.get(s);
    }

    private static Step1287SelfTest.Rec frames(VnSession s, double seconds) {
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(new MemoryProvider("x"));
        for (double t = 0; t < seconds; t += 0.05) { r = new Step1287SelfTest.Rec(new MemoryProvider("x")); s.render(r, 0.05); }
        return r;
    }

    private static boolean says(VnSession s, String text) {
        return s.currentInteraction() instanceof Interaction.Say say && say.text().equals(text);
    }

    private static String lines(int n) {
        StringBuilder b = new StringBuilder("define dissolve = Dissolve(1.0)\nlabel start:\n");
        for (int i = 0; i < n; i++) b.append("    \"line ").append(i).append("\"\n    with dissolve\n    pause 2.0\n");
        return b.toString();
    }

    private static void skip() throws Exception {
        VnSession s = session(lines(20) + "    menu:\n        \"go\":\n            pass\n    \"after\"\n    \"later\"\n");
        s.newGame();
        frames(s, 0.1);
        s.toggleSkipping();
        frames(s, 6.0);
        check(s.currentInteraction() instanceof Interaction.Menu && !s.isSkipping(),
                "20 lines with transitions and pauses are skipped, then the menu stops it: " + s.currentInteraction());
        s.key(VnKey.ADVANCE);
        check(!s.isSkipping(), "no resume while After Choices is off");

        s = session(lines(5));
        s.newGame();
        s.toggleSkipping();
        s.key(VnKey.ADVANCE);
        check(!s.isSkipping() && says(s, "line 0"), "a key press stops the skip without advancing");

        s = session(lines(5));
        s.newGame();
        settings(s).skipUnseen = false;
        s.toggleSkipping();
        frames(s, 1.0);
        check(!s.isSkipping() && says(s, "line 0"), "unseen text stops the skip when Unseen Text is off");

        s = session("label start:\n    \"one\"\n    menu:\n        \"go\":\n            pass\n    \"two\"\n    \"three\"\n");
        s.newGame();
        settings(s).skipAfterChoices = true;
        s.toggleSkipping();
        frames(s, 0.5);
        s.key(VnKey.DOWN);
        s.key(VnKey.ADVANCE);
        check(s.isSkipping(), "After Choices resumes skipping: " + s.currentInteraction());

        s = session("default _skipping = False\nlabel start:\n    \"one\"\n");
        s.newGame();
        s.variables().vars.put("_skipping", false);
        s.toggleSkipping();
        check(!s.isSkipping(), "_skipping = False blocks Skip");

        s = session("default persistent.playthrough = 3\nlabel start:\n    pause 5.0\n    \"monika\"\n    return\n"
                + "label ch30_noskip:\n    \"no skipping\"\n    jump ch30_loop\nlabel ch30_loop:\n    return\n");
        s.newGame();
        s.setSkipping(true);
        frames(s, 0.5);
        check(says(s, "no skipping"), "Act 3 trap fires even when Ctrl was pressed during a pause: " + s.currentInteraction());
    }

    private static void auto() throws Exception {
        VnSession s = session("label start:\n    \"one\"\n    \"two{w}three\"\n    menu:\n        \"go\":\n            pass\n");
        s.newGame();
        settings(s).autoForwardTime = 3f;
        float x = (1280 - (58 + 42 * 4 + 66 + 12 * 5)) / 2f + 58 + 12 + 42 + 12 + 21;   // the Auto button
        s.render(new Step1287SelfTest.Rec(new MemoryProvider("x")), 0.01);
        s.mousePressed(x, 690, 0);
        check(s.isAutoForward() && Boolean.TRUE.equals(s.variables().vars.get("_preferences.afm_enable")),
                "Auto button enables afm");
        frames(s, 2.0);
        check(says(s, "one"), "waits for the Auto-Forward Time");
        frames(s, 2.0);
        check(says(s, "two{w}three"), "then advances");
        frames(s, 10.0);
        check(s.currentInteraction() instanceof Interaction.Menu, "passes {w} and stops at the choice: " + s.currentInteraction());
    }

    private static void lyrics() throws Exception {
        VnSession s = session("label start:\n    show mcredits_1a zorder 50\n    show mcredits_7 zorder 51\n    pause 100\n");
        MemoryProvider probe = new MemoryProvider("x");
        probe.put("images/cg/credits/1.png", PngWriter.encode(4, 4, new int[16]));
        s.newGame();
        Step1287SelfTest.Rec r = frames(s, 9.0);
        check(r.texts.stream().noneMatch(t -> t.startsWith("Every")), "nothing before 10.33 s: " + r.texts);
        r = frames(s, 2.0);
        check(r.texts.stream().anyMatch(t -> !t.isEmpty() && "Every day,".startsWith(t) && !t.equals("Every day,")),
                "the line is being written out: " + r.texts);
        r = frames(s, 8.0);
        check(r.texts.contains("Every day,"), "full line: " + r.texts);
        check(r.draws.stream().noneMatch(d -> d.contains("cg/credits")), "no CG stands in for a lyric: " + r.draws);
    }
}
