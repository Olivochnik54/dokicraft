package dev.dokicraft.engine;

import dev.dokicraft.renderer.Draw;
import dev.dokicraft.renderer.RenderBackend;
import dev.dokicraft.renderer.Stage;

/** DokiCraft's first-run welcome / tutorial screen (English), drawn with the engine's plain font. */
public final class OnboardingScreen {
    public static final float BTN_X = 190f, BTN_W = 420f, BTN_H = 72f, BTN_Y = 548f, BTN_GAP = 80f;
    private int hover = -1;

    /** Everything the screen reports; filled in by the session. */
    public record Info(boolean ddlcFound, String ddlcPath, String keyLabel) {}

    public String statusLine(Info info) {
        if (info.ddlcFound()) {
            return info.ddlcPath() == null || info.ddlcPath().isBlank()
                    ? "DDLC found automatically." : "DDLC found: " + info.ddlcPath();
        }
        return "DDLC was not found automatically.";
    }

    public String statusHint(Info info) {
        return info.ddlcFound()
                ? "Steam (steamapps/common/Doki Doki Literature Club) and local copies are detected on start."
                : "Install DDLC (free on itch.io or Steam), then set \"ddlcPath\" to its folder in config/dokicraft.json.";
    }

    public void render(RenderBackend b, Stage st, Info info) {
        Draw.rect(b, st, 0, 0, 1280, 720, 0xFF17131D);
        Draw.centered(b, st, "Welcome to DokiCraft", 640, 52, 40, 0xFFFFEAF3, true, true);
        Draw.centered(b, st, "Doki Doki Literature Club, running inside Minecraft.", 640, 108, 20, 0xFFF4DCE7, false, false);

        Draw.box(b, st, 130, 160, 1020, 150, 0xFF241C2B, 0xFF6B4A5E, 2);
        Draw.text(b, st, "1. Your DDLC copy", 160, 174, 22, 0xFFF5B6D1, true, false, false);
        boolean ok = info.ddlcFound();
        Draw.text(b, st, (ok ? "[OK] " : "[!] ") + statusLine(info), 160, 212, 20,
                ok ? 0xFFB8F0C8 : 0xFFFFC38A, false, false, false);
        Draw.text(b, st, statusHint(info), 160, 250, 16, 0xFFCABBC5, false, false, false);

        Draw.box(b, st, 130, 326, 1020, 130, 0xFF241C2B, 0xFF6B4A5E, 2);
        Draw.text(b, st, "2. Switch between the games at any time", 160, 340, 22, 0xFFF5B6D1, true, false, false);
        Draw.text(b, st, "Press  [" + info.keyLabel() + "]  to jump between Minecraft and DDLC; your progress is kept.",
                160, 380, 20, 0xFFFFFFFF, false, false, false);
        Draw.text(b, st, "You can change this key in Minecraft's Options > Controls (DokiCraft).",
                160, 414, 16, 0xFFCABBC5, false, false, false);

        Draw.text(b, st, "3. Where should DokiCraft start by default?", 160, 480, 22, 0xFFF5B6D1, true, false, false);
        for (int i = 0; i < 2; i++) {
            float x = BTN_X + i * (BTN_W + 60f);
            boolean active = hover == i;
            Draw.box(b, st, x, BTN_Y, BTN_W, BTN_H, active ? 0xFFFFD4EC : 0xFFF5B6D1, 0xFFFFE7F1, 3);
            Draw.centered(b, st, i == 0 ? "Start in Minecraft (default)" : "Start in the DDLC menu",
                    x + BTN_W / 2f, BTN_Y + 22, 24, 0xFF39212E, true, false);
        }
        Draw.centered(b, st, "You can change this later by deleting dokicraft/launcher.json.", 640, 650, 15, 0xFFCABBC5, false, false);
    }

    /** 0 = Minecraft, 1 = DDLC menu, -1 = none (virtual coordinates). */
    public int buttonAt(float vx, float vy) {
        if (vy < BTN_Y || vy > BTN_Y + BTN_H) return -1;
        for (int i = 0; i < 2; i++) {
            float x = BTN_X + i * (BTN_W + 60f);
            if (vx >= x && vx <= x + BTN_W) return i;
        }
        return -1;
    }

    public void setHover(int index) { hover = index; }
}
