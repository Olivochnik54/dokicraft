package dev.dokicraft.engine;

import dev.dokicraft.engine.audio.AudioMixer;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.SceneState;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;
import dev.dokicraft.renpy.ColorMatrix;
import dev.dokicraft.renpy.ImageValue;
import dev.dokicraft.renpy.Interpolation;
import dev.dokicraft.renpy.Py;
import dev.dokicraft.renpy.RenPyVariables;
import dev.dokicraft.renpy.ScriptHost;
import dev.dokicraft.renpy.TransitionSpec;
import dev.dokicraft.resources.ResourcePaths;
import dev.dokicraft.resources.ResourceProvider;

import dev.dokicraft.renderer.Stage;
import java.util.*;
import java.util.function.Consumer;

/** Мост между интерпретатором (ScriptHost) и моделью сцены/аудио: имена изображений, трансформации, переходы. */
public final class DDLCSceneManager implements ScriptHost {
    public final SceneState scene = new SceneState();
    private final Map<String, Object> images = new LinkedHashMap<>();        // "bg room" -> String | ImageValue
    private final Map<String, Transform> transforms = new HashMap<>();
    private final ResourceProvider res; private final AudioMixer audio; private final Consumer<String> logger;
    private final RenPyVariables variables;
    private final Set<String> warned = new HashSet<>();
    private boolean windowVisible = true;

    public DDLCSceneManager(ResourceProvider res, AudioMixer audio, Consumer<String> logger) {
        this(res, audio, logger, null);
    }

    public DDLCSceneManager(ResourceProvider res, AudioMixer audio, Consumer<String> logger,
                            RenPyVariables variables) {
        this.res = res; this.audio = audio; this.logger = logger; this.variables = variables;
        if (variables != null) {
            variables.vars.putIfAbsent("_window", Boolean.TRUE);
            variables.vars.putIfAbsent("_window_auto", Boolean.FALSE);
        }
        transforms.put("default", new Transform());
        transforms.put("left", new Transform().with("xalign", 0.0).with("yalign", 1.0));
        transforms.put("right", new Transform().with("xalign", 1.0).with("yalign", 1.0));
        transforms.put("center", new Transform().with("xalign", 0.5).with("yalign", 1.0));
        transforms.put("truecenter", new Transform().with("xalign", 0.5).with("yalign", 0.5));
        transforms.put("top", new Transform().with("xalign", 0.5).with("yalign", 0.0));
        transforms.put("topleft", new Transform().with("xalign", 0.0).with("yalign", 0.0));
        transforms.put("topright", new Transform().with("xalign", 1.0).with("yalign", 0.0));
        transforms.put("bottom", new Transform().with("xalign", 0.5).with("yalign", 1.0));
        transforms.put("bottomleft", new Transform().with("xalign", 0.0).with("yalign", 1.0));
        transforms.put("bottomright", new Transform().with("xalign", 1.0).with("yalign", 1.0));
        transforms.put("reset", new Transform());
        transforms.put("offscreenleft", new Transform().with("xpos", -1.0).with("xanchor", 1.0).with("yalign", 1.0));
        transforms.put("offscreenright", new Transform().with("xpos", 2.0).with("xanchor", 0.0).with("yalign", 1.0));
        transforms.put("default", new Transform());
        registerDdlcPositionPresets();
        registerResourceDisplayableAliases();
        // Ren'Py provides these image names without requiring source declarations.
        images.put("black", new ImageValue.Solid(0xFF000000));
        // Monika's console is a local procedural overlay; it must not depend on
        // generated image files or on the player's original RPA being copied.
        images.putIfAbsent("console_bg", new ImageValue.Solid(0xBF333333));
        Map<String, Object> consoleTextProperties = new LinkedHashMap<>();
        consoleTextProperties.put("font", "gui/font/f25_bank_printer.ttf");
        consoleTextProperties.put("size", 15L);
        consoleTextProperties.put("color", "#FFFFFF");
        consoleTextProperties.put("xpos", 15L);
        consoleTextProperties.put("ypos", 15L);
        consoleTextProperties.put("xanchor", 0L);
        consoleTextProperties.put("yanchor", 0L);
        images.putIfAbsent("console_text", new ImageValue.ParameterizedText("console_text", consoleTextProperties));
        registerNoiseDisplayable();
    }

    /**
     * Static positional fallbacks for DDLC's parameterized character transforms.
     * The original tcommon/tinstant/focus/sink/hop/hopfocus/dip/leftin transforms
     * generate these names from a character layout index. ATL timing is deferred,
     * but every generated name must still resolve so Act 1 dialogue can continue.
     */
    private void registerDdlcPositionPresets() {
        String[] families = {"t", "i", "f", "s", "h", "hf", "d", "l"};
        long[][] positions = {
                {640},
                {400, 880},
                {240, 640, 1040},
                {200, 493, 786, 1080}
        };
        for (String family : families) {
            for (int group = 0; group < positions.length; group++) {
                for (int index = 0; index < positions[group].length; index++) {
                    Map<String, Object> properties = new LinkedHashMap<>();
                    properties.put("xcenter", positions[group][index]);
                    properties.put("zoom", 0.75);
                    properties.put("yanchor", 1.0);
                    properties.put("ypos", 735L);
                    properties.put("yoffset", 0L);
                    if (family.equals("f")) {
                        // The renderer applies the live 1.05 speaker multiplier while
                        // keeping every split sprite layer on the same transform group.
                        properties.put("focusPreset", Boolean.TRUE);
                    }
                    String name = family + (group + 1) + (index + 1);
                    transforms.putIfAbsent(name, new Transform(properties));
                }
            }
        }
    }

    /** Local-RPA aliases used by DDLC's Act 2 menu and Act 1 ending transitions. */
    private void registerResourceDisplayableAliases() {
        Map<String, String> aliases = new LinkedHashMap<>();
        aliases.put("s_kill", "images/cg/s_kill.png");
        aliases.put("s_kill2", "images/cg/s_kill2.png");
        aliases.put("s_kill_zoom", "images/cg/s_kill.png");
        aliases.put("s_kill2_zoom", "images/cg/s_kill2.png");
        aliases.put("s_kill_bg_zoom", "images/cg/s_kill_bg.png");
        aliases.put("s_kill_bg2_zoom", "images/cg/s_kill_bg2.png");
        aliases.put("splash_glitch", "images/bg/splash-glitch.png");
        aliases.put("splash_glitch2", "images/bg/splash-glitch2.png");
        aliases.put("splash_glitch_m", "gui/menu_art_m_ghost.png");
        aliases.put("splash_glitch_n", "gui/menu_art_n_ghost.png");
        aliases.put("splash_glitch_y", "gui/menu_art_y_ghost.png");
        // Act 2's second-day room and the character glitch poses use ordinary RPA
        // resources, but their displayable names don't match the archive paths.
        aliases.put("bg club_day2", "images/bg/club.png");
        aliases.put("bg splash_glitch", "images/bg/splash-glitch.png");
        aliases.put("bg splash_glitch2", "images/bg/splash-glitch2.png");
        aliases.put("bg end_glitch1", "images/bg/end-glitch1.jpg");
        aliases.put("bg end_glitch2", "images/bg/end-glitch2.jpg");
        aliases.put("bg end_glitch3", "images/bg/end-glitch3.jpg");
        aliases.put("bg end_glitch4", "images/bg/end-glitch4.jpg");
        aliases.put("bg poem_glitch1", "images/bg/poem-glitch1.png");
        aliases.put("bg poem_glitch2", "images/bg/poem-glitch2.png");
        aliases.put("bg notebook_glitch", "images/bg/notebook-glitch.png");
        aliases.put("bg glitch", "images/bg/glitch.jpg");
        aliases.put("bg glitch_blue", "images/bg/glitch-blue.png");
        aliases.put("bg glitch_green", "images/bg/glitch-green.png");
        aliases.put("bg glitch_red", "images/bg/glitch-red.png");
        aliases.put("monika g1", "images/monika/g1.png");
        aliases.put("monika g2", "images/monika/g2.png");
        aliases.put("sayori glitch", "images/sayori/glitch1.png");
        aliases.put("sayori glitch1", "images/sayori/glitch1.png");
        aliases.put("sayori glitch2", "images/sayori/glitch2.png");
        aliases.put("natsuki glitch", "images/natsuki/glitch1.png");
        aliases.put("natsuki glitch1", "images/natsuki/glitch1.png");
        aliases.put("yuri glitch", "images/yuri/glitch1.png");
        aliases.put("yuri glitch2", "images/yuri/glitch2.png");
        aliases.put("yuri oneeye", "images/yuri/oneeye.png");
        aliases.put("yuri oneeye2", "images/yuri/oneeye2.png");
        aliases.put("yuripupils", "images/yuri/eyes2.png");
        aliases.put("yuri eyes", "images/yuri/eyesfull.png");
        aliases.put("yuri eyes1", "images/yuri/eyes1.png");
        aliases.put("yuri eyes2", "images/yuri/eyes2.png");
        aliases.put("yuri pupils", "images/yuri/eyes2.png");
        aliases.put("yuri_eyes", "images/yuri/eyesfull.png");
        // Safe non-graphic compatibility fallback: use the character's neutral eye
        // artwork for the legacy named eye overlay. Do not load injury imagery here.
        // The actual indexed Act 2 eye layer belongs to the final stab composite.
        // Keep the eye-only asset separate so it can be overlaid without a second body.
        aliases.put("yuri stab_1", "images/yuri/stab/1.png");
        aliases.put("yuri stab_2", "images/yuri/stab/2.png");
        aliases.put("yuri stab_3", "images/yuri/stab/3.png");
        aliases.put("yuri stab_4", "images/yuri/stab/4.png");
        aliases.put("yuri stab_4_wipe", "images/yuri/stab/4_wipe.png");
        aliases.put("yuri stab_5", "images/yuri/stab/5.png");
        aliases.put("yuri stab_6", "images/yuri/stab/6.png");
        aliases.put("yuri stab_6_eyes", "images/yuri/stab/6-eyes.png");
        aliases.put("yuri stab_6_full", "images/yuri/stab/6-full.png");
        aliases.put("yuri stab_6_mask", "images/yuri/stab/6-mask.png");
        aliases.put("yuri stab_6-eyes", "images/yuri/stab/6-eyes.png");
        aliases.put("yuri stab_6-full", "images/yuri/stab/6-full.png");
        aliases.put("yuri stab_6-mask", "images/yuri/stab/6-mask.png");
        aliases.put("yuri stab_4-wipe", "images/yuri/stab/4_wipe.png");
        // Act 2 weekend stages 1a..3c (images/cg/y_kill/). Every spelling a script or cgs.rpyc may use
        // resolves to the same nine files so the picture advances 1a -> 1b -> 1c -> 2a ... -> 3c.
        for (int stage = 1; stage <= 3; stage++) {
            for (char variant : new char[]{'a', 'b', 'c'}) {
                String id = "" + stage + variant, file = "images/cg/y_kill/" + id + ".png";
                for (String tag : new String[]{"y_kill", "yuri_kill", "y_cg3"}) {
                    aliases.put(tag + " " + id, file);
                    aliases.put(tag + "_" + id, file);
                }
                aliases.put("y_kill" + id, file);
                aliases.put("yuri_kill" + id, file);
                aliases.put("y_cg3 kill_" + id, file);
            }
            // Bare stage names (yuri_kill_1 ... yuri_kill_3) show the first variant of that stage.
            for (String tag : new String[]{"y_kill", "yuri_kill"}) aliases.putIfAbsent(tag + "_" + stage, "images/cg/y_kill/" + stage + "a.png");
        }
        aliases.put("y_glitch_head", "images/yuri/glitch2.png");
        // These legacy effect names are not literal filenames in images.rpa. Bind them
        // to the closest indexed eye artwork so they remain renderable on Act 2/3 routes.
        aliases.put("blood_eye", "images/bg/eyes.png");
        aliases.put("blood_eye2", "images/yuri/eyesfull.png");
        aliases.put("yuri ghost", "images/yuri/glitch5.png");
        aliases.put("yuri_ghost", "images/yuri/glitch5.png");
        aliases.put("m ghost", "gui/menu_art_m_ghost.png");
        aliases.put("m_ghost", "gui/menu_art_m_ghost.png");
        aliases.put("m_glitch1", "images/cg/monika/monika_glitch1.png");
        aliases.put("m_glitch2", "images/cg/monika/monika_glitch2.png");
        aliases.put("m_glitch3", "images/cg/monika/monika_glitch3.png");
        aliases.put("m_glitch4", "images/cg/monika/monika_glitch4.png");
        aliases.put("monika_body_glitch1", "images/cg/monika/monika_glitch1.png");
        aliases.put("monika_body_glitch2", "images/cg/monika/monika_glitch2.png");
        // These historical effect identifiers are not literal files in the attached
        // resource index. Bind them to the closest already-indexed local textures.
        aliases.put("m_rectstatic", "images/bg/noise1.jpg");
        aliases.put("m_rectstatic2", "images/bg/noise2.jpg");
        aliases.put("m_rectstatic3", "images/bg/noise3.jpg");
        aliases.put("glitch_color", "images/bg/glitch-red.png");
        aliases.put("glitch_color2", "images/bg/glitch-blue.png");
        aliases.put("n_glitch", "images/natsuki/glitch1.png");
        aliases.put("n_glitch1", "images/natsuki/glitch1.png");
        aliases.put("mask", "images/cg/monika/mask.png");
        aliases.put("mask_2", "images/cg/monika/mask_2.png");
        aliases.put("mask_3", "images/cg/monika/mask_3.png");
        aliases.put("maskb", "images/cg/monika/maskb.png");
        // Names used by the Act 3 room's LiveComposite declarations. Resource index
        // confirms these four local textures; keep the aliases as paths into the
        // player's RPA-backed ResourceProvider, never as bundled/copied assets.
        aliases.put("mask_test", "images/cg/monika/mask.png");
        aliases.put("mask_test2", "images/cg/monika/mask_2.png");
        aliases.put("mask_test3", "images/cg/monika/mask_3.png");
        aliases.put("mask_test4", "images/cg/monika/maskb.png");
        aliases.put("space_bg", "images/cg/monika/monika_bg.png");
        aliases.put("vignette", "images/bg/vignette.png");
        aliases.put("tear", "gui/blood_drop.png");
        aliases.put("y_cg2_bg", "images/cg/y_cg2_bg1.png");

        // Act 4 credits aliases. The original script uses semantic image names while
        // the local RPA stores the actual numbered artwork under images/cg/credits.
        aliases.put("end_glitch1", "images/bg/end-glitch1.jpg");
        aliases.put("credits_logo", "gui/logo.png");
        aliases.put("credits_ts", "images/menu/credits_temp1.png");
        aliases.put("final_message", "images/menu/credits_temp.png");
        for (int credit = 1; credit <= 10; credit++) {
            String number = Integer.toString(credit);
            aliases.put("credits_cg" + number, "images/cg/credits/" + number + ".png");
            aliases.put("credits_cg" + number + "_locked", "images/cg/credits/" + number + "b.png");
            aliases.put("credits_cg" + number + "_unlocked", "images/cg/credits/" + number + ".png");
        }
        aliases.put("s_sticker", "gui/poemgame/s_sticker_1.png");
        // Step12_78: names reported by dokicraft-audit-unregistered. Not literal files in the
        // resource index, so each is bound to the closest indexed local image (never bundled).
        aliases.put("poem_special5", "images/poem_special/poem_special5a.png");
        aliases.put("yuri_half2", "images/yuri/oneeye2.png");
        aliases.put("n_moving_mouth", "images/natsuki/mouth.png");
        aliases.put("veins", "images/bg/veinmask.png");
        aliases.put("y_sticker_cut", "gui/poemgame/y_sticker_cut_1.png");
        aliases.put("bg eyes_move", "images/bg/eyes.png");
        aliases.put("n_rects_ghost1", "images/natsuki/ghost1.png");
        aliases.put("n_rects_ghost2", "images/natsuki/ghost2.png");
        aliases.put("n_rects_ghost3", "images/natsuki/ghost3.png");
        aliases.put("n_rects_ghost4", "images/natsuki/ghost2.png");
        aliases.put("n_rects_ghost5", "images/natsuki/ghost3.png");
        aliases.put("natsuki_ghost_blood", "images/natsuki/ghost_blood.png");
        aliases.put("natsuki ghost4", "images/natsuki/ghost3.png");
        aliases.put("natsuki ghost_base", "images/natsuki/ghost1.png");
        aliases.put("n_sticker", "gui/poemgame/n_sticker_1.png");
        aliases.put("y_sticker", "gui/poemgame/y_sticker_1.png");
        aliases.put("m_sticker", "gui/poemgame/m_sticker_1.png");
        aliases.put("sayori end-glitch", "images/sayori/end-glitch1.png");
        // Act 3 Monika room: aliases reference only files already present in the
        // user's local images.rpa. Scripts can stack these layers in zorder without
        // DokiCraft extracting or repackaging the original images.
        aliases.put("room_mask", "images/cg/monika/mask.png");
        aliases.put("room_mask2", "images/cg/monika/mask_2.png");
        aliases.put("room_mask3", "images/cg/monika/mask_3.png");
        aliases.put("room_maskb", "images/cg/monika/maskb.png");
        aliases.put("monika_bg", "images/cg/monika/monika_bg.png");
        aliases.put("monika_bg_glitch", "images/cg/monika/monika_bg_glitch.png");
        aliases.put("monika_bg_highlight", "images/cg/monika/monika_bg_highlight.png");
        aliases.put("monika_room", "images/cg/monika/monika_room.png");
        aliases.put("monika_room_highlight", "images/cg/monika/monika_room_highlight.png");
        aliases.put("monika_room_base", "images/cg/monika/room.png");
        aliases.put("monika_child", "images/cg/monika/child.png");
        aliases.put("monika_child2", "images/cg/monika/child_2.png");
        // Stable descriptive names for the independently layered Act 3 Monika room.
        // Explicit definitions imported from cgs.rpyc still take precedence (putIfAbsent
        // below); these aliases are fallbacks to real files confirmed by the resource index.
        aliases.put("m_cg_bg", "images/cg/monika/monika_bg.png");
        aliases.put("m_cg_bg_glitch", "images/cg/monika/monika_bg_glitch.png");
        aliases.put("m_cg_bg_highlight", "images/cg/monika/monika_bg_highlight.png");
        aliases.put("m_cg_room", "images/cg/monika/monika_room.png");
        aliases.put("m_cg_room_highlight", "images/cg/monika/monika_room_highlight.png");
        aliases.put("m_cg_room_base", "images/cg/monika/room.png");
        aliases.put("m_cg_child", "images/cg/monika/child.png");
        aliases.put("m_cg_child2", "images/cg/monika/child_2.png");
        aliases.put("m_cg_mask", "images/cg/monika/mask.png");
        aliases.put("m_cg_mask2", "images/cg/monika/mask_2.png");
        aliases.put("m_cg_mask3", "images/cg/monika/mask_3.png");
        aliases.put("m_cg_maskb", "images/cg/monika/maskb.png");
        aliases.put("m_cg_scare", "images/cg/monika/monika_scare.png");
        aliases.put("m_cg_glitch1", "images/cg/monika/monika_glitch1.png");
        aliases.put("m_cg_glitch2", "images/cg/monika/monika_glitch2.png");
        aliases.put("m_cg_glitch3", "images/cg/monika/monika_glitch3.png");
        aliases.put("m_cg_glitch4", "images/cg/monika/monika_glitch4.png");
        aliases.put("m_cg1_bg", "images/cg/monika/monika_bg.png");
        aliases.put("m_cg1_bg_highlight", "images/cg/monika/monika_bg_highlight.png");
        aliases.put("m_cg1_room", "images/cg/monika/monika_room.png");
        aliases.put("m_cg1_room_highlight", "images/cg/monika/monika_room_highlight.png");
        aliases.put("m_cg1_mask", "images/cg/monika/mask.png");
        aliases.put("m_cg1_mask2", "images/cg/monika/mask_2.png");
        aliases.put("m_cg1_mask3", "images/cg/monika/mask_3.png");
        for (Map.Entry<String, String> entry : aliases.entrySet()) {
            String actual = firstExistingPath(entry.getValue());
            if (actual != null) {
                ImageValue.File displayable = new ImageValue.File(actual);
                images.putIfAbsent(entry.getKey(), displayable);
                // LiveComposite expressions resolve layer identifiers in the Python
                // store during init. Publish simple aliases now, before any .rpyc
                // init code can bake a composite that refers to mask_test*.
                if (variables != null && entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]*"))
                    variables.registerInitValue(entry.getKey(), displayable);
            }
        }
        // The credits script shows these displayables with a run-time string argument.
        // Keep them as templates so `show credits_header "..."` and equivalent
        // compiled expression forms use the normal ParameterizedText path.
        String creditsFont = firstExistingPath("gui/font/aller_rg.ttf");
        if (creditsFont == null) creditsFont = "gui/font/aller_rg.ttf";
        Map<String, Object> headerProperties = new LinkedHashMap<>();
        headerProperties.put("ypos", -40L);                 // credits.rpy: ParameterizedText(..., ypos=-40)
        Map<String, Object> textProperties = new LinkedHashMap<>();
        textProperties.put("ypos", 40L);                    // credits.rpy: ParameterizedText(..., ypos=40)
        Map<String, Object> messageProperties = new LinkedHashMap<>(textProperties);
        messageProperties.put("font", creditsFont);
        messageProperties.put("size", 30L);
        messageProperties.put("color", "#FFFFFF");
        messageProperties.put("xcenter", 640L);
        messageProperties.put("ycenter", 360L);
        for (Map.Entry<String, Map<String, Object>> entry : Map.of(
                "credits_header", headerProperties,
                "credits_text", textProperties,
                "final_message", messageProperties).entrySet()) {
            ImageValue.ParameterizedText template = new ImageValue.ParameterizedText(entry.getKey(), entry.getValue());
            images.putIfAbsent(entry.getKey(), template);
            if (variables != null) variables.registerInitValue(entry.getKey(), template);
        }

        // Legacy `blood` is referenced as an effect layer by some compiled routes.
        // Keep the displayable resolvable without reproducing blood/injury artwork.
        images.put("blood", new ImageValue.Solid(0x00000000));
        registerYKillSwitch();

        // DDLC's final Act 2 poem has no standalone PNG in the supplied index. Render
        // its literal text with the locally indexed y3 face and a restrained overprint
        // treatment instead of inventing or importing a stain/splatter asset.
        String poemFont = firstExistingPath("gui/font/y3.ttf");
        if (poemFont == null) poemFont = "gui/font/y3.ttf";
        {
            Map<String, Object> poemProps = new LinkedHashMap<>();
            poemProps.put("font", poemFont);
            poemProps.put("size", 50L);
            poemProps.put("color", "#17121A");
            poemProps.put("bold", Boolean.TRUE);
            poemProps.put("xcenter", 640L);
            poemProps.put("ycenter", 360L);
            poemProps.put("xanchor", 0.5);
            poemProps.put("yanchor", 0.5);
            ImageValue.Text poem = new ImageValue.Text("mdpnfbo,jrfp", "poem_glitch", poemProps);
            images.put("poem_y23", poem);
            images.put("mdpnfbo,jrfp", poem);
        }
        // transforms.rpy `transform face(z=0.80, y=500)`, used only when no script definition was imported.
        transforms.putIfAbsent("face", faceTransform(0.80, 500));
        transforms.putIfAbsent("front", faceTransform(0.80, 500));
        // Some Act 2 choice and ATL declarations use these names as menu/character
        // presentation transforms. They intentionally resolve to neutral placement.
        transforms.putIfAbsent("yuri", new Transform());
        transforms.putIfAbsent("natsuki", new Transform());
        if (variables != null) {
            // cgs.rpy fallbacks for the Act 1 ending (a partial .rpyc import must not lose them).
            transforms.putIfAbsent("s_kill_bg_start", atl("xalign 0.5 yalign 0.5\nzoom 1.10\nlinear 4 zoom 1.00\n"));
            transforms.putIfAbsent("s_kill_start", atl("xalign 0.5 yalign 0.5\nxalign 0.3 yalign 0.25 zoom 0.8\n"
                    + "linear 4 zoom 0.75 xalign 0.315 yoffset 10\n"));
        }
    }

    private static Transform faceTransform(double z, long y) {
        return new Transform().with("xcenter", 640L).with("yanchor", 1.0).with("ypos", 1.03)
                .with("yoffset", y).with("zoom", z * 2.0).with("closeUpPreset", Boolean.TRUE);
    }

    private static boolean isCloseUpName(String name) {
        return name != null && (name.equals("face") || name.equals("front")
                || name.startsWith("face(") || name.startsWith("front("));
    }

    private void warn(String m) { if (warned.add(m)) logger.accept(m); }

    /**
     * Normalize a displayable token emitted by either the .rpy parser or the
     * compiled .rpyc importer. Some compiled `imspec` values retain Python's
     * surrounding quote characters even though they are already represented as
     * a Java String. Strip only a matching outer quote pair; quotes inside a
     * Text(...) expression are part of that expression and must be preserved.
     */
    private static String unquoteDisplayable(String value) {
        if (value == null) return "";
        String s = value.trim();
        if (s.length() >= 2) {
            char first = s.charAt(0), last = s.charAt(s.length() - 1);
            if ((first == '\'' || first == '\"') && last == first) s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static String key(List<String> words) {
        if (words == null || words.isEmpty()) return "";
        String joined = String.join(" ", words).trim();
        return unquoteDisplayable(joined).toLowerCase(Locale.ROOT);
    }

    private String defaultShowTag(List<String> name) {
        String exact = key(name);
        if (exact.startsWith("text(")) return "text_" + Integer.toHexString(exact.hashCode());
        if (looksLikeImagePath(exact)) {
            String file = exact.substring(exact.lastIndexOf('/') + 1);
            int dot = file.lastIndexOf('.');
            return dot > 0 ? file.substring(0, dot) : file;
        }
        if (name == null || name.isEmpty()) return "image";
        return unquoteDisplayable(name.get(0));
    }

    private void registerNoiseDisplayable() {
        List<String> frames = noiseFramePaths();
        if (!frames.isEmpty()) images.put("noise", new ImageValue.AnimatedFrames(frames, 0.10, 0.20f));
    }

    // ------------------------------------------------------------ ScriptHost
    @Override public void defineImage(List<String> name, Object value) { images.put(key(name), value); }

    /** True when a static script image name is backed by an imported image or local resource. */
    public boolean hasRegisteredImage(List<String> name) {
        if (name == null || name.isEmpty()) return false;
        String joined = key(name);
        if (images.containsKey(joined) || LYRICS.containsKey(joined) || joined.equals("mcredits_7")) return true;
        if (isInlineDisplayableExpression(joined)) return true;
        // `show splash_warning "text"`: a text-parameterised tag is always valid.
        if (name.size() > 1 && name.get(0).equalsIgnoreCase("splash_warning")) return true;
        if (name.size() == 1 && joined.equals("splash_warning")) return true;
        if (name.size() == 1 && images.containsKey(name.get(0).toLowerCase(Locale.ROOT))) return true;
        if (name.size() > 1 && images.get(name.get(0).toLowerCase(Locale.ROOT)) instanceof ImageValue.ParameterizedText)
            return true;
        if (name.size() == 1 && Set.of("sayori", "natsuki", "yuri", "monika").contains(joined)) {
            // A bare character tag in a compiled show can mean "reuse the active
            // pose" rather than a new image. Treat it as registered when its folder
            // has imported pose images; DDLCSceneManager.show() reuses the old sprite.
            if (images.keySet().stream().anyMatch(key -> key.startsWith(joined + " "))) return true;
        }
        String direct = firstExistingPath(joined);
        if (direct != null) return true;
        // Ren'Py image namespaces conventionally map `bg room` to images/bg/room.png.
        if (name.size() > 1 && name.get(0).equalsIgnoreCase("bg")) {
            String tail = String.join(" ", name.subList(1, name.size()));
            return firstExistingPath("images/bg/" + tail + ".png") != null
                    || firstExistingPath("images/bg/" + tail + ".jpg") != null;
        }
        return false;
    }
    /** Inline Ren'Py displayables such as Solid("ff0000") or Text("...", style="x"). */
    public static boolean isInlineDisplayableExpression(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (!t.endsWith(")")) return false;
        int paren = t.indexOf('(');
        if (paren <= 0) return false;
        String fn = t.substring(0, paren).trim().toLowerCase(Locale.ROOT);
        return Set.of("solid", "text", "image", "livecomposite", "composite", "im.composite", "im.matrixcolor",
                "im.crop", "im.scale", "im.flip", "im.alphamask", "im.tile", "im.recolor", "im.rotozoom").contains(fn);
    }

    public void autoDefineImage(List<String> name, String path) { images.putIfAbsent(key(name), path); }

    /**
     * Supplies the two high-value DDLC splash displayables when a compiled script
     * references them but its deferred image declarations were not imported.
     * All artwork remains sourced from the player's local DDLC resource provider.
     */
    public void installStartupImageFallbacks(String splashMessage) {
        // The original DDLC intro is the Team Salvato mark, not gui/logo.png.
        // Search bg/splash.png first; firstExistingPath also checks images/bg/splash.png.
        String teamSalvatoLogo = firstExistingPath("bg/splash.png");
        if (teamSalvatoLogo == null) teamSalvatoLogo = firstExistingPath("gui/logo.png");
        if (teamSalvatoLogo != null) images.put("intro", new ImageValue.File(teamSalvatoLogo));

        String message = splashMessage == null || splashMessage.isBlank()
                ? "This game is not suitable for children or those who are easily disturbed."
                : splashMessage;
        message = wrapDisplayText(message, 54);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("size", 24L);             // screens.rpy style splash_text: size 24, #000, outlines []
        properties.put("color", "#000000");
        properties.put("xalign", 0.5);
        properties.put("yalign", 0.5);
        String font = firstExistingPath("gui/font/aller_rg.ttf");
        if (font != null) properties.put("font", font);
        // The compiled splash `show splash_warning "[splash_message]"` can be
        // imported as a combined image-name string. Always install the evaluated
        // local text displayable so that both spellings resolve to the warning.
        images.put("splash_warning", new ImageValue.Text(message, "splash_text", properties));
    }

    /** Approximate 780px wrap for the 28px DDLC warning face; explicit newlines remain. */
    private static String wrapDisplayText(String source, int maxCharacters) {
        String normalized = source == null ? "" : source.replace("\r\n", "\n").replace('\r', '\n');
        List<String> out = new ArrayList<>();
        for (String paragraph : normalized.split("\n", -1)) {
            if (paragraph.isBlank()) { out.add(""); continue; }
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.trim().split("\\s+")) {
                if (line.length() == 0) line.append(word);
                else if (line.length() + 1 + word.length() <= maxCharacters) line.append(' ').append(word);
                else { out.add(line.toString()); line.setLength(0); line.append(word); }
            }
            out.add(line.toString());
        }
        return String.join("\n", out);
    }

    @Override public void defineTransform(String name, Map<String, Object> props) {
        Transform value = new Transform(props);
        Float presetX = positionPresetCenterX(name);
        if (presetX != null) {
            // Compiled parameterized ATL definitions may provide xalign=0.5 as a
            // default. For DDLC's named slots the fixed layout pixel centre wins.
            value.props.remove("xalign");
            value.props.remove("xpos");
            value.props.remove("xanchor");
            value.with("xcenter", Transform.coordinateValue(presetX));
            value.props.putIfAbsent("zoom", 0.75);
            value.props.putIfAbsent("yanchor", 1.0);
            value.props.putIfAbsent("ypos", 735L);
        }
        if (isCloseUpName(name)) value.with("closeUpPreset", Boolean.TRUE);
        transforms.put(name, value);
    }
    @Override public void defineAnimatedTransform(String name, dev.dokicraft.renpy.AtlProgram program) {
        Transform value = Transform.animated(program);
        Float presetX = positionPresetCenterX(name);
        if (presetX != null) {
            value.with("xcenter", Transform.coordinateValue(presetX));
            value.with("zoom", 0.75).with("yanchor", 1.0).with("ypos", 735L);
        }
        if (isCloseUpName(name)) value.with("closeUpPreset", Boolean.TRUE);
        transforms.put(name, value);
    }
    /** Parameterized ATL transform definitions (dip, hop, sink, hopfocus, panic ...). */
    private record ParamTransform(List<String> params, List<dev.dokicraft.renpy.Expr> defaults,
                                  List<dev.dokicraft.renpy.AtlStmt> atl,
                                  java.util.function.Function<dev.dokicraft.renpy.Expr, Object> eval) {}
    private final Map<String, ParamTransform> parameterized = new LinkedHashMap<>();
    private final Map<String, Transform> instantiated = new HashMap<>();

    @Override public void defineParameterizedTransform(String name, List<String> params,
            List<dev.dokicraft.renpy.Expr> defaults, List<dev.dokicraft.renpy.AtlStmt> atl,
            java.util.function.Function<dev.dokicraft.renpy.Expr, Object> eval) {
        if (isCloseUpName(name)) transforms.remove(name);   // the script's own face() wins over the fallback
        parameterized.put(name, new ParamTransform(List.copyOf(params), new ArrayList<>(defaults), List.copyOf(atl), eval));
        instantiated.keySet().removeIf(k -> k.startsWith(name + "("));
    }

    /**
     * `dip(0.5, 2.0)` -> an animated Transform. Arguments are evaluated in the current store; the
     * parameters are bound to temporary store names while the ATL block is compiled, then restored.
     */
    private Transform instantiateParameterized(String callText) {
        String text = callText.trim();
                dev.dokicraft.renpy.Expr parsed;
        try { parsed = dev.dokicraft.renpy.PyParser.parseExprString(text, "transform-call", 0); }
        catch (RuntimeException ex) { warn("Cannot parse transform call '" + text + "'"); return null; }
        String fn; List<dev.dokicraft.renpy.Expr> args; Map<String, dev.dokicraft.renpy.Expr> kwargs;
        if (parsed instanceof dev.dokicraft.renpy.Expr.Call call && call.fn() instanceof dev.dokicraft.renpy.Expr.Name n) {
            fn = n.id(); args = call.args(); kwargs = call.kwargs() == null ? Map.of() : call.kwargs();
        } else if (parsed instanceof dev.dokicraft.renpy.Expr.Name n) { fn = n.id(); args = List.of(); kwargs = Map.of(); }
        else return null;
        ParamTransform def = parameterized.get(fn);
        if (def == null) return null;
        String cacheKey;
        Map<String, Object> bound = new LinkedHashMap<>();
        try {
            for (int i = 0; i < def.params().size(); i++) {
                String param = def.params().get(i);
                dev.dokicraft.renpy.Expr source = i < args.size() ? args.get(i) : kwargs.get(param);
                if (source == null && i < def.defaults().size()) source = def.defaults().get(i);
                if (source == null) { warn("Transform " + fn + " is missing argument '" + param + "'"); return null; }
                bound.put(param, def.eval().apply(source));
            }
            // Keyed by the argument values: `malpha(ac / ad)` is one piece of text but a new alpha on every line.
            cacheKey = fn + bound;
            Transform cached = instantiated.get(cacheKey);
            if (cached != null) return cached;
            Map<String, Object> saved = new HashMap<>();
            Set<String> absent = new HashSet<>();
            for (var e : bound.entrySet()) {
                if (variables != null && variables.vars.containsKey(e.getKey())) saved.put(e.getKey(), variables.vars.get(e.getKey()));
                else absent.add(e.getKey());
                if (variables != null) variables.vars.put(e.getKey(), e.getValue());
            }
            try {
                dev.dokicraft.renpy.AtlProgram program = dev.dokicraft.renpy.AtlProgram.compile(def.atl(), def.eval());
                Transform value = program.isStatic() ? new Transform(program.evaluate(0)) : Transform.animated(program);
                if (isCloseUpName(text)) value.with("closeUpPreset", Boolean.TRUE);
                instantiated.put(cacheKey, value);
                return value;
            } finally {
                if (variables != null) {
                    for (var e : saved.entrySet()) variables.vars.put(e.getKey(), e.getValue());
                    for (String key : absent) variables.vars.remove(key);
                }
            }
        } catch (RuntimeException ex) {
            warn("Cannot instantiate transform '" + text + "': " + ex.getMessage());
            return null;
        }
    }

    @Override public void log(String msg) { logger.accept(msg); }

    @Override public void scene(List<String> name, List<String> at) {
        Sprite bg = null;
        if (name.isEmpty()) bg = new Sprite("bg", List.of(), ImageSource.solid(0xFF000000), true, new Transform());
        else {
            Resolved r = resolve(name, null);
            if (r == null) { warn("Unknown image: " + String.join(" ", name)); bg = new Sprite("bg", List.of(), ImageSource.solid(0xFF000000), true, new Transform()); }
            else bg = new Sprite(name.get(0), r.name, toSource(r.raw), true, buildDisplayableTransform(r.raw, at));
        }
        if (at != null) bg.atNames.addAll(at);
        layers.remove("master");                       // `scene` also clears the layer's at list
        scene.scene(bg);
    }

    private record LayerTransform(Transform transform, double start) {}
    private final Map<String, LayerTransform> layers = new HashMap<>();

    @Override public void showLayer(String layer, List<String> at) {
        if (at == null || at.isEmpty()) { layers.remove(layer); return; }
        Transform t = at.equals(List.of("heartbeat")) ? atl("heartbeat2(1)\n") : buildDisplayableTransform(null, at);
        layers.put(layer, new LayerTransform(t, scene.clock));
    }

    /** The stage to draw {@code layer} on: the virtual canvas moved and zoomed by its `show layer` transform. */
    public Stage layerStage(String layer, Stage base) {
        LayerTransform active = layers.get(layer);
        if (active == null) return base;
        Transform current = active.transform().at(scene.clock - active.start());
        current.props.remove("rotate");   // drawn with a real rotation; its bounding box must not zoom the layer
        Transform.Placement p = current.place(base.vw(), base.vh(), base.vw(), base.vh(), false);
        return new Stage(base.ox() + p.x() * base.scale(), base.oy() + p.y() * base.scale(),
                base.scale() * p.w() / base.vw(), base.vw(), base.vh());
    }

    /** Degrees of `rotate` on a `show layer` transform right now. */
    public float layerRotation(String layer) {
        LayerTransform active = layers.get(layer);
        if (active == null) return 0f;
        Object degrees = active.transform().at(scene.clock - active.start()).props.get("rotate");
        return degrees instanceof Number n ? n.floatValue() : 0f;
    }

    private String pendingLayer;
    @Override public void showOnLayer(String layer) { pendingLayer = layer; }

    private void applyLayer(Sprite sprite, Sprite old) {
        sprite.front = pendingLayer == null ? old != null && old.front : pendingLayer.equals("front");
        pendingLayer = null;
    }

    private static final java.util.regex.Pattern PRESET = java.util.regex.Pattern.compile("(t|i|f|s|hf|h|d|l)[1-4][1-4]");

    /** Starts the transforms.rpy animation named by the `at` list; an attribute change keeps the running one. */
    private void applyMotion(Sprite sprite, Sprite old, List<String> at) {
        if (old != null) { sprite.drawnCenterX = old.drawnCenterX; sprite.drawnZoom = old.drawnZoom; }
        String family = null;
        if (at != null) for (String name : at) {
            var match = PRESET.matcher(name);
            if (match.matches()) family = match.group(1);
        }
        if (family == null) { sprite.motion = old == null || at != null && !at.isEmpty() ? null : old.motion; return; }
        float fromX = old == null ? Float.NaN : !Float.isNaN(old.drawnCenterX) ? old.drawnCenterX
                : old.centerX == null ? Float.NaN : old.centerX;
        float fromZoom = old == null ? Float.NaN : old.drawnZoom;
        double now = scene.clock;
        sprite.motion = switch (family) {
            case "t", "f" -> new Sprite.Motion(fromX, fromZoom, old == null, 0f, false, now);
            case "l" -> new Sprite.Motion(-300f, Float.NaN, false, 0f, false, now);
            case "h" -> new Sprite.Motion(Float.NaN, Float.NaN, false, 20f, false, now);
            case "hf" -> new Sprite.Motion(Float.NaN, Float.NaN, false, 21f, false, now);
            case "d" -> new Sprite.Motion(Float.NaN, Float.NaN, false, 25f, true, now);
            default -> null;   // i (instant) and s (sink)
        };
    }

    @Override public void show(List<String> name, String asTag, List<String> at, Integer zorder) {
        String requestedTag = asTag != null ? asTag : defaultShowTag(name);
        String tag = canonicalSceneSlot(requestedTag, name);
        Sprite old = scene.find(tag);
        Resolved r = resolve(name, old);
        ImageSource src; List<String> full;
        if (r == null) {
            if (old == null) { warn("Unknown image: " + String.join(" ", name)); return; }
            src = old.source; full = old.name;
        } else { src = toSource(r.raw); full = r.name; }
        boolean hasAt = at != null && !at.isEmpty();
        boolean monikaRoomLayer = isMonikaRoomSceneLayer(tag, src);
        Transform t;
        if (hasAt) t = buildDisplayableTransform(r == null ? null : r.raw, at);
        else if (old != null) t = old.transform;
        else t = buildDisplayableTransform(r == null ? null : r.raw, null);
        Transform intrinsic = builtinImageTransform(key(name));
        if (intrinsic != null) {
            t = hasAt ? intrinsic.merged(t) : intrinsic;
            if (key(name).startsWith("glitch_color")) src = glitchColorFrames(src);
        }
        int[] cluster = rectCluster(key(name));
        if (cluster != null) src = new ImageSource(null, true, 0xFF000000, null, cluster[2], cluster[3], null, null,
                24f, 0, false, false, null, 0.0, 1f, "rects:" + cluster[0] + ":" + cluster[1]);
        if (monikaRoomLayer && hasAt && at.stream().anyMatch(transformName -> positionPresetCenterX(transformName) != null)) {
            // Legacy cgs.rpyc may attach a character slot such as t11 to the
            // 960x540 room composite. That slot scales to 0.75 and pins the scene
            // to the lower-left; strip only character-layout presets while keeping
            // real room ATL transforms (space drift, fades, etc.) intact.
            List<String> sceneTransforms = at.stream()
                    .filter(transformName -> positionPresetCenterX(transformName) == null).toList();
            t = buildDisplayableTransform(r == null ? null : r.raw, sceneTransforms);
        }
        if (!hasAt && old == null && tag.equalsIgnoreCase("intro"))
            t = new Transform().with("xalign", 0.5).with("yalign", 0.5);
        if (!hasAt && old == null) { pendingLayer = null;
            String requestedKey = key(name);
            Transform aliasTransform = transforms.get(requestedKey);
            if (aliasTransform == null) aliasTransform = transforms.get(requestedTag.toLowerCase(Locale.ROOT));
            if (aliasTransform != null && (requestedKey.endsWith("_zoom") || requestedTag.toLowerCase(Locale.ROOT).endsWith("_zoom")))
                t = t.merged(aliasTransform);
        }
        // Pose-only Show statements (e.g. `show natsuki 1c`) must retain the
        // transform instance and at_list of the existing character. Besides keeping
        // the X position, the stable identity prevents SceneState from restarting ATL
        // timing on every new facial expression / dialogue line.
        if (isCharacterDisplayable(tag, src.path()) && !isScreenOverlay(tag, src) && !monikaRoomLayer && !(old != null && !hasAt))
            t = new Transform().with("zoom", 0.75).with("yanchor", 1.0).with("ypos", 735L).merged(t);
        // DDLC CGs are composed from transparent n_cg*/s_cg*/y_cg* image layers.
        // Render each layer through the full-screen background pass so all layers share 1280x720 geometry.
        boolean earlyEnding = isEarlyEndingCg(tag, src.path());
        boolean bg = !isScreenOverlay(tag, src) && cluster == null && !tag.startsWith("credits_") && !tag.startsWith("mcredits_") && !isBloodParticles(tag) && ((src.solid() && !tag.equals("console_bg") && !hasExplicitSize(t)) || tag.equals("bg") || (old != null && old.background)
                || (!earlyEnding && (isCgLayerName(tag) || isCgPath(src.path())
                || monikaRoomLayer || isEndImage(tag, src.path())))
                || src.animatedFrames() || tag.equalsIgnoreCase("noise"));
        if (!hasAt && old == null && r != null && r.raw instanceof ImageValue.Cues timelineImage
                && !timelineImage.placement().isEmpty() && variables != null) {
            // Image.atl placement (mcredits_*: ypos credits_ypos, xoffset -205) applies when no `at` is given.
            for (Map.Entry<String, dev.dokicraft.renpy.Expr> entry : timelineImage.placement().entrySet()) {
                try { t = t.with(entry.getKey(), variables.eval(entry.getValue())); }
                catch (RuntimeException ignoredPlacement) { }
            }
        }
        Sprite sp = new Sprite(tag, full, src, bg, t);
        if (hasAt) sp.atNames.addAll(at); else if (old != null) sp.atNames.addAll(old.atNames);
        if (isCharacterDisplayable(tag, src.path()) && !isScreenOverlay(tag, src)) {
            sp.centerX = explicitCenterX(t, sp.atNames, old, hasAt);
            if (sp.centerX != null) sp.transform = sp.transform.with("xcenter", Transform.coordinateValue(sp.centerX));
        }
        if (isCharacterDisplayable(tag, src.path()) && !isScreenOverlay(tag, src)) sp.zorder = zorder == null ? 1 : zorder;
        else if (zorder != null) sp.zorder = zorder;
        decorateDynamic(sp, r == null ? null : r.raw);
        applyLayer(sp, old);
        if (isCharacterDisplayable(tag, src.path()) && !isScreenOverlay(tag, src)) applyMotion(sp, old, at);
        scene.show(sp);
    }

    @Override public void showExpression(Object value, String asTag, List<String> at, Integer zorder) {
        if (value == null) { warn("show expression evaluated to None"); return; }
        String tag = asTag;
        if (tag == null || tag.isBlank()) {
            if (value instanceof String path) {
                String file = path.substring(path.lastIndexOf('/') + 1);
                int dot = file.lastIndexOf('.');
                tag = dot > 0 ? file.substring(0, dot) : file;
            } else tag = "expression";
        }
        tag = canonicalSceneSlot(tag, value instanceof String path ? List.of(path) : List.of(tag));
        Sprite old = scene.find(tag);
        List<String> fullName = value instanceof String path ? List.of(path) : List.of(tag);
        Object resolvedValue = value;
        if (value instanceof String imageIdentifier && !imageIdentifier.isBlank()) {
            List<String> imageWords = Arrays.asList(imageIdentifier.trim().split("\\s+"));
            Resolved namedDisplayable = resolve(imageWords, old);
            if (namedDisplayable != null) {
                fullName = namedDisplayable.name();
                resolvedValue = namedDisplayable.raw();
            }
        }
        ImageSource source = toSource(resolvedValue);
        boolean hasAt = at != null && !at.isEmpty();
        boolean monikaRoomLayer = isMonikaRoomSceneLayer(tag, source);
        Transform transform;
        if (hasAt) transform = buildDisplayableTransform(resolvedValue, at);
        else if (old != null) transform = old.transform;
        else transform = buildDisplayableTransform(resolvedValue, null);
        if (monikaRoomLayer && hasAt && at.stream().anyMatch(name -> positionPresetCenterX(name) != null)) {
            List<String> sceneTransforms = at.stream()
                    .filter(name -> positionPresetCenterX(name) == null).toList();
            transform = buildDisplayableTransform(resolvedValue, sceneTransforms);
        }
        boolean earlyEnding = isEarlyEndingCg(tag, source.path());
        boolean background = !tag.startsWith("credits_") && !tag.startsWith("mcredits_") && !isBloodParticles(tag) && ((source.solid() && !tag.equals("console_bg") && !hasExplicitSize(transform)) || tag.equals("bg") || (old != null && old.background)
                || (!earlyEnding && (isCgLayerName(tag) || isCgPath(source.path())
                || monikaRoomLayer || isEndImage(tag, source.path())))
                || source.animatedFrames() || tag.equalsIgnoreCase("noise"));
        Sprite sprite = new Sprite(tag, fullName, source, background, transform);
        if (hasAt) sprite.atNames.addAll(at);
        else if (old != null) sprite.atNames.addAll(old.atNames);
        if (isCharacterDisplayable(tag, source.path())) {
            sprite.centerX = explicitCenterX(transform, sprite.atNames, old, hasAt);
            if (sprite.centerX != null) sprite.transform = sprite.transform.with("xcenter", Transform.coordinateValue(sprite.centerX));
        }
        if (isCharacterDisplayable(tag, source.path())) sprite.zorder = zorder == null ? 1 : zorder;
        else if (zorder != null) sprite.zorder = zorder;
        decorateDynamic(sprite, resolvedValue);
        applyLayer(sprite, old);
        scene.show(sprite);
    }

    @Override public void hide(String tag) { scene.hide(tag); }
    @Override public void window(boolean visible) {
        windowVisible = visible;
        if (variables != null) variables.vars.put("_window", visible);
    }
    public boolean windowVisible() { return windowVisible; }
    @Override public double with(TransitionSpec t) { return scene.transition(t); }
    @Override public void play(String channel, String file, double fadeIn, boolean loop, boolean queue) {
        if (file != null) audio.play(channel, file, fadeIn, loop, queue);
    }
    @Override public void play(String channel, String file, double fadeIn, boolean loop, boolean queue,
                               double startAtSeconds, double loopStartSeconds) {
        if (file != null) audio.play(channel, file, 0.0, fadeIn, loop, queue, false, 1.0,
                startAtSeconds, loopStartSeconds);
    }
    @Override public void stop(String channel, double fadeOut) { audio.stop(channel, fadeOut); }

    // ------------------------------------------------------------ разрешение имён
    private record Resolved(List<String> name, Object raw) {}

    /** Точное совпадение, иначе лучший кандидат с тем же тегом, содержащий все запрошенные атрибуты. */
    private Resolved resolve(List<String> words, Sprite existing) {
        String rawIdentifier = words == null ? "" : unquoteDisplayable(String.join(" ", words));
        String exact = rawIdentifier.toLowerCase(Locale.ROOT);
        // Color literals are Ren'Py displayables, not filenames. Resolve them before
        // consulting the local RPA index so `scene #000000` and `show #ffffff`
        // become full-canvas solid fills instead of missing-image warnings.
        if (isHexColor(exact)) return new Resolved(List.of(exact), new ImageValue.Solid(Py.parseColor(exact)));
        // A compiled .rpyc can pass a displayable expression through the legacy
        // image-name field instead of Node.Show.expression. Recover the supported
        // fixed Text(...) form here so it reaches the normal text renderer. Parse
        // the original case-preserving string: `key()` is intentionally lowercase
        // for image lookup and would otherwise lowercase the visible sentence.
        java.util.regex.Matcher solid = java.util.regex.Pattern
                .compile("(?i)^\\s*Solid\\(\\s*[\"']#?([0-9a-fA-F]{6}(?:[0-9a-fA-F]{2})?)[\"']\\s*\\)\\s*$").matcher(rawIdentifier);
        if (solid.matches()) return new Resolved(List.of("solid"), new ImageValue.Solid(Py.parseColor("#" + solid.group(1))));
        ImageValue.Text textExpression = parseTextDisplayable(rawIdentifier);
        if (textExpression != null) return new Resolved(List.of("text"), textExpression);
        // DDLC's `noise` is a built-in animated overlay, so prefer this generated
        // displayable even when an incomplete/deferred image declaration shares
        // the same name in the compiled image table.
        if (exact.equals("noise")) {
            registerNoiseDisplayable();
            if (images.get("noise") instanceof ImageValue.AnimatedFrames frames)
                return new Resolved(List.of("noise"), frames);
        }
        // Act 2 displayables declared as ATL / LiveComposite / RectCluster, which the importers cannot build.
        Object act2 = act2Image(exact);
        if (act2 != null) return new Resolved(Arrays.asList(exact.split(" ")), act2);
        // credits.rpy images carry ATL (size, 8.6 s switch, fades) that the script importers cannot run.
        Object credits = creditsImage(exact);
        if (credits != null) return new Resolved(List.of(exact), credits);
        // The compiled console Show often contains a second token ("_" or
        // "[text]") even though console_text is a ParameterizedText image.
        // Resolve it as a dynamic console displayable instead of looking for a PNG.
        if (exact.equals("console_text") || exact.startsWith("console_text ")) {
            Object displayable = images.get("console_text");
            if (!(displayable instanceof ImageValue.ParameterizedText)) {
                Map<String, Object> properties = new LinkedHashMap<>();
                properties.put("font", "gui/font/f25_bank_printer.ttf");
                properties.put("size", 15L); properties.put("color", "#FFFFFF");
                properties.put("xpos", 15L); properties.put("ypos", 15L);
                properties.put("xanchor", 0L); properties.put("yanchor", 0L);
                displayable = new ImageValue.ParameterizedText("console_text", properties);
            }
            ImageValue.ParameterizedText template = (ImageValue.ParameterizedText) displayable;
            // Compiled imspecs keep the source quotes (`"_"`), which must not reach the screen.
            String showText = words != null && words.size() > 1
                    ? unquoteDisplayable(String.join(" ", words.subList(1, words.size()))) : null;
            // Keep the declared style: console.rpy's `console_text_console` carries slow_cps 30.
            // A declaration without a console style falls back to the plain console one.
            String style = template.style().toLowerCase(Locale.ROOT).startsWith("console_text")
                    ? template.style() : "console_text";
            displayable = new ImageValue.ParameterizedText(style, template.properties(), showText);
            return new Resolved(List.of("console_text"), displayable);
        }
        if (words != null && words.size() > 1) {
            String baseName = words.get(0).toLowerCase(Locale.ROOT);
            Object template = images.get(baseName);
            if (template instanceof ImageValue.ParameterizedText parameterized) {
                String showText = unescapeLiteral(unquoteDisplayable(String.join(" ", words.subList(1, words.size()))));
                return new Resolved(List.of(words.get(0)), parameterized.withText(showText));
            }
        }
        if (exact.equals("console_bg"))
            return new Resolved(List.of("console_bg"), images.getOrDefault("console_bg", new ImageValue.Solid(0xBF333333)));
        // RPC2 may preserve `show splash_warning "[splash_message]"` as one
        // composite token rather than an image name plus dynamic text expression.
        // Map that form (and the bare name) to the evaluated warning displayable.
        if ((exact.equals("splash_warning") || exact.startsWith("splash_warning "))
                && images.containsKey("splash_warning")) {
            Object shown = images.get("splash_warning");
            // `show splash_warning "Just Monika."` carries its own line; the startup one is only the default.
            String joined = words == null ? "" : String.join(" ", words).trim();
            int space = joined.indexOf(' ');
            if (space > 0 && shown instanceof ImageValue.Text base) {
                String line = unescapeLiteral(unquoteDisplayable(joined.substring(space + 1).trim()));
                if (line.startsWith("[") && line.endsWith("]") && variables != null) {
                    Object value = variables.vars.get(line.substring(1, line.length() - 1));
                    line = value == null ? "" : String.valueOf(value);
                }
                if (!line.isBlank())
                    shown = new ImageValue.Text(wrapDisplayText(line, 54), "splash_text", base.properties());
            }
            return new Resolved(List.of("splash_warning"), shown);
        }
        if (images.containsKey(exact)) return new Resolved(List.of(exact), images.get(exact));
        // Act 2 and later define several backgrounds with a `_day2` / `_glitch`
        // displayable suffix while reusing the actual base artwork in images.rpa.
        // Resolve only against paths that physically exist in the user's archive.
        String generatedBackground = resolveBackgroundVariant(exact);
        if (generatedBackground != null)
            return new Resolved(Arrays.asList(exact.split("\\s+")), new ImageValue.File(generatedBackground));
        // Direct image paths in Show/Scene are legal displayable expressions in Ren'Py.
        // They do not have to appear in the generated image-name table.
        if (looksLikeImagePath(exact)) {
            String direct = firstExistingPath(exact);
            if (direct != null) return new Resolved(List.of(exact), new ImageValue.File(direct));
        }
        // Resolve CG layer identifiers directly against the local images.rpa namespace.
        // Both `cg/name.png` and bare `n_cg1_base` spellings are accepted.
        String cgCandidate = null;
        if (exact.startsWith("cg/")) cgCandidate = exact;
        else if (exact.startsWith("images/cg/")) cgCandidate = exact.substring("images/".length());
        else if (isCgLayerName(exact)) cgCandidate = "cg/" + exact + ".png";
        if (cgCandidate != null) {
            String resolvedCgPath = firstExistingPath(cgCandidate);
            if (resolvedCgPath != null) return new Resolved(lower(words), resolvedCgPath);
        }
        // DDLC splash uses `end` as the centered END lettering over a black scene.
        // Prefer the local GUI image when present; keep black only as a last-resort fallback.
        if (exact.equals("end")) {
            String endImage = firstExistingPath("gui/end.png");
            if (endImage == null) endImage = firstExistingPath("images/gui/end.png");
            return new Resolved(List.of("end"), endImage == null
                    ? new ImageValue.Solid(0xFF000000) : new ImageValue.File(endImage));
        }
        String tag = words.get(0).toLowerCase(Locale.ROOT);
        List<String> attrs = lower(words).subList(1, words.size());
        if (attrs.isEmpty()) return null;
        Set<String> prev = new HashSet<>();
        if (existing != null && existing.name.size() > 1) prev.addAll(existing.name.subList(1, existing.name.size()));
        String bestKey = null; int bestScore = Integer.MIN_VALUE;
        for (String k : images.keySet()) {
            String[] w = k.split(" ");
            if (!w[0].equals(tag)) continue;
            List<String> ws = Arrays.asList(w).subList(1, w.length);
            if (!ws.containsAll(attrs)) continue;
            int overlap = 0; for (String s : ws) if (prev.contains(s)) overlap++;
            int score = overlap * 10 - (ws.size() - attrs.size());
            if (score > bestScore) { bestScore = score; bestKey = k; }
        }
        return bestKey == null ? null : new Resolved(Arrays.asList(bestKey.split(" ")), images.get(bestKey));
    }
    private String resolveBackgroundVariant(String identifier) {
        if (identifier == null || !identifier.startsWith("bg ")) return null;
        String background = identifier.substring(3).trim();
        if (background.isEmpty()) return null;
        String base = background.replaceFirst("(?i)_(day2|day3|day4|day5)$", "");
        if (!base.equals(background)) {
            String resolved = firstExistingPath("bg/" + base + ".png");
            if (resolved == null) resolved = firstExistingPath("bg/" + base + ".jpg");
            if (resolved != null) return resolved;
        }
        if (background.endsWith("_glitch")) {
            String baseName = background.substring(0, background.length() - "_glitch".length());
            for (String candidate : List.of("bg/" + baseName + "-glitch.png",
                    "bg/" + baseName + "_glitch.png", "bg/" + baseName + "-glitch.jpg",
                    "bg/" + baseName + "_glitch.jpg")) {
                String resolved = firstExistingPath(candidate);
                if (resolved != null) return resolved;
            }
        }
        return null;
    }

    private static boolean looksLikeImagePath(String value) {
        return value != null && value.matches("(?i).+\\.(png|jpe?g|webp|gif|bmp)");
    }

    /** Parse the fixed-text subset used by DDLC when an .rpyc Show lost its expression node. */
    private ImageValue.Text parseTextDisplayable(String expression) {
        if (expression == null) return null;
        String value = expression.trim();
        if (!value.regionMatches(true, 0, "Text(", 0, 5) || !value.endsWith(")")) return null;
        int cursor = 5;
        while (cursor < value.length() && Character.isWhitespace(value.charAt(cursor))) cursor++;
        if (cursor >= value.length() || (value.charAt(cursor) != '\'' && value.charAt(cursor) != '\"')) return null;
        char quote = value.charAt(cursor++);
        StringBuilder text = new StringBuilder();
        boolean closed = false;
        while (cursor < value.length()) {
            char c = value.charAt(cursor++);
            if (c == quote) { closed = true; break; }
            if (c == '\\' && cursor < value.length()) {
                char escaped = value.charAt(cursor++);
                switch (escaped) {
                    case 'n' -> text.append('\n');
                    case 'r' -> text.append('\r');
                    case 't' -> text.append('\t');
                    case '\\' -> text.append('\\');
                    case '\'' -> text.append('\'');
                    case '\"' -> text.append('\"');
                    default -> text.append(escaped);
                }
            } else text.append(c);
        }
        if (!closed) return null;
        String tail = value.substring(cursor, value.length() - 1);
        String style = "default";
        java.util.regex.Matcher styleMatcher = java.util.regex.Pattern
                .compile("(?i)\\bstyle\\s*=\\s*(['\"])(.*?)\\1").matcher(tail);
        if (styleMatcher.find()) style = styleMatcher.group(2);
        Map<String, Object> properties = new LinkedHashMap<>();
        if (style.equalsIgnoreCase("sayori_text")) {
            // Sayori's ending line uses her handwritten face and a dark, compact ink color.
            // The font is shipped in the user's local fonts.rpa; keep a safe fallback if absent.
            properties.put("xcenter", 830L);
            properties.put("ycenter", 350L);
            properties.put("size", 34L);
            properties.put("color", "#222222");
            String handwritten = firstExistingPath("gui/font/s1.ttf");
            if (handwritten != null) properties.put("font", handwritten);
        }
        return new ImageValue.Text(text.toString(), style, properties);
    }

    private String firstExistingPath(String path) {
        for (String candidate : new String[]{path, "images/" + path})
            if (res.exists(candidate)) return ResourcePaths.normalize(candidate);
        return null;
    }

    private List<String> noiseFramePaths() {
        List<String> frames = new ArrayList<>();
        // DDLC 1.1.1 stores these noise frames as JPG, not PNG. Retain the other
        // extensions as compatibility fallbacks for local resource packs.
        for (int i = 1; i <= 4; i++) {
            String path = null;
            for (String extension : List.of("jpg", "png", "jpeg", "webp")) {
                path = firstExistingPath("bg/noise" + i + "." + extension);
                if (path == null) path = firstExistingPath("noise" + i + "." + extension);
                if (path != null) break;
            }
            if (path != null) frames.add(path);
        }
        return frames;
    }

    private static boolean isHexColor(String value) {
        return value != null && value.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?");
    }

    private static boolean isCharacterDisplayable(String tag, String path) {
        String value = (tag == null ? "" : tag).toLowerCase(Locale.ROOT);
        if (value.startsWith("sayori") || value.startsWith("natsuki")
                || value.startsWith("yuri") || value.startsWith("monika")
                || value.startsWith("s ") || value.startsWith("n ")
                || value.startsWith("y ") || value.startsWith("m ")) return true;
        if (path == null) return false;
        String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        return normalized.contains("/images/sayori/") || normalized.contains("/images/natsuki/")
                || normalized.contains("/images/yuri/") || normalized.contains("/images/monika/")
                || normalized.startsWith("images/sayori/") || normalized.startsWith("images/natsuki/")
                || normalized.startsWith("images/yuri/") || normalized.startsWith("images/monika/");
    }

    private static boolean isCgLayerName(String value) {
        if (value == null) return false;
        String name = value.toLowerCase(Locale.ROOT).replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        return name.startsWith("n_cg") || name.startsWith("s_cg") || name.startsWith("y_cg")
                || name.startsWith("s_kill") || name.startsWith("y_kill") || name.startsWith("yuri_kill");
    }

    private static boolean isEndImage(String tag, String path) {
        if (tag != null && tag.equalsIgnoreCase("end")) return true;
        if (path == null) return false;
        String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        return normalized.endsWith("/gui/end.png") || normalized.equals("gui/end.png");
    }

    /** `show black as bar: size (1280,500)` - a sized solid is a band, not the full-screen backdrop. */
    private static boolean hasExplicitSize(Transform t) {
        if (t == null) return false;
        Transform start = t.at(0.0);   // ATL-driven transforms only expose their properties once evaluated
        return start.props.containsKey("xsize") || start.props.containsKey("ysize");
    }

    private static boolean isEarlyEndingCg(String tag, String path) {
        if (tag != null && tag.equalsIgnoreCase("s_kill_early")) return true;
        if (path == null) return false;
        String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        return normalized.endsWith("/s_kill_early.png") || normalized.equals("s_kill_early.png");
    }

    /**
     * Monika's Act 3 room is a 16:9 scene composite, not a 960px character portrait.
     * Composite ImageSource values have no single path, so inspect their local RPA layer
     * paths as well as the stable displayable aliases when deciding the render pass.
     */
    private static boolean isMonikaRoomSceneLayer(String tag, ImageSource source) {
        String name = tag == null ? "" : tag.toLowerCase(Locale.ROOT).replace('\\', '/');
        if (name.equals("space_bg") || name.equals("monika_bg") || name.equals("monika_bg_highlight")
                || name.equals("monika_room") || name.equals("monika_room_highlight")
                || name.equals("m_cg_room") || name.equals("m_cg_room_highlight")
                || name.equals("m_cg_room_base") || name.startsWith("mask_test")
                || name.startsWith("room_mask") || name.startsWith("m_cg_mask")) return true;
        if (isMonikaCgPath(source == null ? null : source.path())) return true;
        if (source != null && source.composite() && source.layers() != null) {
            for (ImageSource.Layer layer : source.layers()) {
                String layerPath = layer.path();
                if (isMonikaCgPath(layerPath) || isMonikaRoomLayerName(layerPath)) return true;
            }
        }
        return false;
    }


    private static boolean isMonikaRoomLayerName(String path) {
        if (path == null) return false;
        String name = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot >= 0) name = name.substring(0, dot);
        return name.startsWith("mask_test") || name.startsWith("room_mask")
                || name.startsWith("m_cg_mask") || name.equals("mask")
                || name.equals("mask_2") || name.equals("mask_3") || name.equals("maskb")
                || name.startsWith("monika_room") || name.startsWith("m_cg_room")
                || name.startsWith("monika_bg");
    }

    private static boolean isMonikaCgPath(String path) {
        if (path == null) return false;
        String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        return normalized.startsWith("images/cg/monika/")
                || normalized.contains("/images/cg/monika/");
    }

    private static boolean isCgPath(String path) {
        if (path == null) return false;
        String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        return normalized.startsWith("cg/") || normalized.startsWith("images/cg/")
                || normalized.contains("/images/cg/");
    }

    private static List<String> lower(List<String> w) { List<String> o = new ArrayList<>(); for (String s : w) o.add(s.toLowerCase(Locale.ROOT)); return o; }

    // ------------------------------------------------------------ Step 12.86: dynamic displayables
    /** Stage thresholds of persistent.yuri_kill (0..1440): 1a, 1b 260, 1c 460, 2a 660, 2b 720, 2c 920, 3a 1120, 3b 1180, 3c 1380. */
    static final int[] Y_KILL_THRESHOLDS = {1380, 1180, 1120, 920, 720, 660, 460, 260, 0};
    static final String[] Y_KILL_STAGES = {"3c", "3b", "3a", "2c", "2b", "2a", "1c", "1b", "1a"};

    /**
     * Built-in y_kill: a ConditionSwitch over persistent.yuri_kill that is re-evaluated EVERY FRAME (see
     * {@link #decorateDynamic}), so the nine stages 1a..3c change live inside yuri_kill_loop while the script only
     * writes the persistent counter. A script/cgs.rpyc `image y_kill = ConditionSwitch(...)` overrides this default.
     */
    private void registerYKillSwitch() {
        if (variables == null || images.containsKey("y_kill")) return;
        List<ImageValue.ConditionBranch> branches = new ArrayList<>();
        for (int i = 0; i < Y_KILL_STAGES.length; i++) {
            String file = firstExistingPath("images/cg/y_kill/" + Y_KILL_STAGES[i] + ".png");
            if (file == null) file = "images/cg/y_kill/" + Y_KILL_STAGES[i] + ".png";
            branches.add(new ImageValue.ConditionBranch(i == Y_KILL_STAGES.length - 1 ? null
                    : "persistent.yuri_kill >= " + Y_KILL_THRESHOLDS[i], file));
        }
        images.put("y_kill", new ImageValue.ConditionSwitch(branches, expression -> {
            try { return Py.truthy(variables.eval(expression)); } catch (RuntimeException ex) { return false; }
        }));
    }

    /** `show blood` / `blood2` / `blood_eye`: particle emitters live in the sprite layer, never in the backdrop. */
    private static boolean isBloodParticles(String tag) {
        return tag != null && tag.toLowerCase(Locale.ROOT).startsWith("blood");
    }

    /** Makes ConditionSwitch sprites re-select their frame each tick, and gives blood* sprites a particle emitter. */
    private void decorateDynamic(Sprite sprite, Object raw) {
        String first = sprite.name != null && !sprite.name.isEmpty() ? sprite.name.get(0) : sprite.tag;
        if (first != null && first.startsWith("room_mask") && sprite.source.composite())
            sprite.source = ImageSource.solid(0x00000000);
        if (raw instanceof ImageValue.ConditionSwitch conditional) {
            sprite.dynamicSource = () -> {
                Object selected = conditional.select();
                return selected == null ? null : toSource(selected);
            };
        }
        String head = sprite.name != null && !sprite.name.isEmpty() ? sprite.name.get(0) : sprite.tag;
        String n = head == null ? "" : head.toLowerCase(Locale.ROOT);
        if (n.equals("blood") || n.equals("blood_eye") || n.equals("blood_eye2") || sprite.tag.startsWith("blood")) {
            String path = firstExistingPath(dev.dokicraft.renderer.scene.BloodEmitter.PARTICLE_IMAGE);
            if (path == null) return;
            long seed = 0x5DEECE66DL ^ (sprite.tag.hashCode() * 31L + (long) (scene.clock * 1000));
            sprite.emitter = switch (n) {
                case "blood_eye" -> new dev.dokicraft.renderer.scene.BloodEmitter(0.5, 0, 0, seed);
                case "blood_eye2" -> new dev.dokicraft.renderer.scene.BloodEmitter(0.005, 0, 0, seed);
                default -> dev.dokicraft.renderer.scene.BloodEmitter.standard(seed);
            };
            sprite.emitterImage = path;
        }
    }

    private ImageSource toSource(Object raw) {
        if (raw instanceof ImageSource built) return built;
        if (raw instanceof String color && isHexColor(color)) return ImageSource.solid(Py.parseColor(color));
        if (raw instanceof ImageValue.ConditionSwitch conditional) {
            Object selected = conditional.select();
            if (selected == null) {
                warn("ConditionSwitch did not match any branch; drawing transparent fallback");
                return ImageSource.solid(0x00000000);
            }
            return toSource(selected);
        }
        if (raw instanceof ImageValue.Solid s) return ImageSource.solid(s.argb());
        if (raw instanceof ImageValue.Cues timeline) {
            List<ImageSource.Cue> cues = new ArrayList<>();
            for (ImageValue.Cue cue : timeline.cues()) {
                ImageSource frame;
                if (cue.image() instanceof String name) frame = ImageSource.file(resolvePath(name));
                else frame = toSource(cue.image());
                cues.add(new ImageSource.Cue(frame, cue.hold(), cue.fade()));
            }
            if (cues.isEmpty()) return ImageSource.solid(0x00000000);
            return cues.size() == 1 ? cues.get(0).image() : ImageSource.cues(cues, timeline.loop());
        }
        if (raw instanceof ImageValue.AnimatedFrames frames) {
            List<String> resolvedFrames = new ArrayList<>();
            for (String path : frames.paths()) {
                String resolved = firstExistingPath(path);
                if (resolved != null) resolvedFrames.add(resolved);
            }
            return resolvedFrames.isEmpty() ? ImageSource.solid(0x00000000)
                    : ImageSource.animatedFrames(resolvedFrames, frames.frameDuration(), frames.alpha());
        }
        if (raw instanceof ImageValue.Text text) {
            Map<String, Object> p = styled(text.style(), text.properties());
            String font = p.get("font") instanceof String f ? f : null;
            boolean sayoriStyle = text.style().equalsIgnoreCase("sayori_text");
            if (font == null && sayoriStyle) {
                // Text(...) objects constructed by init/python do not carry the
                // convenience properties added by the raw-string Show fallback.
                // Apply the same local DDLC handwritten face here as well.
                font = firstExistingPath("gui/font/s1.ttf");
            }
            float size = numberProperty(p.get("size"), sayoriStyle ? 34f : 24f);
            int color = colorProperty(p.get("color"), sayoriStyle ? 0xFF222222 : 0xFFFFFFFF);
            boolean bold = Py.truthy(p.get("bold"));
            boolean italic = Py.truthy(p.get("italic"));
            return ImageSource.text(text.text(), font, size, color, bold, italic, text.style());
        }
        if (raw instanceof ImageValue.ParameterizedText parameterized) {
            Map<String, Object> properties = styled(parameterized.style(), parameterized.properties());
            boolean consoleText = parameterized.style().toLowerCase(Locale.ROOT).startsWith("console_text");
            String text = parameterized.text();
            if (text == null) {
                if (!consoleText) {
                    warn("ParameterizedText has no show-time text; skipping this displayable");
                    return ImageSource.solid(0x00000000);
                }
                text = consoleTextContents();
            } else if (consoleText && text.trim().equals("[text]")
                    && (variables == null || variables.vars.get("text") == null || !images.containsKey("console_history"))) {
                // With console.rpy loaded, history has its own displayable and [text] is just the typed command.
                // DDLC's console passes [text] as a marker for its combined history
                // and current input, rather than a single store variable.
                text = consoleTextContents();
            } else if (variables != null) {
                text = Interpolation.apply(text, variables, null, 0);
            }
            String font = properties.get("font") instanceof String f ? f
                    : (consoleText ? "gui/font/f25_bank_printer.ttf" : null);
            float size = numberProperty(properties.get("size"), consoleText ? 15f : 24f);
            int color = colorProperty(properties.get("color"), 0xFFFFFFFF);
            return ImageSource.text(text, font, size, color,
                    Py.truthy(properties.get("bold")), Py.truthy(properties.get("italic")),
                    parameterized.style());
        }
        if (raw instanceof ImageValue.ColorMatrixImage tinted) {
            return ImageSource.file(resolvePath(ColorMatrix.registerDerived(tinted)));
        }
        if (raw instanceof ImageValue.Composite c) {
            List<ImageSource.Layer> layers = new ArrayList<>();
            for (ImageValue.Layer l : c.layers()) layers.add(new ImageSource.Layer(l.x(), l.y(), resolvePath(l.path())));
            return ImageSource.composite(c.w(), c.h(), layers);
        }
        return ImageSource.file(resolvePath(raw instanceof ImageValue.File f ? f.path() : String.valueOf(raw)));
    }

    private String consoleTextContents() {
        if (variables == null) return "";
        StringBuilder text = new StringBuilder();
        Object history = variables.vars.get("consolehistory");
        if (history instanceof Iterable<?> entries) {
            List<String> lines = new ArrayList<>();
            for (Object entry : entries) {
                if (entry == null) continue;
                String line = Py.str(entry);
                if (!line.isBlank()) lines.add(line);
            }
            // Keep the latest rows visible inside the 480x180 console window.
            int start = Math.max(0, lines.size() - 9);
            for (int i = start; i < lines.size(); i++) {
                if (!text.isEmpty()) text.append('\n');
                text.append(lines.get(i));
            }
        }
        Object currentText = variables.vars.get("text");
        if (currentText != null && !Py.str(currentText).isBlank()) {
            if (!text.isEmpty()) text.append('\n');
            text.append(Py.str(currentText));
        }
        return text.toString();
    }

    /**
     * cgs.rpy / definitions.rpy `image name:` ATL blocks of the Act 1 ending. ATL image blocks are not imported,
     * so these are the displayables' intrinsic transforms (the `contains:` child placement plus the outer ATL).
     */
    private Transform builtinImageTransform(String name) {
        if (variables == null) return null;
        String bg = "xalign 0.2 yalign 0.3 zoom 2.0\n", body = "xalign 0.5 yalign 0.05 zoom 2.0\n";
        String topLeft = "xanchor 0.0 yanchor 0.0\n";
        return switch (name) {
            case "y_glitch_head" -> atl(topLeft);
            case "natsuki_ghost_blood" -> atl(topLeft + "xpos 620 ypos 320 zoom 0.8\n");
            case "n_moving_mouth" -> atl("xpos 615 ypos 305 xanchor 0.5 yanchor 0.5\n"
                    + "block:\n    ease 0.10 yzoom 0.2\n    0.02\n    ease 0.05 yzoom 1.0\n    ease 0.075 yzoom 0.2\n"
                    + "    0.05\n    ease 0.10 yzoom 1.0\n    repeat\n");
            case "n_rects1" -> atl(topLeft + "xpos 899 ypos 350\n");
            case "n_rects2" -> atl(topLeft + "xpos 749 ypos 430\n");
            case "n_rects3" -> atl(topLeft + "xpos 764 ypos 490\n");
            case "n_rects_mouth" -> atl(topLeft);
            case "n_rects_ghost1" -> atl(topLeft + "xpos 580 ypos 270\n" + RECT_FADE);
            case "n_rects_ghost2" -> atl(topLeft + "xpos 652 ypos 264\n" + RECT_FADE);
            case "n_rects_ghost3" -> atl(topLeft + "xpos 616 ypos 310\n" + RECT_FADE);
            case "n_rects_ghost4" -> atl(topLeft + "xpos 735 ypos 310\n0.5\neaseout 0.25 zoom 4.5 xoffset 250 yoffset -250\n");
            case "n_rects_ghost5" -> atl(topLeft + "xpos 740 ypos 376\n0.5\neaseout 0.25 zoom 4.5 xoffset 250 yoffset -100\n");
            case "s_kill_bg_zoom" -> atl(bg + "dizzy(0.25, 1.0)\n");
            case "s_kill_zoom" -> atl(body + "dizzy(1, 1.0)\n");
            case "s_kill_bg2_zoom" -> atl(bg + "parallel:\n    dizzy(0.25, 1.0)\nparallel:\n"
                    + flicker(0.2, 0.2, 0.25, 0.2, 0.3, 0.25, 0.35, 0.3, 0.35, 0.2));
            case "s_kill2_zoom" -> atl(body + "parallel:\n    dizzy(1, 1.0)\nparallel:\n"
                    + flicker(0.3, 0.3, 0.4, 0.3, 0.5, 0.4, 0.6, 0.5, 0.6, 0.4));
            case "glitch_color", "glitch_color2" -> {
                StringBuilder shake = new StringBuilder("parallel:\n");
                for (int x : new int[]{0, 20, -10, 35, -30, 10, -20}) shake.append("    xoffset ").append(x).append("\n    0.01\n");
                shake.append("    repeat\n");
                String fade = name.endsWith("2") ? "    alpha 0.7\n    linear 0.45 alpha 0\n"
                        : "    alpha 0.6\n    linear 0.15 alpha 0.1\n    0.2\n    alpha 0.6\n    linear 0.15 alpha 0.1\n"
                        + "    0.2\n    alpha 0.7\n    linear 0.45 alpha 0\n";
                yield atl("ytile 3\nzoom 2.5\nparallel:\n    yoffset 720\n    linear 0.5 yoffset 0\n    repeat\n"
                        + shake + "parallel:\n" + fade);
            }
            default -> null;
        };
    }

    private static final String RECT_FADE = "alpha 0.0\n8.0\neaseout 12 alpha 1.0\n";

    /** RectCluster(Solid("#000"), count, areaW, areaH) plus the image's `size`: {count, area as w*10000+h, w, h}. */
    private static int[] rectCluster(String name) {
        return switch (name) {
            case "n_rects_mouth" -> new int[]{4, 15_0005, 20, 25};
            case "n_rects1" -> new int[]{12, 30_0030, 34, 34};
            case "n_rects2" -> new int[]{12, 30_0024, 34, 34};
            case "n_rects3" -> new int[]{4, 15_0005, 30, 20};
            case "n_rects_ghost1", "n_rects_ghost2" -> new int[]{4, 15_0005, 20, 25};
            case "n_rects_ghost3" -> new int[]{4, 15_0005, 25, 15};
            case "n_rects_ghost4", "n_rects_ghost5" -> new int[]{4, 15_0005, 25, 20};
            default -> null;
        };
    }

    /** Layers placed in screen coordinates, not as a standing character. */
    private static boolean isScreenOverlay(String tag, ImageSource src) {
        String t = tag.toLowerCase(Locale.ROOT);
        if (t.startsWith("n_eye") || t.startsWith("n_rects") || t.equals("n_moving_mouth")
                || t.equals("natsuki_ghost_blood") || t.equals("y_glitch_head") || t.equals("yuripupils")) return true;
        // `yuri eyes` / `yuri eyes_base` are 1280x720 close-ups that share the yuri tag.
        if (src.path() != null && src.path().endsWith("yuri/eyes1.png")) return true;
        return src.composite() && src.layers().stream().anyMatch(l -> l.path().endsWith("yuri/eyes1.png"));
    }

    private Object act2Image(String name) {
        if (rectCluster(name) != null) return new ImageValue.Solid(0xFF000000);
        switch (name) {
            case "yuripupils" -> { return firstExistingPath("images/yuri/eyes2.png"); }
            case "yuri eyes" -> {
                String eyes = firstExistingPath("images/yuri/eyes1.png"), pupils = firstExistingPath("images/yuri/eyes2.png");
                if (eyes == null || pupils == null) return null;
                return ImageSource.composite(1280, 720, List.of(new ImageSource.Layer(0, 0, eyes),
                        new ImageSource.Layer(0, 0, pupils)));
            }
            case "y_glitch_head" -> {
                List<String> frames = new ArrayList<>();
                for (String f : new String[]{"za", "zb", "zc", "zd"}) {
                    String p = firstExistingPath("images/yuri/" + f + ".png");
                    if (p != null) frames.add(p);
                }
                return frames.isEmpty() ? null : ImageSource.animatedFrames(frames, 0.15, 1f);
            }
            case "yuri dragon" -> {
                String one = firstExistingPath("images/yuri/dragon1.png"), two = firstExistingPath("images/yuri/dragon2.png");
                Resolved base = resolve(List.of("yuri", "3"), null);
                if (one == null || two == null || base == null) return null;
                ImageSource pose = toSource(base.raw());
                List<ImageSource.Cue> cues = new ArrayList<>();
                cues.add(new ImageSource.Cue(pose, 0.25, 0));
                for (int i = 0; i < 30; i++)                       // until `time 0.55`
                    cues.add(new ImageSource.Cue(ImageSource.file(i % 2 == 0 ? one : two), 0.01, 0));
                cues.add(new ImageSource.Cue(pose, 1.0, 0));
                return ImageSource.cues(cues, false);
            }
            default -> { return null; }
        }
    }

    private static String flicker(double first, double... steps) {
        StringBuilder out = new StringBuilder("    alpha " + first + "\n");
        for (double a : steps) out.append("    linear 0.25 alpha ").append(a).append('\n');
        return out.append("    repeat\n").toString();
    }

    private ImageSource glitchColorFrames(ImageSource fallback) {
        List<String> frames = new ArrayList<>();
        for (String c : new String[]{"red", "green", "blue"}) {
            String p = firstExistingPath("images/bg/glitch-" + c + ".png");
            if (p != null) frames.add(p);
        }
        return frames.isEmpty() ? fallback : ImageSource.animatedFrames(frames, 0.1, 1f);
    }

    /** Text displayables carry their own placement properties in addition to any ATL transform. */
    private Transform buildDisplayableTransform(Object raw, List<String> at) {
        Map<String, Object> properties = raw instanceof ImageValue.Text t ? t.properties()
                : raw instanceof ImageValue.ParameterizedText t ? t.properties() : Map.of();
        Transform displayable = new Transform();
        if (raw instanceof ImageValue.Text text && text.style().equalsIgnoreCase("sayori_text")) {
            // Reserve the left half for the original-aspect Sayori CG.
            displayable.with("xcenter", 830L).with("ycenter", 350L);
        }
        for (String key : List.of("xpos", "ypos", "xanchor", "yanchor", "xalign", "yalign",
                "xcenter", "ycenter", "xoffset", "yoffset", "zoom", "xzoom", "yzoom", "alpha",
                "rotate", "xtile", "ytile", "additive")) {
            if (properties.containsKey(key)) displayable.with(key, properties.get(key));
        }
        Object anchor = properties.get("anchor");
        if (anchor instanceof List<?> pair && pair.size() == 2) {
            displayable.with("xanchor", pair.get(0));
            displayable.with("yanchor", pair.get(1));
        }
        Transform intrinsic = creditsTransform(raw);
        if (intrinsic != null) displayable = intrinsic.merged(displayable);
        return displayable.merged(buildTransform(at));
    }

    private static final java.util.regex.Pattern CREDITS_CG =
            java.util.regex.Pattern.compile("credits_cg(10|[1-9])(_locked|_clearall)?");
    /** Marker for the built-in credits displayables, so their intrinsic transform can be found again. */
    private final Map<Object, String> creditsImages = new IdentityHashMap<>();
    private final Map<String, Object> creditsByName = new HashMap<>();

    /** credits.rpy `image mcredits_*`: ypos offset from credits_ypos (250), xoffset, "black" hold, wipe time, line. */
    private record Lyric(int dy, int dx, double start, double wipe, String text) {}
    private static final Map<String, Lyric> LYRICS = Map.ofEntries(
            Map.entry("mcredits_1a", new Lyric(0, -205, 10.33, 13, "Every day,")),
            Map.entry("mcredits_1b", new Lyric(0, -35, 11.75, 12, "I imagine a future where")),
            Map.entry("mcredits_1c", new Lyric(0, 170, 13.76, 15, "I can be with you")),
            Map.entry("mcredits_2a", new Lyric(50, -226, 19.45, 13, "In my hand")),
            Map.entry("mcredits_2b", new Lyric(50, -10, 20.9, 9, " is a pen that will write a poem")),
            Map.entry("mcredits_2c", new Lyric(50, 225, 23.27, 15, "of me and you")),
            Map.entry("mcredits_3", new Lyric(100, 0, 28.35, 16, "The ink flows down into a dark puddle")),
            Map.entry("mcredits_4", new Lyric(150, -5, 32.9, 9, " Just move your hand -- write the way into his heart!")),
            Map.entry("mcredits_5", new Lyric(200, 0, 37.5, 16, "But in this world of infinite choices")),
            Map.entry("mcredits_6a", new Lyric(250, -145, 42.0, 10, " What will it take")),
            Map.entry("mcredits_6b", new Lyric(250, 85, 43.47, 10, " just to find that special day?")));

    /** The lines sharing one screen row, left to right, as [xoffset, text] pairs. */
    private static List<Object> lyricRow(int dy) {
        return LYRICS.values().stream().filter(l -> l.dy() == dy)
                .sorted(Comparator.comparingInt(Lyric::dx))
                .<Object>map(l -> List.<Object>of((long) l.dx(), l.text())).toList();
    }

    private Object creditsImage(String name) {
        Lyric lyric = LYRICS.get(name);
        if (lyric != null || name.equals("mcredits_7")) {
            Object value = creditsByName.get(name);
            if (value == null) {
                value = lyric == null ? new ImageValue.Solid(0xFF000000)
                        : new ImageValue.Text(lyric.text(), "monika_credits_text", new LinkedHashMap<>());
                creditsByName.put(name, value);
                creditsImages.put(value, name);
            }
            return value;
        }
        java.util.regex.Matcher cg = CREDITS_CG.matcher(name);
        String path;
        if (cg.matches()) path = firstExistingPath("images/cg/credits/" + cg.group(1)
                + ("_locked".equals(cg.group(2)) ? "b" : "") + ".png");
        else if (name.equals("credits_logo")) path = firstExistingPath("gui/logo.png");
        else if (name.equals("credits_ts")) {
            path = firstExistingPath("images/bg/splash-white.png");
            if (path == null) path = firstExistingPath("images/menu/credits_temp1.png");
        } else return null;
        if (path == null) return null;
        Object cached = creditsByName.get(name);
        if (cached != null) return cached;
        Object value;
        if (cg.matches() && !"_clearall".equals(cg.group(2))) {
            // image credits_cgN: "N.png"; size (640, 360); 8.6; "images/menu/notfound.png"
            String gone = firstExistingPath("images/menu/notfound.png");
            value = new ImageValue.Cues(List.of(new ImageValue.Cue(path, 8.6, 0.0),
                    new ImageValue.Cue(gone != null ? gone : new ImageValue.Solid(0x00000000), 0.0, 0.0)),
                    false, new LinkedHashMap<>());
        } else value = new ImageValue.File(path);
        creditsByName.put(name, value);
        creditsImages.put(value, name);
        return value;
    }

    private Transform creditsTransform(Object raw) {
        String name = raw == null ? null : creditsImages.get(raw);
        if (name == null) return null;
        if (name.startsWith("credits_cg")) return new Transform().with("xsize", 640L).with("ysize", 360L);
        Lyric lyric = LYRICS.get(name);
        if (lyric != null) return new Transform().with("xpos", 640L).with("xanchor", 0.5).with("yanchor", 1.0)
                .with("ypos", 250L + lyric.dy()).with("xoffset", (long) lyric.dx())
                .with("wipe_start", lyric.start()).with("wipe_duration", lyric.wipe())
                .with("lyric_row", lyricRow(lyric.dy()));
        if (name.equals("mcredits_7"))     // "black"; alpha 0.0; 48.62; linear 1.5 alpha 1.0
            return atl("alpha 0.0\n48.62\nlinear 1.5 alpha 1.0\n").merged(
                    new Transform().with("xsize", 1280L).with("ysize", 720L).with("xpos", 0L).with("ypos", 0L)
                            .with("xanchor", 0.0).with("yanchor", 0.0));
        String atl = (name.equals("credits_logo")
                ? "truecenter_props\nzoom 0.6 alpha 0\n" : "xalign 0.5 yalign 0.6\nzoom 0.65 alpha 0\n")
                .replace("truecenter_props", "xalign 0.5 yalign 0.5")
                + "linear 2.0 alpha 1\n4.5\nlinear 2.0 alpha 0\n";
        return atl(atl);
    }

    private Transform atl(String source) {
        List<String> warnings = new ArrayList<>();
        return Transform.animated(dev.dokicraft.renpy.AtlProgram.compile(
                dev.dokicraft.renpy.AtlParser.parse(dev.dokicraft.renpy.LineReader.read(source, "credits"), "credits", warnings),
                variables::eval));
    }

    /** credits.rpy scroll transforms, built in so a partial script import cannot leave the text standing still. */
    private Transform creditsScrollTransform(String name) {
        String text = "xanchor 0.5 yanchor 0.5\nyoffset 920\nlinear 15 yoffset -200\n";
        String cg = "yoffset 740\nlinear 15 yoffset -380\n";
        String source = switch (name) {
            case "credits_scroll" -> cg;
            case "credits_scroll_right" -> "xalign 0.9\n" + cg;
            case "credits_scroll_left" -> "xalign 0.1\n" + cg;
            case "credits_text_scroll" -> text;
            case "credits_text_scroll_right" -> "xpos 960\n" + text;
            case "credits_text_scroll_left" -> "xpos 320\n" + text;
            case "credits_sticker_scroll" -> "yoffset 940\n7.8\nlinear 15 yoffset -180\n";
            default -> null;
        };
        return source == null ? null : atl(source);
    }

    /** `"Masha Gutin\\nKagefumi"` arrives as source text from a compiled imspec. */
    private static String unescapeLiteral(String text) {
        if (text.indexOf('\\') < 0) return text;
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\\' || i + 1 == text.length()) { out.append(c); continue; }
            char next = text.charAt(++i);
            out.append(next == 'n' ? '\n' : next);
        }
        return out.toString();
    }

    /** credits.rpy `style credits_header / credits_text / monika_credits_text` (style blocks are not imported). */
    private Map<String, Object> styled(String style, Map<String, Object> own) {
        String font; long size; String color;
        switch (style) {
            case "credits_header" -> { font = "gui/font/RifficFree-Bold.ttf"; size = 36; color = "#ffaae6"; }
            case "credits_text" -> { font = "gui/font/Halogen.ttf"; size = 36; color = "#ffffff"; }
            case "monika_credits_text" -> { font = "gui/font/m1.ttf"; size = 40; color = "#ffffff"; }
            default -> { return own; }
        }
        Map<String, Object> merged = new LinkedHashMap<>(own);
        String found = firstExistingPath(font);
        if (found == null) found = firstExistingPath(font.toLowerCase(Locale.ROOT));
        if (found == null) found = firstExistingPath("gui/font/aller_rg.ttf");
        if (found != null) merged.putIfAbsent("font", found);
        merged.putIfAbsent("size", size);
        merged.putIfAbsent("color", color);
        return merged;
    }

    private static float numberProperty(Object value, float fallback) {
        return value instanceof Number n ? n.floatValue() : fallback;
    }

    private static int colorProperty(Object value, int fallback) {
        if (value instanceof String s) {
            try { return Py.parseColor(s); }
            catch (RuntimeException ignored) { return fallback; }
        }
        return fallback;
    }

    private ColorMatrixBaker matrixBaker;

    /** Supplies the in-memory resource layer that holds baked colour-matrix images. */
    public void setDerivedResources(dev.dokicraft.resources.MemoryProvider derived) {
        this.matrixBaker = derived == null ? null : new ColorMatrixBaker(res, derived);
    }

    private String resolvePath(String path) {
        if (ColorMatrix.isDerivedPath(path)) {
            String baked = matrixBaker == null ? null : matrixBaker.bake(path);
            if (baked != null) return baked;
            warn("Colour-matrix image could not be baked; drawing nothing for this layer");
            return "derived/missing.png";
        }
        String alias = resolveTextureAlias(path);
        if (alias.matches("(images/)?cg/s_kill(_bg)?2?_zoom\\.png")) alias = alias.replace("_zoom.png", ".png");
        String existing = firstExistingPath(alias);
        if (existing != null) return existing;
        // A composite layer may name a registered displayable ("yuri stab_6_eyes") rather than a file.
        String byName = resolveRegisteredImageName(path);
        if (byName != null) return byName;
        warn("Image file not found: " + path);
        return ResourcePaths.normalize(alias);
    }

    private String resolveRegisteredImageName(String path) {
        if (path == null || path.isBlank()) return null;
        String name = unquoteDisplayable(path.trim()).toLowerCase(Locale.ROOT).replace('/', ' ').trim();
        String spaced = name.replaceAll("\\s+", " ");
        for (String candidate : new String[]{spaced, spaced.replace('-', '_'), spaced.replace('_', ' ')}) {
            Object registered = images.get(candidate);
            if (registered instanceof ImageValue.File file && !file.path().equalsIgnoreCase(path)) {
                String existing = firstExistingPath(resolveTextureAlias(file.path()));
                if (existing != null) return existing;
            } else if (registered instanceof String text && !text.equalsIgnoreCase(path)) {
                String existing = firstExistingPath(resolveTextureAlias(text));
                if (existing != null) return existing;
            } else if (registered instanceof ImageValue.Composite || registered instanceof ImageValue.ColorMatrixImage) {
                String baked = matrixBaker == null ? null : matrixBaker.bake(ColorMatrix.registerDerived(registered));
                if (baked != null) return baked;
            }
        }
        return null;
    }

    /** Canonicalizes a few DDLC displayable names that do not match physical RPA paths. */
    private static String resolveTextureAlias(String path) {
        if (path == null) return "";
        String normalized = ResourcePaths.normalize(path);
        String withoutImages = normalized.startsWith("images/") ? normalized.substring("images/".length()) : normalized;
        String alias = switch (withoutImages.toLowerCase(Locale.ROOT)) {
            case "cg/y_cg2_bg.png" -> "cg/y_cg2_bg1.png";
            case "blood_eye", "blood_eye.png" -> "bg/eyes.png";
            case "blood_eye2", "blood_eye2.png" -> "yuri/eyesfull.png";
            case "mask_test", "mask_test.png", "room_mask", "room_mask.png" -> "cg/monika/mask.png";
            case "mask_test2", "mask_test2.png", "room_mask2", "room_mask2.png" -> "cg/monika/mask_2.png";
            case "mask_test3", "mask_test3.png", "room_mask3", "room_mask3.png" -> "cg/monika/mask_3.png";
            case "mask_test4", "mask_test4.png", "room_maskb", "room_maskb.png" -> "cg/monika/maskb.png";
            case "monika_body_glitch1", "monika_body_glitch1.png" -> "cg/monika/monika_glitch1.png";
            case "monika_body_glitch2", "monika_body_glitch2.png" -> "cg/monika/monika_glitch2.png";
            case "monika_bg", "monika_bg.png", "space_bg", "space_bg.png", "m_cg_bg", "m_cg1_bg" -> "cg/monika/monika_bg.png";
            case "monika_bg_glitch", "monika_bg_glitch.png", "m_cg_bg_glitch" -> "cg/monika/monika_bg_glitch.png";
            case "monika_bg_highlight", "monika_bg_highlight.png", "m_cg_bg_highlight", "m_cg1_bg_highlight" -> "cg/monika/monika_bg_highlight.png";
            case "monika_room", "monika_room.png", "m_cg_room", "m_cg1_room" -> "cg/monika/monika_room.png";
            case "monika_room_highlight", "monika_room_highlight.png", "m_cg_room_highlight", "m_cg1_room_highlight" -> "cg/monika/monika_room_highlight.png";
            case "monika_room_base", "monika_room_base.png", "m_cg_room_base", "m_cg1_room_base" -> "cg/monika/room.png";
            case "monika_child", "monika_child.png", "m_cg_child" -> "cg/monika/child.png";
            case "monika_child2", "monika_child2.png", "m_cg_child2" -> "cg/monika/child_2.png";
            case "m_rectstatic", "m_rectstatic.png" -> "bg/noise1.jpg";
            case "m_rectstatic2", "m_rectstatic2.png" -> "bg/noise2.jpg";
            case "m_rectstatic3", "m_rectstatic3.png" -> "bg/noise3.jpg";
            case "glitch_color", "glitch_color.png" -> "bg/glitch-red.png";
            case "glitch_color2", "glitch_color2.png" -> "bg/glitch-blue.png";
            case "yuripupils", "yuripupils.png", "yuri/yuripupils", "yuri/yuripupils.png" -> "yuri/eyes2.png";
            case "yuri_eyes", "yuri_eyes.png" -> "yuri/eyesfull.png";
            case "y_glitch_head", "y_glitch_head.png" -> "yuri/glitch2.png";
            default -> null;
        };
        if (alias != null) return alias;
        return path;
    }

    private Transform buildTransform(List<String> at) {
        Transform acc = new Transform();
        if (at == null) return acc;
        for (String n : at) {
            Transform t = n.indexOf('(') > 0 ? instantiateParameterized(n) : creditsScrollTransform(n);
            if (t == null && n.indexOf('(') < 0) t = transforms.get(n);
            if (t == null && n.indexOf('(') < 0 && parameterized.containsKey(n)) t = instantiateParameterized(n);
            // Screen/choice transforms that belong to unimplemented screen language
            // constructs resolve as identity. Core position and ATL names are registered
            // and evaluated; do not misreport these optional identities as image failures.
            if (t == null) continue;
            acc = acc.merged(t);
        }
        return acc;
    }

    /**
     * The DDLC t21/t22 and t31/t32/t33 presets are layout positions, not merely
     * animation hints. Store the resolved X centre on the sprite as well as in
     * its transform so a later pose-only Show cannot silently fall back to 640.
     */
    private static Float explicitCenterX(Transform transform, List<String> atNames,
                                         Sprite old, boolean hasAt) {
        if (!hasAt && old != null && old.centerX != null) return old.centerX;
        // Compiled ATL may carry a generic/default xcenter in its ImSpec transform.
        // The named DDLC layout preset is authoritative for its character slot.
        if (atNames != null) {
            for (String name : atNames) {
                Float center = positionPresetCenterX(name);
                if (center != null) return center;
            }
        }
        Object configured = transform == null ? null : transform.props.get("xcenter");
        if (configured instanceof Number number) return number.floatValue();
        return null;
    }

    private static String canonicalSceneSlot(String requestedTag, List<String> imageName) {
        String tag = requestedTag == null ? "" : requestedTag.trim().toLowerCase(Locale.ROOT);
        String display = imageName == null ? "" : String.join("_", imageName).trim().toLowerCase(Locale.ROOT);
        return requestedTag;
    }

    private static Float positionPresetCenterX(String name) {
        if (name == null) return null;
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?:t|i|f|s|h|hf|d|l)([1-4])([1-4])", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(name);
        if (!matcher.matches()) return null;
        int group = Integer.parseInt(matcher.group(1)) - 1;
        int index = Integer.parseInt(matcher.group(2)) - 1;
        long[][] positions = {{640}, {400, 880}, {240, 640, 1040}, {200, 493, 786, 1080}};
        return group < positions.length && index < positions[group].length
                ? (float) positions[group][index] : null;
    }

    // ------------------------------------------------------------ сохранения сцены
    public List<Object> snapshot() {
        List<Object> out = new ArrayList<>();
        List<Sprite> list = new ArrayList<>(scene.sprites());
        list.sort(SceneState.DRAW_ORDER);
        for (Sprite s : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tag", s.tag); m.put("name", new ArrayList<Object>(s.name)); m.put("at", new ArrayList<Object>(s.atNames));
            m.put("z", (long) s.zorder); m.put("bg", s.background);
            if (s.front) m.put("front", Boolean.TRUE);
            if (s.source.solid()) m.put("solid", (long) s.source.argb());
            out.add(m);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public void restore(List<Object> snap) {
        scene.clearAll();
        for (Object o : snap) {
            Map<String, Object> m = (Map<String, Object>) o;
            String tag = (String) m.get("tag");
            List<String> name = new ArrayList<>(); for (Object x : (List<Object>) m.get("name")) name.add((String) x);
            List<String> at = new ArrayList<>(); for (Object x : (List<Object>) m.get("at")) at.add((String) x);
            boolean bg = Boolean.TRUE.equals(m.get("bg"));
            ImageSource src;
            if (m.containsKey("solid")) src = ImageSource.solid(((Long) m.get("solid")).intValue());
            else { Resolved r = name.isEmpty() ? null : resolve(name, null); if (r == null) { warn("Cannot restore image " + name); continue; } src = toSource(r.raw); }
            Sprite sp = new Sprite(tag, name, src, bg, buildTransform(at));
            sp.atNames.addAll(at); sp.zorder = ((Long) m.get("z")).intValue();
            sp.front = Boolean.TRUE.equals(m.get("front"));
            scene.show(sp);
        }
        scene.commit();
    }
}
