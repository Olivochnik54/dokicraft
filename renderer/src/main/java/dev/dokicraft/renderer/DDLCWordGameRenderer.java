package dev.dokicraft.renderer;

/** Static, click-driven presentation for the poem word-selection minigame. */
public final class DDLCWordGameRenderer {
    private static final float[] COLUMN_X = {440f, 680f};
    private static final float FIRST_ROW_Y = 160f;
    private static final float ROW_STEP = 56f;
    private static final float BUTTON_W = 190f;
    private static final float BUTTON_H = 42f;

    public void render(RenderBackend b, Stage st, DDLCWordGame game) {
        if (game.phase() == DDLCWordGame.Phase.COMPLETE) return;
        renderStickers(b, st, game);
        if (game.phase() == DDLCWordGame.Phase.INTRO) {
            renderIntro(b, st);
            return;
        }

        Draw.text(b, st, game.progress() + "/" + game.totalWords(), 810, 80, 27,
                0xFF17120F, true, false, false);
        var choices = game.choices();
        for (int i = 0; i < choices.size(); i++) {
            int col = i / 5;
            int row = i % 5;
            float x = COLUMN_X[col];
            float y = FIRST_ROW_Y + row * ROW_STEP;
            boolean selected = i == game.selectedIndex();
            // DDLC's poem choices are plain words, not boxed UI buttons. Keep the
            // clickable hit region for mouse input, but show selection only through
            // text emphasis so the notebook remains visually uncluttered.
            Draw.centered(b, st, choices.get(i).text(), x + BUTTON_W / 2f - 10, y + 4,
                    23, selected ? 0xFFB34F83 : 0xFF17120F, selected, false);
        }
    }

    public int choiceAt(Stage st, float sx, float sy, DDLCWordGame game) {
        if (game.phase() == DDLCWordGame.Phase.INTRO) {
            float x = (st.vw() - 300f) / 2f;
            float y = 520f;
            float vx = st.vx(sx), vy = st.vy(sy);
            return vx >= x && vx <= x + 300 && vy >= y && vy <= y + 64 ? -2 : -1;
        }
        if (game.phase() != DDLCWordGame.Phase.WORDS) return -1;
        float vx = st.vx(sx), vy = st.vy(sy);
        for (int i = 0; i < game.choices().size(); i++) {
            int col = i / 5;
            int row = i % 5;
            float x = COLUMN_X[col] - 10;
            float y = FIRST_ROW_Y + row * ROW_STEP - 6;
            if (vx >= x && vx <= x + BUTTON_W && vy >= y && vy <= y + BUTTON_H) return i;
        }
        return -1;
    }

    private void renderIntro(RenderBackend b, Stage st) {
        Draw.box(b, st, 220, 150, 840, 390, 0xF9FFF9EF, 0xFF9E8064, 3);
        Draw.centered(b, st, "It's time to write a poem!", 640, 205, 34, 0xFF282018, true, false);
        String[] lines = {
                "Pick words you think your favorite club member will like.",
                "Something good might happen with whoever likes your poem the most!"
        };
        Draw.centered(b, st, lines[0], 640, 300, 22, 0xFF40372E, false, false);
        Draw.centered(b, st, lines[1], 640, 340, 22, 0xFF40372E, false, false);
        Draw.box(b, st, 490, 520, 300, 64, 0xFFFFE6F1, 0xFFD98CAF, 2);
        Draw.centered(b, st, "Continue", 640, 537, 27, 0xFF4A2742, true, false);
    }

    private void renderStickers(RenderBackend b, Stage st, DDLCWordGame game) {
        if (game.actThree()) {
            drawSticker(b, st, "gui/poemgame/m_sticker_1.png", 155, 490);
        } else if (!game.actTwo()) {
            drawSticker(b, st, game.sayoriHappy() ? "gui/poemgame/s_sticker_2.png" : "gui/poemgame/s_sticker_1.png", 85, 490);
            drawSticker(b, st, game.natsukiHappy() ? "gui/poemgame/n_sticker_2.png" : "gui/poemgame/n_sticker_1.png", 195, 490);
            drawSticker(b, st, game.yuriHappy() ? "gui/poemgame/y_sticker_2.png" : "gui/poemgame/y_sticker_1.png", 305, 490);
        } else {
            // Sayori has no sticker in Act 2. Natsuki and Yuri remain on the
            // notebook's left page, leaving the right-hand word page unobstructed.
            drawSticker(b, st, game.natsukiHappy() ? "gui/poemgame/n_sticker_2.png" : "gui/poemgame/n_sticker_1.png", 120, 490);
            drawSticker(b, st, game.yuriHappy() ? "gui/poemgame/y_sticker_2.png" : "gui/poemgame/y_sticker_1.png", 245, 490);
            if (game.monikaGlitchSticker()) {
                String glitch = "gui/poemgame/m_sticker_2g.png";
                // Fall back to the indexed Monika 2 sticker if this optional variant
                // is absent from the user's DDLC archive.
                if (b.imageSize(glitch) == null) glitch = "gui/poemgame/m_sticker_2.png";
                drawSticker(b, st, glitch, 110, game.monikaStickerY(), 140f);
            }
        }
    }

    private void drawSticker(RenderBackend b, Stage st, String path, float x, float y) {
        drawSticker(b, st, path, x, y, 140f);
    }

    private void drawSticker(RenderBackend b, Stage st, String path, float x, float y, float targetHeight) {
        int[] size = b.imageSize(path);
        if (size == null || size[0] <= 0 || size[1] <= 0) return;
        // All character stickers, including the brief Act 2 Monika pop-up, share one height.
        float scale = targetHeight / size[1];
        float w = size[0] * scale, h = targetHeight;
        b.image(path, st.x(x), st.y(y), w * st.scale(), h * st.scale(), 1f);
    }
}
