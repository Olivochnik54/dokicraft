package dev.dokicraft.renderer;

import dev.dokicraft.resources.ResourceProvider;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class DDLCDialogue {
    private static final String ALLER_REGULAR_FONT = "gui/font/aller_rg.ttf";
    private static final String ALLER_BOLD_FONT = "gui/font/aller_bd.ttf";
    private static final String RIFFIC_BOLD_FONT = "gui/font/rifficfree-bold.ttf";
    private static volatile List<String> configuredFonts = List.of();
    public static void setConfiguredFonts(List<String> fonts) { configuredFonts = fonts == null ? List.of() : List.copyOf(fonts); }

    static String bodyFont(ResourceProvider resources) {
        if (resources == null || resources.exists(ALLER_REGULAR_FONT)) return ALLER_REGULAR_FONT;
        for (String f : configuredFonts) if (f != null && !f.isBlank() && resources.exists(f)) return f;
        for (String f : new String[]{"gui/font/comic.ttf", "gui/font/Rotonda.ttf", "gui/font/DejaVuSans.ttf"})
            if (resources.exists(f)) return f;
        return ALLER_REGULAR_FONT;
    }
    static final float DIALOGUE_FONT_SIZE = 24f;
    static final float DIALOGUE_OUTLINE_PX = 2f;
    static final int DIALOGUE_OUTLINE_ARGB = 0xAA000000;
    static final float EDITED_OUTLINE_PX = 10f;
    static final int EDITED_OUTLINE_ARGB = 0xFF000000;
    static final float NAME_FONT_SIZE = 24f;
    static final float NAME_OUTLINE_PX = 3.25f;
    private String name; private int nameColor = Theme.WHITE;
    private String raw = ""; private RichText.Parsed parsed = RichText.parse("");
    private double revealed; private double elapsed; private int waitIdx; private double waitTimer; private boolean waitingClick;
    public int revealedCountForTest() { return (int) Math.floor(revealed); }
    private boolean active;
    private int cpsOverride = -1;
    private final VnSettings settings;
    private List<TextLayout.Line> cacheLines;
    private RichText.Parsed layoutSource;
    private float layoutScale;
    private RenderBackend layoutBackend;
    private ResourceProvider layoutResources;
    private float layoutLineHeight;
    private record EditedGlyphs(String[] chars, int[] starts, float[] offsets) {}
    private final Map<TextLayout.Piece, EditedGlyphs> editedCache = new IdentityHashMap<>();

    private String caption; private String captionName; private List<String> choices = new ArrayList<>(); private int hover = -1;

    public static final float BOX_X = 232, BOX_Y = 564, BOX_W = 816, BOX_H = 146;
    public static final float NAMEBOX_X = 252, NAMEBOX_Y = 525, NAMEBOX_W = 168, NAMEBOX_H = 39;
    public static final float PAD = 30, TEXT_SIZE = DIALOGUE_FONT_SIZE, LINE_H = 30;
    public static final float CH_W = 420, CH_H = 38, CH_GAP = 22;

    public DDLCDialogue(VnSettings settings) { this.settings = settings; }

    public boolean isActive() { return active; }
    public boolean isMenu() { return !choices.isEmpty(); }
    public int currentCps() { return cpsOverride >= 0 ? cpsOverride : settings.cps; }

    public void say(String name, int nameColor, String text, boolean extend) {
        say(name, nameColor, text, extend, -1);
    }

    public void say(String name, int nameColor, String text, boolean extend, int fixedCps) {
        choices = new ArrayList<>(); caption = null; captionName = null; hover = -1;
        this.name = name; this.nameColor = nameColor;
        this.cpsOverride = fixedCps > 0 ? fixedCps : -1;
        String normalizedText = normalizePunctuationSpacing(text);
        if (extend) { raw = raw + normalizedText; } else { raw = normalizedText; revealed = 0; elapsed = 0; waitIdx = 0; }
        parsed = RichText.parse(raw);
        waitTimer = 0; waitingClick = false; active = true;
        if (currentCps() <= 0) revealed = parsed.total();
    }

    public void menu(String caption, String captionName, List<String> options) {
        this.caption = caption; this.captionName = captionName;
        this.choices = new ArrayList<>(options); hover = -1; active = true;
        cpsOverride = -1;
        raw = ""; parsed = RichText.parse("");
    }

    public void clear() { active = false; choices = new ArrayList<>(); caption = null; captionName = null; raw = ""; parsed = RichText.parse(""); revealed = 0; elapsed = 0; waitIdx = 0; cpsOverride = -1; }

    public boolean isComplete() { return revealed >= parsed.total() && waitIdx >= parsed.waits().size() && !waitingClick && waitTimer <= 0; }

    public int totalChars() { return parsed.total(); }

    public double typingSeconds() {
        double seconds = currentCps() <= 0 ? 0.0 : parsed.total() / (double) currentCps();
        for (RichText.Wait w : parsed.waits()) if (w.seconds() > 0) seconds += w.seconds();
        return seconds;
    }

    public boolean isWaitingClick() { return waitingClick; }

    public boolean autoAdvance() { return active && !isMenu() && parsed.noWait() && isComplete(); }

    public void update(double dt) {
        if (!active || isMenu()) return;
        if (waitTimer > 0) { waitTimer -= dt; if (waitTimer <= 0) { waitTimer = 0; waitIdx++; } return; }
        if (waitingClick) return;
        if (revealed >= parsed.total()) {
            if (waitIdx < parsed.waits().size() && parsed.waits().get(waitIdx).atChar() >= parsed.total()) {
                RichText.Wait w = parsed.waits().get(waitIdx);
                if (w.seconds() < 0) { if (!parsed.noWait()) waitingClick = true; else waitIdx++; }
                else waitTimer = w.seconds();
            }
            return;
        }
        int cps = currentCps();
        double speed = cps <= 0 ? 1e9 : cps;
        elapsed += Math.max(0.0, dt);
        double next = Math.max(revealed, elapsed * speed);
        if (waitIdx < parsed.waits().size()) {
            RichText.Wait w = parsed.waits().get(waitIdx);
            if (next >= w.atChar() && revealed < w.atChar() + 0.0001) {
                revealed = w.atChar();
                elapsed = w.atChar() / speed;
                if (w.seconds() < 0) waitingClick = true; else waitTimer = w.seconds();
                return;
            }
        }
        revealed = Math.min(next, parsed.total());
    }

    public boolean click() { return click(true); }

    public boolean click(boolean abortable) {
        if (!active || isMenu()) return false;
        if (!abortable && !waitingClick && (waitTimer > 0 || revealed < parsed.total())) return false;
        if (waitingClick) { waitingClick = false; waitIdx++; return false; }
        if (waitTimer > 0) { waitTimer = 0; waitIdx++; return false; }
        if (revealed < parsed.total() || waitIdx < parsed.waits().size() && parsed.waits().get(waitIdx).atChar() < parsed.total()) {
            revealed = parsed.total();
            elapsed = currentCps() <= 0 ? 0.0 : parsed.total() / (double) currentCps();
            waitIdx = parsed.waits().size(); return false;
        }
        return true;
    }

    private float choiceY(int i) {
        float total = choices.size() * CH_H + Math.max(0, choices.size() - 1) * CH_GAP;
        return 270f - total * 0.5f + i * (CH_H + CH_GAP);
    }
    private float choiceHeight() { return CH_H; }
    public int choiceAt(Stage st, float sx, float sy) {
        if (!isMenu()) return -1;
        float vx = st.vx(sx), vy = st.vy(sy), x0 = (st.vw() - CH_W) / 2f;
        for (int i = 0; i < choices.size(); i++) {
            float y = choiceY(i);
            if (vx >= x0 && vx <= x0 + CH_W && vy >= y && vy <= y + choiceHeight()) return i;
        }
        return -1;
    }
    public float[] choiceCentre(Stage st, int i) {
        if (i < 0 || i >= choices.size()) return null;
        return new float[]{st.vw() / 2f, choiceY(i) + choiceHeight() / 2f};
    }
    public void hover(Stage st, float sx, float sy) { hover = choiceAt(st, sx, sy); }
    public void moveChoice(int delta) {
        if (!isMenu()) return;
        hover = hover < 0 ? (delta > 0 ? 0 : choices.size() - 1) : Math.floorMod(hover + delta, choices.size());
    }
    public int selectedChoice() { return isMenu() ? hover : -1; }

    public void render(RenderBackend b, Stage st) {
        render(b, st, null);
    }

    public void render(RenderBackend b, Stage st, ResourceProvider resources) {
        if (!active) return;
        if (isMenu()) { renderMenu(b, st, resources); return; }
        if (raw.isEmpty()) return;
        boolean hasTextBox = resources != null && resources.exists("gui/textbox.png")
                && b.image("gui/textbox.png", st.x(BOX_X), st.y(BOX_Y),
                BOX_W * st.scale(), BOX_H * st.scale(), 1f);
        if (!hasTextBox) Draw.box(b, st, BOX_X, BOX_Y, BOX_W, BOX_H,
                Theme.BOX_FILL, Theme.BOX_BORDER, 3);
        if (name != null && !name.isEmpty()) {
            boolean hasNameBox = resources != null && resources.exists("gui/namebox.png")
                    && b.image("gui/namebox.png", st.x(NAMEBOX_X), st.y(NAMEBOX_Y),
                    NAMEBOX_W * st.scale(), NAMEBOX_H * st.scale(), 1f);
            if (!hasNameBox) Draw.box(b, st, NAMEBOX_X, NAMEBOX_Y,
                    NAMEBOX_W, NAMEBOX_H, Theme.BOX_FILL, Theme.BOX_BORDER, 2);
            String nameFont = resolveNameFont(resources);
            float nameWidth = Draw.widthWithFont(b, st, nameFont, name, NAME_FONT_SIZE, true, false);
            float nameX = NAMEBOX_X + Math.max(10f, (NAMEBOX_W - nameWidth) / 2f);
            b.textOutlinedWithFont(nameFont, name, st.x(nameX), st.y(NAMEBOX_Y + 6),
                    NAME_FONT_SIZE * st.scale(), 0xFFFFFFFF, 0xFFBB5599, true, false, 1f,
                    NAME_OUTLINE_PX * st.scale());
        }
        float maxW = TextLayout.TEXT_WIDTH;
        float textTop = BOX_Y + 24f;
        if (cacheLines == null || layoutSource != parsed || layoutScale != st.scale()
                || layoutBackend != b || layoutResources != resources) {
            RichText.Parsed renderParsed = withFontFallbacks(parsed, resources);
            cacheLines = TextLayout.wrap(renderParsed, b, st, TEXT_SIZE, maxW);
            layoutSource = parsed; layoutScale = st.scale(); layoutBackend = b; layoutResources = resources;
            layoutLineHeight = hasTallMarks(raw) ? TEXT_SIZE * 1.62f : LINE_H;
            for (RichText.Run run : renderParsed.runs())
                b.prepareText(run.font(), run.text().replace("\n", ""), TEXT_SIZE * st.scale(), run.bold() && !run.edited(),
                        run.italic(), (run.edited() ? EDITED_OUTLINE_PX : DIALOGUE_OUTLINE_PX) * st.scale());
            cacheEditedGlyphs(b, st, resources);
        }
        int shown = (int) revealed;
        float y = textTop;
        for (TextLayout.Line line : cacheLines) {
            for (TextLayout.Piece p : line.pieces()) {
                int vis = Math.min(p.text().length(), shown - p.start());
                if (vis <= 0) continue;
                int fill = p.color() != 0 ? p.color() : 0xFFFFFFFF;
                String font = drawFontFor(p, resources);
                if (p.edited()) {
                    EditedGlyphs glyphs = editedCache.get(p);
                    for (int i = 0; i < glyphs.chars().length && glyphs.starts()[i] < vis; i++)
                        b.textOutlinedWithFont(font, glyphs.chars()[i], st.x(BOX_X + PAD + p.x() + glyphs.offsets()[i]),
                                st.y(y), TEXT_SIZE * st.scale(), fill, EDITED_OUTLINE_ARGB, false, p.italic(), 1f,
                                EDITED_OUTLINE_PX * st.scale());
                    continue;
                }
                String t = p.text().substring(0, vis);
                boolean bold = p.bold();
                b.textOutlinedWithFont(font, t, st.x(BOX_X + PAD + p.x()), st.y(y),
                        TEXT_SIZE * st.scale(), fill, DIALOGUE_OUTLINE_ARGB, bold, p.italic(), 1f,
                        DIALOGUE_OUTLINE_PX * st.scale());
            }
            y += layoutLineHeight;
        }
        if (isComplete() || waitingClick) {
            float bob = (float) (Math.sin(System.nanoTime() / 2.5e8) * 2.2);
            float iconX = BOX_X + BOX_W - 42f;
            float iconY = BOX_Y + BOX_H - 30f + bob;
            float pulse = 0.78f + 0.22f * (float) ((Math.sin(System.nanoTime() / 3.2e8) + 1.0) * 0.5);
            if (resources != null && resources.exists("gui/ctc.png")
                    && b.image("gui/ctc.png", st.x(iconX), st.y(iconY),
                    20f * st.scale(), 20f * st.scale(), pulse)) {
            } else {
                Draw.text(b, st, "\u25BC", iconX, iconY + 2f, 16, Theme.PINK, false, false, false);
            }
        }
    }

    private static boolean hasTallMarks(String text) {
        return text.codePoints().anyMatch(cp -> {
            int type = Character.getType(cp);
            return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK;
        });
    }

    private static String drawFontFor(TextLayout.Piece piece, ResourceProvider resources) {
        String font = piece.font();
        if (font == null || font.isBlank()) return bodyFont(resources);
        if (resources != null && !resources.exists(font)) return bodyFont(resources);
        return font;
    }

    private void cacheEditedGlyphs(RenderBackend b, Stage st, ResourceProvider resources) {
        editedCache.clear();
        for (TextLayout.Line line : cacheLines) {
            for (TextLayout.Piece piece : line.pieces()) {
                if (!piece.edited()) continue;
                String font = drawFontFor(piece, resources);
                String text = piece.text();
                int count = text.codePointCount(0, text.length());
                String[] chars = new String[count];
                int[] starts = new int[count];
                float[] offsets = new float[count];
                float offset = 0f;
                for (int i = 0, at = 0; i < count; i++) {
                    int cp = text.codePointAt(at);
                    chars[i] = Character.toString(cp);
                    starts[i] = at;
                    offsets[i] = offset;
                    offset += Draw.widthWithFont(b, st, font, chars[i], TEXT_SIZE, false, piece.italic())
                            + TextLayout.EDITED_KERNING;
                    at += Character.charCount(cp);
                }
                editedCache.put(piece, new EditedGlyphs(chars, starts, offsets));
            }
        }
    }

    private static String normalizePunctuationSpacing(String text) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        return text.replaceAll("([,.])[ \t]{2,}", "$1 ");
    }

    static String resolveNameFont(ResourceProvider resources) {
        String modFont = FontRoles.pick("name", null);
        if (modFont != null) return modFont;
        if (resources == null || resources.exists(RIFFIC_BOLD_FONT)) return RIFFIC_BOLD_FONT;
        return resources != null && resources.exists(ALLER_BOLD_FONT) ? ALLER_BOLD_FONT : bodyFont(resources);
    }

    private static RichText.Parsed withFontFallbacks(RichText.Parsed source, ResourceProvider resources) {
        List<RichText.Run> resolved = new ArrayList<>(source.runs().size());
        for (RichText.Run run : source.runs()) {
            String font = run.font();
            if (font == null || font.isBlank()) font = run.edited() ? RichText.EDITED_FONT : bodyFont(resources);
            if (run.edited() && font.equals(RichText.EDITED_FONT) && resources != null
                    && resources.exists("gui/font/VerilySerifMono.otf")) font = "gui/font/VerilySerifMono.otf";
            if (run.edited() && (resources == null || !resources.exists(font)))
                font = resources != null && resources.exists("gui/font/VerilySerifMono.otf")
                        ? "gui/font/VerilySerifMono.otf" : bodyFont(resources);
            if (font != null && font.toLowerCase(java.util.Locale.ROOT).endsWith("aller_bd.ttf")
                    && (resources == null || !resources.exists(font)))
                font = bodyFont(resources);
            resolved.add(new RichText.Run(run.text(), run.bold(), run.italic(), run.color(),
                    run.start(), font, run.edited()));
        }
        return new RichText.Parsed(List.copyOf(resolved), source.waits(), source.noWait(), source.total());
    }

    private static int darken(int argb) {
        int r = (argb >> 16 & 255) * 3 / 4, g = (argb >> 8 & 255) * 3 / 4, bl = (argb & 255) * 3 / 4;
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private void renderMenu(RenderBackend b, Stage st, ResourceProvider resources) {
        Draw.rect(b, st, 0, 0, st.vw(), st.vh(), 0x55FFE6F2);
        if (caption != null && !caption.isBlank()) renderMenuCaptionBox(b, st, resources);
        float x0 = (st.vw() - CH_W) / 2f;
        for (int i = 0; i < choices.size(); i++) {
            boolean h = i == hover;
            float y = choiceY(i);
            String art = h ? "gui/button/choice_hover_background.png" : "gui/button/choice_idle_background.png";
            if (resources == null || !resources.exists(art)
                    || !b.image(art, st.x(x0), st.y(y), CH_W * st.scale(), CH_H * st.scale(), 1f))
                Draw.box(b, st, x0, y, CH_W, CH_H, h ? Theme.BUTTON_HOVER : Theme.BUTTON, Theme.BUTTON_BORDER, 3);
            Draw.centered(b, st, choices.get(i), st.vw() / 2f, y + 6f, 24f, h ? 0xFFFFAA99 : 0xFF000000,
                    false, false);
        }
    }

    private void renderMenuCaptionBox(RenderBackend b, Stage st, ResourceProvider resources) {
        boolean hasTextBox = resources != null && resources.exists("gui/textbox.png")
                && b.image("gui/textbox.png", st.x(BOX_X), st.y(BOX_Y),
                BOX_W * st.scale(), BOX_H * st.scale(), 1f);
        if (!hasTextBox) Draw.box(b, st, BOX_X, BOX_Y, BOX_W, BOX_H,
                Theme.BOX_FILL, Theme.BOX_BORDER, 3);
        if (captionName != null && !captionName.isBlank()) {
            boolean hasNameBox = resources != null && resources.exists("gui/namebox.png")
                    && b.image("gui/namebox.png", st.x(NAMEBOX_X), st.y(NAMEBOX_Y),
                    NAMEBOX_W * st.scale(), NAMEBOX_H * st.scale(), 1f);
            if (!hasNameBox) Draw.box(b, st, NAMEBOX_X, NAMEBOX_Y,
                    NAMEBOX_W, NAMEBOX_H, Theme.BOX_FILL, Theme.BOX_BORDER, 2);
            String nameFont = resolveNameFont(resources);
            float nameWidth = Draw.widthWithFont(b, st, nameFont, captionName, NAME_FONT_SIZE, true, false);
            float nameX = NAMEBOX_X + Math.max(10f, (NAMEBOX_W - nameWidth) / 2f);
            b.textOutlinedWithFont(nameFont, captionName, st.x(nameX), st.y(NAMEBOX_Y + 6),
                    NAME_FONT_SIZE * st.scale(), 0xFFFFFFFF, 0xFFBB5599, true, false, 1f,
                    NAME_OUTLINE_PX * st.scale());
        }
        List<String> lines = wrapMenuCaption(caption, b, st, 24f, BOX_W - 2 * PAD);
        float lineHeight = 28f;
        float y = BOX_Y + 22f;
        if (lines.size() > 4) {
            lineHeight = Math.max(20f, 104f / lines.size());
            y = BOX_Y + 18f;
        }
        for (String line : lines) {
            Draw.text(b, st, line, BOX_X + PAD, y, lineHeight <= 21f ? 19 : 23,
                    Theme.TEXT, false, false, false);
            y += lineHeight;
        }
    }

    private static List<String> wrapMenuCaption(String text, RenderBackend backend, Stage stage,
                                                 float size, float maxWidth) {
        List<String> result = new ArrayList<>();
        String[] paragraphs = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (String paragraph : paragraphs) {
            if (paragraph.isBlank()) { result.add(""); continue; }
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.strip().split("\\s+")) {
                float wordWidth = Draw.width(backend, stage, word, size, true, false);
                if (line.length() == 0) {
                    if (wordWidth <= maxWidth) line.append(word);
                    else appendLongWord(result, line, word, backend, stage, size, maxWidth);
                    continue;
                }
                String candidate = line + " " + word;
                if (Draw.width(backend, stage, candidate, size, true, false) <= maxWidth) {
                    line.append(' ').append(word);
                } else {
                    result.add(line.toString());
                    line.setLength(0);
                    if (wordWidth <= maxWidth) line.append(word);
                    else appendLongWord(result, line, word, backend, stage, size, maxWidth);
                }
            }
            if (line.length() > 0) result.add(line.toString());
        }
        return result.isEmpty() ? List.of("") : result;
    }

    private static void appendLongWord(List<String> result, StringBuilder line, String word,
                                       RenderBackend backend, Stage stage, float size, float maxWidth) {
        StringBuilder part = new StringBuilder();
        for (int offset = 0; offset < word.length();) {
            int cp = word.codePointAt(offset);
            String chars = new String(Character.toChars(cp));
            if (part.length() > 0 && Draw.width(backend, stage, part + chars, size, true, false) > maxWidth) {
                result.add(part.toString());
                part.setLength(0);
            }
            part.append(chars);
            offset += Character.charCount(cp);
        }
        if (part.length() > 0) line.append(part);
    }
}
