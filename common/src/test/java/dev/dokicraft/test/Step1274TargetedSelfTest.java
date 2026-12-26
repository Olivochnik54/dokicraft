package dev.dokicraft.test;

import dev.dokicraft.renderer.DDLCMenu;
import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.Stage;
import dev.dokicraft.renderer.TtfGlyphAtlas;
import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.SceneState;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;
import dev.dokicraft.renpy.TransitionSpec;
import dev.dokicraft.renpy.AtlProgram;
import dev.dokicraft.renpy.AtlStmt;
import dev.dokicraft.renpy.Expr;
import java.util.Map;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

/** Fast, focused regression suite for Step12_74 (does not run EngineSelfTest). */
public final class Step1274TargetedSelfTest {
    private static int passed;
    private static int failed;

    private static void check(boolean condition, String label) {
        if (condition) passed++;
        else {
            failed++;
            System.err.println("FAIL: " + label);
        }
    }

    private static final class Capture implements RenderBackend {
        final List<String> texts = new ArrayList<>();
        final List<String> images = new ArrayList<>();
        final List<String> fills = new ArrayList<>();
        @Override public int width() { return 1280; }
        @Override public int height() { return 720; }
        @Override public void fill(int x1, int y1, int x2, int y2, int argb) {
            fills.add(x1 + "," + y1 + ":" + x2 + "," + y2);
        }
        @Override public boolean image(String key, float x, float y, float w, float h, float alpha) {
            images.add(key + "@" + x + "," + y + ":" + w + "x" + h);
            return true;
        }
        @Override public int[] imageSize(String key) { return new int[]{1280, 720}; }
        @Override public void text(String s, float x, float y, float sizePx, int argb,
                                   boolean bold, boolean italic, boolean shadow) {
            texts.add(s);
        }
        @Override public float textWidth(String s, float sizePx, boolean bold, boolean italic) {
            return s == null ? 0f : s.length() * sizePx * 0.5f;
        }
    }

    private static DDLCMenu.Listener listener() {
        return new DDLCMenu.Listener() {
            @Override public void newGame() { }
            @Override public void load(int slot) { }
            @Override public void save(int slot) { }
            @Override public void resume() { }
            @Override public void toMain() { }
            @Override public void quit() { }
            @Override public void settingsChanged() { }
        };
    }

    private static DDLCMenu menu() {
        DDLCMenu.SlotProvider slots = new DDLCMenu.SlotProvider() {
            @Override public int slotCount() { return 9; }
            @Override public DDLCMenu.SlotInfo info(int slot) {
                return new DDLCMenu.SlotInfo(true, "", "");
            }
        };
        return new DDLCMenu(listener(), slots, new VnSettings());
    }

    private static void testAtlasRegions() {
        Font face = new Font("Dialog", Font.PLAIN, 32);
        try (TtfGlyphAtlas atlas = new TtfGlyphAtlas(face, false, false,
                0xFFFFFFFF, 0xFF1A1A1A, 8f)) {
            String sample = "Sayori Natsuki Yuri Monika Load Game Slot 1 Empty";
            List<TtfGlyphAtlas.Placement> placements = atlas.layout(sample);
            int drawable = 0;
            for (TtfGlyphAtlas.Placement placement : placements) {
                TtfGlyphAtlas.Glyph glyph = placement.glyph();
                if (glyph.page() < 0 || glyph.width() <= 0 || glyph.height() <= 0) continue;
                TtfGlyphAtlas.Region region = atlas.region(glyph);
                float scale = (24f * 2f) / TtfGlyphAtlas.BASE_SIZE;
                float drawWidth = region.drawWidth(scale);
                float uvWidthPixels = region.uWidthPixels();
                check(Math.abs(uvWidthPixels - glyph.width()) < 0.001f,
                        "normalized U extent maps back to the full packed glyph width");
                check(Math.abs(drawWidth - uvWidthPixels * scale) < 0.001f,
                        "scaled drawWidth equals source uWidth multiplied by text scale");
                check(region.x() == glyph.x() && region.y() == glyph.y()
                                && region.width() == glyph.width() && region.height() == glyph.height(),
                        "pixel-coordinate blit region matches the baked glyph rectangle");
                check(region.x() >= 0 && region.y() >= 0
                                && region.x() + region.width() <= TtfGlyphAtlas.PAGE_SIZE
                                && region.y() + region.height() <= TtfGlyphAtlas.PAGE_SIZE,
                        "prewarmed glyph source rectangle stays inside its atlas page");
                drawable++;
            }
            check(drawable >= 25, "selection, dialogue and load-slot alphabet is prewarmed");
        }
    }

    private static void testGameMenuPages() {
        Stage stage = Stage.fit(1280, 720, 1280, 720);
        DDLCMenu menu = menu();
        menu.setGameMenuContext(true);
        menu.show(DDLCMenu.Screen.LOAD);
        Capture load = new Capture();
        menu.render(load, stage);
        check(load.images.stream().anyMatch(x -> x.startsWith("gui/overlay/game_menu.png@")),
                "in-game Load Game uses the full-screen game_menu overlay");
        check(load.texts.containsAll(List.of("Load Game", "History", "Save Game", "Load Game",
                        "Main Menu", "Settings", "Minecraft", "Quit", "Return", "Slot 1", "— empty —")),
                "in-game Load Game renders title, eight-item navigation and save slots");
        check(menu.buttonLabels().containsAll(List.of("History", "Save Game", "Load Game", "Main Menu",
                        "Settings", "Minecraft", "Quit", "Return", "#1")),
                "in-game Load Game hitboxes include navigation and slot grid");

        menu.show(DDLCMenu.Screen.SAVE);
        Capture save = new Capture();
        menu.render(save, stage);
        check(save.images.stream().anyMatch(x -> x.startsWith("gui/overlay/game_menu.png@")),
                "in-game Save Game uses the full-screen game_menu overlay");
        check(save.texts.contains("Save Game") && save.texts.contains("Slot 1"),
                "in-game Save Game title and slot cards are visible");

        DDLCMenu titleLoadMenu = menu();
        titleLoadMenu.setGameMenuContext(false);
        titleLoadMenu.show(DDLCMenu.Screen.LOAD);
        Capture titleLoad = new Capture();
        titleLoadMenu.render(titleLoad, stage);
        check(titleLoad.images.stream().anyMatch(x -> x.startsWith("gui/overlay/game_menu.png@")),
                "title-screen Load Game also uses the full-screen game_menu scaffold");
        check(titleLoad.texts.containsAll(List.of("Load Game", "New Game", "Settings", "Minecraft", "Quit", "Return")),
                "title-screen Load Game uses the correct six-action navigation");
    }

    private static void testAlphaExitTransitions() {
        for (String kind : List.of("lhide", "rhide", "moveoutleft", "moveoutright")) {
            SceneState scene = new SceneState();
            Sprite character = new Sprite("sayori", List.of("sayori", "happy"),
                    ImageSource.file("images/sayori/a.png"), false, new Transform());
            scene.show(character);
            scene.commit();
            scene.hide("sayori");
            scene.transition(TransitionSpec.slide(kind, 1.0));
            check(scene.ghosts().size() == 1, kind + " keeps an outgoing character alive during transition");
            scene.tick(0.5);
            Sprite ghost = scene.ghosts().get(0);
            check(Math.abs(ghost.alpha(scene.clock) - 0.5f) < 0.01f,
                    kind + " fades the outgoing character to half alpha");
            check(Math.abs(Math.abs(ghost.dx(scene.clock)) - 0.5f) < 0.01f,
                    kind + " moves the outgoing character while fading");
            scene.tick(0.6);
            check(scene.ghosts().isEmpty(), kind + " removes the character after its fade completes");
        }

        for (String warper : List.of("linear", "easein", "easeout")) {
            AtlProgram alpha = AtlProgram.compile(List.of(new AtlStmt.Interp(warper, new Expr.Lit(1.0),
                            Map.of("alpha", new Expr.Lit(1.0)))),
                    expression -> ((Expr.Lit) expression).value());
            Map<String, Object> midpoint = alpha.evaluate(0.5, Map.of("alpha", 0.0));
            check(midpoint.get("alpha") instanceof Number n && n.doubleValue() > 0.0
                            && n.doubleValue() < 1.0,
                    "ATL alpha interpolation remains continuous for " + warper);
        }
        Transform alphaTransform = new Transform().with("alpha", 0.35);
        Transform.Placement placement = alphaTransform.place(400, 600, 1280, 720, true);
        check(Math.abs(placement.alpha() - 0.35f) < 0.001f,
                "ATL alpha property remains part of the effective sprite placement");

        for (String kind : List.of("hide", "dissolve")) {
            SceneState scene = new SceneState();
            Sprite character = new Sprite("yuri", List.of("yuri", "happy"),
                    ImageSource.file("images/yuri/a.png"), false, new Transform());
            scene.show(character);
            scene.commit();
            scene.hide("yuri");
            scene.transition(TransitionSpec.slide(kind, 1.0));
            scene.tick(0.5);
            check(scene.ghosts().size() == 1
                            && Math.abs(scene.ghosts().get(0).alpha(scene.clock) - 0.5f) < 0.01f,
                    kind + " uses a timed alpha fade rather than an instant removal");
        }
    }

    public static void main(String[] args) {
        int before = passed;
        testAtlasRegions();
        System.out.println("TtfGlyphAtlas: " + (passed - before) + " passed");
        before = passed;
        testGameMenuPages();
        System.out.println("GameMenu: " + (passed - before) + " passed");
        before = passed;
        testAlphaExitTransitions();
        System.out.println("Alpha transitions: " + (passed - before) + " passed");
        System.out.println("Step1274TargetedSelfTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }
}
