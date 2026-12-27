package dev.dokicraft.renderer;

public final class DDLCWordGameRenderer {
    private static final float[] COLUMN_X = {440f, 680f};
    private static final float FIRST_ROW_Y = 160f;
    private static final float ROW_STEP = 56f;
    private static final float BUTTON_W = 190f;
    private static final float BUTTON_H = 42f;

    public void render(RenderBackend b, Stage st, DDLCWordGame game) {
        if (game.phase() == DDLCWordGame.Phase.COMPLETE) return;
        renderStickers(b, st, game);
        if (game.phase() == DDLCWordGame.Phase.INTRO) return;

        Draw.text(b, st, game.progress() + "/" + game.totalWords(), 810, 80, 27,
                0xFF17120F, true, false, false);
        var choices = game.choices();
        for (int i = 0; i < choices.size(); i++) {
            int col = i / 5;
            int row = i % 5;
            float x = COLUMN_X[col];
            float y = FIRST_ROW_Y + row * ROW_STEP;
            boolean selected = i == game.selectedIndex();
            Draw.centered(b, st, choices.get(i).text(), x + BUTTON_W / 2f - 10, y + 4,
                    23, selected ? 0xFFB34F83 : 0xFF17120F, selected, false);
        }
    }

    public int choiceAt(Stage st, float sx, float sy, DDLCWordGame game) {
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

    private void renderStickers(RenderBackend b, Stage st, DDLCWordGame game) {
        if (game.glitched()) {
            Draw.rect(b, st, 0, 0, st.vw(), st.vh(), 0xFFFFFFFF);
            String broken = "gui/poemgame/y_sticker_1_broken.png";
            int[] size = b.imageSize(broken);
            if (size == null || size[1] <= 0) return;
            StickerMotion motion = game.sticker(DDLCWordGame.YURI);
            float w = size[0] * 3f, h = size[1] * 3f;
            draw(b, st, broken, 50f - w / 2f + motion.x(), 1.8f * (st.vh() - h) + motion.y(), w, h, motion.mirrored());
            return;
        }
        if (game.actThree()) {
            sticker(b, st, "m", game.sticker(DDLCWordGame.MONIKA), 155, 490);
        } else if (!game.actTwo()) {
            sticker(b, st, "s", game.sticker(DDLCWordGame.SAYORI), 85, 490);
            sticker(b, st, "n", game.sticker(DDLCWordGame.NATSUKI), 195, 490);
            sticker(b, st, "y", game.sticker(DDLCWordGame.YURI), 305, 490);
        } else {
            sticker(b, st, "n", game.sticker(DDLCWordGame.NATSUKI), 120, 490);
            StickerMotion yuri = game.sticker(DDLCWordGame.YURI);
            if (game.rareSticker()) image(b, st, "gui/poemgame/y_sticker_2g.png", yuri, 245, 490);
            else sticker(b, st, game.cutYuri() ? "y_sticker_cut" : "y", yuri, 245, 490);
            StickerMotion monika = game.sticker(DDLCWordGame.MONIKA);
            if (monika.hopping()) image(b, st, "gui/poemgame/m_sticker_2.png", monika, 110, 735);
            else if (game.monikaGlitchSticker()) {
                String glitch = "gui/poemgame/m_sticker_2g.png";
                if (b.imageSize(glitch) == null) glitch = "gui/poemgame/m_sticker_2.png";
                image(b, st, glitch, monika, 110, game.monikaStickerY());
            }
        }
    }

    private void sticker(RenderBackend b, Stage st, String who, StickerMotion motion, float x, float y) {
        String base = who.endsWith("_cut") ? who : who + "_sticker";
        image(b, st, "gui/poemgame/" + base + (motion.hopping() ? "_2.png" : "_1.png"), motion, x, y);
    }

    private void image(RenderBackend b, Stage st, String path, StickerMotion motion, float x, float y) {
        int[] size = b.imageSize(path);
        if (size == null || size[0] <= 0 || size[1] <= 0) return;
        float height = 140f, width = size[0] * height / size[1];
        draw(b, st, path, x + motion.x(), y + motion.y(), width, height, motion.mirrored());
    }

    private void draw(RenderBackend b, Stage st, String path, float x, float y, float w, float h, boolean mirrored) {
        if (mirrored) b.imageMirrored(path, st.x(x), st.y(y), w * st.scale(), h * st.scale(), 1f);
        else b.image(path, st.x(x), st.y(y), w * st.scale(), h * st.scale(), 1f);
    }
}
