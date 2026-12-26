package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.*;
import dev.dokicraft.renderer.*;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.*;

import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;

/** Step 12.88: Act 3 room/intro/waits/restart, stab_6 eyes and blood, console typing, outlines, layer order. */
public final class Step1288SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) throws Exception {
        parser();
        roomLayers();
        stabEyesAndBlood();
        consoleTyping();
        introReplayAndWaits();
        restartToMenu();
        outline();
        noiseBelowUi();
        System.out.println("Step1288SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void parser() {
        Script script = new Script();
        new RenPyParser(script).parse("p.rpy", """
label start:
    call draw (drawtext="ab")
    $ if True: x = 1
    show sayori 4r
    show splash-glitch2
label draw(drawtext=""):
    return
""");
        script.finish();
        check(script.labels.containsKey("draw"), "label kwargs, one-line if, numeric and hyphenated image names parse");
    }

    static MemoryProvider images(String... names) {
        MemoryProvider res = new MemoryProvider("1288");
        byte[] png = PngWriter.encode(16, 16, new int[256]);
        for (String n : names) res.put(n, png);
        return res;
    }

    static void roomLayers() {
        MemoryProvider res = images("images/cg/monika/mask.png", "images/cg/monika/mask_2.png",
                "images/cg/monika/mask_3.png", "images/cg/monika/maskb.png", "images/cg/monika/monika_bg.png",
                "images/cg/monika/monika_bg_highlight.png");
        DDLCSceneManager mgr = Step1287SelfTest.scene(res, """
image monika_bg_highlight:
    "images/cg/monika/monika_bg_highlight.png"
    function monika_alpha
image room_mask = LiveComposite((1280, 720), (0, 0), "mask_test", (0, 0), "mask_test2")
label start:
    show mask_2
    show mask_3
    show room_mask as rm:
        size (320,180)
        pos (30,200)
    show monika_bg
    show monika_bg_highlight
    pause
""", new RenPyVariables());
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(res);
        DDLCBackgroundRenderer bg = new DDLCBackgroundRenderer();
        Stage st = Stage.fit(1280, 720, 1280, 720);
        mgr.scene.tick(4 * Math.PI);           // st = 4*pi -> sin(st/8) = 1 -> highlight at its peak
        bg.render(r, st, mgr.scene);
        check(r.draws.stream().noneMatch(d -> d.contains("/mask.png") || d.contains("/maskb.png")),
                "raw AnimatedMask textures are never painted over the windows: " + r.draws);
        int m2 = r.firstIndex("images/cg/monika/mask_2.png"), room = r.firstIndex("images/cg/monika/monika_bg.png");
        int glow = r.firstIndex("images/cg/monika/monika_bg_highlight.png");
        check(m2 >= 0 && m2 < room && room < glow, "order is mask_2/mask_3, then monika_bg, then highlight");
        check(AtlFunctions.monikaAlpha(0) < 0.001 && AtlFunctions.monikaAlpha(4 * Math.PI) > 0.999,
                "monika_alpha pulses between 0 and 1");
        r.clear(); mgr.scene.tick(4 * Math.PI); bg.render(r, st, mgr.scene);
        check(r.firstIndex("images/cg/monika/monika_bg_highlight.png") < 0, "highlight is invisible between pulses: " + r.draws);
    }

    static void stabEyesAndBlood() {
        MemoryProvider res = images("images/yuri/stab/6-mask.png", "images/yuri/stab/6-eyes.png",
                "images/yuri/stab/6.png", "gui/blood_drop.png");
        DDLCSceneManager mgr = Step1287SelfTest.scene(res, """
image yuri stab_6 = LiveComposite((960,960), (0, 0), "yuri/stab/6-mask.png", (0, 0), "yuri/stab/6-eyes.png", (0, 0), "yuri/stab/6.png")
label start:
    show yuri stab_6
    show blood as blood2:
        pos (635,335)
    pause
""", new RenPyVariables());
        Sprite blood = mgr.scene.find("blood2");
        check(blood != null && !blood.background && blood.emitter != null, "blood is a particle sprite, not a backdrop");
        check(Math.abs(AtlFunctions.stab6EyesYOffset(3.5) + 15.0) < 1e-9 && Math.abs(AtlFunctions.stab6EyesYOffset(1.0)) <= 0.5,
                "eyes tremble first, then roll up 15 px");
        DDLCCharacterRenderer chars = new DDLCCharacterRenderer();
        Stage st = Stage.fit(1280, 720, 1280, 720);
        Step1287SelfTest.Rec a = new Step1287SelfTest.Rec(res), b = new Step1287SelfTest.Rec(res);
        mgr.scene.tick(0.5); chars.renderBeforeUi(a, st, mgr.scene, null, 0.016);
        mgr.scene.tick(3.0); chars.renderBeforeUi(b, st, mgr.scene, null, 0.016);
        String eyes = "images/yuri/stab/6-eyes.png";
        check(y(b, eyes) < y(a, eyes), "the eye layer moves up on screen: " + y(a, eyes) + " -> " + y(b, eyes));
        int e = b.firstIndex(eyes);
        check(b.firstIndex("images/yuri/stab/6-mask.png") < e && e < b.firstIndex("images/yuri/stab/6.png@"),
                "eyes stay between the white mask and the face");
        check(b.firstIndex("gui/blood_drop.png") > b.lastIndex("images/yuri/stab/6.png@"), "blood is painted above Yuri: " + b.draws);
    }

    private static int y(Step1287SelfTest.Rec r, String key) {
        int i = r.firstIndex(key);
        return i < 0 ? Integer.MIN_VALUE : Integer.parseInt(r.draws.get(i).split("@")[1].split(" ")[0].split(",")[1]);
    }

    static void consoleTyping() {
        MemoryProvider res = images();
        RenPyVariables vars = new RenPyVariables();
        AudioMixer mixer = new AudioMixer(new NullAudioBackend(), new VnSettings(), res, x -> {});
        Script script = new Script();
        new RenPyParser(script).parse("c.rpy", """
image console_text = ParameterizedText(style="console_text_console", anchor=(0,0), xpos=30, ypos=10)
label start:
    show console_text "_" as ctext zorder 100
    show console_text "abcdef" as ctext zorder 100
    pause 1
    show console_text "_" as ctext zorder 100
    pause 1
    show console_text "ghijkl" as ctext zorder 100
    pause 1
""");
        script.finish();
        DDLCSceneManager mgr = new DDLCSceneManager(res, mixer, x -> {}, vars);
        RenPyInterpreter it = new RenPyInterpreter(script, vars, mgr);
        it.runInit(); it.start("start"); it.step();
        DDLCCharacterRenderer chars = new DDLCCharacterRenderer();
        Stage st = Stage.fit(1280, 720, 1280, 720);
        check(frames(mgr, chars, st, res).equals(List.of("_", "a_", "ab_", "abc_", "abcd_", "abcde_", "abcdef")),
                "one letter per frame at 30 cps with a cursor: " + frames(mgr, chars, st, res));
        it.step(); mgr.scene.tick(1.0); it.step();
        List<String> second = frames(mgr, chars, st, res);
        check(second.contains("g_") && second.contains("ghijkl"), "the next command types again: " + second);
    }

    private static List<String> frames(DDLCSceneManager mgr, DDLCCharacterRenderer chars, Stage st, MemoryProvider res) {
        Sprite s = mgr.scene.find("ctext");
        List<String> seen = new ArrayList<>();
        double start = mgr.scene.clock;
        for (int i = 0; i <= 6; i++) {
            mgr.scene.tick(start + i / 30.0 - mgr.scene.clock + (i == 0 ? 0 : 0.001));
            Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(res);
            chars.renderBeforeUi(r, st, mgr.scene, null, 0.016); chars.renderAboveUi(r, st, mgr.scene);
            seen.add(r.texts.isEmpty() ? "" : r.texts.get(r.texts.size() - 1));
        }
        return seen;
    }

    static VnSession session(String source) throws Exception {
        Path install = Files.createTempDirectory("s1288");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), source);
        return new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1288-data"), null, new NullAudioBackend(), () -> {}, x -> {});
    }

    static void introReplayAndWaits() throws Exception {
        VnSession s = session("""
label start:
    $ persistent.autoload = "ch30_main"
    jump ch30_main
label ch30_main:
    "intro one"
    "intro two"
    "intro three"
    jump ch30_loop
label ch30_noskip:
    "reaction"
    if persistent.current_monikatopic != 0:
        "Now, where was I"
    jump ch30_loop
label ch30_loop:
    pause 5
    "topic"
    jump ch30_loop
""");
        s.variables().persistent.map.put("playthrough", 3L);
        s.newGame();
        s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE);
        s.setSkipping(true);
        check(say(s, "reaction"), "skip attempt runs ch30_noskip");
        s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE);
        check(say(s, "intro two"), "the interrupted line comes back (Step 12.90): " + s.currentInteraction());
        for (int i = 0; i < 12 && !(s.currentInteraction() instanceof Interaction.Pause); i++) s.key(VnKey.ADVANCE);
        Interaction wait = s.currentInteraction();
        check(wait instanceof Interaction.Pause, "after the replay ch30_loop is reached normally");
        s.key(VnKey.ADVANCE); s.mousePressed(600f, 300f, 0); s.advanceKeyRepeat();
        check(s.currentInteraction() == wait, "click / Space cannot cut a ch30_loop wait");
    }

    private static boolean say(VnSession s, String start) {
        return s.currentInteraction() instanceof Interaction.Say a && a.text().startsWith(start);
    }

    static void restartToMenu() throws Exception {
        VnSession s = session("""
label start:
    $ persistent.playthrough = 4
    $ renpy.full_restart(transition=None, label="splashscreen")
label splashscreen:
    scene white
    pause 1
    return
""");
        s.newGame();
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(new MemoryProvider("x"));
        s.markStartupPresentationReady();
        for (int i = 0; i < 40; i++) s.render(r, 0.1);
        Field f = VnSession.class.getDeclaredField("mode"); f.setAccessible(true);
        check("MENU".equals(String.valueOf(f.get(s))), "full_restart(splashscreen) ends in the title menu: " + f.get(s));
    }

    static void outline() {
        try (TtfGlyphAtlas atlas = new TtfGlyphAtlas(new java.awt.Font("SansSerif", java.awt.Font.PLAIN, 20), false, false, 32f)) {
            TtfGlyphAtlas.Glyph g = atlas.layout("I").get(0).glyph();
            TtfGlyphAtlas.Glyph rim = atlas.outlineGlyph(g, 4f);
            check(rim != null && rim.width() >= g.width() + 16 && Math.abs(rim.advance() - g.advance()) < 1e-6,
                    "outline glyph is grown by the radius and keeps the advance");
            check(atlas.outlineGlyph(g, 4f) == rim, "outline glyphs are cached");
            java.awt.image.BufferedImage page = atlas.pages().get(rim.page()).image();
            int cx = rim.x() + rim.width() / 2, cy = rim.y() + rim.height() / 2;
            check((page.getRGB(cx, cy) >>> 24) == 255 && (page.getRGB(cx + g.width() / 2 + 4, cy) >>> 24) == 255,
                    "the silhouette is solid: one draw, no rings");
        }
    }

    static void noiseBelowUi() {
        MemoryProvider res = images("images/bg/noise1.jpg", "images/bg/noise2.jpg");
        DDLCSceneManager mgr = Step1287SelfTest.scene(res, """
label start:
    show noise zorder 9
    pause
""", new RenPyVariables());
        DDLCCharacterRenderer chars = new DDLCCharacterRenderer();
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(res);
        Stage st = Stage.fit(1280, 720, 1280, 720);
        chars.renderBeforeUi(r, st, mgr.scene, null, 0.016);
        r.clear(); chars.renderAboveUi(r, st, mgr.scene);
        check(r.draws.isEmpty(), "noise is never deferred above the textbox / Menu: " + r.draws);
    }
}
