package dev.dokicraft.test;

import dev.dokicraft.engine.ScreenAuditCollector;
import dev.dokicraft.resources.RpycPickleReader;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Step 12.84: the GUI-structure audit report and the ASCII glyph warm-up guarantee. */
public final class Step1284SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    private static final class Pickle {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        void op(int op) { out.write(op); }
        void raw(String s) { out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1)); }
        void shortText(String s) { byte[] b = s.getBytes(StandardCharsets.ISO_8859_1); op('U'); op(b.length); out.writeBytes(b); }
        void unicode(String s) { byte[] b = s.getBytes(StandardCharsets.UTF_8); op('X'); i32(b.length); out.writeBytes(b); }
        void i32(int n) { op(n); op(n >>> 8); op(n >>> 16); op(n >>> 24); }
        void objectStart(String cls) { op('c'); raw(cls.substring(0, cls.lastIndexOf('.')) + "\n" + cls.substring(cls.lastIndexOf('.') + 1) + "\n"); op(')'); op(0x81); op('('); op('N'); op('}'); op('('); }
        void objectEnd() { op('u'); op('t'); op('b'); }
        void fieldText(String key, String value) { shortText(key); unicode(value); }
        void fieldInt(String key, int value) { shortText(key); op('J'); i32(value); }
        void pyExpr(String source) { op('c'); raw("renpy.ast\nPyExpr\n"); op('('); unicode(source); unicode("fixture.rpy"); op('J'); i32(6); op('t'); op(0x81); }
        /** (name, PyExpr) keyword pair appended to the open list. */
        void keyword(String name, String expr) { op('('); unicode(name); pyExpr(expr); op('t'); op('a'); }
        void pyExpr0(String source) { shortText("duration"); pyExpr(source); }
        byte[] bytes() { return out.toByteArray(); }
    }

    private static Object read(Pickle p) throws Exception { return RpycPickleReader.read(p.bytes()); }

    public static void main(String[] args) throws Exception {
        // 1. A Screen node with an SL2 tree -> hierarchy, positions, actions, at-transform.
        Pickle screen = new Pickle();
        screen.op(0x80); screen.op(2);
        screen.objectStart("renpy.ast.Screen");
        screen.fieldText("filename", "game/screens.rpy"); screen.fieldInt("linenumber", 120);
        screen.shortText("screen");
        screen.objectStart("renpy.sl2.slast.SLScreen");
        screen.fieldText("name", "main_menu");
        screen.shortText("children"); screen.op(']');
        screen.objectStart("renpy.sl2.slast.SLDisplayable");
        screen.fieldText("displayable_name", "textbutton");
        screen.shortText("positional"); screen.op(']'); screen.pyExpr("_(\"New Game\")"); screen.op('a');
        screen.shortText("keyword"); screen.op(']');
        screen.keyword("xpos", "55"); screen.keyword("ypos", "188"); screen.keyword("action", "Start()"); screen.keyword("at", "menu_nav_move");
        screen.objectEnd(); screen.op('a');
        screen.objectEnd();
        screen.objectEnd();
        screen.op('.');

        ScreenAuditCollector collector = new ScreenAuditCollector();
        collector.offer((RpycPickleReader.PyObject) read(screen), "game/screens.rpy", 120);
        String report = collector.render("test");
        check(report.contains("SCREEN main_menu | game/screens.rpy:120"), "screen section is titled with name and location");
        check(report.contains("SLScreen") && report.contains("SLDisplayable"), "element hierarchy is listed");
        check(report.contains("xpos=55") && report.contains("ypos=188"), "position parameters are listed");
        check(report.contains("action=Start()") && report.contains("at=menu_nav_move"), "actions and ATL references are listed");
        check(report.contains("New Game"), "button label expression is listed");

        // 2. A menu_* transform: ATL warper, duration and properties.
        Pickle transform = new Pickle();
        transform.op(0x80); transform.op(2);
        transform.objectStart("renpy.ast.Transform");
        transform.fieldText("varname", "menu_logo_move"); transform.fieldText("filename", "game/splash.rpy"); transform.fieldInt("linenumber", 7);
        transform.shortText("atl");
        transform.objectStart("renpy.atl.RawBlock");
        transform.shortText("statements"); transform.op(']');
        transform.objectStart("renpy.atl.RawMultipurpose");
        transform.fieldText("warper", "easeout_expo"); transform.pyExpr0("1.5");
        transform.shortText("properties"); transform.op(']'); transform.keyword("yoffset", "-500");
        transform.objectEnd(); transform.op('a');
        transform.objectEnd();
        transform.objectEnd();
        transform.op('.');
        ScreenAuditCollector tc = new ScreenAuditCollector();
        tc.offer((RpycPickleReader.PyObject) read(transform), "game/splash.rpy", 7);
        String treport = tc.render("test");
        check(treport.contains("TRANSFORM menu_logo_move"), "menu_* transform is reported");
        check(treport.contains("warper=\"easeout_expo\"") && treport.contains("duration=1.5") && treport.contains("yoffset=-500"),
                "ATL timing, curve and properties are reported");

        // 3. splashscreen label: structure only, dialogue is never written.
        Pickle label = new Pickle();
        label.op(0x80); label.op(2);
        label.objectStart("renpy.ast.Label");
        label.fieldText("name", "splashscreen"); label.fieldText("filename", "game/splash.rpy"); label.fieldInt("linenumber", 1);
        label.shortText("block"); label.op(']');
        label.objectStart("renpy.ast.Say"); label.fieldText("what", "SECRET STORY LINE"); label.objectEnd(); label.op('a');
        label.objectStart("renpy.ast.Pause"); label.shortText("delay"); label.pyExpr("2.0"); label.objectEnd(); label.op('a');
        label.objectEnd();
        label.op('.');
        ScreenAuditCollector lc = new ScreenAuditCollector();
        lc.offer((RpycPickleReader.PyObject) read(label), "game/splash.rpy", 1);
        String lreport = lc.render("test");
        check(lreport.contains("LABEL splashscreen") && lreport.contains("Pause 2.0"), "splashscreen structure is listed");
        check(!lreport.contains("SECRET STORY LINE") && lreport.contains("<dialogue omitted>"), "dialogue text is never written");

        // 4. Nothing unrelated is collected.
        ScreenAuditCollector none = new ScreenAuditCollector();
        none.offer((RpycPickleReader.PyObject) read(label), "game/script-ch1.rpy", 1);
        check(none.isEmpty() || !none.render("t").contains("SECRET"), "story files do not leak text");

        // 5. Printable ASCII (including 'O') is warm before the first frame and never routed to the glitch pool.
        java.nio.file.Path[] fonts = {
                java.nio.file.Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
                java.nio.file.Path.of("/mnt/skills/examples/canvas-design/canvas-fonts/BigShoulders-Bold.ttf"),
                java.nio.file.Path.of("/mnt/skills/examples/canvas-design/canvas-fonts/Boldonse-Regular.ttf")};
        StringBuilder ascii = new StringBuilder();
        for (int cp = 0x20; cp <= 0x7E; cp++) ascii.appendCodePoint(cp);
        int tested = 0;
        for (java.nio.file.Path ttf : fonts) {
            if (!java.nio.file.Files.isRegularFile(ttf)) continue;
            tested++;
            java.awt.Font face = java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, ttf.toFile());
            for (boolean bold : new boolean[]{false, true}) {
                dev.dokicraft.renderer.TtfGlyphAtlas atlas = new dev.dokicraft.renderer.TtfGlyphAtlas(face, bold, false, 0xFFFFFFFF);
                String name = ttf.getFileName() + (bold ? " bold" : "");
                check(atlas.asciiWarm(), "all of 0x20..0x7E is baked in the constructor: " + name);
                int revision = atlas.revision();
                var placed = atlas.layout("Press [O] to jump between Minecraft and DDLC. " + ascii);
                check(atlas.revision() == revision, "laying out 'Press [O]' and all ASCII bakes nothing (no mid-frame re-upload): " + name);
                // 'O' is the normal glyph of the font, not one of the 64 pooled glitch glyphs.
                var o = atlas.layout("O").get(0).glyph();
                var pool = atlas.layout("\u0301\uE000\u0378\u0301");
                boolean pooled = false;
                for (var g : pool) if (g.glyph() == o) pooled = true;
                check(!pooled, "'O' is never one of the pooled glitch glyphs: " + name);
                check(placed.size() >= "Press [O]".length(), "layout returns glyphs for the whole line: " + name);
            }
        }
        check(tested > 0, "at least one TTF was available for the ASCII warm-up check");

        System.out.println("Step1284SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
