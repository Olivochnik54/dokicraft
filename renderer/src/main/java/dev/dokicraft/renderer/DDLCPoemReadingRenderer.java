package dev.dokicraft.renderer;

import java.util.ArrayList;
import java.util.List;

public final class DDLCPoemReadingRenderer {
    private static final float PAPER_X = 290f;
    private static final float PAPER_WIDTH = 700f;
    private static final float PAPER_HEIGHT = 720f;
    private static final float TEXT_X = 350f;
    private static final float TEXT_WIDTH = 555f;
    private static final float TITLE_Y = 60f;
    private static final float BODY_Y = 112f;
    private static final float BODY_BOTTOM = 690f;
    private static final float BODY_HEIGHT = BODY_BOTTOM - BODY_Y;
    private static final float SCROLL_TRACK_X = 976f;
    private static final float SCROLL_TRACK_W = 14f;
    private static final float SCROLL_TRACK_BOTTOM = 650f;
    private static final float SCROLL_TRACK_HEIGHT = SCROLL_TRACK_BOTTOM - BODY_Y;
    private float scrollOffset;
    private float maxScroll;
    private float thumbY = BODY_Y;
    private float thumbHeight = SCROLL_TRACK_HEIGHT;
    private boolean draggingScrollbar;
    private float dragOffset;

    public void resetScroll() {
        scrollOffset = 0f;
        maxScroll = 0f;
        draggingScrollbar = false;
    }

    public void scroll(double verticalAmount) {
        if (!Double.isFinite(verticalAmount)) return;
        scrollOffset = clamp(scrollOffset - (float) verticalAmount * 54f, 0f, maxScroll);
    }

    public float scrollOffset() { return scrollOffset; }
    public float maxScroll() { return maxScroll; }

    public void render(RenderBackend backend, Stage stage, String background,
                       String title, String body) {
        render(backend, stage, background, title, body, null);
    }

    public void render(RenderBackend backend, Stage stage, String background,
                       String title, String body, String authorFont) {
        render(backend, stage, background, title, body, authorFont, false);
    }

    public void render(RenderBackend backend, Stage stage, String background,
                       String title, String body, String authorFont, boolean showDismissHint) {
        if (background != null && !background.isBlank()
                && backend.image(background, stage.x(PAPER_X), stage.y(0),
                PAPER_WIDTH * stage.scale(), PAPER_HEIGHT * stage.scale(), 1f)) {
        } else {
            Draw.rect(backend, stage, PAPER_X, 0, PAPER_WIDTH, PAPER_HEIGHT, 0xFFF8F5EA);
            Draw.rect(backend, stage, PAPER_X + 4, 4, PAPER_WIDTH - 8, PAPER_HEIGHT - 8, 0xFFE0D9C9);
            Draw.rect(backend, stage, PAPER_X + 8, 8, PAPER_WIDTH - 16, PAPER_HEIGHT - 16, 0xFFF8F5EA);
        }

        String safeTitle = title == null ? "" : title.strip();
        if (!safeTitle.isEmpty()) drawLeft(backend, stage, authorFont, safeTitle,
                TEXT_X, TITLE_Y, 29f, 0xFF24211D, true);

        String safeBody = body == null ? "" : body.replace("\r\n", "\n").replace('\r', '\n');
        float fontSize = 30f;
        fontSize = fitUnbrokenLines(backend, stage, authorFont, safeBody, fontSize);
        List<String> lines = wrap(backend, stage, authorFont, safeBody, fontSize);
        float lineHeight = fontSize * 1.34f;
        float totalHeight = Math.max(0f, lines.size() * lineHeight - BODY_HEIGHT);
        maxScroll = totalHeight;
        scrollOffset = clamp(scrollOffset, 0f, maxScroll);
        for (int i = 0; i < lines.size(); i++) {
            float y = BODY_Y + i * lineHeight - scrollOffset;
            if (y < BODY_Y - lineHeight || y > BODY_BOTTOM) continue;
            String line = lines.get(i);
            if (!line.isEmpty()) drawLeft(backend, stage, authorFont, line,
                    TEXT_X, y, fontSize, 0xFF24211D, false);
        }

        if (maxScroll > 1f) renderScrollbar(backend, stage);
        if (showDismissHint) renderDismissHint(backend, stage);
    }

    private void renderScrollbar(RenderBackend backend, Stage stage) {
        Draw.box(backend, stage, SCROLL_TRACK_X, BODY_Y, SCROLL_TRACK_W, SCROLL_TRACK_HEIGHT,
                0xFFE7E0D2, 0xFFB7AC9C, 1f);
        float ratio = SCROLL_TRACK_HEIGHT / (SCROLL_TRACK_HEIGHT + maxScroll);
        thumbHeight = Math.max(28f, SCROLL_TRACK_HEIGHT * ratio);
        float travel = Math.max(0f, SCROLL_TRACK_HEIGHT - thumbHeight);
        thumbY = BODY_Y + travel * (scrollOffset / maxScroll);
        Draw.box(backend, stage, SCROLL_TRACK_X + 1, thumbY, SCROLL_TRACK_W - 2, thumbHeight,
                0xFFB9A5A8, 0xFF8F7C80, 1f);
    }

    private void renderDismissHint(RenderBackend backend, Stage stage) {
        int[] size = backend.imageSize("gui/poem_dismiss.png");
        if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) return;
        float height = Math.min(44f, size[1]);
        float width = size[0] * (height / size[1]);
        if (width > 230f) { float factor = 230f / width; width *= factor; height *= factor; }
        float x = 975f - width;
        float y = 705f - height;
        backend.image("gui/poem_dismiss.png", stage.x(x), stage.y(y),
                width * stage.scale(), height * stage.scale(), 1f);
    }

    public boolean mousePressed(Stage stage, float screenX, float screenY) {
        float x = stage.vx(screenX), y = stage.vy(screenY);
        if (maxScroll <= 1f) return false;
        if (x < SCROLL_TRACK_X - 8f || x > SCROLL_TRACK_X + SCROLL_TRACK_W + 8f
                || y < BODY_Y || y > SCROLL_TRACK_BOTTOM) return false;
        draggingScrollbar = true;
        if (y >= thumbY && y <= thumbY + thumbHeight) dragOffset = y - thumbY;
        else {
            dragOffset = thumbHeight * 0.5f;
            setScrollFromThumbTop(y - dragOffset);
        }
        return true;
    }

    public void mouseDragged(Stage stage, float screenX, float screenY) {
        if (!draggingScrollbar) return;
        float y = stage.vy(screenY);
        setScrollFromThumbTop(y - dragOffset);
    }

    public void mouseReleased() { draggingScrollbar = false; }

    private void setScrollFromThumbTop(float desiredThumbY) {
        float travel = Math.max(1f, SCROLL_TRACK_HEIGHT - thumbHeight);
        float top = clamp(desiredThumbY, BODY_Y, SCROLL_TRACK_BOTTOM - thumbHeight);
        scrollOffset = maxScroll <= 0f ? 0f : ((top - BODY_Y) / travel) * maxScroll;
        thumbY = top;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void drawLeft(RenderBackend backend, Stage stage, String font,
                                 String text, float x, float y, float size, int color, boolean bold) {
        if (font == null || font.isBlank())
            Draw.text(backend, stage, text, x, y, size, color, bold, false, false);
        else Draw.textWithFont(backend, stage, font, text, x, y, size, color, bold, false, false);
    }

    private static float measure(RenderBackend backend, Stage stage, String font,
                                 String text, float size) {
        return font == null || font.isBlank()
                ? Draw.width(backend, stage, text, size, false, false)
                : Draw.widthWithFont(backend, stage, font, text, size, false, false);
    }

    private static float fitUnbrokenLines(RenderBackend backend, Stage stage, String font,
                                          String text, float size) {
        float widest = 0f;
        for (String paragraph : text.split("\n", -1)) {
            String line = paragraph.strip();
            if (line.length() < 16 || line.chars().anyMatch(Character::isWhitespace)) continue;
            float width = measure(backend, stage, font, line, size);
            if (width <= TEXT_WIDTH * 1.4f) widest = Math.max(widest, width);
        }
        if (widest <= TEXT_WIDTH) return size;
        return size * TEXT_WIDTH / widest * 0.98f;
    }

    private static List<String> wrap(RenderBackend backend, Stage stage, String font,
                                     String text, float size) {
        List<String> result = new ArrayList<>();
        if (text.isEmpty()) return result;
        for (String paragraph : text.split("\\n", -1)) {
            if (paragraph.isEmpty()) { result.add(""); continue; }
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.strip().split("\\s+")) {
                if (word.isEmpty()) continue;
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (measure(backend, stage, font, candidate, size) <= TEXT_WIDTH) {
                    if (!line.isEmpty()) line.append(' ');
                    line.append(word);
                    continue;
                }
                if (!line.isEmpty()) { result.add(line.toString()); line.setLength(0); }
                if (measure(backend, stage, font, word, size) <= TEXT_WIDTH) line.append(word);
                else {
                    StringBuilder part = new StringBuilder();
                    for (int offset = 0; offset < word.length();) {
                        int cp = word.codePointAt(offset);
                        String chars = new String(Character.toChars(cp));
                        if (part.length() > 0 && measure(backend, stage, font, part + chars, size) > TEXT_WIDTH) {
                            result.add(part.toString()); part.setLength(0);
                        }
                        part.append(chars);
                        offset += Character.charCount(cp);
                    }
                    line.append(part);
                }
            }
            if (!line.isEmpty()) result.add(line.toString());
        }
        return result;
    }
}
