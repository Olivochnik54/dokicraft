package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.*;
import dev.dokicraft.renderer.*;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.*;

import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;

/** Step 12.89: credits, console cursor, call screen, confirms, name input, rigged menu, splash, eye roll. */
public final class Step1289SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) throws Exception {
        compiledShowKeepsTransforms();
        creditsAndConsole();
        callScreens();
        quitConfirm();
        playerName();
        riggedMenu();
        splashAndEyes();
        System.out.println("Step1289SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void compiledShowKeepsTransforms() throws Exception {
        Method m = RpycScriptImporter.class.getDeclaredMethod("imSpecSceneTransformNames", List.class, String.class, int.class);
        m.setAccessible(true);
        Constructor<?> c = RpycScriptImporter.class.getDeclaredConstructors()[0];
        c.setAccessible(true);
        Object[] params = new Object[c.getParameterCount()];
        for (int i = 0; i < params.length; i++) if (c.getParameterTypes()[i] == Script.class) params[i] = new Script();
        Object names = m.invoke(c.newInstance(params), Arrays.asList("x", null, null, List.of("credits_scroll_right"), "master"), "t", 1);
        check(names.equals(List.of("credits_scroll_right")), "a compiled show keeps `at credits_scroll_right`: " + names);
    }

    static void creditsAndConsole() {
        MemoryProvider res = new MemoryProvider("1289");
        byte[] png = PngWriter.encode(16, 16, new int[256]);
        res.put("images/cg/credits/1.png", png);
        res.put("images/menu/notfound.png", png);
        RenPyVariables vars = new RenPyVariables();
        DDLCSceneManager mgr = Step1287SelfTest.scene(res, """
transform credits_scroll:
    yoffset 740
    linear 15 yoffset -380
transform credits_scroll_right:
    xalign 0.9
    credits_scroll
transform credits_text_scroll:
    anchor (0.5, 0.5)
    yoffset 920
    linear 15 yoffset -200
transform credits_text_scroll_left:
    xpos 320
    credits_text_scroll
transform credits_text_scroll_right:
    xpos 960
    credits_text_scroll
image credits_header = ParameterizedText(style="credits_header", ypos=-40)
image credits_text = ParameterizedText(style="credits_text", ypos=40)
label start:
    show credits_cg1 as credits_image_1 at credits_scroll_right
    show credits_header "Music" as credits_header_1 at credits_text_scroll_left
    show credits_text "Dan Salvato" as credits_text_1 at credits_text_scroll_left
    show credits_text "Satchely" as credits_text_2 at credits_text_scroll_right
    show console_text "\\"_\\"" as ctext zorder 100
    pause
""", vars);
        Sprite image = mgr.scene.find("credits_image_1");
        check(image != null && !image.background && image.source.hasCues(), "credits CG is a timed, scrolling sprite");
        check("images/menu/notfound.png".equals(image.source.cueAt(8.7).current().path())
                && "images/cg/credits/1.png".equals(image.source.cueAt(8.5).current().path()), "CG is deleted after 8.6 s");
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(res);
        mgr.scene.tick(5.0);
        new DDLCCharacterRenderer().renderBeforeUi(r, Stage.fit(1280, 720, 1280, 720), mgr.scene, null, 0.016);
        check(r.draws.stream().anyMatch(d -> d.startsWith("images/cg/credits/1.png@576,")), "640x360 CG on the right: " + r.draws);
        float[] a = at(mgr, "credits_header_1", 1), b = at(mgr, "credits_header_1", 10);
        float[] body = at(mgr, "credits_text_1", 1), other = at(mgr, "credits_text_2", 1);
        check(b[1] < a[1], "credits text scrolls bottom to top: " + a[1] + " -> " + b[1]);
        check(body[1] - a[1] == 80f, "header and name are on separate lines");
        check(other[0] - body[0] == 640f, "left and right columns are separate");
        Sprite console = mgr.scene.find("ctext");
        check(console != null && "_".equals(console.source.text()), "no quotes around the cursor: "
                + (console == null ? null : console.source.text()));
    }

    private static float[] at(DDLCSceneManager mgr, String tag, double t) {
        Transform.Placement p = mgr.scene.find(tag).transform.at(t).place(100, 20, 1280, 720, true);
        return new float[]{p.x(), p.y()};
    }

    static VnSession session(String source) throws Exception {
        Path install = Files.createTempDirectory("s1289");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), source);
        return new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("s1289-data"), null, new NullAudioBackend(), () -> {}, x -> {});
    }

    private static boolean says(VnSession s, String text) {
        return s.currentInteraction() instanceof Interaction.Say say && say.text().equals(text);
    }

    static void callScreens() throws Exception {
        VnSession s = session("""
label start:
    call screen confirm("You have unlocked a special poem.\\nWould you like to read it?", Return(True), Return(False))
    if _return:
        "read"
    call screen dialog(message="Just Monika.", ok_action=Return())
    call screen confirm("", Return(True), Return(True))
    if _return:
        "done"
""");
        s.newGame();
        check(s.currentInteraction() instanceof Interaction.CallScreen, "`call screen confirm` opens a modal");
        Step1287SelfTest.Rec r = new Step1287SelfTest.Rec(new MemoryProvider("x"));
        s.render(r, 0.1);
        check(r.texts.contains("Would you like to read it?"), "the prompt is drawn: " + r.texts);
        s.key(VnKey.ADVANCE);
        check(says(s, "read"), "Yes returns True: " + s.currentInteraction());
        s.key(VnKey.ADVANCE); s.key(VnKey.ADVANCE);
        check(s.currentInteraction() instanceof Interaction.CallScreen c && c.screenName().equals("dialog"), "OK dialog opens");
        s.key(VnKey.ADVANCE);
        r = new Step1287SelfTest.Rec(new MemoryProvider("x"));
        s.render(r, 0.1);
        check(!r.texts.contains("confirm"), "an empty prompt stays empty");
        s.key(VnKey.DOWN); s.key(VnKey.ADVANCE);
        check(says(s, "done"), "No returns the authored Return(True)");
    }

    static void quitConfirm() throws Exception {
        VnSession s = session("label start:\n    \"hi\"\n");
        s.newGame();
        s.requestMain();
        check(s.confirmOpen() && s.mode() == VnSession.Mode.GAME, "Main Menu asks first");
        s.key(VnKey.MENU);
        check(!s.confirmOpen() && s.mode() == VnSession.Mode.GAME, "No keeps the game");
        s.requestMain(); s.key(VnKey.UP); s.key(VnKey.ADVANCE);
        check(s.mode() == VnSession.Mode.MENU, "Yes returns to the title");
    }

    static void playerName() throws Exception {
        VnSession s = session("default persistent.playername = \"\"\ndefault player = persistent.playername\n"
                + "label start:\n    \"[player]\"\n");
        s.newGame();
        check(s.textInputActive() && s.mode() == VnSession.Mode.MENU, "New Game asks for the name");
        s.key(VnKey.ADVANCE);
        check(s.textInputActive(), "an empty name is refused");
        "Sam1 h".codePoints().forEach(s::textTyped);
        s.textBackspace();
        check("Sam".equals(s.typedName()), "letters only, with backspace: " + s.typedName());
        s.key(VnKey.ADVANCE);
        check(!s.textInputActive() && s.mode() == VnSession.Mode.GAME && "Sam".equals(s.variables().vars.get("player")),
                "OK stores the name and starts");
    }

    static void riggedMenu() throws Exception {
        VnSession s = session("""
label start:
    python:
        choice = renpy.display_menu([("Natsuki.", "n"), ("Yuri.", "y"), ("Monika.", "m")], screen="rigged_choice")
    "[choice]"
""");
        s.newGame();
        Field f = VnSession.class.getDeclaredField("riggedMenu"); f.setAccessible(true);
        check(s.currentInteraction() instanceof Interaction.Menu && f.getBoolean(s), "screen=rigged_choice pulls the mouse");
    }

    static void splashAndEyes() {
        DDLCSceneManager mgr = Step1287SelfTest.scene(new MemoryProvider("s"), "label start:\n    pause\n", new RenPyVariables());
        mgr.installStartupImageFallbacks("warning");
        mgr.show(List.of("splash_warning"), null, List.of(), null);
        check("splash_text".equals(mgr.scene.find("splash_warning").source.style()), "splash warning has no outline");
        check(Math.abs(AtlFunctions.STAB6_EYE_ROLL_START - 1.87) < 1e-9
                && AtlFunctions.stab6EyesYOffset(2.2) < -0.5 && Math.abs(AtlFunctions.stab6EyesYOffset(1.8)) <= 0.5, "eyes start rolling at 1.87 s");
    }
}
