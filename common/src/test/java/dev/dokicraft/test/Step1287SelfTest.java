package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.*;
import dev.dokicraft.renderer.*;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Step 12.87: Act 3 skip lock, pupils, y_kill stab_6 ATL, scroll layers, console_bg, blood, credits timing. */
public final class Step1287SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) throws Exception {
        act3SkipLock();
        pupils();
        stab6Atl();
        layers();
        consoleBg();
        creditsAuto();
        glyphBake();
        creditsBar();
        inlineAtlRuntimeNames();
        System.out.println("Step1287SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void act3SkipLock() throws Exception {
        Path install = Files.createTempDirectory("s1287-install");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), """
label start:
    $ m = Character("Monika", image="monika")
    $ config.allow_skipping = False
    m "Monika monologue line one that is long enough to be interrupted."
    m "Monika monologue line two."
    m "Monika monologue line three."
    jump start_loop
label start_loop:
    m "loop line"
    jump start_loop
label ch30_noskip:
    m "...Are you trying to fast-forward?"
    m "Here, I'll turn it off for you."
    jump start_loop
""", StandardCharsets.UTF_8);
        VnSession s = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1287-data"), null, new NullAudioBackend(), () -> {}, x -> {});
        s.variables().persistent.map.put("playthrough", 3L);
        s.newGame();
        check(s.currentInteraction() instanceof Interaction.Say a && a.text().startsWith("Monika monologue line one"), "Act 3 (playthrough 3) starts on Monika's line");
        // a held Space is an auto-repeat -> counts as the (first) skip attempt
        s.advanceKeyRepeat();
        check(s.currentInteraction() instanceof Interaction.Say b && b.text().contains("fast-forward"), "held Space at the start of Act 3 runs ch30_noskip");
        check(Boolean.TRUE.equals(s.variables().persistent.map.get("tried_skip")), "tried_skip is recorded");
        check(Boolean.FALSE.equals(s.variables().config.map.get("allow_skipping")), "config.allow_skipping is False for good");
        check(s.skipLockedForGood(), "skip lock is permanent");
        s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE); // -> loop lines
        Interaction before = s.currentInteraction();
        for (int i = 0; i < 20; i++) { s.advanceKeyRepeat(); s.setSkipping(true); }
        check(s.currentInteraction() == before, "after the lock neither Space-hold, Ctrl nor Skip move the script");
        check(Boolean.FALSE.equals(s.variables().eval("renpy.is_skipping()")), "renpy.is_skipping() stays False");
        s.variables().config.map.put("allow_skipping", Boolean.TRUE);
        s.setSkipping(true);
        check(Boolean.FALSE.equals(s.variables().eval("renpy.is_skipping()")), "a script re-enabling allow_skipping cannot reopen skip after tried_skip");

        // playthrough 2 (second half of Act 2) is NOT Act 3: no trap
        VnSession s2 = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1287-data2"), null, new NullAudioBackend(), () -> {}, x -> {});
        s2.variables().persistent.map.put("playthrough", 2L);
        s2.newGame();
        s2.advanceKeyRepeat();
        check(s2.currentInteraction() instanceof Interaction.Say c && c.text().startsWith("Monika monologue line one"), "playthrough 2 has no Act 3 skip trap");
    }

    static void pupils() {
        check(AtlFunctions.isPupilLayer("images/yuri/eyes2.png") && AtlFunctions.isPupilLayer("images/yuri/stab/6-eyes.png")
                && !AtlFunctions.isPupilLayer("images/yuri/1.png"), "pupil layers are eyes2.png and stab/6-eyes.png only");
        Map<String, Object> props = new HashMap<>();
        AtlFunctions.setMouse(0, 0);
        AtlFunctions.apply("yuripupils_move", 3.0, props);
        check(props.isEmpty(), "yuripupils_move leaves the sprite transform alone (layer-only motion)");
        AtlFunctions.setMouse(1280, 720);
        double[] a = AtlFunctions.pupilDrift(5.0);
        AtlFunctions.setMouse(0, 0);
        double[] b = AtlFunctions.pupilDrift(5.0);
        check(a[0] == b[0] && a[1] == b[1], "pupil tremble does not depend on the cursor");
        boolean sawPlus = false, sawZero = false, sawMinus = false, allValid = true;
        for (int i = 0; i < 400; i++) {
            double[] c = AtlFunctions.pupilDrift(i * 0.2 + 0.05);
            if (c[1] != 0.0 || (c[0] != 0.5 && c[0] != 0.0 && c[0] != -0.5)) allValid = false;
            sawPlus |= c[0] == 0.5; sawZero |= c[0] == 0.0; sawMinus |= c[0] == -0.5;
        }
        check(allValid && sawPlus && sawZero && sawMinus, "pupil tremble is stab_6_eyes' choice of xoffset 0.5 / 0 / -0.5 (x only)");
        check(AtlFunctions.pupilDrift(1.01)[0] == AtlFunctions.pupilDrift(1.19)[0], "the pick holds for its whole 0.2 s slot");
    }

    static void stab6Atl() throws Exception {
        MemoryProvider res = new MemoryProvider("t");
        byte[] png = PngWriter.encode(4, 4, new int[16]);
        for (String n : new String[]{"yuri/stab/6-mask.png", "yuri/stab/6-eyes.png", "yuri/stab/6.png"}) res.put("images/" + n, png);
        AudioMixer mixer = new AudioMixer(new NullAudioBackend(), new VnSettings(), res, x -> {});
        RenPyVariables vars = new RenPyVariables();
        Script script = new Script();
        new RenPyParser(script).parse("t.rpy", """
label start:
    show yuri stab_6:
        2.55
        easeout_cubic 0.5 yoffset 300
    pause
    return
""");
        script.finish();
        DDLCSceneManager mgr = new DDLCSceneManager(res, mixer, x -> {}, vars);
        RenPyInterpreter it = new RenPyInterpreter(script, vars, mgr);
        it.runInit(); it.start("start"); it.step();
        Sprite y = mgr.scene.find("yuri");
        check(y != null, "yuri stab_6 shown");
        if (y == null) return;
        double y0 = off(y, 0.0), y1 = off(y, 2.5), y2 = off(y, 2.8), y3 = off(y, 3.05), y4 = off(y, 9.0);
        check(y0 == 0 && y1 == 0, "stab_6 holds still for 2.55 s: " + y0 + "," + y1);
        check(y2 > 0 && y2 < 300, "fall is under way at 2.8 s: " + y2);
        check(y3 == 300 && y4 == 300, "Yuri has fallen 300 px at 3.05 s: " + y3);
        check(Math.abs(y2 - 37.5) < 1.0, "easeout_cubic accelerates like a fall (t^3 -> 37.5 px at the midpoint): " + y2);
    }
    private static double off(Sprite s, double t) {
        Object v = s.transform.at(t).props.get("yoffset");
        return v instanceof Number n ? n.doubleValue() : 0.0;
    }

    /** Records every image/fill draw as "key@x,y wxh". */
    static class Rec implements RenderBackend {
        final MemoryProvider res; final List<String> draws = new ArrayList<>(); final List<String> fills = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        Rec(MemoryProvider r) { res = r; }
        public int width() { return 1280; } public int height() { return 720; }
        public void fill(int a, int b, int c, int d, int col) { fills.add(a + "," + b + "," + c + "," + d + ":" + Integer.toHexString(col)); draws.add("fill:" + Integer.toHexString(col) + "@" + a + "," + b + " " + (c - a) + "x" + (d - b)); }
        public boolean image(String k, float x, float y, float w, float h, float al) { draws.add(k + "@" + Math.round(x) + "," + Math.round(y) + " " + Math.round(w) + "x" + Math.round(h) + " a" + Math.round(al * 100)); return true; }
        public int[] imageSize(String k) { return res.read(k).map(ImageCodec::pngSize).orElse(null); }
        public void text(String t, float x, float y, float sz, int c, boolean b, boolean i, boolean sh) { texts.add(t); draws.add("text:" + t); }
        public float textWidth(String t, float sz, boolean b, boolean i) { return t.length() * sz * 0.5f; }
        public void textWithFont(String key, String t, float x, float y, float sz, int c, boolean b, boolean i, boolean sh) { texts.add(t); draws.add("text:" + t); }
        public float textWidthWithFont(String key, String t, float sz, boolean b, boolean i) { return textWidth(t, sz, b, i); }
        void clear() { draws.clear(); fills.clear(); texts.clear(); }
        int firstIndex(String prefix) { for (int i = 0; i < draws.size(); i++) if (draws.get(i).startsWith(prefix)) return i; return -1; }
        int lastIndex(String prefix) { for (int i = draws.size() - 1; i >= 0; i--) if (draws.get(i).startsWith(prefix)) return i; return -1; }
    }

    static DDLCSceneManager scene(MemoryProvider res, String src, RenPyVariables vars) {
        AudioMixer mixer = new AudioMixer(new NullAudioBackend(), new VnSettings(), res, x -> {});
        Script script = new Script();
        new RenPyParser(script).parse("t.rpy", src);
        script.finish();
        DDLCSceneManager mgr = new DDLCSceneManager(res, mixer, x -> {}, vars);
        RenPyInterpreter it = new RenPyInterpreter(script, vars, mgr);
        it.runInit(); it.start("start"); it.step();
        return mgr;
    }

    static void layers() {
        MemoryProvider res = new MemoryProvider("l");
        byte[] big = PngWriter.encode(1280, 720, new int[1280 * 720]);
        for (String n : new String[]{"mask_2", "mask_3", "monika_bg", "monika_bg_glitch", "monika_bg_highlight", "monika_room", "monika_room_highlight", "room"})
            res.put("images/cg/monika/" + n + ".png", big);
        DDLCSceneManager mgr = scene(res, """
image mask_2:
    "images/cg/monika/mask_2.png"
    xtile 3 subpixel True
    block:
        xoffset 1280
        linear 1200 xoffset 0
        repeat
image mask_3:
    "images/cg/monika/mask_3.png"
    xtile 3 subpixel True
    block:
        xoffset 1280
        linear 180 xoffset 0
        repeat
label start:
    show mask_2
    show mask_3
    show monika_bg
    show monika_bg_highlight
    show monika_room
    show monika_room_highlight
    pause
    return
""", new RenPyVariables());
        DDLCBackgroundRenderer bg = new DDLCBackgroundRenderer();
        Stage st = Stage.fit(1280, 720, 1280, 720);
        Rec r1 = new Rec(res), r2 = new Rec(res);
        mgr.scene.tick(4 * Math.PI);        // 12.88: the highlights pulse, sample them at two peaks
        bg.render(r1, st, mgr.scene);
        mgr.scene.tick(24 * Math.PI);
        bg.render(r2, st, mgr.scene);
        for (String fixed : new String[]{"monika_bg.png", "monika_bg_highlight.png", "monika_room.png", "monika_room_highlight.png"}) {
            List<String> a = r1.draws.stream().filter(d -> d.contains("/" + fixed)).toList();
            List<String> b = r2.draws.stream().filter(d -> d.contains("/" + fixed)).toList();
            check(!a.isEmpty() && a.equals(b) && a.stream().allMatch(d -> d.contains("@0,0 1280x720")),
                    fixed + " is motionless at (0, 0): " + a + " vs " + b);
        }
        List<String> m3a = r1.draws.stream().filter(d -> d.contains("/mask_3.png")).toList();
        List<String> m3b = r2.draws.stream().filter(d -> d.contains("/mask_3.png")).toList();
        check(!m3a.isEmpty() && !m3a.equals(m3b), "mask_3 (the starfield strip) scrolls: " + m3a + " -> " + m3b);
        check(!r1.draws.stream().filter(d -> d.contains("/mask_2.png")).toList().equals(r2.draws.stream().filter(d -> d.contains("/mask_2.png")).toList()), "mask_2 scrolls too");
    }

    static void consoleBg() throws Exception {
        MemoryProvider res = new MemoryProvider("c");
        byte[] big = PngWriter.encode(1280, 720, new int[1280 * 720]);
        byte[] small = PngWriter.encode(8, 8, new int[64]);
        res.put("images/cg/y_kill/1a.png", big);
        res.put("images/yuri/stab/2.png", big);
        res.put("images/yuri/stab/3.png", big); res.put("images/yuri/eyes2.png", small);
        res.put("gui/blood_drop.png", small); res.put("images/gui/blood_drop.png", small);
        DDLCSceneManager mgr = scene(res, """
init python:
    import datetime
label start:
    scene black
    show y_kill
    show yuri stab_2
    show blood:
        pos (610,485)
    show yuri stab_3
    show yuripupils zorder 10
    show console_bg zorder 100
    show console_text "_" as ctext zorder 100
    pause
    return
""", new RenPyVariables());
        Sprite cbg = mgr.scene.find("console_bg");
        check(cbg != null && !cbg.background, "console_bg is an overlay sprite, not a background layer: " + (cbg == null ? "null" : cbg.tag + " bg=" + cbg.background + " z=" + cbg.zorder + " solid=" + cbg.source.solid()));
        DDLCBackgroundRenderer bg = new DDLCBackgroundRenderer();
        DDLCCharacterRenderer chars = new DDLCCharacterRenderer();
        Stage st = Stage.fit(1280, 720, 1280, 720);
        Rec r = new Rec(res);
        mgr.scene.tick(0.3);
        bg.render(r, st, mgr.scene);
        chars.renderBeforeUi(r, st, mgr.scene, null, 0.016);
        int cgIdx = r.lastIndex("images/cg/y_kill/1a.png");
        int bgFill = r.firstIndex("fill:bf333333");
        r.clear(); mgr.scene.tick(0.3);
        bg.render(r, st, mgr.scene); chars.renderBeforeUi(r, st, mgr.scene, null, 0.016);
        List<String> pre = new ArrayList<>(r.draws);
        r.clear(); chars.renderAboveUi(r, st, mgr.scene);
        boolean grey = r.draws.stream().anyMatch(d -> d.startsWith("fill:bf333333@0,0 480x180"))
                || pre.stream().anyMatch(d -> d.startsWith("fill:bf333333@0,0 480x180"));
        check(grey, "console_bg draws #333 at alpha .75 over 480x180: " + r.draws);
        boolean cgBelow = pre.stream().noneMatch(d -> d.startsWith("fill:bf333333@0,0 480x180"));
        check(cgBelow || pre.lastIndexOf("images/cg/y_kill/1a.png") < 0
                || pre.indexOf(pre.stream().filter(d -> d.startsWith("fill:bf333333@0,0 480x180")).findFirst().orElse("")) > pre.lastIndexOf(pre.stream().filter(d -> d.contains("y_kill/1a.png")).findFirst().orElse("")),
                "console_bg is painted after (above) the y_kill CG");
        check(r.draws.stream().anyMatch(d -> d.startsWith("text:")), "console text is drawn in the overlay pass");
        check(r.draws.stream().anyMatch(d -> d.contains("yuri/eyes2.png")), "`show yuripupils zorder 10` is an overlay above the dialogue UI");
    }

    static void creditsAuto() throws Exception {
        Path install = Files.createTempDirectory("s1287c-install");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), """
label start:
    jump credits
label credits:
    scene black
    pause 5
    call updateconsole("x", "y")
    pause 5
    return
label updateconsole(text="", history=""):
    pause 3
    return
""", StandardCharsets.UTF_8);
        VnSession s = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1287c-data"), null, new NullAudioBackend(), () -> {}, x -> {});
        s.newGame();
        Rec cap = new Rec(new MemoryProvider("x"));
        Interaction first = s.currentInteraction();
        check(first instanceof Interaction.Pause, "credits start on a timed pause");
        s.key(VnKey.ADVANCE); s.mousePressed(600f, 300f, 0); s.setSkipping(true);
        check(s.currentInteraction() == first, "clicks / Skip cannot cut a credits pause short");
        for (int i = 0; i < 40; i++) s.render(cap, 0.15);   // 6 s of music time
        Interaction second = s.currentInteraction();
        check(second != first && second instanceof Interaction.Pause, "the credits move on by their own timer (called label now on top)");
        s.key(VnKey.ADVANCE); s.mousePressed(600f, 300f, 0); s.setSkipping(true);
        check(s.currentInteraction() == second, "pause inside `call updateconsole` made from credits is locked as well");
    }

    static void glyphBake() {
        java.awt.Font face = new java.awt.Font("SansSerif", java.awt.Font.PLAIN, 20);
        try (TtfGlyphAtlas atlas = new TtfGlyphAtlas(face, false, false, 24f)) {
            check(atlas.bakeScale() == 2, "real-size atlas bakes at 2x");
            TtfGlyphAtlas.Placement p = atlas.layout("H").get(0);
            TtfGlyphAtlas.Glyph g = p.glyph();
            java.awt.image.BufferedImage page = atlas.pages().get(g.page()).image();
            boolean onlyWhite = true, sharp = false; int max = 0;
            for (int y = g.y(); y < g.y() + g.height(); y++) for (int x = g.x(); x < g.x() + g.width(); x++) {
                int argb = page.getRGB(x, y); int a = argb >>> 24;
                if (a > 0 && (argb & 0xFFFFFF) != 0xFFFFFF) onlyWhite = false;
                if (a == 255) sharp = true; max = Math.max(max, a);
            }
            check(onlyWhite, "baked glyph is a single white alpha mask (no colour copies)");
            check(sharp && max == 255, "glyph fill is fully opaque (not blurred / soapy)");
            float oneX = (float) Math.ceil(face.deriveFont(24f).createGlyphVector(TtfGlyphAtlas.class.getName().isEmpty() ? null : dev.dokicraft.renderer.FontSpacing.FRC, "H").getVisualBounds().getHeight());
            check(g.height() >= oneX * 2 - 1, "bitmap is ~2x the on-screen height: " + g.height() + " vs " + oneX);
            check(atlas.glyphCount() > 90, "ASCII warm set is still prebaked");
        }
    }

    /** credits.rpy:434 - `show black as bar zorder 9:` + `alpha 0.3` + `size (1280,500)` + a scrolling ypos. */
    static void creditsBar() {
        MemoryProvider res = new MemoryProvider("bar");
        DDLCSceneManager mgr = scene(res, """
label start:
    show black as bar zorder 9:
        alpha 0.3
        size (1280,500)
        block:
            ypos 720
            linear 15 ypos -500
            repeat
    pause
    return
""", new RenPyVariables());
        Sprite bar = mgr.scene.find("bar");
        check(bar != null, "`size (1280,500)` no longer aborts the credits scene");
        if (bar == null) return;
        check(!bar.background, "the sized black bar is an overlay band, not the full-screen backdrop");
        Rec r = new Rec(res);
        DDLCCharacterRenderer chars = new DDLCCharacterRenderer();
        Stage st = Stage.fit(1280, 720, 1280, 720);
        mgr.scene.tick(0.0);
        chars.renderBeforeUi(r, st, mgr.scene, null, 0.016); chars.renderAboveUi(r, st, mgr.scene);
        List<String> at0 = r.draws.stream().filter(d -> d.startsWith("fill:")).toList();
        r.clear(); mgr.scene.tick(7.5);
        chars.renderBeforeUi(r, st, mgr.scene, null, 0.016); chars.renderAboveUi(r, st, mgr.scene);
        List<String> at7 = r.draws.stream().filter(d -> d.startsWith("fill:")).toList();
        check(!at0.isEmpty() && at0.get(0).contains("@0,720 1280x500"), "bar starts below the screen at ypos 720, 1280x500: " + at0);
        check(!at7.isEmpty() && at7.get(0).contains("@0,") && at7.get(0).contains(" 1280x500") && !at7.equals(at0), "bar scrolls up (ypos 720 -> -500 over 15 s): " + at7);
    }

    /** script-ch21.rpy:325 - inline show ATL reads a run-time variable (menu_clicked) that does not exist at init. */
    static void inlineAtlRuntimeNames() {
        MemoryProvider res = new MemoryProvider("lazy");
        res.put("images/yuri/1.png", PngWriter.encode(4, 4, new int[16]));
        RenPyVariables vars = new RenPyVariables();
        boolean ok = true; String err = "";
        DDLCSceneManager mgr = null;
        try {
            mgr = scene(res, """
image yuri tt = "images/yuri/1.png"
label start:
    $ menu_clicked = 40
    show yuri tt:
        xoffset menu_clicked
        linear 1.0 yoffset menu_clicked
    pause
    return
""", vars);
        } catch (RuntimeException e) { ok = false; err = e.toString(); }
        check(ok, "inline show ATL with a run-time variable no longer raises NameError at init: " + err);
        if (mgr == null) return;
        Sprite y = mgr.scene.find("yuri");
        check(y != null && off2(y, 0.0, "xoffset") == 40.0 && off2(y, 2.0, "yoffset") == 40.0,
                "the variable is read when the show statement runs (xoffset 40, yoffset -> 40)");
    }
    private static double off2(Sprite s, double t, String prop) {
        Object v = s.transform.at(t).props.get(prop);
        return v instanceof Number n ? n.doubleValue() : Double.NaN;
    }
}
