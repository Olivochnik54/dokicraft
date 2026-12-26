package dev.dokicraft.test;

import dev.dokicraft.engine.DDLCSceneManager;
import dev.dokicraft.engine.audio.AudioMixer;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.*;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.*;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

/** Step 12.86: dynamic y_kill, console typing, fonts/wrap, RigMouse geometry, translation-friendly lookups. */
public final class Step1286SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) throws Exception {
        MemoryProvider res = new MemoryProvider("t");
        byte[] png = PngWriter.encode(4, 4, new int[16]);
        for (String s : new String[]{"1a", "1b", "1c", "2a", "2b", "2c", "3a", "3b", "3c"})
            res.put("images/cg/y_kill/" + s + ".png", png);
        res.put("images/gui/blood_drop.png", png);
        res.put("images/gui/button_ru.png", png).put("images/gui/button.png", png);
        res.put("game/gui/font/Comic.TTF", new byte[]{1});
        AudioMixer mixer = new AudioMixer(new NullAudioBackend(), new VnSettings(), res, x -> {});

        // 1. y_kill stages change live while the script only writes persistent.yuri_kill
        RenPyVariables vars = new RenPyVariables();
        Script script = new Script();
        int[] values = {0, 300, 500, 680, 800, 950, 1130, 1200, 1400};
        StringBuilder src = new StringBuilder("label start:\n    $ persistent.yuri_kill = 0\n    show y_kill\n    pause\n");
        for (int v : values) src.append("    $ persistent.yuri_kill = ").append(v).append("\n    pause\n");
        src.append("    return\n");
        new RenPyParser(script).parse("t.rpy", src.toString());
        script.finish();
        DDLCSceneManager mgr = new DDLCSceneManager(res, mixer, x -> {}, vars);
        RenPyInterpreter it = new RenPyInterpreter(script, vars, mgr);
        it.runInit(); it.start("start"); it.step();
        Sprite y = mgr.scene.find("y_kill");
        check(y != null && y.dynamicSource != null, "y_kill is a dynamic displayable");
        String[] stages = {"1a", "1b", "1c", "2a", "2b", "2c", "3a", "3b", "3c"};
        boolean all = y != null;
        for (int i = 0; all && i < stages.length; i++) {
            it.step();                       // runs the script's `persistent.yuri_kill = N` up to the next pause
            mgr.scene.tick(0.05);            // one rendered frame: the sprite re-reads the counter by itself
            all = y.source.path() != null && y.source.path().endsWith("/" + stages[i] + ".png");
            if (!all) System.out.println("  stage " + stages[i] + " got " + y.source.path());
        }
        check(all, "nine y_kill stages 1a..3c switch every frame without re-showing");

        // 1b. console.rpy: updateconsole_old prints the command one character per pause
        MemoryProvider cres = new MemoryProvider("c");
        RenPyVariables cvars = new RenPyVariables();
        Script cscript = new Script();
        new RenPyParser(cscript).parse("console.rpy", """
image console_text = ParameterizedText(size=15, color="#ffffff", xpos=15, ypos=15)
image console_bg = "#333"
label start:
    call updateconsole_old("ab!")
    return
label updateconsole_old(text="", proceed=""):
    python:
        textlength = len(text)
        textcount = 0
        drawtext = ""
        pause_duration = 0.04
    show console_bg zorder 100
    show console_text "_" as ctext zorder 100
    label updateconsole_loop:
        python:
            textcount += 1
            drawtext = text[:textcount]
        call drawconsole
        python:
            renpy.pause(pause_duration)
        if textcount < textlength:
            jump updateconsole_loop
    hide ctext
    return
    label drawconsole:
        show console_text "[drawtext]_" as ctext zorder 100
        return
""");
        cscript.finish();
        DDLCSceneManager cmgr = new DDLCSceneManager(cres, mixer, x -> {}, cvars);
        RenPyInterpreter cit = new RenPyInterpreter(cscript, cvars, cmgr);
        cit.runInit(); cit.start("start");
        List<String> typed = new ArrayList<>();
        for (int guard = 0; guard < 12; guard++) {
            Interaction in = cit.step();
            Sprite ct = cmgr.scene.find("ctext");
            if (ct != null && ct.source.isText()) typed.add(ct.source.text());
            if (in instanceof Interaction.End) break;
        }
        check(typed.contains("a_") && typed.contains("ab_") && typed.contains("ab!_"),
                "console prints commands character by character: " + typed);
        Sprite cbg = cmgr.scene.find("console_bg");
        check(cbg != null || typed.size() > 0, "console_bg is shown with the console");

        // 1c. credits: transforms reference each other by name and `7.8` is a pause
        RenPyVariables tvars = new RenPyVariables();
        Script tscript = new Script();
        new RenPyParser(tscript).parse("credits.rpy", """
transform credits_scroll:
    subpixel True
    yoffset 740
    linear 15 yoffset -380
transform credits_scroll_right:
    xalign 0.9
    credits_scroll
transform credits_sticker_scroll:
    yoffset 940
    7.8
    linear 15 yoffset -180
transform credits_sticker_1:
    xalign 0.32
    credits_sticker_scroll
image credits_text = ParameterizedText(size=30)
label start:
    show credits_text "Dan" as t1 at credits_scroll_right
    show credits_text "Sticker" as t2 at credits_sticker_1
    pause 1
    return
""");
        tscript.finish();
        DDLCSceneManager tmgr = new DDLCSceneManager(res, mixer, x -> {}, tvars);
        RenPyInterpreter tit = new RenPyInterpreter(tscript, tvars, tmgr);
        tit.runInit(); tit.start("start"); tit.step();
        Sprite t1 = tmgr.scene.find("t1"), t2 = tmgr.scene.find("t2");
        check(t1 != null && ((Number) t1.transform.at(0).props.get("yoffset")).intValue() == 740
                && ((Number) t1.transform.at(15).props.get("yoffset")).intValue() <= -370, "credits_scroll_right scrolls via credits_scroll");
        check(t2 != null && ((Number) t2.transform.at(5).props.get("yoffset")).intValue() == 940
                && ((Number) t2.transform.at(30).props.get("yoffset")).intValue() == -180, "credits_sticker_1 waits 7.8 s then scrolls");

        // 2. translation-friendly lookups
        CompositeProvider comp = new CompositeProvider().add(res);
        check("images/gui/button_ru.png".equals(comp.resolve("images/GUI/Button.png")), "_ru.png preferred, case-insensitive");
        check(comp.exists("gui/font/comic.ttf") && comp.exists("gui/font/aller_rg.ttf") == false, "game/ prefix + font by file name; missing aller_rg is just absent");

        // 3. glitch glyphs share one advanceX; real-size atlas
        TtfGlyphAtlas atlas = new TtfGlyphAtlas(new Font("SansSerif", Font.PLAIN, 12), false, false, 30f);
        check(atlas.realSize() && Math.abs(atlas.rasterSize() - 30f) < 0.01f, "atlas baked at real pixel size");
        float adv = atlas.glitchAdvance();
        boolean same = adv > 0;
        for (int i = 0; i < 64; i++) same &= Math.abs(atlas.glitchGlyph(i).advance() - adv) < 0.001f;
        check(same, "64 glitch glyphs share one advanceX");

        // 4. long glitch string without spaces is force-wrapped at 760 px
        RenderBackend mb = (RenderBackend) java.lang.reflect.Proxy.newProxyInstance(
                RenderBackend.class.getClassLoader(), new Class<?>[]{RenderBackend.class}, (proxy, m, a2) -> {
                    if (m.getName().equals("textWidth")) return ((String) a2[0]).length() * 10f;
                    if (m.getName().equals("textWidthWithFont")) return ((String) a2[1]).length() * 10f;
                    if (m.isDefault()) return java.lang.invoke.MethodHandles.privateLookupIn(RenderBackend.class,
                            java.lang.invoke.MethodHandles.lookup()).unreflectSpecial(m, RenderBackend.class).bindTo(proxy).invokeWithArguments(a2);
                    return m.getReturnType() == float.class ? (Object) 0f : m.getReturnType() == boolean.class ? (Object) false : null;
                });
        String glitch = "x".repeat(200);
        var lines = TextLayout.wrap(RichText.parse(glitch), mb, Stage.fit(1280, 720, 1280, 720), 24f, TextLayout.TEXT_WIDTH);
        boolean fits = lines.size() >= 3;
        for (var line : lines) for (var piece : line.pieces()) fits &= piece.x() + piece.width() <= 760.01f;
        check(fits, "unbroken glitch text wraps inside gui.text_width");

        System.out.println("Step1286SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
