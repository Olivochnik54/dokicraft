package dev.dokicraft.renderer;

import dev.dokicraft.resources.ResourceProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * Диалоговая система: окно реплики с эффектом «печатной машинки», рамка с именем,
 * теги {w}/{p}/{nw}, а также меню выбора. Состояние чисто логическое — рисует через RenderBackend.
 */
public final class DDLCDialogue {
    private static final String ALLER_REGULAR_FONT = "gui/font/aller_rg.ttf";
    private static final String ALLER_BOLD_FONT = "gui/font/aller_bd.ttf";
    private static final String RIFFIC_BOLD_FONT = "gui/font/rifficfree-bold.ttf";
    /** gui.default_font / name_font / interface_font of a translation mod (comic.ttf, Rotonda.ttf, DejaVuSans.ttf ...). */
    private static volatile List<String> configuredFonts = List.of();
    public static void setConfiguredFonts(List<String> fonts) { configuredFonts = fonts == null ? List.of() : List.copyOf(fonts); }

    /** Aller Regular when present; otherwise the mod's configured font; never a missing file. */
    static String bodyFont(ResourceProvider resources) {
        if (resources == null || resources.exists(ALLER_REGULAR_FONT)) return ALLER_REGULAR_FONT;
        for (String f : configuredFonts) if (f != null && !f.isBlank() && resources.exists(f)) return f;
        for (String f : new String[]{"gui/font/comic.ttf", "gui/font/Rotonda.ttf", "gui/font/DejaVuSans.ttf"})
            if (resources.exists(f)) return f;
        return ALLER_REGULAR_FONT;
    }
    static final float DIALOGUE_FONT_SIZE = 24f;
    static final float DIALOGUE_OUTLINE_PX = 2f;           // style default: outlines=[(2, "#000000aa", 0, 0)]
    static final int DIALOGUE_OUTLINE_ARGB = 0xAA000000;
    static final float EDITED_OUTLINE_PX = 10f;           // style edited: outlines=[(10, "#000", 0, 0)]
    static final int EDITED_OUTLINE_ARGB = 0xFF000000;
    static final float NAME_FONT_SIZE = 24f;
    static final float NAME_OUTLINE_PX = 3.25f;
    // --- реплика ---
    private String name; private int nameColor = Theme.WHITE;
    private String raw = ""; private RichText.Parsed parsed = RichText.parse("");
    private double revealed; private double elapsed; private int waitIdx; private double waitTimer; private boolean waitingClick;
    /** Visible character count (floor of the cumulative reveal timer); used by self-tests. */
    public int revealedCountForTest() { return (int) Math.floor(revealed); }
    private boolean active;
    /** -1 means the user's text-speed setting; positive values override it for this line. */
    private int cpsOverride = -1;
    private final VnSettings settings;
    private List<TextLayout.Line> cacheLines;
    private RichText.Parsed layoutSource;
    private float layoutScale;
    private RenderBackend layoutBackend;
    private ResourceProvider layoutResources;

    // --- меню ---
    private String caption; private String captionName; private List<String> choices = new ArrayList<>(); private int hover = -1;

    public static final float BOX_X = 232, BOX_Y = 564, BOX_W = 816, BOX_H = 146;
    public static final float NAMEBOX_X = 252, NAMEBOX_Y = 525, NAMEBOX_W = 168, NAMEBOX_H = 39;
    public static final float PAD = 30, TEXT_SIZE = DIALOGUE_FONT_SIZE, LINE_H = 30;
    public static final float CH_W = 420, CH_H = 38, CH_GAP = 22;   // gui.rpy choice_button_width / choice_spacing

    public DDLCDialogue(VnSettings settings) { this.settings = settings; }

    public boolean isActive() { return active; }
    public boolean isMenu() { return !choices.isEmpty(); }
    public int currentCps() { return cpsOverride >= 0 ? cpsOverride : settings.cps; }

    public void say(String name, int nameColor, String text, boolean extend) {
        say(name, nameColor, text, extend, -1);
    }

    /** Shows a line with an optional fixed CPS, without changing the saved Settings value. */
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

    /** Для {nw}: строка закончилась и должна пойти дальше сама. */
    public int totalChars() { return parsed.total(); }

    /** Time the typewriter needs for the whole line, timed {w=…} pauses included. */
    public double typingSeconds() {
        double seconds = currentCps() <= 0 ? 0.0 : parsed.total() / (double) currentCps();
        for (RichText.Wait w : parsed.waits()) if (w.seconds() > 0) seconds += w.seconds();
        return seconds;
    }

    public boolean isWaitingClick() { return waitingClick; }

    /** Для {nw}. */
    public boolean autoAdvance() { return active && !isMenu() && parsed.noWait() && isComplete(); }

    public void update(double dt) {
        if (!active || isMenu()) return;
        if (waitTimer > 0) { waitTimer -= dt; if (waitTimer <= 0) { waitTimer = 0; waitIdx++; } return; }
        if (waitingClick) return;
        if (revealed >= parsed.total()) {
            // хвостовые {w}, стоящие в самом конце
            if (waitIdx < parsed.waits().size() && parsed.waits().get(waitIdx).atChar() >= parsed.total()) {
                RichText.Wait w = parsed.waits().get(waitIdx);
                if (w.seconds() < 0) { if (!parsed.noWait()) waitingClick = true; else waitIdx++; }
                else waitTimer = w.seconds();
            }
            return;
        }
        int cps = currentCps();
        double speed = cps <= 0 ? 1e9 : cps;
        // Even, cumulative float timer: visible characters = floor(elapsed * cps).
        elapsed += Math.max(0.0, dt);
        double next = Math.max(revealed, elapsed * speed);
        // не проскакивать мимо ожидания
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

    /** Клик по тексту. true — реплика дочитана и хост должен перейти к следующей. */
    public boolean click() { return click(true); }

    /** @param abortable false for `slow_abortable=False` lines: input cannot finish the typewriter or a timed wait. */
    public boolean click(boolean abortable) {
        if (!active || isMenu()) return false;
        if (!abortable && !waitingClick && (waitTimer > 0 || revealed < parsed.total())) return false;
        if (waitingClick) { waitingClick = false; waitIdx++; return false; }
        if (waitTimer > 0) { waitTimer = 0; waitIdx++; return false; }
        if (revealed < parsed.total() || waitIdx < parsed.waits().size() && parsed.waits().get(waitIdx).atChar() < parsed.total()) {
            revealed = parsed.total();                // допечатать мгновенно, пропуская ожидания
            elapsed = currentCps() <= 0 ? 0.0 : parsed.total() / (double) currentCps();
            waitIdx = parsed.waits().size(); return false;
        }
        return true;
    }

    // ---------- меню выбора ----------
    /**
     * screens.rpy choice_vbox: ypos 270, yanchor 0.5, stock button size. Long lists run off the screen edges
     * exactly as in Ren'Py (11 "Monika": the first button is above the top edge).
     */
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
    /** Virtual-space centre of choice i: the point the cursor is pulled towards by RigMouse. */
    public float[] choiceCentre(Stage st, int i) {
        if (i < 0 || i >= choices.size()) return null;
        return new float[]{st.vw() / 2f, choiceY(i) + choiceHeight() / 2f};
    }
    public void hover(Stage st, float sx, float sy) { hover = choiceAt(st, sx, sy); }
    /** Клавиатурный выбор ответа: сдвиг подсветки с переходом по кругу. */
    public void moveChoice(int delta) {
        if (!isMenu()) return;
        hover = hover < 0 ? (delta > 0 ? 0 : choices.size() - 1) : Math.floorMod(hover + delta, choices.size());
    }
    public int selectedChoice() { return isMenu() ? hover : -1; }

    // ---------- рендер ----------
    public void render(RenderBackend b, Stage st) {
        render(b, st, null);
    }

    /** Render with the local DDLC textbox/namebox textures when the resource provider has them. */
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
            // All speakers use the original DDLC Riffic Free Bold face and a single
            // atlas-baked 3.25px pink outline (one textured glyph draw, no multi-pass ring).
            b.textOutlinedWithFont(nameFont, name, st.x(nameX), st.y(NAMEBOX_Y + 6),
                    NAME_FONT_SIZE * st.scale(), 0xFFFFFFFF, 0xFFBB5599, true, false, 1f,
                    NAME_OUTLINE_PX * st.scale());
        }
        float maxW = TextLayout.TEXT_WIDTH;   // gui.text_width (760 px)
        // Extra vertical leading protects stacked combining marks used by Yuri's Act 2 dialogue.
        boolean tallMarks = raw.codePoints().anyMatch(cp -> {
            int type = Character.getType(cp);
            return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK;
        });
        float lineHeight = tallMarks ? TEXT_SIZE * 1.62f : LINE_H;
        // Keep the stock baseline for every line. Extra raster padding for combining
        // marks is handled in the font backend, not by moving all text inside the box.
        float textTop = BOX_Y + 24f;
        // Wrapping measures every word: do it once per line of dialogue, not once per frame.
        if (cacheLines == null || layoutSource != parsed || layoutScale != st.scale()
                || layoutBackend != b || layoutResources != resources) {
            RichText.Parsed renderParsed = withFontFallbacks(parsed, resources);
            cacheLines = TextLayout.wrap(renderParsed, b, st, TEXT_SIZE, maxW);
            layoutSource = parsed; layoutScale = st.scale(); layoutBackend = b; layoutResources = resources;
            for (RichText.Run run : renderParsed.runs())
                b.prepareText(run.font(), run.text().replace("\n", ""), TEXT_SIZE * st.scale(), run.bold(),
                        run.italic(), (run.edited() ? EDITED_OUTLINE_PX : DIALOGUE_OUTLINE_PX) * st.scale());
        }
        int shown = (int) revealed;
        float y = textTop;
        for (TextLayout.Line line : cacheLines) {
            for (TextLayout.Piece p : line.pieces()) {
                int vis = Math.min(p.text().length(), shown - p.start());
                if (vis <= 0) continue;
                String t = p.text().substring(0, vis);
                int fill = p.color() != 0 ? p.color() : 0xFFFFFFFF;
                String font = p.font();
                // All dialogue text is rasterized through the local Aller glyph atlas.
                // The body uses 24px white Aller with a dense 2.25px dark edge; edited
                // runs keep their bold style without switching to Minecraft's font.
                if (font == null || font.isBlank()) font = bodyFont(resources);
                if (resources != null && !resources.exists(font)) font = bodyFont(resources);
                if (p.edited()) {
                    // Edited style: PTM55F, kerning 8, thick black outline. Drawn per character so the kerning is exact.
                    float cx = BOX_X + PAD + p.x();
                    for (int ci = 0; ci < t.length(); ) {
                        int cp = t.codePointAt(ci); ci += Character.charCount(cp);
                        String ch = new String(Character.toChars(cp));
                        b.textOutlinedWithFont(font, ch, st.x(cx), st.y(y), TEXT_SIZE * st.scale(), fill,
                                EDITED_OUTLINE_ARGB, false, p.italic(), 1f, EDITED_OUTLINE_PX * st.scale());
                        cx += Draw.widthWithFont(b, st, font, ch, TEXT_SIZE, false, p.italic()) + TextLayout.EDITED_KERNING;
                    }
                    continue;
                }
                boolean bold = p.bold();
                b.textOutlinedWithFont(font, t, st.x(BOX_X + PAD + p.x()), st.y(y),
                        TEXT_SIZE * st.scale(), fill, DIALOGUE_OUTLINE_ARGB, bold, p.italic(), 1f,
                        DIALOGUE_OUTLINE_PX * st.scale());
            }
            y += lineHeight;
        }
        // индикатор «ждёт клика»
        if (isComplete() || waitingClick) {
            float bob = (float) (Math.sin(System.nanoTime() / 2.5e8) * 2.2);
            float iconX = BOX_X + BOX_W - 42f;
            float iconY = BOX_Y + BOX_H - 30f + bob;
            float pulse = 0.78f + 0.22f * (float) ((Math.sin(System.nanoTime() / 3.2e8) + 1.0) * 0.5);
            if (resources != null && resources.exists("gui/ctc.png")
                    && b.image("gui/ctc.png", st.x(iconX), st.y(iconY),
                    20f * st.scale(), 20f * st.scale(), pulse)) {
                // The original DDLC click-to-continue marker is animated subtly in place.
            } else {
                Draw.text(b, st, "\u25BC", iconX, iconY + 2f, 16, Theme.PINK, false, false, false);
            }
        }
    }

    /** Avoid doubled visual word gaps after punctuation in imported dialogue strings. */
    private static String normalizePunctuationSpacing(String text) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        return text.replaceAll("([,.])[ \t]{2,}", "$1 ");
    }

    /** Use the bundled Riffic Free Bold face for every speaker; Aller Bold is the fallback. */
    static String resolveNameFont(ResourceProvider resources) {
        String modFont = FontRoles.pick("name", null);
        if (modFont != null) return modFont;
        if (resources == null || resources.exists(RIFFIC_BOLD_FONT)) return RIFFIC_BOLD_FONT;
        // FabricRenderBackend resolves Aller Bold to the real face when present,
        // otherwise it synthesizes bold from Aller Regular.
        return resources != null && resources.exists(ALLER_BOLD_FONT) ? ALLER_BOLD_FONT : bodyFont(resources);
    }

    private static RichText.Parsed withFontFallbacks(RichText.Parsed source, ResourceProvider resources) {
        List<RichText.Run> resolved = new ArrayList<>(source.runs().size());
        for (RichText.Run run : source.runs()) {
            String font = run.font();
            if (font == null || font.isBlank()) font = run.edited() ? RichText.EDITED_FONT : bodyFont(resources);
            // screens.rpy style edited: VerilySerifMono.
            if (run.edited() && font.equals(RichText.EDITED_FONT) && resources != null
                    && resources.exists("gui/font/VerilySerifMono.otf")) font = "gui/font/VerilySerifMono.otf";
            if (run.edited() && (resources == null || !resources.exists(font)))
                font = resources != null && resources.exists("gui/font/VerilySerifMono.otf")
                        ? "gui/font/VerilySerifMono.otf" : bodyFont(resources);
            // The supplied DDLC index has Aller Regular, but no aller_bd.ttf.
            // Keep the edited style's synthetic bold + black outline while
            // measuring with the real local regular face instead of zero width.
            if (font != null && font.toLowerCase(java.util.Locale.ROOT).endsWith("aller_bd.ttf")
                    && (resources == null || !resources.exists(font)))
                font = bodyFont(resources);
            resolved.add(new RichText.Run(run.text(), run.bold(), run.italic(), run.color(),
                    run.start(), font, run.edited()));
        }
        return new RichText.Parsed(List.copyOf(resolved), source.waits(), source.noWait(), source.total());
    }

    private static int darken(int argb) {   // имя персонажа в светлой рамке должно читаться
        int r = (argb >> 16 & 255) * 3 / 4, g = (argb >> 8 & 255) * 3 / 4, bl = (argb & 255) * 3 / 4;
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private void renderMenu(RenderBackend b, Stage st, ResourceProvider resources) {
        Draw.rect(b, st, 0, 0, st.vw(), st.vh(), 0x55FFE6F2);
        // The prompt is the say screen: it goes down first, so the choice screen's buttons stay above it.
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

    /** The question/prompt for a Ren'Py menu is shown in the standard lower textbox. */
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

    /** Wraps menu headings to the requested virtual width, preserving explicit newlines. */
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
