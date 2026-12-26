package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renpy.Interaction;
import dev.dokicraft.resources.MemoryProvider;

import java.lang.reflect.Field;
import java.nio.file.*;
import java.util.*;

/** Step 12.90: poem sheet dismissal, ch30_noskip resume, process_list, 11-choice menu, RigMouse, dialogs. */
public final class Step1290SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }
    private static final List<double[]> warps = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        poemSheet();
        noskipResumesLine();
        processList();
        elevenChoices();
        dialogs();
        System.out.println("Step1290SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static VnSession session(String source) throws Exception {
        Path install = Files.createTempDirectory("s1290");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), source);
        VnSession.Host host = new VnSession.Host() {
            @Override public void quit() { }
            @Override public void setMousePosition(double x, double y) { warps.add(new double[]{x, y}); }
        };
        return new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1290-data"), null, new NullAudioBackend(), host, x -> { });
    }

    private static Step1287SelfTest.Rec render(VnSession s) {
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(new MemoryProvider("x"));
        s.render(r, 0.1);
        return r;
    }

    private static boolean says(VnSession s, String text) {
        return s.currentInteraction() instanceof Interaction.Say say && say.text().equals(text);
    }

    private static void next(VnSession s) { s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE); }

    private static Object field(VnSession s, String name) throws Exception {
        Field f = VnSession.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(s);
    }

    /** The sheet must close both over a pause() and over a line that is already waiting underneath. */
    private static void poemSheet() throws Exception {
        String poem = """
default persistent.playthrough = 3
init python:
    class Poem:
        def __init__(self, author="", title="", text=""):
            self.author = author
            self.title = title
            self.text = text
    poem_m4 = Poem("monika", "Happy End", "Pen in hand")
label start:
    call showpoem (poem_m4)
    "after"
""";
        VnSession s = session(poem + """
label showpoem(poem=None):
    $ renpy.ui.interact()
    return
""");
        s.newGame();
        check(field(s, "poemPage") != null, "poem sheet shown");
        s.key(VnKey.ADVANCE);
        check(field(s, "poemPage") == null && says(s, "after"), "advance closes the sheet and continues");

        s = session(poem + """
label showpoem(poem=None):
    $ renpy.ui.interact()
    "under the sheet"
    return
""");
        s.newGame();
        next(s);   // whichever state the script is in, no press may leave the sheet up
        check(field(s, "poemPage") == null, "sheet does not survive over waiting dialogue: " + s.currentInteraction());
    }

    private static void noskipResumesLine() throws Exception {
        VnSession s = session("""
default persistent.playthrough = 3
default persistent.current_monikatopic = 0
label start:
    jump ch30_main
label ch30_main:
    $ persistent.autoload = "ch30_main"
    "one"
    "two"
    "three"
    return
label ch30_noskip:
    "are you trying to fast-forward"
    if persistent.current_monikatopic != 0:
        "where was I"
    jump ch30_loop
label ch30_loop:
    "loop"
    return
""");
        s.newGame();
        next(s);
        check(says(s, "two"), "at line two: " + s.currentInteraction());
        s.setSkipping(true);
        check(says(s, "are you trying to fast-forward"), "noskip runs: " + s.currentInteraction());
        next(s);
        check(says(s, "two"), "returns to the interrupted line: " + s.currentInteraction());
        next(s);
        check(says(s, "three"), "and carries on: " + s.currentInteraction());
    }

    private static void processList() throws Exception {
        VnSession s = session("""
label start:
    $ stream_list = ["obs64.exe"]
    if list(set(process_list).intersection(stream_list)):
        "recording"
    python:
        process_list = subprocess.check_output("wmic process get Description", shell=True).lower().replace("\\r", "").split("\\n")
    if list(set(process_list).intersection(stream_list)):
        "recording"
    "safe"
""");
        s.newGame();
        check(says(s, "safe"), "process_list never throws and finds no recorder: " + s.currentInteraction());
    }

    private static void elevenChoices() throws Exception {
        String answers = "        \"Monika\":\n            pass\n".repeat(11);
        VnSession s = session("""
init python:
    def RigMouse():
        currentpos = renpy.get_mouse_pos()
        targetpos = [640, 345]
        if currentpos[1] < targetpos[1]:
            renpy.display.draw.set_mouse_pos((currentpos[0] * 9 + targetpos[0]) / 10.0, (currentpos[1] * 9 + targetpos[1]) / 10.0)
label start:
    window hide(None)
    menu:
""" + answers + "    \"chosen\"\n");
        s.newGame();
        render(s);
        s.mouseMoved(640, 40);
        Step1287SelfTest.Rec r = render(s);
        check(Collections.frequency(r.texts, "Monika") == 11, "all 11 drawn after window hide: " + r.texts);
        check(warps.isEmpty(), "the 11 answers are not rigged (Step 12.92)");
        check(r.fills.stream().anyMatch(f -> f.startsWith("430,-49,850,-11:")), "stock 420x38 buttons overflow the top");
        s.mousePressed(640, 330, 0);
        check(says(s, "chosen"), "a button can be clicked: " + s.currentInteraction());
    }

    private static void dialogs() throws Exception {
        VnSession s = session("default persistent.playername = \"\"\nlabel start:\n    \"hi\"\n");
        s.newGame();
        render(s);
        check(field(s, "modalLayout") != null && s.textInputActive(), "name prompt open");
        Step1287SelfTest.Rec idle = render(s);
        check(idle.texts.contains("Please enter your name"), "prompt text drawn");
        s.textTyped('a');
        s.key(VnKey.ADVANCE);
        s.requestQuit();
        check(render(s).texts.contains("Are you sure you want to quit?"), "quit prompt drawn");
    }
}
