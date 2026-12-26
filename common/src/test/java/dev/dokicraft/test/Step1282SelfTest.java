package dev.dokicraft.test;

import dev.dokicraft.engine.DDLCSceneManager;
import dev.dokicraft.engine.audio.AudioMixer;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;

import java.util.ArrayList;
import java.util.List;

/** Step 12.82: executed Image.atl timelines, parameterized ATL transforms (dip/hop/sink), ATL pause. */
public final class Step1282SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }
    private static boolean near(double a, double b) { return Math.abs(a - b) < 0.02; }

    public static void main(String[] args) {
        // 1. Timeline maths: show, dissolve, hold, next frame, loop.
        ImageSource a = ImageSource.file("a.png"), b = ImageSource.file("b.png"), c = ImageSource.file("c.png");
        ImageSource tl = ImageSource.cues(List.of(new ImageSource.Cue(a, 1.0, 0.0),
                new ImageSource.Cue(b, 1.0, 0.5), new ImageSource.Cue(c, 0.0, 0.5)), false);
        check(tl.cueAt(0.5).current().path().equals("a.png") && tl.cueAt(0.5).previous() == null, "frame a holds for 1s");
        ImageSource.CueState mid = tl.cueAt(1.25);
        check(mid.current().path().equals("b.png") && mid.previous().path().equals("a.png") && near(mid.mix(), 0.5), "b dissolves in over a");
        check(tl.cueAt(2.0).current().path().equals("b.png") && tl.cueAt(2.0).previous() == null, "b holds after the dissolve");
        check(tl.cueAt(3.0).current().path().equals("c.png") && tl.cueAt(99).current().path().equals("c.png"), "last frame stays");
        ImageSource loop = ImageSource.cues(List.of(new ImageSource.Cue(a, 1.0, 0.0), new ImageSource.Cue(b, 1.0, 0.0)), true);
        check(loop.cueAt(2.5).current().path().equals("a.png") && loop.cueAt(3.5).current().path().equals("b.png"), "repeat loops the timeline");

        // 2. The scene manager shows an executed Image.atl and the frames are the nine stage files.
        MemoryProvider res = new MemoryProvider("t");
        byte[] png = PngWriter.encode(4, 4, new int[16]);
        List<ImageValue.Cue> stages = new ArrayList<>();
        for (int stage = 1; stage <= 3; stage++) for (char v : new char[]{'a', 'b', 'c'}) {
            res.put("images/cg/y_kill/" + stage + v + ".png", png);
            stages.add(new ImageValue.Cue("images/cg/y_kill/" + stage + v + ".png", 2.0, 0.5));
        }
        List<String> logs = new ArrayList<>();
        AudioMixer audio = new AudioMixer(new NullAudioBackend(), new VnSettings(), res, x -> {});
        DDLCSceneManager manager = new DDLCSceneManager(res, audio, logs::add);
        manager.defineImage(List.of("y_cg3"), new ImageValue.Cues(stages, false));
        manager.show(List.of("y_cg3"), null, null, null);
        Sprite cg = manager.scene.find("y_cg3");
        check(cg != null && cg.source.hasCues(), "Image.atl becomes a timeline source (not a static fallback)");
        String[] order = {"1a", "1b", "1c", "2a", "2b", "2c", "3a", "3b", "3c"};
        for (int i = 0; cg != null && i < order.length; i++) {
            double t = i * 2.5 + 2.4;
            check(cg.source.cueAt(t).current().path().equals("images/cg/y_kill/" + order[i] + ".png"),
                    "stage " + order[i] + " is active at t=" + t);
        }

        // 3. Parameterized ATL: dip(x, z) instantiated by a Show with arguments.
        String src = "transform dip(x, z):\n    xcenter x\n    zoom z\n    ypos 0.5\n    easein_quad 1.0 ypos 2.0\n"
                + "transform sink(x, z):\n    xcenter x\n    zoom z\n    pause 0.5\n    linear 0.5 yoffset 100\n"
                + "label start:\n    return\n";
        Script script = new Script();
        new RenPyParser(script).parse("t.rpy", src);
        script.finish();
        RenPyVariables vars = new RenPyVariables();
        DDLCSceneManager host = new DDLCSceneManager(res, audio, logs::add, vars);
        new RenPyInterpreter(script, vars, host).runInit();
        res.put("images/yuri/1a.png", png);
        host.defineImage(List.of("yuri", "1a"), "images/yuri/1a.png");
        host.show(List.of("yuri", "1a"), null, List.of("dip(0.25, 0.5)"), null);
        Sprite yuri = host.scene.find("yuri");
        check(yuri != null && yuri.transform != null, "yuri shows with a dip(0.25, 0.5) transform");
        if (yuri != null) {
            Transform.Placement start = yuri.transform.at(0.0).place(960, 960, 1280, 720, true);
            Transform.Placement end = yuri.transform.at(1.0).place(960, 960, 1280, 720, true);
            check(end.y() - start.y() > 400, "dip moves Yuri down the screen over 1s (" + start.y() + " -> " + end.y() + ")");
            check(Math.abs(start.w() - 960 * 0.5) < 1.0, "dip(x, z) bound z=0.5 to zoom, width " + start.w());
        }
        host.show(List.of("yuri", "1a"), null, List.of("sink(0.5, 1.0)"), null);
        Sprite sunk = host.scene.find("yuri");
        if (sunk != null) {
            double y0 = sunk.transform.at(0.4).place(960, 960, 1280, 720, true).y();
            double y1 = sunk.transform.at(1.0).place(960, 960, 1280, 720, true).y();
            check(y1 - y0 > 90, "pause 0.5 is honoured before sink starts moving (" + y0 + " -> " + y1 + ")");
        }
        check(logs.stream().noneMatch(m -> m.contains("Cannot instantiate")), "no instantiate warnings: " + logs);

        System.out.println("Step1282SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
