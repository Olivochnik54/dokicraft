package dev.dokicraft.test;

import dev.dokicraft.renderer.TtfGlyphAtlas;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;
import java.util.ArrayList;
import java.util.List;

/** Step 12.93: face close-up, Act 1 ending layers, Act 2 eye layers, show layer, gui.rpy syntax, Cyrillic text. */
public final class Step1293SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String what) {
        if (ok) passed++; else { failed++; System.out.println("FAIL: " + what); }
    }

    public static void main(String[] args) {
        MemoryProvider res = new MemoryProvider("t");
        byte[] png = PngWriter.encode(4, 4, new int[16]);
        for (String p : new String[]{"images/cg/s_kill.png", "images/cg/s_kill2.png", "images/cg/s_kill_bg.png",
                "images/yuri/eyes1.png", "images/yuri/eyes2.png", "images/sayori/1l.png"}) res.put(p, png);

        var scene = Step1287SelfTest.scene(res, """
                transform face(z=0.80, y=500):
                    subpixel True
                    xcenter 640
                    yanchor 1.0
                    ypos 1.03
                    yoffset y
                    zoom z*2.00
                label start:
                    show expression "images/sayori/1l.png" as sayori at face
                    show s_kill zorder 3
                    show s_kill2 zorder 3
                    show s_kill_zoom zorder 1
                    show yuri eyes
                    show yuripupils zorder 10
                    return
                """,
                new RenPyVariables());
        List<String> tags = new ArrayList<>();
        for (Sprite s : scene.scene.sprites()) tags.add(s.tag);
        Sprite face = scene.scene.find("sayori");
        var p = face.transform.at(0).place(960, 960, 1280, 720, true);
        check(Math.abs(p.w() - 1536) < 1 && Math.abs(p.x() + 128) < 1 && Math.abs(p.y() + 294.4) < 1,
                "face is zoom 1.6, centred, ypos 1.03 + yoffset 500: " + p);
        check(tags.containsAll(List.of("s_kill", "s_kill2", "s_kill_zoom")), "ending layers keep their own tags " + tags);
        check(tags.containsAll(List.of("yuri", "yuripupils")), "pupils do not replace Yuri " + tags);
        ImageSource eyes = scene.scene.find("yuri").source;
        check(eyes.composite() && eyes.w() == 1280 && eyes.layers().size() == 2, "yuri eyes = whites + pupils");

        Script script = new Script();
        new RenPyParser(script).parse("gui.rpy", """
                init offset = -2
                define -2 gui.name_font = "gui/font/x.ttf"
                init -1 style default:
                    font gui.default_font
                transform -1 blink:
                    alpha 0.5
                label start:
                    show layer master at blink
                    show sayori behind yuri, natsuki
                    return
                """);
        check(script.nodes.stream().anyMatch(n -> n instanceof Node.ShowLayer l && l.layer.equals("master")),
                "show layer parses to its own node");

        java.awt.Font primary = new java.awt.Font(java.awt.Font.DIALOG, java.awt.Font.BOLD, 24);
        check(TtfGlyphAtlas.runs(primary, "Новая игра").stream()
                .allMatch(r -> r.face().canDisplayUpTo(r.text()) < 0), "every Cyrillic run has a face that draws it");

        System.out.println("Step1293SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
