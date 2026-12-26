package dev.dokicraft.test;

import dev.dokicraft.renderer.DDLCCharacterRenderer;
import dev.dokicraft.renderer.DDLCMenu;
import dev.dokicraft.renderer.MenuTheme;
import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.Stage;
import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.SceneState;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;
import dev.dokicraft.renpy.TransitionSpec;

import java.util.ArrayList;
import java.util.List;

/** Fast Step12_75 regression checks for true sprite exits and the 2s DDLC menu intro. */
public final class Step1275AlphaMenuSelfTest {
    private static int passed;
    private static int failed;

    private static void check(boolean value, String label) {
        if (value) passed++;
        else {
            failed++;
            System.err.println("FAIL: " + label);
        }
    }

    private record ImageDraw(String key, float x, float y, float width, float height, float alpha, float rotation) {}

    private static final class Capture implements RenderBackend {
        final List<ImageDraw> images = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        @Override public int width() { return 1280; }
        @Override public int height() { return 720; }
        @Override public void fill(int x1, int y1, int x2, int y2, int argb) { }
        @Override public boolean image(String key, float x, float y, float width, float height, float alpha) {
            images.add(new ImageDraw(key, x, y, width, height, alpha, 0f));
            return true;
        }
        @Override public boolean imageTransformed(String key, float x, float y, float width, float height,
                                                  float alpha, float rotationDegrees, int xTiles, int yTiles,
                                                  float additive) {
            images.add(new ImageDraw(key, x, y, width, height, alpha, rotationDegrees));
            return true;
        }
        @Override public int[] imageSize(String key) { return new int[]{128, 128}; }
        @Override public void text(String text, float x, float y, float sizePx, int argb,
                                   boolean bold, boolean italic, boolean shadow) { texts.add(text); }
        @Override public float textWidth(String text, float sizePx, boolean bold, boolean italic) {
            return text == null ? 0f : text.length() * sizePx * 0.5f;
        }
    }

    private static Sprite sayori() {
        return new Sprite("sayori", List.of("sayori", "happy"),
                ImageSource.file("images/sayori/a.png"), false, new Transform());
    }

    private static void testBareHideFadeLifecycle() {
        SceneState scene = new SceneState();
        scene.show(sayori());
        scene.commit();
        scene.hide("sayori");
        check(scene.find("sayori") == null && scene.sprites().isEmpty(),
                "hide removes the sprite from the live scene immediately");
        check(scene.exitingSprites().size() == 1,
                "hide retains the removed character in the independent exitingSprites layer");
        check(Math.abs(scene.exitingSprites().get(0).alpha(scene.clock) - 1f) < 0.001f,
                "bare hide starts fully opaque");

        // A new dialogue interaction commits pending scene changes; the exit animation
        // is independently owned and must survive that commit.
        scene.commit();
        check(scene.exitingSprites().size() == 1, "bare hide fade survives interaction commit");
        scene.tick(0.175);
        check(Math.abs(scene.exitingSprites().get(0).alpha(scene.clock) - 0.5f) < 0.01f,
                "default hide fade reaches half opacity at 175ms");

        Capture capture = new Capture();
        new DDLCCharacterRenderer().renderBeforeUi(capture, Stage.fit(1280, 720, 1280, 720), scene, null, 0.016);
        check(capture.images.size() == 1 && Math.abs(capture.images.get(0).alpha() - 0.5f) < 0.01f,
                "renderer passes exiting sprite alpha to the transformed texture blit");

        scene.tick(0.18);
        check(scene.exitingSprites().isEmpty(), "exiting sprite is removed after alpha reaches zero");
    }

    private static void testAuthoredExitTransitions() {
        for (String kind : List.of("lhide", "rhide", "dissolve")) {
            SceneState scene = new SceneState();
            scene.show(sayori());
            scene.commit();
            scene.hide("sayori");
            TransitionSpec transition = kind.equals("dissolve")
                    ? TransitionSpec.dissolve(0.4) : TransitionSpec.slide(kind, 0.4);
            scene.transition(transition);
            check(scene.exitingSprites().isEmpty() && scene.ghosts().size() == 1,
                    kind + " transfers hide lifecycle ownership to the authored transition");
            scene.tick(0.2);
            Sprite exiting = scene.ghosts().get(0);
            check(Math.abs(exiting.alpha(scene.clock) - 0.5f) < 0.01f,
                    kind + " renders the removed sprite at half opacity");
            if (kind.equals("lhide")) check(exiting.dx(scene.clock) < 0f, "lhide exits left while fading");
            if (kind.equals("rhide")) check(exiting.dx(scene.clock) > 0f, "rhide exits right while fading");
            scene.tick(0.21);
            check(scene.ghosts().isEmpty(), kind + " releases the transition sprite after completion");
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

    private static void testMenuChoreographyAndAssetBarrier() {
        MenuTheme theme = new MenuTheme(0xFFFFFFFF, null,
                List.of(new MenuTheme.Layer("gui/menu_nav.png", "left", "top", 20f, 0f, 180f, 720f)),
                new MenuTheme.Buttons("text", 70f, 330f, 54f, 38f, 0xFFFFFFFF, 0xFFFFF0A0, 0xFFBB5599),
                "gui/logo.png", "gui/font/aller_rg.ttf", null, null, null,
                "gui/menu_particle.png",
                // Deliberately shuffled: DDLCMenu must impose Yuri -> Natsuki -> Sayori -> Monika.
                List.of(
                        new MenuTheme.CharacterArt("gui/menu_art_m.png", 1080f, 720f, 600f, 0f, 0.6f, 0f, 2f),
                        new MenuTheme.CharacterArt("gui/menu_art_s.png", 760f, 720f, 600f, 0f, 0.6f, 0f, 2f),
                        new MenuTheme.CharacterArt("gui/menu_art_y.png", 220f, 720f, 600f, 0f, 0.6f, 0f, 2f),
                        new MenuTheme.CharacterArt("gui/menu_art_n.png", 490f, 720f, 600f, 0f, 0.6f, 0f, 2f)),
                MenuTheme.Animation.defaults());

        DDLCMenu menu = new DDLCMenu(listener(), new DDLCMenu.SlotProvider() {
            @Override public int slotCount() { return 9; }
            @Override public DDLCMenu.SlotInfo info(int slot) { return new DDLCMenu.SlotInfo(true, "", ""); }
        }, new VnSettings());
        menu.setTheme(theme);
        menu.show(DDLCMenu.Screen.MAIN);
        menu.update(0.5);
        check(!menu.presentationAssetsWarmed() && Math.abs(menu.presentationClock()) < 0.0001,
                "intro clock remains at zero until GPU texture/font warmup");

        Stage stage = Stage.fit(1280, 720, 1280, 720);
        Capture capture = new Capture();
        menu.render(capture, stage);
        check(capture.images.stream().noneMatch(draw -> draw.key().startsWith("gui/menu_art_")),
                "the character cascade stays hidden during the opening nav-only phase");
        check(menu.presentationAssetsWarmed(), "first render resolves all menu assets before starting intro");
        check(Math.abs(menu.presentationClock()) < 0.0001,
                "asset warmup frame itself does not consume intro time");
        check(Math.abs(menu.navigationSlideOffsetForTest() + 500f) < 0.01f,
                "nav arc and buttons begin together 500px off the left edge");

        menu.update(0.325);
        float middleOffset = menu.navigationSlideOffsetForTest();
        check(middleOffset > -500f && middleOffset < 0f,
                "nav panel is smoothly moving during the first 650ms phase");
        menu.update(0.325);
        check(Math.abs(menu.navigationSlideOffsetForTest()) < 0.01f,
                "nav panel reaches its resting position at 650ms");

        // Reach the end of the cascade (last character starts at .78 and lasts .57s).
        menu.update(0.70);
        capture.images.clear();
        menu.render(capture, stage);
        List<String> characters = capture.images.stream().map(ImageDraw::key)
                .filter(key -> key.startsWith("gui/menu_art_") && !key.contains("ghost"))
                .toList();
        check(characters.equals(List.of("gui/menu_art_y.png", "gui/menu_art_n.png",
                        "gui/menu_art_s.png", "gui/menu_art_m.png")),
                "characters appear in the required Yuri, Natsuki, Sayori, Monika order");
        check(characters.size() == 4, "all four character portraits have completed the overlapping cascade by 1.35s");

        // At exactly the logo landing time the logo is at its final 115,20 / 265x265 position.
        menu.update(0.61);
        capture.images.clear();
        menu.render(capture, stage);
        ImageDraw logo = capture.images.stream().filter(draw -> draw.key().equals("gui/logo.png"))
                .findFirst().orElse(null);
        check(logo != null && Math.abs(logo.x() - 115f) < 0.01f && Math.abs(logo.y() - 20f) < 0.01f
                        && Math.abs(logo.width() - 265f) < 0.01f && Math.abs(logo.height() - 265f) < 0.01f,
                "Bounce Out logo settles at its target position and size at 1.95s");
        long particles = capture.images.stream().filter(draw -> draw.key().equals("gui/menu_particle.png")).count();
        check(particles == 40, "logo impact spawns forty separately positioned particles");
        check(capture.images.stream().filter(draw -> draw.key().equals("gui/menu_particle.png"))
                        .map(ImageDraw::rotation).distinct().count() > 5,
                "particle burst uses varied rotation angles");

        menu.update(0.625);
        capture.images.clear();
        menu.render(capture, stage);
        List<ImageDraw> fadingParticles = capture.images.stream()
                .filter(draw -> draw.key().equals("gui/menu_particle.png")).toList();
        check(fadingParticles.size() == 40 && fadingParticles.stream().allMatch(draw -> draw.alpha() > 0f && draw.alpha() < 1f),
                "all particles smoothly fade during the burst lifetime");
    }

    public static void main(String[] args) {
        int before = passed;
        testBareHideFadeLifecycle();
        testAuthoredExitTransitions();
        System.out.println("Alpha transitions: " + (passed - before) + " passed");
        before = passed;
        testMenuChoreographyAndAssetBarrier();
        System.out.println("DDLCMenu: " + (passed - before) + " passed");
        System.out.println("Step1275 Alpha transitions + DDLCMenu: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }
}
