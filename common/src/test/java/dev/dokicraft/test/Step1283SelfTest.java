package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renderer.TtfGlyphAtlas;

import java.awt.Font;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/** Step 12.83: fixed glitch glyph pool, first-run onboarding and its persisted launch mode. */
public final class Step1283SelfTest {
    private static int passed, failed;
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }

    public static void main(String[] args) throws Exception {
        // 1. Glitch glyph pool: any amount of Zalgo / missing-font text bakes nothing new.
        // A physical TTF (like RifficFree/Aller in the mod) reports honestly which code points it lacks.
        Path ttf = Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf");
        Font face = Files.isRegularFile(ttf) ? Font.createFont(Font.TRUETYPE_FONT, ttf.toFile()) : new Font(Font.SANS_SERIF, Font.PLAIN, 12);
        TtfGlyphAtlas atlas = new TtfGlyphAtlas(face, false, false, 0xFFFFFFFF);
        int revision = atlas.revision(), glyphs = atlas.glyphCount(), pages = atlas.pageCount();
        check(TtfGlyphAtlas.GLITCH_POOL_SIZE == 64, "glitch pool holds 64 glyphs");
        Random random = new Random(11);
        StringBuilder zalgo = new StringBuilder();
        for (int i = 0; i < 600; i++) {
            zalgo.appendCodePoint('a' + random.nextInt(26));
            for (int k = 0; k < 4; k++) zalgo.appendCodePoint(0x0300 + random.nextInt(0x70));   // combining marks
            zalgo.appendCodePoint(0xE000 + random.nextInt(0x1000));                                // private use
            zalgo.appendCodePoint(0x4E00 + random.nextInt(0x4000));                                // CJK (not in the font)
            zalgo.appendCodePoint(0x30000 + random.nextInt(0x300));                                 // not in the font
        }
        for (int frame = 0; frame < 5; frame++) {
            String line = zalgo.substring(random.nextInt(200), 800 + random.nextInt(200));
            var placed = atlas.layout(line);
            check(!placed.isEmpty() && atlas.measure(line) > 0f, "glitch line lays out and measures (frame " + frame + ")");
        }
        check(atlas.revision() == revision, "atlas texture revision unchanged -> no GPU re-upload (" + revision + " vs " + atlas.revision() + ")");
        check(atlas.glyphCount() == glyphs && atlas.pageCount() == pages, "no new glyphs or pages were baked while rendering glitch text");
        check(atlas.layout("plain ASCII text").size() == "plain ASCII text".length(), "ordinary text still lays out one glyph per character");
        float plain = atlas.measure("Monika");
        check(Math.abs(atlas.measure("Mon\u0301ika") - plain) < 0.01f, "combining marks add no advance");

        // 2. OnboardingStore persistence.
        Path dir = Files.createTempDirectory("doki1283");
        OnboardingStore store = new OnboardingStore(dir);
        check(!store.done() && !store.launchesIntoDdlc(), "first run: not done, default launch mode is Minecraft");
        store.choose(OnboardingStore.DDLC);
        OnboardingStore again = new OnboardingStore(dir);
        check(again.done() && again.launchesIntoDdlc(), "the DDLC launch choice is persisted");
        store.choose(OnboardingStore.MINECRAFT);
        check(new OnboardingStore(dir).done() && !new OnboardingStore(dir).launchesIntoDdlc(), "the Minecraft choice is persisted");

        // 3. OnboardingScreen hit testing.
        OnboardingScreen screen = new OnboardingScreen();
        check(screen.buttonAt(OnboardingScreen.BTN_X + 10, OnboardingScreen.BTN_Y + 10) == 0, "left button = Minecraft");
        check(screen.buttonAt(OnboardingScreen.BTN_X + OnboardingScreen.BTN_W + 70, OnboardingScreen.BTN_Y + 10) == 1, "right button = DDLC menu");
        check(screen.buttonAt(5, 5) == -1, "elsewhere = nothing");
        var info = new OnboardingScreen.Info(false, "", "O");
        check(screen.statusLine(info).contains("not found") && screen.statusHint(info).contains("ddlcPath"),
                "missing DDLC explains how to set the path");
        check(screen.statusLine(new OnboardingScreen.Info(true, "C:/Steam/DDLC", "O")).contains("C:/Steam/DDLC"), "found DDLC shows its path");

        // 4. The release session shows onboarding first and records the choice.
        Path data = Files.createTempDirectory("doki1283s");
        Path pack = Files.createDirectories(data.resolve("pack"));
        AtomicInteger minecraft = new AtomicInteger();
        VnSession.Host host = new VnSession.Host() {
            @Override public void quit() { }
            @Override public void playMinecraft() { minecraft.incrementAndGet(); }
            @Override public String toggleKeyLabel() { return "K"; }
        };
        DokiConfig cfg = new DokiConfig("", "", "start", 1280, 720);
        VnSession first = new VnSession(cfg, data, pack, new NullAudioBackend(), host, m -> {}, true);
        check(first.onboardingPending(), "release session starts on the onboarding screen");
        first.key(VnKey.ADVANCE);
        check(!first.onboardingPending() && minecraft.get() == 1 && !first.launchesIntoDdlc(), "Enter accepts the default: Minecraft");
        VnSession second = new VnSession(cfg, data, pack, new NullAudioBackend(), host, m -> {}, true);
        check(!second.onboardingPending(), "onboarding is shown only once");
        VnSession legacy = new VnSession(cfg, Files.createTempDirectory("doki1283l"), pack, new NullAudioBackend(), host, m -> {});
        check(!legacy.onboardingPending(), "non-release sessions (tests, sample assets) skip onboarding");

        System.out.println("Step1283SelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
