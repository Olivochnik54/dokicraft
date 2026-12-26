package dev.dokicraft.renderer;

public final class StartupIntroRenderer {
    public static final double TEAM_CARD_END_SECONDS = 2.75;
    public static final double WARNING_CARD_START_SECONDS = 3.10;
    public static final double WARNING_CARD_END_SECONDS = 5.85;
    public static final double MENU_START_SECONDS = 6.10;
    public static final double MENU_DROP_SECONDS = 2.75;
    public static final double DURATION_SECONDS = MENU_START_SECONDS + MENU_DROP_SECONDS;

    private static final String TEAM_SALVATO_SPLASH = "images/bg/splash.png";
    private static final String WARNING_LINE_1 = "This game is not suitable for children";
    private static final String WARNING_LINE_2 = "or those who are easily disturbed.";

    private StartupIntroRenderer() {}

    public static void render(RenderBackend backend, Stage stage, double elapsed, String fontKey) {
        double t = Math.max(0.0, Math.min(DURATION_SECONDS, elapsed));
        backend.fill(0, 0, backend.width(), backend.height(), 0xFFFFFCFE);

        if (t < TEAM_CARD_END_SECONDS) {
            float alpha = cardAlpha(t, 0.20, TEAM_CARD_END_SECONDS - 0.25, 0.25);
            int[] size = backend.imageSize(TEAM_SALVATO_SPLASH);
            if (size != null && size[0] > 0 && size[1] > 0) {
                float w = size[0];
                float h = size[1];
                backend.image(TEAM_SALVATO_SPLASH, stage.x((stage.vw() - w) / 2f),
                        stage.y((stage.vh() - h) / 2f), w * stage.scale(), h * stage.scale(), alpha);
            } else {
                int color = Draw.withAlpha(0xFF554653, alpha);
                if (fontKey != null && !fontKey.isBlank()) {
                    Draw.centeredWithFont(backend, stage, fontKey, "TEAM SALVATO", 640, 330, 48,
                            color, false, false);
                } else {
                    Draw.centered(backend, stage, "TEAM SALVATO", 640, 330, 48, color, false, false);
                }
            }
            return;
        }

        if (t >= WARNING_CARD_START_SECONDS && t < WARNING_CARD_END_SECONDS) {
            double pageTime = t - WARNING_CARD_START_SECONDS;
            double warningDuration = WARNING_CARD_END_SECONDS - WARNING_CARD_START_SECONDS;
            float alpha = cardAlpha(pageTime, 0.20, warningDuration - 0.25, 0.25);
            int color = Draw.withAlpha(0xFF202020, alpha);
            if (fontKey != null && !fontKey.isBlank()) {
                Draw.centeredWithFont(backend, stage, fontKey, WARNING_LINE_1, 640, 325, 29, color, false, false);
                Draw.centeredWithFont(backend, stage, fontKey, WARNING_LINE_2, 640, 363, 29, color, false, false);
            } else {
                Draw.centered(backend, stage, WARNING_LINE_1, 640, 325, 29, color, false, false);
                Draw.centered(backend, stage, WARNING_LINE_2, 640, 363, 29, color, false, false);
            }
            return;
        }
    }

    private static float cardAlpha(double t, double fadeIn, double fadeOutStart, double fadeOut) {
        if (t <= fadeIn) return easeOut((float) (t / Math.max(0.001, fadeIn)));
        if (t < fadeOutStart) return 1f;
        return 1f - easeIn((float) ((t - fadeOutStart) / Math.max(0.001, fadeOut)));
    }

    private static float easeOut(float t) {
        t = clamp(t);
        float inv = 1f - t;
        return 1f - inv * inv * inv;
    }

    private static float easeIn(float t) {
        t = clamp(t);
        return t * t * t;
    }

    private static float clamp(float t) { return Math.max(0f, Math.min(1f, t)); }
}
