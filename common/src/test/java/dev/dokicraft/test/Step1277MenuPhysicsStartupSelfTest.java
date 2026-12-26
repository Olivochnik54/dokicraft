package dev.dokicraft.test;

import dev.dokicraft.renderer.DDLCMenu;
import dev.dokicraft.renderer.MenuTheme;
import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.Stage;
import dev.dokicraft.renderer.TtfGlyphAtlas;
import dev.dokicraft.renderer.VnSettings;

import java.awt.Font;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** Targeted Step12_76 tests: shared Settings UI, Minecraft display mode and four-second menu intro. */
public final class Step1277MenuPhysicsStartupSelfTest {
    private static int passed;
    private static int failed;

    private static void check(boolean value, String label) {
        if (value) passed++;
        else {
            failed++;
            System.err.println("FAIL: " + label);
        }
    }

    private record ImageDraw(String key, float x, float y, float width, float height, float alpha) {}

    private static final class Capture implements RenderBackend {
        final List<ImageDraw> images = new ArrayList<>();
        final List<String> outlinedFonts = new ArrayList<>();
        final List<String> plainFonts = new ArrayList<>();
        final List<String> plainText = new ArrayList<>();
        @Override public int width() { return 1280; }
        @Override public int height() { return 720; }
        final List<int[]> fills = new ArrayList<>();
        @Override public void fill(int x1, int y1, int x2, int y2, int argb) { fills.add(new int[]{argb}); }
        @Override public boolean image(String key, float x, float y, float width, float height, float alpha) {
            images.add(new ImageDraw(key, x, y, width, height, alpha));
            return true;
        }
        @Override public boolean imageTransformed(String key, float x, float y, float width, float height,
                                                  float alpha, float rotationDegrees, int xTiles, int yTiles,
                                                  float additive) {
            images.add(new ImageDraw(key, x, y, width, height, alpha));
            return true;
        }
        @Override public int[] imageSize(String key) { return new int[]{128, 128}; }
        @Override public void text(String text, float x, float y, float sizePx, int argb,
                                   boolean bold, boolean italic, boolean shadow) { plainText.add(text); }
        @Override public void textWithFont(String fontKey, String text, float x, float y, float sizePx,
                                           int argb, boolean bold, boolean italic, boolean shadow) {
            plainFonts.add(fontKey);
            plainText.add(text);
        }
        @Override public void textOutlinedWithFont(String fontKey, String text, float x, float y, float sizePx,
                                                   int fillArgb, int outlineArgb, boolean bold, boolean italic,
                                                   float alpha, float outlineWidthPx) {
            outlinedFonts.add(fontKey);
            plainText.add(text);
        }
        @Override public float textWidth(String text, float sizePx, boolean bold, boolean italic) {
            return text == null ? 0f : text.length() * sizePx * 0.5f;
        }
        @Override public float textWidthWithFont(String fontKey, String text, float sizePx,
                                                 boolean bold, boolean italic) {
            return textWidth(text, sizePx, bold, italic);
        }
    }

    private static final class Probe implements DDLCMenu.Listener, DDLCMenu.SlotProvider {
        boolean fullscreen;
        boolean settingsSaved;
        int impactSounds;
        @Override public void newGame() { }
        @Override public void load(int slot) { }
        @Override public void save(int slot) { }
        @Override public void resume() { }
        @Override public void toMain() { }
        @Override public void quit() { }
        @Override public void settingsChanged() { settingsSaved = true; }
        @Override public boolean isFullscreen() { return fullscreen; }
        @Override public void setFullscreen(boolean value) { fullscreen = value; }
        @Override public int slotCount() { return 9; }
        @Override public DDLCMenu.SlotInfo info(int slot) { return new DDLCMenu.SlotInfo(true, "", ""); }
    }

    private static MenuTheme theme() {
        return new MenuTheme(0xFFFFFFFF, null,
                List.of(new MenuTheme.Layer("gui/menu_nav.png", "left", "top", 0, 0, 260, 720)),
                new MenuTheme.Buttons("text", 70, 330, 54, 38, 0xFFFFFFFF, 0xFFFFF0A0, 0xFFBB5599),
                "gui/logo.png", "gui/font/aller_rg.ttf", null, null, null,
                "gui/menu_particle.png",
                List.of(
                        new MenuTheme.CharacterArt("gui/menu_art_m.png", 1080, 720, 600, 0, 1, 0, 2),
                        new MenuTheme.CharacterArt("gui/menu_art_s.png", 760, 720, 600, 0, 1, 0, 2),
                        new MenuTheme.CharacterArt("gui/menu_art_y.png", 220, 720, 600, 0, 1, 0, 2),
                        new MenuTheme.CharacterArt("gui/menu_art_n.png", 490, 720, 600, 0, 1, 0, 2)),
                MenuTheme.Animation.defaults());
    }

    private static DDLCMenu menu(Probe probe, VnSettings settings) {
        return new DDLCMenu(probe, probe, settings);
    }

    private static void testSharedSettingsPage() {
        Probe probe = new Probe();
        VnSettings settings = new VnSettings();
        DDLCMenu menu = menu(probe, settings);
        menu.setTheme(theme());
        Stage stage = Stage.fit(1280, 720, 1280, 720);
        Capture capture = new Capture();

        // Settings from the title menu uses the same full-screen frame but a title nav rail.
        menu.show(DDLCMenu.Screen.SETTINGS);
        check(menu.buttonLabels().subList(0, 6).equals(
                        List.of("New Game", "Load Game", "Settings", "Minecraft", "Quit", "Return")),
                "title-screen Settings contains New Game/Load/Settings/Minecraft/Quit/Return navigation");
        menu.render(capture, stage);
        check(capture.images.stream().anyMatch(i -> i.key().equals("gui/overlay/game_menu.png")
                        || i.key().equals("gui/overlay/main_menu.png")),
                "title-screen Settings draws the shared full-screen game_menu composition");
        check(menu.checkBoxLabels().equals(List.of("Window", "Fullscreen", "Unseen Text", "After Choices")),
                "Settings exposes Display and Skip option checkboxes");
        check(menu.sliderLabels().equals(List.of("Text Speed", "Auto-Forward Time", "Music Volume", "Sound Volume")),
                "Settings exposes the four required sliders in two columns");
        check(capture.images.stream().anyMatch(i -> i.key().equals("gui/button/check_foreground.png"))
                        && capture.images.stream().anyMatch(i -> i.key().equals("gui/button/check_selected_foreground.png")),
                "Display and Skip options use native empty/cross checkbox textures");
        check(capture.outlinedFonts.contains("gui/font/rifficfree-bold.ttf"),
                "Settings title, groups and navigation use Riffic Free Bold");
        check(capture.plainFonts.contains("gui/font/halogen.ttf"),
                "Settings option labels and slider values use Halogen");
        float[] fullscreen = menu.checkBoxCenter("Fullscreen");
        menu.press(stage, fullscreen[0], fullscreen[1]);
        check(probe.fullscreen && probe.settingsSaved,
                "Fullscreen selection toggles the real platform window mode and saves settings");
        float[] window = menu.checkBoxCenter("Window");
        menu.press(stage, window[0], window[1]);
        check(!probe.fullscreen, "Window selection returns Minecraft to windowed mode");
        float[] unseen = menu.checkBoxCenter("Unseen Text");
        menu.press(stage, unseen[0], unseen[1]);
        check(!settings.skipUnseen, "Unseen Text checkbox is bound to the skip preference");

        // Settings entered from the running game keeps the in-game navigation rail.
        menu.setGameMenuContext(true);
        menu.show(DDLCMenu.Screen.SETTINGS);
        check(menu.buttonLabels().subList(0, 8).equals(List.of("History", "Save Game", "Load Game",
                        "Main Menu", "Settings", "Minecraft", "Quit", "Return")),
                "in-game Settings keeps the eight-entry pause navigation rail");
        capture.images.clear(); capture.outlinedFonts.clear(); capture.plainFonts.clear();
        menu.render(capture, stage);
        check(capture.images.stream().anyMatch(i -> i.key().equals("gui/overlay/game_menu.png")
                        || i.key().equals("gui/overlay/main_menu.png")),
                "in-game Settings uses the same full-screen game_menu frame");
    }

    private static double bounceOut(double x) {
        final double n = 7.5625, d = 2.75;
        if (x < 1.0 / d) return n * x * x;
        if (x < 2.0 / d) { x -= 1.5 / d; return n * x * x + 0.75; }
        if (x < 2.5 / d) { x -= 2.25 / d; return n * x * x + 0.9375; }
        x -= 2.625 / d; return n * x * x + 0.984375;
    }

    private static List<String> menuLayerOrder(Capture capture) {
        return capture.images.stream().map(ImageDraw::key)
                .filter(key -> (key.startsWith("gui/menu_art_") && !key.contains("ghost")) || key.equals("gui/logo.png")).toList();
    }

    /** Exact main-menu timeline from dokicraft-screen-audit.txt (splash.rpy menu_* ATL). */
    private static void testFourSecondChoreography() {
        Probe probe = new Probe();
        DDLCMenu menu = menu(probe, new VnSettings());
        menu.setTheme(theme());
        menu.setAudioHooks(null, () -> probe.impactSounds++);
        menu.show(DDLCMenu.Screen.MAIN);
        Stage stage = Stage.fit(1280, 720, 1280, 720);
        Capture capture = new Capture();
        menu.render(capture, stage); // GPU/font warm-up barrier; must not consume intro time.
        check(menu.presentationAssetsWarmed() && Math.abs(menu.presentationClock()) < 0.0001,
                "intro starts at t=0 after asset warm-up");
        check(Math.abs(menu.navigationSlideOffsetForTest() + 500f) < 0.01f, "menu_nav_move starts with xoffset -500");

        menu.update(0.5); // t = 0.5
        capture.images.clear(); menu.render(capture, stage);
        check(menuLayerOrder(capture).equals(List.of("gui/menu_art_y.png", "gui/menu_art_n.png", "gui/logo.png",
                        "gui/menu_art_s.png", "gui/menu_art_m.png")),
                "z-order is Yuri, Natsuki, logo, Sayori, Monika (screen main_menu)");
        boolean allBelow = capture.images.stream().filter(i -> i.key().startsWith("gui/menu_art_")).allMatch(i -> i.y() >= 720f);
        check(allBelow, "all four girls wait entirely below the bottom edge (yoffset = 1200 * z) until 1.0s");
        ImageDraw earlyLogo = capture.images.stream().filter(i -> i.key().equals("gui/logo.png")).findFirst().orElse(null);
        check(earlyLogo != null && earlyLogo.y() + earlyLogo.height() < 0f, "logo waits above the screen (yoffset -300) until 1.925s");

        menu.update(1.0); // 1.5
        check(Math.abs(menu.navigationSlideOffsetForTest() + 500f) < 0.01f, "arc still off-screen at 1.5s");
        menu.update(0.5); // 2.0
        double expectedNav = -500.0 * (1.0 - (1.0 - Math.pow(0.5, 5.0)));
        check(Math.abs(menu.navigationSlideOffsetForTest() - expectedNav) < 0.05f,
                "menu_nav_move: easein_quint at 2.0s, got " + menu.navigationSlideOffsetForTest());
        double expectedLogo = -300.0 * (1.0 - bounceOut((2.0 - 1.925) / 1.5));
        check(Math.abs(menu.logoYForTest() - expectedLogo) < 0.05f, "menu_logo_move: easein_bounce at 2.0s, got " + menu.logoYForTest());
        check(probe.impactSounds == 0, "no impact cue before 2.481s");

        menu.update(0.5); // 2.5: past the first bounce contact (2.481)
        capture.images.clear(); menu.render(capture, stage);
        check(Math.abs(menu.navigationSlideOffsetForTest()) < 0.01f, "arc fully in at 2.5s");
        check(probe.impactSounds == 1, "impact cue fires once at 2.481s");
        long particles = capture.images.stream().filter(i -> i.key().equals("gui/menu_particle.png")).count();
        check(particles == 40, "forty particles from menu_particles at 2.481s");
        check(capture.fills.stream().anyMatch(f -> (f[0] >>> 24) > 0 && (f[0] & 0xFFFFFF) == 0xFFFFFF),
                "white menu_fadeout flash (alpha 0.4 -> 0) is drawn right after 2.481s");

        menu.update(1.0); // 3.5: everything has landed
        capture.images.clear(); menu.render(capture, stage);
        ImageDraw landedLogo = capture.images.stream().filter(i -> i.key().equals("gui/logo.png")).findFirst().orElse(null);
        check(landedLogo != null && Math.abs(landedLogo.x() - (240f - 128f * 0.6f / 2f)) < 0.05f
                        && Math.abs(landedLogo.y() - (120f - 128f * 0.6f / 2f)) < 0.05f
                        && Math.abs(landedLogo.width() - 128f * 0.6f) < 0.05f,
                "logo rests at xcenter 240, ycenter 120, zoom 0.60");
        ImageDraw yuri = capture.images.stream().filter(i -> i.key().equals("gui/menu_art_y.png")).findFirst().orElse(null);
        ImageDraw monika = capture.images.stream().filter(i -> i.key().equals("gui/menu_art_m.png")).findFirst().orElse(null);
        check(yuri != null && Math.abs(yuri.x() + yuri.width() / 2f - 600f) < 0.05f
                        && Math.abs(yuri.y() + yuri.height() / 2f - 335f) < 0.05f && Math.abs(yuri.width() - 128f * 0.60f) < 0.05f,
                "Yuri rests at xcenter 600, ycenter 335, zoom 0.60");
        check(monika != null && Math.abs(monika.x() + monika.width() / 2f - 1000f) < 0.05f
                        && Math.abs(monika.y() + monika.height() / 2f - 640f) < 0.05f && Math.abs(monika.width() - 128f) < 0.05f,
                "Monika rests at xcenter 1000, ycenter 640, zoom 1.00");
        menu.update(0.6); // 4.1 > 2.481 + 1.5
        capture.images.clear(); menu.render(capture, stage);
        check(capture.images.stream().noneMatch(i -> i.key().equals("gui/menu_particle.png")), "particle_fadeout ends the burst after 1.5s");
    }

    /** screens.rpy file_slots / slider geometry from dokicraft-screen-audit.txt. */
    private static void testExactSlotsAndSliders() {
        Probe probe = new Probe();
        DDLCMenu menu = menu(probe, new VnSettings());
        menu.setTheme(theme());
        menu.show(DDLCMenu.Screen.LOAD);
        Stage stage = Stage.fit(1280, 720, 1280, 720);
        Capture capture = new Capture();
        menu.render(capture, stage);
        capture.images.clear(); menu.render(capture, stage);
        List<ImageDraw> slots = capture.images.stream().filter(i -> i.key().equals("gui/button/slot_idle_background.png")
                || i.key().equals("gui/button/slot_hover_background.png")).toList();
        check(slots.size() == 6, "a file page shows 3x2 = 6 slot buttons, got " + slots.size());
        boolean sizes = slots.stream().allMatch(i -> Math.abs(i.width() - 276f) < 0.01f && Math.abs(i.height() - 206f) < 0.01f);
        check(sizes, "every slot button is 276x206 (gui.slot_button)");
        ImageDraw first = slots.get(0), second = slots.get(1), fourth = slots.get(3);
        check(Math.abs(first.x() - 366f) < 0.01f && Math.abs(first.y() - 199f) < 0.01f,
                "grid is centred in the content frame: first slot at (366, 199), got " + first.x() + "," + first.y());
        check(Math.abs(second.x() - first.x() - 286f) < 0.01f && Math.abs(fourth.y() - first.y() - 216f) < 0.01f,
                "grid spacing is 10px both ways");

        DDLCMenu settings = menu(new Probe(), new VnSettings());
        settings.setTheme(theme());
        settings.show(DDLCMenu.Screen.SETTINGS);
        Capture sc = new Capture();
        settings.render(sc, stage);
        sc.images.clear(); settings.render(sc, stage);
        List<ImageDraw> bars = sc.images.stream().filter(i -> i.key().equals("gui/scrollbar/horizontal_poem_bar.png")).toList();
        check(bars.size() == 4 && bars.stream().allMatch(i -> Math.abs(i.width() - 350f) < 0.01f && Math.abs(i.height() - 18f) < 0.01f),
                "four sliders use the 350x18 horizontal_poem_bar.png base bar (style slider)");
    }

    private static void testSupersampledGlyphAtlas() {
        check(TtfGlyphAtlas.rasterSupersampleFactor() == 2,
                "TTF glyphs and outlines use a 2x supersampling buffer");
        try (TtfGlyphAtlas atlas = new TtfGlyphAtlas(new Font("Serif", Font.PLAIN, 30), false, false,
                0xFFFFFFFF, 0xFFBB5599, 3.25f)) {
            check(!atlas.pages().isEmpty(), "2x glyph atlas builds at least one atlas page");
            check(atlas.glyphCount() < 240, "startup glyph preload stays compact instead of baking whole Unicode ranges");
            int beforeLazy = atlas.glyphCount();
            atlas.layout("Привет — DDLC");
            check(atlas.glyphCount() > beforeLazy, "Cyrillic and non-ASCII punctuation are baked lazily on first use");
            int fractionalCoverage = 0;
            for (TtfGlyphAtlas.Page page : atlas.pages()) {
                BufferedImage image = page.image();
                for (int y = 0; y < image.getHeight() && fractionalCoverage < 10; y += 3) {
                    for (int x = 0; x < image.getWidth() && fractionalCoverage < 10; x += 3) {
                        int alpha = (image.getRGB(x, y) >>> 24) & 255;
                        if (alpha > 0 && alpha < 255) fractionalCoverage++;
                    }
                }
            }
            check(fractionalCoverage > 0, "bicubic downsample preserves fractional anti-aliased edge coverage");
            check(Math.abs(atlas.measure("Aller 0123, Test!")
                    - atlas.layout("Aller 0123, Test!").stream().mapToDouble(p -> p.advance()).sum()) < 0.05,
                    "2x rasterization leaves original GlyphVector advance widths unchanged");
        }
    }

    public static void main(String[] args) {
        testSharedSettingsPage();
        testFourSecondChoreography();
        testExactSlotsAndSliders();
        testSupersampledGlyphAtlas();
        System.out.println("Step1277MenuPhysicsStartupSelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
