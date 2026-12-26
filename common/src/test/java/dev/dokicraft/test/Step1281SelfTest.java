package dev.dokicraft.test;

import dev.dokicraft.engine.DDLCSceneManager;
import dev.dokicraft.engine.audio.AudioMixer;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renpy.ImageValue;
import dev.dokicraft.resources.MemoryProvider;
import dev.dokicraft.resources.PngWriter;

import java.util.ArrayList;
import java.util.List;

/** Step 12.81: Act 2 weekend stages 1a..3c and the yuri stab_6 composite layers. */
public final class Step1281SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) {
        MemoryProvider res = new MemoryProvider("t");
        byte[] png = PngWriter.encode(4, 4, new int[16]);
        for (int stage = 1; stage <= 3; stage++)
            for (char v : new char[]{'a', 'b', 'c'}) res.put("images/cg/y_kill/" + stage + v + ".png", png);
        res.put("images/cg/y_cg3_base.png", png);
        for (String f : List.of("6.png", "6-eyes.png", "6-full.png", "6-mask.png"))
            res.put("images/yuri/stab/" + f, png);

        List<String> logs = new ArrayList<>();
        AudioMixer audio = new AudioMixer(new NullAudioBackend(), new VnSettings(), res, x -> {});
        DDLCSceneManager manager = new DDLCSceneManager(res, audio, logs::add);

        String[] order = {"1a", "1b", "1c", "2a", "2b", "2c", "3a", "3b", "3c"};
        for (String tag : new String[]{"y_kill", "yuri_kill", "y_cg3"}) {
            String previous = null;
            for (String id : order) {
                manager.show(List.of(tag, id), null, null, null);
                Sprite sprite = manager.scene.find(tag);
                String path = sprite == null ? null : sprite.source.path();
                check(("images/cg/y_kill/" + id + ".png").equals(path), tag + " " + id + " shows images/cg/y_kill/" + id + ".png, got " + path);
                check(previous == null || !previous.equals(path), tag + " " + id + " differs from the previous stage");
                check(path == null || !path.endsWith("y_cg3_base.png"), tag + " " + id + " is not stuck on y_cg3_base.png");
                previous = path;
            }
            manager.hide(tag);
        }

        // A composite layer that names a registered displayable instead of a file.
        manager.defineImage(List.of("yuri", "stab_6x"), new ImageValue.Composite(960, 960, List.of(
                new ImageValue.Layer(0, 0, "yuri stab_6"),
                new ImageValue.Layer(0, 0, "yuri stab_6_eyes"),
                new ImageValue.Layer(0, 0, "yuri stab_6_full"),
                new ImageValue.Layer(0, 0, "yuri stab_6_mask"))));
        manager.show(List.of("yuri", "stab_6x"), null, null, null);
        Sprite stab = manager.scene.find("yuri");
        ImageSource src = stab == null ? null : stab.source;
        check(src != null && src.composite(), "yuri stab_6x is a composite");
        List<String> paths = new ArrayList<>();
        if (src != null && src.layers() != null) for (ImageSource.Layer l : src.layers()) paths.add(l.path());
        check(paths.equals(List.of("images/yuri/stab/6.png", "images/yuri/stab/6-eyes.png",
                "images/yuri/stab/6-full.png", "images/yuri/stab/6-mask.png")),
                "stab_6 layers resolve to the four real files, got " + paths);
        check(logs.stream().noneMatch(m -> m.contains("not found")), "no 'Image file not found' warning in the log: " + logs);

        System.out.println("Step1281SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
