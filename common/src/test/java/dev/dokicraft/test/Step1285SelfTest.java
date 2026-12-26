package dev.dokicraft.test;

import dev.dokicraft.engine.DDLCSceneManager;
import dev.dokicraft.engine.ScreenAuditCollector;
import dev.dokicraft.engine.audio.AudioMixer;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.DDLCBackgroundRenderer;
import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.Stage;
import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;
import dev.dokicraft.resources.RpycPickleReader;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Step 12.85: Image.atl clock, star-layer-only scrolling, layout compat, full flow map. */
public final class Step1285SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    private record Img(String key, float x, float y, float w, float h) {}
    private record Comp(List<ImageSource.Layer> layers, float x, float y) {}

    private static final class Backend implements RenderBackend {
        final List<Img> images = new ArrayList<>();
        final List<Comp> composites = new ArrayList<>();
        @Override public int width() { return 1280; }
        @Override public int height() { return 720; }
        @Override public void fill(int x1, int y1, int x2, int y2, int argb) { }
        @Override public boolean image(String key, float x, float y, float w, float h, float alpha) { images.add(new Img(key, x, y, w, h)); return true; }
        @Override public int[] imageSize(String key) { return new int[]{1280, 720}; }
        @Override public boolean imageComposite(List<ImageSource.Layer> layers, int cw, int ch, float x, float y, float w, float h, float alpha) {
            composites.add(new Comp(layers, x, y)); return true;
        }
        @Override public boolean imageCompositeTransformed(List<ImageSource.Layer> layers, int cw, int ch, float x, float y, float w, float h,
                                                           float alpha, float rot, int xt, int yt, float add) {
            composites.add(new Comp(layers, x, y)); return true;
        }
        @Override public void text(String s, float x, float y, float sizePx, int argb, boolean bold, boolean italic, boolean shadow) { }
        @Override public float textWidth(String s, float sizePx, boolean bold, boolean italic) { return 0; }
    }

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
        void pyExpr(String source) { op('c'); raw("renpy.ast\nPyExpr\n"); op('('); unicode(source); unicode("f.rpy"); op('J'); i32(1); op('t'); op(0x81); }
        byte[] bytes() { return out.toByteArray(); }
    }

    public static void main(String[] args) throws Exception {
        MemoryProvider res = new MemoryProvider("t");
        byte[] png = PngWriter.encode(4, 4, new int[16]);
        for (int stage = 1; stage <= 3; stage++) for (char v : new char[]{'a', 'b', 'c'}) res.put("images/cg/y_kill/" + stage + v + ".png", png);
        res.put("images/cg/monika/mask_2.png", png);
        res.put("images/cg/monika/monika_room.png", png);
        List<String> logs = new ArrayList<>();
        AudioMixer audio = new AudioMixer(new NullAudioBackend(), new VnSettings(), res, x -> {});

        // 1. Image.atl clock: keeps running through dialogue clicks (re-shows of the same timeline).
        DDLCSceneManager manager = new DDLCSceneManager(res, audio, logs::add);
        List<ImageValue.Cue> stages = new ArrayList<>();
        for (int stage = 1; stage <= 3; stage++) for (char v : new char[]{'a', 'b', 'c'})
            stages.add(new ImageValue.Cue("images/cg/y_kill/" + stage + v + ".png", 2.0, 0.5));
        manager.defineImage(List.of("y_cg3"), new ImageValue.Cues(stages, false));
        manager.show(List.of("y_cg3"), null, null, null);
        double start = manager.scene.find("y_cg3").cueStart;
        for (int i = 0; i < 60; i++) manager.scene.tick(0.1);                  // 6 s of dialogue, no restart
        manager.show(List.of("y_cg3"), null, null, null);                      // the script re-shows the CG on a new line
        Sprite after = manager.scene.find("y_cg3");
        check(Math.abs(after.cueStart - start) < 1e-9, "re-showing the same Image.atl does not restart its clock");
        String frame = after.source.cueAt(manager.scene.clock - after.cueStart).current().path();
        check(frame.endsWith("2b.png") || frame.endsWith("2a.png") || frame.endsWith("1c.png"),
                "after 6s of dialogue the timeline advanced past stage 1a: " + frame);
        double mid = manager.scene.clock;
        manager.scene.tick(1.0 / 60.0);
        check(manager.scene.clock - mid > 0.016, "scene clock ticks every frame (dt)");

        // 2. Space: only the star layer moves; the room composite stays at its static placement.
        String atl = "transform slide:\n    xoffset 0\n    linear 4.0 xoffset -400\nlabel start:\n    return\n";
        Script script = new Script();
        new RenPyParser(script).parse("t.rpy", atl); script.finish();
        RenPyVariables vars = new RenPyVariables();
        DDLCSceneManager host = new DDLCSceneManager(res, audio, logs::add, vars);
        new RenPyInterpreter(script, vars, host).runInit();
        host.defineImage(List.of("spaceroom"), new ImageValue.Composite(1280, 720, List.of(
                new ImageValue.Layer(0, 0, "images/cg/monika/mask_2.png"),
                new ImageValue.Layer(0, 0, "images/cg/monika/monika_room.png"))));
        host.show(List.of("spaceroom"), null, List.of("slide"), null);
        DDLCBackgroundRenderer renderer = new DDLCBackgroundRenderer();
        Stage stage = Stage.fit(1280, 720, 1280, 720);
        Backend b0 = new Backend();
        renderer.render(b0, stage, host.scene);
        host.scene.tick(2.0);
        Backend b1 = new Backend();
        renderer.render(b1, stage, host.scene);
        check(!b0.images.isEmpty() && !b1.images.isEmpty() && !b0.composites.isEmpty() && !b1.composites.isEmpty(),
                "space background draws star tiles and a separate room composite");
        boolean starsMoved = b0.images.stream().mapToDouble(Img::x).min().orElse(0) != b1.images.stream().mapToDouble(Img::x).min().orElse(0);
        check(starsMoved, "the star layer scrolls");
        check(b0.composites.get(0).x() == b1.composites.get(0).x() && b0.composites.get(0).y() == b1.composites.get(0).y(),
                "the room composite (seated Monika) stays put: no duplicate room drifting through the windows");
        check(b1.composites.get(0).layers().stream().noneMatch(l -> l.path().endsWith("mask_2.png")),
                "the room composite no longer contains the star layer");

        // 3. layout / _preferences.language (translation mods).
        RenPyVariables plain = new RenPyVariables();
        plain.vars.put("layout", new LayoutCompat());
        check(Boolean.FALSE.equals(plain.eval("layout.is_rtl()")), "layout.is_rtl() is False");
        check(plain.eval("layout.anything_else()") == null, "other layout.* helpers are inert");

        // 4. Flow map over a label: no dialogue, screens and timings kept.
        Pickle label = new Pickle();
        label.op(0x80); label.op(2);
        label.objectStart("renpy.ast.Label");
        label.fieldText("name", "ch99_scene"); label.fieldText("filename", "game/script-ch99.rpy"); label.fieldInt("linenumber", 3);
        label.shortText("block"); label.op(']');
        label.objectStart("renpy.ast.Say"); label.fieldText("what", "A SECRET LINE"); label.objectEnd(); label.op('a');
        label.objectStart("renpy.ast.UserStatement"); label.fieldText("line", "show screen quick_menu"); label.objectEnd(); label.op('a');
        label.objectStart("renpy.ast.UserStatement"); label.fieldText("line", "play music \"bgm/secret_title.ogg\""); label.objectEnd(); label.op('a');
        label.objectStart("renpy.ast.With"); label.shortText("expr"); label.pyExpr("dissolve"); label.objectEnd(); label.op('a');
        label.objectStart("renpy.ast.Jump"); label.fieldText("target", "ch99_next"); label.objectEnd(); label.op('a');
        label.objectEnd(); label.op('.');
        ScreenAuditCollector collector = new ScreenAuditCollector();
        collector.offer((RpycPickleReader.PyObject) RpycPickleReader.read(label.bytes()), "game/script-ch99.rpy", 3);
        String report = collector.render("test");
        check(report.contains("LABEL ch99_scene") && report.contains("With dissolve") && report.contains("Jump ch99_next"),
                "flow map lists labels, transitions and jumps");
        check(report.contains("User show screen quick_menu"), "ShowScreen statements are kept");
        check(report.contains("<media omitted>") && !report.contains("secret_title") && !report.contains("A SECRET LINE"),
                "dialogue text and audio file names are never written");

        System.out.println("Step1285SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
