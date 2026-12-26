package dev.dokicraft.renderer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Главное меню и игровое меню (пауза): New Game / Load / Settings / Help / Quit, экраны сохранения и загрузки,
 * настройки и справка. Оформление задаётся MenuTheme; без изображений рисуется встроенный оригинальный вариант.
 * Логика и рисование независимы от Minecraft; управление — мышью и клавиатурой (moveFocus/activate).
 */
public final class DDLCMenu {
    public enum Screen { MAIN, LOAD, SAVE, SETTINGS, HISTORY, PAUSE, HELP }

    public interface Listener {
        void newGame();
        void load(int slot);
        void save(int slot);
        void resume();
        void toMain();
        void quit();
        /** screens.rpy `MainMenu()` / `Quit(confirm=not main_menu)`: hosts may ask for confirmation first. */
        default void requestMain() { toMain(); }
        default void requestQuit() { quit(); }
        void settingsChanged();
        /** Pause the VN and return control to the active Minecraft world. */
        default void returnToMinecraft() { }
        /** Open the dialogue history without changing the current VN interaction. */
        default void history() { }
        /** Current Minecraft window mode, queried live so the Display checkboxes stay accurate. */
        default boolean isFullscreen() { return false; }
        /** Switch the real Minecraft window mode; no-op for headless hosts. */
        default void setFullscreen(boolean fullscreen) { }
    }
    /** thumbnail is a resource key for the 256x144 scene screenshot, or null when none exists. */
    public record SlotInfo(boolean empty, String title, String detail, String thumbnail) {
        public SlotInfo(boolean empty, String title, String detail) { this(empty, title, detail, null); }
    }
    public interface SlotProvider { int slotCount(); SlotInfo info(int slot); }

    private record Button(String label, float x, float y, float w, float h, boolean text, Runnable action) {
        boolean hit(float vx, float vy) { return vx >= x && vx <= x + w && vy >= y && vy <= y + h; }
    }
    private record Slider(String label, float x, float y, float w,
                          java.util.function.Consumer<Float> set,
                          java.util.function.Supplier<Float> get,
                          java.util.function.Supplier<String> valueText) {
        boolean hit(float vx, float vy) { return vx >= x && vx <= x + w && vy >= y - 12 && vy <= y + 34; }
    }
    private record CheckBox(String label, float x, float y, float width,
                            java.util.function.Supplier<Boolean> get,
                            java.util.function.Consumer<Boolean> set) {
        boolean hit(float vx, float vy) { return vx >= x && vx <= x + width && vy >= y - 6 && vy <= y + 38; }
    }

    private Screen screen;
    private final ArrayDeque<Screen> history = new ArrayDeque<>();
    private final Listener listener; private final SlotProvider slots; private final VnSettings settings;
    private MenuTheme theme = MenuTheme.defaults();
    private List<Button> buttons = new ArrayList<>(); private List<Slider> sliders = new ArrayList<>();
    private List<CheckBox> checkBoxes = new ArrayList<>();
    private boolean gameMenuContext;
    private float hx = -1, hy = -1; private Slider dragging;
    private int focus; private final ArrayDeque<Integer> focusHistory = new ArrayDeque<>();
    private static final int MAX_STATUS_CODE_POINTS = 512;
    private String status = "";
    private double clock;
    private boolean startupBackgroundVisible;
    /** Becomes true only after the first render thread pass has resolved/uploaded menu assets. */
    private boolean presentationAssetsWarmed;
    private boolean logoImpactPlayed;
    private boolean actTwo;
    private boolean monikaVisible = true;
    private boolean glitchNewGame;
    private boolean ghostMenu;
    private boolean ghostQuitRequested;
    private Runnable ghostQuitAction = () -> {};
    private Runnable hoverSound = () -> {};
    private Runnable selectSound = () -> {};
    /**
     * Release client: the original DDLC button set (New Game, Load Game, Settings, Help, Quit) without the
     * custom Minecraft button, since the hotkey switches games. Off by default so legacy tests keep their layout.
     */
    private boolean originalButtonSet;
    public void setOriginalButtonSet(boolean enabled) { originalButtonSet = enabled; }

    /** Six cards per page (3x2) and nine pages, exactly like DDLC's file pages. */
    public final int pageSize = 6;
    public static final int PAGE_COUNT = 9;
    private int slotPage;
    public int slotPage() { return slotPage; }
    public void setSlotPage(int page) { slotPage = Math.max(0, Math.min(PAGE_COUNT - 1, page)); }
    private static final String RIFFIC_BOLD_FONT = "gui/font/rifficfree-bold.ttf";
    private static final String HALOGEN_FONT = "gui/font/halogen.ttf";
    private static final String ALLER_REGULAR_FONT = "gui/font/aller_rg.ttf";
    /** Baked outline of RifficFree-Bold menu buttons and screen titles; counters fill into solid pink. */
    static final float MENU_OUTLINE_PX = 4.0f;          // navigation_button_text outlines [(4,#b59,0,0),(2,#b59,2,2)]
    static final float TITLE_OUTLINE_PX = 6.0f;         // game_menu_label_text outlines [(6,#b59,0,0),(3,#b59,2,2)]
    static final float PREF_LABEL_OUTLINE_PX = 3.0f;    // pref_label_text outlines [(3,#b59,0,0),(1,#b59,1,1)]
    static final int NAV_IDLE_OUTLINE = 0xFFBB5599, NAV_HOVER_OUTLINE = 0xFFFFAACC, NAV_INSENSITIVE_OUTLINE = 0xFFFFCCEE;
    /** screens.rpy: navigation vbox xpos 80, yalign 0.8, spacing 6; buttons are gui.button_height 36 with 24px text. */
    static final float NAV_X = 80f, NAV_BUTTON_H = 36f, NAV_SPACING = 6f, NAV_TEXT_SIZE = 24f;
    static float navTop(int count) {
        float height = count * NAV_BUTTON_H + Math.max(0, count - 1) * NAV_SPACING;
        return (720f - height) * 0.8f;
    }
    static float navY(int count, int index) { return navTop(count) + index * (NAV_BUTTON_H + NAV_SPACING); }
    /** return_button: xpos gui.navigation_xpos, yalign 1.0, yoffset -30. */
    static final float RETURN_Y = 720f - NAV_BUTTON_H - 30f;
    /*
     * Exact main-menu timeline from dokicraft-screen-audit.txt (game/splash.rpy ATL):
     *  menu_bg_move   : bg drifts (-100,-100) every 3.0s, linear, forever; from 0.65s ypos 0 -> -500 over 2.5s (ease_cubic)
     *  menu_nav_move  : xoffset -500 until 1.5s, then easein_quint 1.0s -> 0
     *  menu_logo_move : yoffset -300 until 1.925s, then easein_bounce 1.5s -> 0 (xcenter 240, ycenter 120, zoom 0.60)
     *  menu_art_move(z, x, z2): yoffset 1200*z, xoffset (740-x)*z*0.5, zoom z2*0.75 until 1.0s;
     *                   then yoffset -> 0 (ease, 1.75s) in parallel with [pause 0.75s, zoom -> z2 and xoffset -> 0 (ease, 1.5s)]
     *  menu_particles : 2.481s, ParticleBurst(40, particleTime 2.0) at (224,104), particle_fadeout easeout 1.5s
     *  menu_fadeout   : white, alpha 1 -> 0 (easeout 0.75s); at 2.481s alpha 0.4 -> 0 (linear 0.5s)
     * The buttons (screen navigation) are NOT part of any of these: they are static.
     */
    private static final float NAV_SLIDE_START = 1.5f;
    private static final float NAV_SLIDE_DURATION = 1.0f;
    private static final float NAV_SLIDE_DISTANCE = 500f;
    private static final float ART_MOVE_START = 1.0f;
    private static final float ART_RISE_DURATION = 1.75f;
    private static final float ART_ZOOM_DELAY = 0.75f;
    private static final float ART_ZOOM_DURATION = 1.5f;
    private static final float LOGO_START = 1.925f;
    private static final float LOGO_DURATION = 1.5f;
    private static final float LOGO_OFFSET = 300f;
    private static final float PARTICLE_START = 2.481f;
    /** First contact of the logo bounce (impact cue and particle burst). */
    private static final float LOGO_IMPACT = PARTICLE_START;
    private static final float LOGO_FALL_DURATION = LOGO_IMPACT - LOGO_START;
    private static final float PARTICLE_ORIGIN_X = 224f, PARTICLE_ORIGIN_Y = 104f;
    private static final float FADE_IN_DURATION = 0.75f;
    private static final float FLASH_ALPHA = 0.4f, FLASH_DURATION = 0.5f;
    /** Pink-dot field scroll: 100px per 3.0s on both axes (menu_bg_move / menu_bg_loop), float coordinates. */
    private static final float DOT_SCROLL_SPEED = 100f / 3f;
    private static final float DOT_TILE_PERIOD = 100f;
    private double dotScroll;
    private static final int MENU_PARTICLE_COUNT = 40;
    private static final float PARTICLE_LIFETIME = 1.5f;

    public DDLCMenu(Listener l, SlotProvider s, VnSettings st) { this.listener = l; this.slots = s; this.settings = st; this.screen = Screen.MAIN; this.ghostQuitAction = l::quit; }

    public Screen screen() { return screen; }
    public void setStatus(String s) { this.status = clampStatus(s); }
    private static String clampStatus(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder safe = new StringBuilder(Math.min(value.length(), MAX_STATUS_CODE_POINTS));
        int count = 0;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) {
                if (cp == '\n' || cp == '\r' || cp == '\t') cp = ' ';
                else continue;
            }
            if (count++ >= MAX_STATUS_CODE_POINTS) { safe.append('…'); break; }
            safe.appendCodePoint(cp);
        }
        return safe.toString();
    }
    public void setTheme(MenuTheme t) {
        this.theme = t == null ? MenuTheme.defaults() : t;
        presentationAssetsWarmed = false;
    }
    public MenuTheme theme() { return theme; }
    public void setActTwo(boolean value) { actTwo = value; }
    public boolean isActTwo() { return actTwo; }
    /** Act 4 main menu keeps the three club members and omits Monika entirely. */
    public void setMonikaVisible(boolean value) { monikaVisible = value; }
    public boolean isMonikaVisible() { return monikaVisible; }
    public void setGameMenuContext(boolean value) { gameMenuContext = value; }
    public boolean isGameMenuContext() { return gameMenuContext; }
    public void setGlitchNewGame(boolean value) { glitchNewGame = value; }
    public void setGhostMenu(boolean value) {
        ghostMenu = value;
        ghostQuitRequested = false;
        clock = 0;
        focus = 0;
        hx = hy = -1;
    }
    public boolean isGhostMenu() { return ghostMenu; }
    public void setGhostQuitAction(Runnable action) { ghostQuitAction = action == null ? listener::quit : action; }
    /** Called after the startup screen has already faded in the menu backdrop. */
    public void markStartupBackgroundVisible() { startupBackgroundVisible = true; }
    public void setAudioHooks(Runnable hover, Runnable select) {
        hoverSound = hover == null ? () -> {} : hover;
        selectSound = select == null ? () -> {} : select;
    }
    public void show(Screen s) {
        history.clear(); focusHistory.clear(); screen = s; focus = 0;
        if (s == Screen.MAIN) {
            clock = 0;
            startupBackgroundVisible = false;
            ghostQuitRequested = false;
            logoImpactPlayed = false;
        }
    }
    /** Переход на экран: запоминаем экран и позицию подсветки, чтобы «Назад» вернул на ту же кнопку. */
    private void go(Screen s) { history.push(screen); focusHistory.push(focus); screen = s; focus = 0; }
    /** Open a save/load/settings page while preserving the game pause screen as Back target. */
    public void openSubscreen(Screen s) {
        if (s == null || s == Screen.MAIN || s == Screen.PAUSE) return;
        go(s);
    }
    public boolean back() {
        if (ghostMenu) return true;
        if (screen == Screen.MAIN) return false;
        if (!history.isEmpty()) { screen = history.pop(); focus = focusHistory.isEmpty() ? 0 : focusHistory.pop(); return true; }
        if (gameMenuContext || screen == Screen.PAUSE || screen == Screen.HISTORY) { listener.resume(); return true; }
        screen = Screen.MAIN; focus = 0; return true;
    }

    public void update(double dt) {
        // A DDLC intro starts at t=0 only after its textures and local font atlases
        // have been resolved on the render thread. The first client tick may happen
        // before Screen.render(), so never consume intro time during that gap.
        double previous = clock;
        // The dot field scrolls on a plain float accumulator (also while paused in game_menu).
        dotScroll += DOT_SCROLL_SPEED * Math.max(0.0, Double.isFinite(dt) ? dt : 0.0);
        if (dotScroll > 1.0e6) dotScroll %= DOT_TILE_PERIOD;
        if (!theme.hasDdlcPresentation() || presentationAssetsWarmed)
            clock += Math.max(0.0, dt);
        if (screen == Screen.MAIN && theme.hasDdlcPresentation()
                && !logoImpactPlayed && previous < LOGO_IMPACT && clock >= LOGO_IMPACT) {
            logoImpactPlayed = true;
            // Use the theme's locally supplied menu impact/select cue. The engine does
            // not package or substitute a copyrighted voice recording.
            selectSound.run();
        }
        if (ghostMenu && screen == Screen.MAIN && !ghostQuitRequested && clock >= 4.0) {
            ghostQuitRequested = true;
            ghostQuitAction.run();
        }
    }

    // ------------------------------------------------------------ клавиатура
    public void moveFocus(int delta) {
        if (ghostMenu) return;
        layout();
        if (buttons.isEmpty()) return;
        setFocus(Math.floorMod(focus + delta, buttons.size()));
    }
    public void activate() {
        if (ghostMenu) return;
        layout();
        if (focus >= 0 && focus < buttons.size()) { selectSound.run(); buttons.get(focus).action().run(); }
    }
    /** Для тестов и отладки: подписи кнопок текущего экрана и центр кнопки в виртуальных координатах. */
    public List<String> buttonLabels() { layout(); List<String> l = new ArrayList<>(); for (Button b : buttons) l.add(b.label()); return l; }
    public float[] buttonCenter(String label) {
        layout();
        for (Button b : buttons) if (b.label().equals(label)) return new float[]{b.x() + b.w() / 2f, b.y() + b.h() / 2f};
        return null;
    }
    public List<String> checkBoxLabels() { layout(); return checkBoxes.stream().map(CheckBox::label).toList(); }
    public float[] checkBoxCenter(String label) {
        layout();
        for (CheckBox check : checkBoxes) if (check.label().equals(label))
            return new float[]{check.x() + Math.min(check.width(), 90f) / 2f, check.y() + 14f};
        return null;
    }
    public List<String> sliderLabels() { layout(); return sliders.stream().map(Slider::label).toList(); }
    public int focusIndex() { return focus; }
    private void setFocus(int next) {
        if (next != focus) { focus = next; hoverSound.run(); }
    }

    // ------------------------------------------------------------ раскладка
    private void layout() {
        buttons = new ArrayList<>();
        sliders = new ArrayList<>();
        checkBoxes = new ArrayList<>();
        MenuTheme.Buttons th = theme.buttons();
        boolean text = th.style().equals("text");

        boolean fullPage = screen == Screen.SETTINGS || screen == Screen.HISTORY
                || screen == Screen.LOAD || screen == Screen.SAVE
                || (gameMenuContext && screen == Screen.HELP);
        if (fullPage) {
            Item help = originalButtonSet ? new Item("Help", () -> go(Screen.HELP)) : new Item("Minecraft", listener::returnToMinecraft);
            List<Item> nav = gameMenuContext
                    // In-game game_menu navigation.
                    ? List.of(new Item("History", listener::history), new Item("Save Game", () -> go(Screen.SAVE)),
                            new Item("Load Game", () -> go(Screen.LOAD)), new Item("Main Menu", listener::requestMain),
                            new Item("Settings", () -> go(Screen.SETTINGS)), help, new Item("Quit", listener::requestQuit))
                    // Title-screen Settings/Load pages share the game_menu frame with the title navigation set.
                    : List.of(new Item("New Game", listener::newGame), new Item("Load Game", () -> go(Screen.LOAD)),
                            new Item("Settings", () -> go(Screen.SETTINGS)), help, new Item("Quit", listener::requestQuit));
            for (int i = 0; i < nav.size(); i++)
                add(nav.get(i).label(), NAV_X, navY(nav.size(), i), 270, NAV_BUTTON_H, true, nav.get(i).run());
            add("Return", NAV_X, RETURN_Y, 270, NAV_BUTTON_H, true, gameMenuContext ? listener::resume : this::back);

            if (screen == Screen.SETTINGS) {
                layoutSettingsWidgets();
            } else if (screen == Screen.LOAD || screen == Screen.SAVE) {
                boolean save = screen == Screen.SAVE;
                // screens.rpy file_slots: grid 3x2 of 276x206 buttons, spacing 10, centred in the content frame (x 320..1260, y 130..690).
                float sw = 276, sh = 206, gx = 10, gy = 10, x0 = 790f - (3 * sw + 2 * gx) / 2f, y0 = 410f - (2 * sh + gy) / 2f;
                for (int i = 0; i < pageSize; i++) {
                    final int slot = slotPage * pageSize + i + 1;
                    if (slot > slots.slotCount()) break;
                    float sx = x0 + (i % 3) * (sw + gx), sy = y0 + (i / 3) * (sh + gy);
                    add("#" + slot, sx, sy, sw, sh, false, () -> {
                        if (save) listener.save(slot);
                        else if (!slots.info(slot).empty()) listener.load(slot);
                        else status = "Slot " + slot + " is empty";
                    });
                }
                // Page hbox: xalign 0.5, yalign 1.0, spacing 0; page_button borders (10,4,10,4), height 36.
                float pageW = 34f;
                float rowW = PAGE_COUNT * pageW;
                float px0 = 790f - rowW * 0.5f;
                for (int pg = 0; pg < PAGE_COUNT; pg++) {
                    final int page = pg;
                    add("p" + (pg + 1), px0 + pg * pageW, 690f - NAV_BUTTON_H, pageW, NAV_BUTTON_H, false, () -> slotPage = page);
                }
            }
            if (focus >= buttons.size()) focus = Math.max(0, buttons.size() - 1);
            return;
        }

        switch (screen) {
            case MAIN -> column(text, th, new Item(glitchNewGame ? glitchText12() : "New Game", listener::newGame),
                    new Item("Load Game", () -> go(Screen.LOAD)), new Item("Settings", () -> go(Screen.SETTINGS)),
                    originalButtonSet ? new Item("Help", () -> go(Screen.HELP)) : new Item("Minecraft", listener::returnToMinecraft),
                    new Item("Quit", listener::requestQuit));
            case PAUSE -> pauseColumn(text, th, new Item("Resume", listener::resume), new Item("History", listener::history),
                    new Item("Save", () -> go(Screen.SAVE)), new Item("Load", () -> go(Screen.LOAD)),
                    new Item("Settings", () -> go(Screen.SETTINGS)), new Item("Main Menu", listener::requestMain),
                    new Item("Minecraft", listener::returnToMinecraft), new Item("Quit", listener::requestQuit));
            case HELP -> add("Back", 60, 640, 200, 52, false, this::back);
            default -> { }
        }
        if (focus >= buttons.size()) focus = Math.max(0, buttons.size() - 1);
    }

    private void layoutSettingsWidgets() {
        // Display and Skip form two groups across the top row.
        checkBoxes.add(new CheckBox("Window", 435, 158, 125,
                () -> !listener.isFullscreen(), value -> { if (value) listener.setFullscreen(false); }));
        checkBoxes.add(new CheckBox("Fullscreen", 575, 158, 165,
                listener::isFullscreen, value -> { if (value) listener.setFullscreen(true); }));
        checkBoxes.add(new CheckBox("Unseen Text", 790, 158, 150,
                () -> settings.skipUnseen, value -> settings.skipUnseen = value));
        checkBoxes.add(new CheckBox("After Choices", 955, 158, 165,
                () -> settings.skipAfterChoices, value -> settings.skipAfterChoices = value));

        float leftX = 435f, rightX = 805f, sliderW = 350f;   // slider_slider xsize 350
        sliders.add(new Slider("Text Speed", leftX, 292f, sliderW,
                value -> settings.cps = Math.round(VnSettings.CPS_MIN + value * (VnSettings.CPS_MAX - VnSettings.CPS_MIN)),
                () -> (settings.cps - VnSettings.CPS_MIN) / (float) (VnSettings.CPS_MAX - VnSettings.CPS_MIN),
                () -> settings.cps + " cps"));
        sliders.add(new Slider("Auto-Forward Time", leftX, 422f, sliderW,
                value -> settings.autoForwardTime = VnSettings.AUTO_FORWARD_MIN + value * (VnSettings.AUTO_FORWARD_MAX - VnSettings.AUTO_FORWARD_MIN),
                () -> (settings.autoForwardTime - VnSettings.AUTO_FORWARD_MIN) / (VnSettings.AUTO_FORWARD_MAX - VnSettings.AUTO_FORWARD_MIN),
                () -> String.format(java.util.Locale.ROOT, "%.1f s", settings.autoForwardTime)));
        sliders.add(new Slider("Music Volume", rightX, 292f, sliderW,
                value -> settings.musicVolume = value, () -> settings.musicVolume,
                () -> Math.round(settings.musicVolume * 100) + "%"));
        sliders.add(new Slider("Sound Volume", rightX, 422f, sliderW,
                value -> settings.soundVolume = value, () -> settings.soundVolume,
                () -> Math.round(settings.soundVolume * 100) + "%"));
        add(settings.muteAll ? "Unmute All" : "Mute All", rightX, 520f, 230f, 40f, true,
                () -> settings.muteAll = !settings.muteAll);
    }

    private record Item(String label, Runnable run) {}

    /** Java-side equivalent of DDLC's glitchtext(12), refreshed several times per second. */
    private String glitchText12() {
        final String alphabet = "░▒▓█▙▚▞▛▜▝▗▖▫◆◇※۞╳╱╲";
        int frame = (int) Math.floor(clock * 7.0);
        StringBuilder out = new StringBuilder(12);
        long state = 0x9E3779B97F4A7C15L ^ (frame * 0xBF58476D1CE4E5B9L);
        for (int i = 0; i < 12; i++) {
            state ^= state >>> 12; state ^= state << 25; state ^= state >>> 27;
            int index = (int) Math.floorMod(state * 0x2545F4914F6CDD1DL, alphabet.length());
            out.append(alphabet.charAt(index));
        }
        return out.toString();
    }

    private void column(boolean text, MenuTheme.Buttons th, Item... items) {
        for (int i = 0; i < items.length; i++) {
            if (text) add(items[i].label(), NAV_X, navY(items.length, i), 360, NAV_BUTTON_H, true, items[i].run());
            else add(items[i].label(), 790, 190 + i * 82, 360, 62, false, items[i].run());
        }
    }

    /** Eight pause-menu actions fit inside the 720px canvas at the requested 42px rhythm. */
    private void pauseColumn(boolean text, MenuTheme.Buttons th, Item... items) {
        for (int i = 0; i < items.length; i++) {
            float y = 260f + i * 42f;
            if (text) add(items[i].label(), th.x(), y, 360, 36, true, items[i].run());
            else add(items[i].label(), 790, y, 360, 36, false, items[i].run());
        }
    }
    private void add(String label, float x, float y, float w, float h, boolean text, Runnable r) { buttons.add(new Button(label, x, y, w, h, text, r)); }

    // ------------------------------------------------------------ мышь
    public void mouseMoved(Stage st, float sx, float sy) {
        if (ghostMenu) return;
        hx = st.vx(sx); hy = st.vy(sy);
        if (dragging != null) { applySlider(dragging, hx); return; }
        layout();
        for (int i = 0; i < buttons.size(); i++) if (buttons.get(i).hit(hx, hy)) { setFocus(i); break; }
    }
    public boolean press(Stage st, float sx, float sy) {
        if (ghostMenu) return true;
        float vx = st.vx(sx), vy = st.vy(sy); hx = vx; hy = vy;
        layout();
        for (CheckBox check : checkBoxes) if (check.hit(vx, vy)) {
            check.set().accept(!check.get().get());
            listener.settingsChanged();
            return true;
        }
        for (Slider s : sliders) if (s.hit(vx, vy)) { dragging = s; applySlider(s, vx); return true; }
        for (int i = 0; i < buttons.size(); i++) if (buttons.get(i).hit(vx, vy)) {
            setFocus(i); selectSound.run(); buttons.get(i).action().run();
            if (screen == Screen.SETTINGS || screen == Screen.PAUSE) listener.settingsChanged();
            return true;
        }
        return false;
    }
    /** Continue dragging a slider while a pointer capture is active. */
    public void mouseDragged(Stage st, float sx, float sy) {
        if (ghostMenu || dragging == null) return;
        float vx = st.vx(sx);
        hx = vx;
        hy = st.vy(sy);
        applySlider(dragging, vx);
    }

    public void release() { if (dragging != null) { dragging = null; listener.settingsChanged(); } }
    private void applySlider(Slider s, float vx) {
        float t = Math.max(0, Math.min(1, (vx - s.x()) / s.w()));
        s.set().accept(t);
    }

    // ------------------------------------------------------------ рендер
    public void render(RenderBackend b, Stage st) {
        if (screen == Screen.MAIN && theme.hasDdlcPresentation()) warmPresentationAssets(b);
        if (ghostMenu && screen == Screen.MAIN && actTwo) {
            renderGhostMenu(b, st);
            return;
        }
        layout();
        boolean fullGameMenuPage = (gameMenuContext && screen != Screen.MAIN)
                || screen == Screen.SETTINGS || screen == Screen.HISTORY
                || screen == Screen.LOAD || screen == Screen.SAVE;
        if (fullGameMenuPage) {
            renderGameMenuFrame(b, st);
            renderGameMenuTitle(b, st);
            renderGameMenuNavigation(b, st);
            if (screen == Screen.SETTINGS || (screen == Screen.PAUSE && gameMenuContext)) renderGameSettings(b, st);
            else if (screen == Screen.LOAD || screen == Screen.SAVE) renderSlots(b, st);
            else if (screen == Screen.HELP) renderHelp(b, st);
            if (!status.isEmpty()) Draw.text(b, st, status, 410, 690, 18, Theme.TEXT_SOFT, false, false, false);
            return;
        }

        boolean mainLike = screen == Screen.MAIN || screen == Screen.PAUSE;
        boolean actTwoMain = screen == Screen.MAIN && actTwo;
        boolean themed;
        if (actTwoMain) {
            themed = renderBackground(b, st);
            renderLayers(b, st);
            renderDdlcPresentation(b, st, true);
        } else {
            themed = renderBackground(b, st);
            if (screen == Screen.MAIN) {
                renderLayers(b, st);
                if (theme.hasDdlcPresentation()) renderDdlcPresentation(b, st);
            }
        }
        if (screen == Screen.PAUSE) renderPauseOverlay(b, st);
        if (mainLike) {
            if (!themed && !theme.hasDdlcPresentation()) {
                Draw.text(b, st, "DokiCraft", 60, 130, 70, Theme.WHITE, true, false, true);
                Draw.text(b, st, screen == Screen.MAIN ? "a visual-novel engine" : "Game menu", 66, 214, 24, Theme.WHITE, false, true, true);
            }
        } else {
            String title = switch (screen) { case LOAD -> "Load Game"; case SAVE -> "Save Game"; case HELP -> "Help"; case HISTORY -> "History"; default -> "Settings"; };
            if (boldMenuFont() != null) Draw.centeredWithFont(b, st, boldMenuFont(), title, 640, 60, 54, Theme.PINK_DARK, true, true);
            else Draw.centered(b, st, title, 640, 60, 54, Theme.PINK_DARK, true, true);
        }
        if (screen == Screen.LOAD || screen == Screen.SAVE) renderSlots(b, st);
        else if (screen == Screen.HELP) renderHelp(b, st);
        else {
            float fade = menuButtonAlpha();
            for (int i = 0; i < buttons.size(); i++) {
                Button bt = buttons.get(i); boolean active = i == focus || bt.hit(hx, hy);
                if (bt.text()) drawTextButton(b, st, bt, active, fade, 0f);
                else drawBoxButton(b, st, bt, active, 0f);
            }
        }
        if (screen == Screen.SETTINGS) renderSliders(b, st);
        if (!status.isEmpty()) Draw.text(b, st, status, 24, 690, 18, Theme.TEXT_SOFT, false, false, false);
    }

    /**
     * Large pink polka dots for every game_menu page (Settings, History, Save, Load, pause).
     * They drift up and left at DOT_SCROLL_SPEED px/s using float coordinates accumulated
     * from the frame delta, so the motion is continuous (also while the game is paused).
     * Textures are sampled with GL_LINEAR; the procedural fallback is anti-aliased.
     */
    private void renderScrollingDots(RenderBackend b, Stage st) {
        float wrapped = (float) (dotScroll % DOT_TILE_PERIOD);
        MenuTheme.Background bg = theme.background();
        if (bg != null && bg.image() != null) {
            int[] sz = b.imageSize(bg.image());
            if (sz != null && sz.length > 1 && sz[0] > 0 && sz[1] > 0) {
                float yBase = -Math.min(500f, Math.max(0f, sz[1] - st.vh() - DOT_TILE_PERIOD));
                b.image(bg.image(), st.x(-wrapped), st.y(yBase - wrapped), sz[0] * st.scale(), sz[1] * st.scale(), 1f);
                return;
            }
        }
        // Procedural pattern: period 100 on both axes, so wrapping at 100 is seamless.
        float cell = DOT_TILE_PERIOD * 2f;
        float shift = (float) (dotScroll % cell);
        for (float cy = -cell + 0f - shift; cy < st.vh() + cell; cy += cell) {
            for (float cx = -cell - shift; cx < st.vw() + cell; cx += cell) {
                smoothDot(b, st, cx + 40f, cy + 40f, 60f, 0xFFFFE6F4);
                smoothDot(b, st, cx + 40f + cell * 0.5f, cy + 40f + cell * 0.5f, 60f, 0xFFFFE6F4);
            }
        }
    }

    /** Anti-aliased filled circle: 1-physical-pixel scanlines with fractional edge coverage. */
    private void smoothDot(RenderBackend b, Stage st, float cx, float cy, float r, int argb) {
        float scale = st.scale();
        if (cx + r < 0 || cx - r > st.vw() || cy + r < 0 || cy - r > st.vh()) return;
        float step = 1f / Math.max(1f, scale);
        for (float dy = -r; dy < r; dy += step) {
            float yy = dy + step * 0.5f;
            float half = (float) Math.sqrt(Math.max(0f, r * r - yy * yy));
            if (half <= 0f) continue;
            Draw.rect(b, st, cx - half, cy + dy, half * 2f, step, argb);
            // Soft 1px rim on both sides.
            int rim = Draw.withAlpha(argb, 0.5f);
            Draw.rect(b, st, cx - half - step, cy + dy, step, step, rim);
            Draw.rect(b, st, cx + half, cy + dy, step, step, rim);
        }
    }

    private void renderGameMenuFrame(RenderBackend b, Stage st) {
        // DDLC game_menu: pink-dot field and the left pink crescent/navigation rail.
        Draw.rect(b, st, 0, 0, st.vw(), st.vh(), 0xFFFFFFFF);
        renderScrollingDots(b, st);
        boolean overlay = false;
        for (String candidate : List.of("gui/overlay/game_menu.png", "gui/overlay/main_menu.png")) {
            int[] size = b.imageSize(candidate);
            if (size != null && size.length > 1 && size[0] > 0 && size[1] > 0) {
                b.image(candidate, st.x(0), st.y(0), st.vw() * st.scale(), st.vh() * st.scale(), 1f);
                overlay = true;
                break;
            }
        }
        if (!overlay) {
            Draw.rect(b, st, 0, 0, 350, 720, 0xFFF3B5D0);
            Draw.rect(b, st, 350, 0, 14, 720, 0xFFD98AAF);
            for (float y = -40; y < 800; y += 84) {
                float dx = (float) Math.sqrt(Math.max(0, 175f * 175f - (y - 360f) * (y - 360f)));
                Draw.rect(b, st, 350f - dx, y, dx * 2f, 3f, 0x44FFFFFF);
            }
        }
    }

    private void renderGameMenuTitle(RenderBackend b, Stage st) {
        String title = switch (screen) {
            case HISTORY -> "History"; case SAVE -> "Save Game"; case LOAD -> "Load Game";
            case HELP -> "Help"; default -> "Settings";
        };
        String face = boldMenuFont();
        if (face != null) b.textOutlinedWithFont(face, title, st.x(50), st.y(60f - 38f / 2f),
                38f * st.scale(), 0xFFFFFFFF, NAV_IDLE_OUTLINE, true, false, 1f, TITLE_OUTLINE_PX * st.scale());
        else Draw.text(b, st, title, 55, 45, 42, 0xFF6D3B55, true, false, false);
    }

    private void renderGameMenuNavigation(RenderBackend b, Stage st) {
        for (Button bt : buttons) {
            if (bt.label().startsWith("#") || bt.label().matches("p[1-9]") || bt.label().equals("Mute All") || bt.label().equals("Unmute All")) continue;
            boolean active = bt.hit(hx, hy);
            drawTextButton(b, st, bt, active);
        }
    }

    private void renderGameSettings(RenderBackend b, Stage st) {
        drawSettingsHeading(b, st, "Display", 435f, 112f);
        drawSettingsHeading(b, st, "Skip", 790f, 112f);
        for (CheckBox check : checkBoxes) {
            float iconSize = 30f;
            String icon = check.get().get() ? "gui/button/check_selected_foreground.png"
                    : "gui/button/check_foreground.png";
            int[] dimensions = b.imageSize(icon);
            if (dimensions != null) {
                b.image(icon, st.x(check.x()), st.y(check.y()), iconSize * st.scale(), iconSize * st.scale(), 1f);
            } else {
                Draw.text(b, st, check.get().get() ? "X" : "□", check.x() + 2f, check.y(), 25f, 0xFFBB5599, true, false, false);
            }
            drawOptionLabel(b, st, check.label(), check.x() + 38f, check.y() + 4f, 19f);
        }
        renderSliders(b, st);
        String mute = settings.muteAll ? "Unmute All" : "Mute All";
        for (Button button : buttons) {
            if (!button.label().equals("Mute All") && !button.label().equals("Unmute All")) continue;
            boolean active = button.hit(hx, hy) || (button.label().equals("Unmute All") && settings.muteAll);
            float size = 19f * st.scale();
            float textWidth = b.textWidthWithFont(HALOGEN_FONT, mute, size, false, false);
            float tx = st.x(button.x() + (button.w() - textWidth / st.scale()) * 0.5f);
            b.textWithFont(HALOGEN_FONT, mute, tx, st.y(button.y() + 8f), size,
                    active ? 0xFFBB5599 : 0xFF514A50, false, false, false);
        }
        Draw.text(b, st, "v1.1.1", 1130, 690, 16, 0xFF8A7181, false, false, false);
    }

    private void drawSettingsHeading(RenderBackend b, Stage st, String text, float x, float y) {
        String font = boldMenuFont();
        if (font != null) b.textOutlinedWithFont(font, text, st.x(x), st.y(y), 24f * st.scale(),
                0xFFFFFFFF, NAV_IDLE_OUTLINE, true, false, 1f, PREF_LABEL_OUTLINE_PX * st.scale());
        else Draw.text(b, st, text, x, y, 24f, 0xFFFFFFFF, true, false, false);
    }

    private void drawOptionLabel(RenderBackend b, Stage st, String text, float x, float y, float size) {
        b.textWithFont(HALOGEN_FONT, text, st.x(x), st.y(y), size * st.scale(),
                0xFF514A50, false, false, false);
    }

    /** White, buttonless Act 2 ghost menu followed by a brief Monika close-up. */
    private void renderGhostMenu(RenderBackend b, Stage st) {
        b.fill(0, 0, b.width(), b.height(), 0xFFFFFFFF);
        if (clock < 4.0) {
            drawGhostArt(b, st, "gui/menu_art_s_ghost.png", 170f, 380f, 1f);
            drawGhostArt(b, st, "gui/menu_art_m_ghost.png", 480f, 380f, 1f);
            drawGhostArt(b, st, "gui/menu_art_n_ghost.png", 800f, 380f, 1f);
            drawGhostArt(b, st, "gui/menu_art_y_ghost.png", 1110f, 380f, 1f);
        } else {
            float t = Draw.easeOutCubic((float) ((clock - 4.0) / 0.65));
            int[] size = b.imageSize("gui/menu_art_m_ghost.png");
            if (size != null && size[0] > 0 && size[1] > 0) {
                float height = 700f + 1750f * t;
                float width = height * size[0] / (float) size[1];
                // Keep the face anchor near screen center as the monochrome portrait
                // rapidly scales beyond the viewport.
                float y = 360f - height * 0.18f;
                b.image("gui/menu_art_m_ghost.png", st.x(640f - width * 0.5f), st.y(y),
                        width * st.scale(), height * st.scale(), 1f);
            }
        }
    }

    private static void drawCover(RenderBackend b, Stage st, String path, float alpha) {
        int[] size = b.imageSize(path);
        if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) return;
        float fit = Math.max(st.vw() / (float) size[0], st.vh() / (float) size[1]);
        float width = size[0] * fit, height = size[1] * fit;
        b.image(path, st.x((st.vw() - width) * 0.5f), st.y((st.vh() - height) * 0.5f),
                width * st.scale(), height * st.scale(), alpha);
    }

    private static void drawGhostArt(RenderBackend b, Stage st, String path, float centerX,
                                     float targetHeight, float alpha) {
        int[] size = b.imageSize(path);
        if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) return;
        float height = targetHeight;
        float width = height * size[0] / (float) size[1];
        b.image(path, st.x(centerX - width * 0.5f), st.y(720f - height),
                width * st.scale(), height * st.scale(), alpha);
    }

    /**
     * Resolve all menu textures and the configured local font before the intro clock
     * is allowed to advance. TextureCache.imageSize() decodes and registers the dynamic
     * GPU texture synchronously on the render thread; FabricRenderBackend.begin() has
     * already warmed its base TTF atlases before this call.
     */
    private void warmPresentationAssets(RenderBackend b) {
        if (presentationAssetsWarmed) return;
        if (theme.background() != null && theme.background().image() != null)
            b.imageSize(theme.background().image());
        for (MenuTheme.Layer layer : theme.layers()) b.imageSize(layer.image());
        for (MenuTheme.CharacterArt character : theme.characters()) b.imageSize(character.image());
        if (theme.logo() != null) b.imageSize(theme.logo());
        if (theme.particle() != null) b.imageSize(theme.particle());
        if (theme.font() != null && !theme.font().isBlank())
            b.textWidthWithFont(theme.font(), "Doki Doki!", 40f, true, false);
        presentationAssetsWarmed = true;
    }

    /** Test/diagnostic accessors for the startup barrier and deterministic intro timeline. */
    public double presentationClock() { return clock; }
    public boolean presentationAssetsWarmed() { return presentationAssetsWarmed; }
    public float navigationSlideOffsetForTest() { return menuNavSlideOffset(); }
    /** menu_logo_move yoffset (-300 before 1.925s, easein_bounce to 0 over 1.5s). */
    public float logoYForTest() {
        if (clock < LOGO_START) return -LOGO_OFFSET;
        return -LOGO_OFFSET * (1f - (float) dev.dokicraft.renpy.AtlProgram.warp("easein_bounce", (clock - LOGO_START) / LOGO_DURATION));
    }

    /** Intro timeline: see the menu_* ATL summary above (bg, art 1.0s, nav 1.5s, logo 1.925s, flash 2.481s). */
    private void renderDdlcPresentation(RenderBackend b, Stage st) { renderDdlcPresentation(b, st, false); }

    /** One girl of the main menu: image, resting centre, resting zoom and the menu_art_move(z, x, z2) arguments. */
    private record ArtSpec(String file, float xcenter, float ycenter, float zoom, float moveZ, float moveX, float moveZoom) {}

    private static ArtSpec artSpec(String normalizedImage, boolean actTwo) {
        if (normalizedImage.endsWith("menu_art_y.png")) return new ArtSpec("menu_art_y", 600, 335, 0.60f, 0.54f, 600, 0.60f);
        if (normalizedImage.endsWith("menu_art_n.png")) return new ArtSpec("menu_art_n", 750, 385, 0.58f, 0.58f, 750, 0.58f);
        if (normalizedImage.endsWith("menu_art_s_break.png") || (actTwo && normalizedImage.endsWith("menu_art_s.png")))
            return new ArtSpec("menu_art_s_glitch", 470, 600, 0.68f, 0.8f, 470, 0.8f);
        if (normalizedImage.endsWith("menu_art_s.png")) return new ArtSpec("menu_art_s", 510, 500, 0.68f, 0.68f, 510, 0.68f);
        if (normalizedImage.endsWith("menu_art_m.png") || normalizedImage.endsWith("menu_art_m_ghost.png"))
            return new ArtSpec("menu_art_m", 1000, 640, 1.0f, 1.0f, 1000, 1.0f);
        return null;
    }

    private void drawMenuArt(RenderBackend b, Stage st, String image, ArtSpec spec) {
        int[] size = b.imageSize(image);
        if (size == null || size[0] <= 0 || size[1] <= 0) return;
        float z = spec.moveZ(), z2 = spec.moveZoom();
        float yoffset = 1200f * z, xoffset = (740f - spec.moveX()) * z * 0.5f, zoom = z2 * 0.75f;
        if (clock >= ART_MOVE_START) {
            double t = clock - ART_MOVE_START;
            yoffset = 1200f * z * (1f - (float) dev.dokicraft.renpy.AtlProgram.warp("ease", t / ART_RISE_DURATION));
            double zt = (t - ART_ZOOM_DELAY) / ART_ZOOM_DURATION;
            float k = (float) dev.dokicraft.renpy.AtlProgram.warp("ease", zt);   // clamped to 0..1 by warp
            zoom = z2 * 0.75f + (z2 - z2 * 0.75f) * k;
            xoffset = (740f - spec.moveX()) * z * 0.5f * (1f - k);
        }
        float w = size[0] * zoom, h = size[1] * zoom;
        float x = spec.xcenter() + xoffset - w / 2f, y = spec.ycenter() + yoffset - h / 2f;
        b.image(image, st.x(x), st.y(y), w * st.scale(), h * st.scale(), 1f);
    }

    private void renderDdlcPresentation(RenderBackend b, Stage st, boolean actTwoPresentation) {
        List<MenuTheme.CharacterArt> ordered = new ArrayList<>(theme.characters());
        ordered.sort(java.util.Comparator.comparingInt(art -> characterMenuOrder(art.image())));
        // Original z-order (screen main_menu): Yuri, Natsuki, ... logo, Sayori, Monika, white fade.
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) renderMenuLogo(b, st);
            for (MenuTheme.CharacterArt art : ordered) {
                String image = art.image();
                String normalized = normalizeMenuPath(image);
                int order = characterMenuOrder(normalized);
                if ((pass == 0) != (order <= 1)) continue;
                boolean monikaSlot = normalized.endsWith("menu_art_m.png") || normalized.endsWith("menu_art_m_ghost.png");
                if (!monikaVisible && monikaSlot) continue;
                boolean sayoriSlot = normalized.endsWith("menu_art_s.png");
                if (actTwoPresentation && sayoriSlot) image = "gui/menu_art_s_break.png";
                ArtSpec spec = artSpec(normalizeMenuPath(image), actTwoPresentation);
                if (spec == null) continue;
                drawMenuArt(b, st, image, spec);
            }
        }
        renderMenuParticles(b, st);
        renderMenuFade(b, st);
    }

    /** menu_logo: xcenter 240, ycenter 120, zoom 0.60; yoffset -300 until 1.925s, then easein_bounce 1.5s. */
    private void renderMenuLogo(RenderBackend b, Stage st) {
        if (theme.logo() == null) return;
        int[] size = b.imageSize(theme.logo());
        if (size == null || size[0] <= 0 || size[1] <= 0) return;
        float yoffset = -LOGO_OFFSET;
        if (clock >= LOGO_START)
            yoffset = -LOGO_OFFSET * (1f - (float) dev.dokicraft.renpy.AtlProgram.warp("easein_bounce", (clock - LOGO_START) / LOGO_DURATION));
        float w = size[0] * 0.60f, h = size[1] * 0.60f;
        b.image(theme.logo(), st.x(240f - w / 2f), st.y(120f + yoffset - h / 2f), w * st.scale(), h * st.scale(), 1f);
    }

    /** menu_fade: a white sheet; alpha 1 -> 0 (easeout 0.75s), then a 0.4 flash at 2.481s fading out over 0.5s. */
    private void renderMenuFade(RenderBackend b, Stage st) {
        float alpha = 0f;
        if (clock < FADE_IN_DURATION)
            alpha = 1f - (float) dev.dokicraft.renpy.AtlProgram.warp("easeout", clock / FADE_IN_DURATION);
        else if (clock >= PARTICLE_START && clock < PARTICLE_START + FLASH_DURATION)
            alpha = FLASH_ALPHA * (1f - (float) ((clock - PARTICLE_START) / FLASH_DURATION));
        if (alpha > 0.002f) Draw.rect(b, st, 0, 0, st.vw(), st.vh(), (Math.round(alpha * 255f) << 24) | 0xFFFFFF);
    }

    private static String normalizeMenuPath(String image) {
        return image == null ? "" : image.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
    }

    private static int characterMenuOrder(String image) {
        String normalized = normalizeMenuPath(image);
        if (normalized.endsWith("menu_art_y.png")) return 0; // Yuri: back
        if (normalized.endsWith("menu_art_n.png")) return 1;
        if (normalized.endsWith("menu_art_s.png") || normalized.endsWith("menu_art_s_break.png")) return 2;
        if (normalized.endsWith("menu_art_m.png") || normalized.endsWith("menu_art_m_ghost.png")) return 3;
        return 4;
    }

    private static float easeOutBack(float t) {
        t = Draw.clamp01(t);
        float c1 = 1.70158f, c3 = c1 + 1f;
        float u = t - 1f;
        return 1f + c3 * u * u * u + c1 * u * u;
    }

    private static float easeOutQuart(float t) {
        t = Draw.clamp01(t);
        float u = 1f - t;
        return 1f - u * u * u * u;
    }

    private static float easeOutQuint(float t) {
        t = Draw.clamp01(t);
        float u = 1f - t;
        return 1f - u * u * u * u * u;
    }

    private static float easeOutBounce(float t) {
        t = Draw.clamp01(t);
        float n1 = 7.5625f, d1 = 2.75f;
        if (t < 1f / d1) return n1 * t * t;
        if (t < 2f / d1) { t -= 1.5f / d1; return n1 * t * t + 0.75f; }
        if (t < 2.5f / d1) { t -= 2.25f / d1; return n1 * t * t + 0.9375f; }
        t -= 2.625f / d1;
        return n1 * t * t + 0.984375f;
    }

    private void renderMenuParticles(RenderBackend b, Stage st) {
        if (theme.particle() == null) return;
        float age = (float) (clock - PARTICLE_START);
        if (age < 0f || age >= PARTICLE_LIFETIME) return;
        int[] size = b.imageSize(theme.particle());
        if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) return;
        float base = Math.max(16f, Math.min(28f, Math.min(size[0], size[1])));
        float progress = Draw.clamp01(age / PARTICLE_LIFETIME);
        float fade = 1f - (float) dev.dokicraft.renpy.AtlProgram.warp("easeout", progress);   // particle_fadeout
        float centerX = PARTICLE_ORIGIN_X;   // ParticleBurst origin from menu_particles (xpos 224, ypos 104)
        float centerY = PARTICLE_ORIGIN_Y;
        for (int i = 0; i < MENU_PARTICLE_COUNT; i++) {
            float r0 = particleRandom(i, 0x31);
            float r1 = particleRandom(i, 0x67);
            float r2 = particleRandom(i, 0x9B);
            float r3 = particleRandom(i, 0xD5);
            float radius = 12f * (float) Math.sqrt(r0); // a point burst, as ParticleBurst(explodeTime=0)
            float initialAngle = (float) (r1 * Math.PI * 2.0);
            float x0 = centerX + (float) Math.cos(initialAngle) * radius;
            float y0 = centerY + (float) Math.sin(initialAngle) * radius;
            // A broad radial fan with a slight upward preference, like the logo impact burst.
            float angle = initialAngle * 0.72f + (float) (r2 * Math.PI * 0.56) - (float) (Math.PI * 0.28);
            float speed = 78f + 130f * r3;
            float x = x0 + (float) Math.cos(angle) * speed * age;
            float y = y0 + (float) Math.sin(angle) * speed * age + 54f * age * age;
            float scale = 0.4f + 0.6f * particleRandom(i, 0xE1);
            float particleSize = base * scale;
            float spin = (particleRandom(i, 0xA7) - 0.5f) * 720f;
            float rotation = Math.round((spin * age + initialAngle * 57.29578f) / 15f) * 15f;
            boolean drawn = b.imageTransformed(theme.particle(), st.x(x - particleSize * 0.5f),
                    st.y(y - particleSize * 0.5f), particleSize * st.scale(), particleSize * st.scale(),
                    fade, rotation, 1, 1, 0f);
            if (!drawn) b.image(theme.particle(), st.x(x - particleSize * 0.5f),
                    st.y(y - particleSize * 0.5f), particleSize * st.scale(), particleSize * st.scale(), fade);
        }
    }

    private static float particleRandom(int index, int salt) {
        long value = 0x9E3779B97F4A7C15L ^ ((long) (index + 1) * 0xBF58476D1CE4E5B9L)
                ^ ((long) salt * 0x94D049BB133111EBL);
        value ^= value >>> 30; value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27; value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return (value >>> 40) / (float) (1L << 24);
    }

    /** The in-game pause screen uses Ren'Py's dedicated overlay, with main-menu art as fallback. */
    private void renderPauseOverlay(RenderBackend b, Stage st) {
        for (String candidate : List.of("gui/overlay/game_menu.png", "gui/overlay/main_menu.png")) {
            int[] size = b.imageSize(candidate);
            if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) continue;
            b.image(candidate, st.x(0), st.y(0), st.vw() * st.scale(), st.vh() * st.scale(), 1f);
            return;
        }
        // A custom theme may supply only its configured left navigation panel.
        for (MenuTheme.Layer layer : theme.layers()) {
            int[] size = b.imageSize(layer.image());
            if (size == null || size[0] <= 0 || size[1] <= 0) continue;
            b.image(layer.image(), st.x(0), st.y(0), st.vw() * st.scale(), st.vh() * st.scale(), 1f);
            return;
        }
    }

    private boolean renderBackground(RenderBackend b, Stage st) {
        b.fill(0, 0, b.width(), b.height(), theme.bgColor());                        // закрывает и поля вокруг сцены
        MenuTheme.Background bg = theme.background();
        if (bg != null && bg.image() != null) {
            int[] sz = b.imageSize(bg.image());
            if (sz != null) {
                float drift = screen == Screen.MAIN ? (float) Math.sin(clock * 0.12) * theme.animation().backgroundDrift() : 0f;
                float alpha = screen == Screen.MAIN && theme.hasDdlcPresentation() && !startupBackgroundVisible
                        ? Draw.easeOutCubic((float) (clock / Math.max(0.01f, theme.animation().backgroundDuration()))) : 1f;
                switch (bg.mode()) {
                    case "menu" -> {
                        // Continuous, seamless diagonal scroll (never restarts); the intro
                        // rise of the field is eased in on top of it.
                        float wrapped = (float) (dotScroll % DOT_TILE_PERIOD);
                        float rise = Math.min(500f, Math.max(0f, sz[1] - st.vh() - DOT_TILE_PERIOD))
                                * (float) dev.dokicraft.renpy.AtlProgram.warp("ease_cubic", (clock - 0.65) / 2.5);
                        b.image(bg.image(), st.x(-wrapped), st.y(-wrapped - rise),
                                sz[0] * st.scale(), sz[1] * st.scale(), alpha);
                    }
                    case "cover" -> {
                        float s = Math.max(b.width() / (float) sz[0], b.height() / (float) sz[1]);
                        float w = sz[0] * s, h = sz[1] * s;
                        b.image(bg.image(), (b.width() - w) / 2f + drift * st.scale(), (b.height() - h) / 2f, w, h, alpha);
                    }
                    case "tile" -> {
                        float tw = sz[0] * st.scale(), th = sz[1] * st.scale();
                        if (tw >= 1 && th >= 1) {
                            float startX = st.ox() - (float) Math.ceil(st.ox() / tw) * tw + drift * st.scale(), startY = st.oy() - (float) Math.ceil(st.oy() / th) * th;
                            for (float y = startY; y < b.height(); y += th) for (float x = startX; x < b.width(); x += tw) b.image(bg.image(), x, y, tw, th, alpha);
                        }
                    }
                    default -> b.image(bg.image(), st.x(drift), st.y(0), st.vw() * st.scale(), st.vh() * st.scale(), alpha);
                }
                return true;
            }
        }
        proceduralBackground(b, st);
        return false;
    }

    /** Оригинальный фон: белый горошек, розовая боковая панель, кольцо для логотипа. */
    private void proceduralBackground(RenderBackend b, Stage st) {
        Draw.rect(b, st, 0, 0, 1280, 720, Theme.WHITE);
        float cell = 190, off = (float) (clock * 12 % cell);
        for (int r = -1; r < 5; r++) for (int c = -1; c < 8; c++) {
            float cx = 420 + c * cell + ((r & 1) * cell / 2) + off, cy = r * cell * 0.9f + off * 0.9f;
            dot(b, st, cx, cy, 52, Theme.PINK_LIGHT);
        }
        boolean mainLike = screen == Screen.MAIN || screen == Screen.PAUSE;
        if (mainLike) {
            Draw.rect(b, st, 0, 0, 400, 720, Theme.PINK_LIGHT);
            Draw.rect(b, st, 400, 0, 22, 720, Theme.PINK);
            Draw.rect(b, st, 0, 0, 400, 720, Draw.withAlpha(Theme.PINK, 0.35f));
            dot(b, st, 210, 150, 150, Theme.PINK); dot(b, st, 210, 150, 128, Theme.WHITE); dot(b, st, 210, 150, 112, Theme.PINK_LIGHT);
        }
    }
    private void dot(RenderBackend b, Stage st, float cx, float cy, float r, int argb) {
        for (float dy = -r; dy < r; dy += 4) {
            float half = (float) Math.sqrt(Math.max(0, r * r - (dy + 2) * (dy + 2)));
            Draw.rect(b, st, cx - half, cy + dy, half * 2, 4, argb);
        }
    }

    private void renderLayers(RenderBackend b, Stage st) {
        for (MenuTheme.Layer l : theme.layers()) {
            int[] sz = b.imageSize(l.image());
            if (sz == null) continue;
            float w = l.w() > 0 ? l.w() : l.h() > 0 ? l.h() * sz[0] / sz[1] : sz[0];
            float h = l.h() > 0 ? l.h() : l.w() > 0 ? l.w() * sz[1] / sz[0] : sz[1];
            float x = switch (l.anchorX()) { case "right" -> st.vw() - w + l.x(); case "center" -> (st.vw() - w) / 2f + l.x(); default -> l.x(); };
            float y = switch (l.anchorY()) { case "bottom" -> st.vh() - h + l.y(); case "center" -> (st.vh() - h) / 2f + l.y(); default -> l.y(); };
            float slideOffset = screen == Screen.MAIN && isMenuNavigationLayer(l.image())
                    ? menuNavSlideOffset() : 0f;
            b.image(l.image(), st.x(x + slideOffset), st.y(y), w * st.scale(), h * st.scale(), 1f);
        }
    }

    private float menuNavSlideOffset() {
        if (screen != Screen.MAIN || theme.layers().stream().noneMatch(layer -> isMenuNavigationLayer(layer.image())))
            return 0f;
        double t = (clock - NAV_SLIDE_START) / NAV_SLIDE_DURATION;
        float progress = (float) dev.dokicraft.renpy.AtlProgram.warp("easein_quint", t);
        return -NAV_SLIDE_DISTANCE * (1f - progress);
    }

    /** Alpha of the main-menu buttons: they do not travel with the arc, they only fade in. */
    private float menuButtonAlpha() {
        if (screen != Screen.MAIN || theme.layers().stream().noneMatch(layer -> isMenuNavigationLayer(layer.image())))
            return 1f;
        return 1f;   // navigation buttons are static in the original (no `at`), visible from the first frame
    }

    private static float easeOutExpo(float t) {
        t = Draw.clamp01(t);
        return t >= 1f ? 1f : 1f - (float) Math.pow(2.0, -10.0 * t);
    }

    private static boolean isMenuNavigationLayer(String image) {
        if (image == null) return false;
        String normalized = image.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        return normalized.endsWith("menu_nav.png") || normalized.contains("main_menu");
    }

    private String boldMenuFont() {
        // FabricRenderBackend resolves this case-insensitively and falls back to
        // Aller Bold/Regular only when the local Riffic face is absent.
        return FontRoles.pick("menu", RIFFIC_BOLD_FONT);
    }

    private static final int SLOT_CARD = 0xFFFFE6F4, SLOT_CARD_HOVER = 0xFFFFD4EC;
    /** slot_button_text: colour "#666" idle, gui.hover_color on hover; 14px Aller. */
    private static final int SLOT_TEXT = 0xFF666666, SLOT_TEXT_HOVER = 0xFFCC6699;

    private void renderSlots(RenderBackend b, Stage st) {
        boolean any = false;
        for (int i = 1; i <= slots.slotCount(); i++) if (!slots.info(i).empty()) { any = true; break; }
        // page_label (button xalign 0.5, ypadding 3): "Page N", black 28px Aller, no outline.
        drawAllerCentered(b, st, "Page " + (slotPage + 1), 790f, 130f + 3f, 28f, 0xFF000000);
        if (screen == Screen.LOAD && !any) Draw.centered(b, st, "No saved games found.", 790f, 572f, 20f, 0xFF9A7A8C, false, false);
        for (int i = 0; i < buttons.size(); i++) {
            Button bt = buttons.get(i); boolean active = i == focus || bt.hit(hx, hy);
            if (bt.label().matches("p[1-9]")) { drawPageNumber(b, st, bt, active); continue; }
            if (!bt.label().startsWith("#")) continue;
            int slot = Integer.parseInt(bt.label().substring(1));
            SlotInfo info = slots.info(slot);
            // gui/button/slot_idle_background.png | slot_hover_background.png, Frame(borders 10) over 276x206.
            String background = active ? "gui/button/slot_hover_background.png" : "gui/button/slot_idle_background.png";
            if (b.imageSize(background) != null) b.image(background, st.x(bt.x()), st.y(bt.y()), bt.w() * st.scale(), bt.h() * st.scale(), 1f);
            else Draw.rect(b, st, bt.x(), bt.y(), bt.w(), bt.h(), active ? SLOT_CARD_HOVER : SLOT_CARD);
            int textColor = active ? SLOT_TEXT_HOVER : SLOT_TEXT;
            // vbox inside borders 10: FileScreenshot (256x144, xalign 0.5), then FileTime / "empty slot", centred.
            float tx = bt.x() + 10f, ty = bt.y() + 10f;
            if (!info.empty()) {
                boolean drawn = info.thumbnail() != null
                        && b.image(info.thumbnail(), st.x(tx), st.y(ty), 256f * st.scale(), 144f * st.scale(), 1f);
                if (!drawn) Draw.rect(b, st, tx, ty, 256f, 144f, 0xFFF3C9E0);
            }
            drawAllerCentered(b, st, info.empty() ? "empty slot" : info.detail(), bt.x() + bt.w() / 2f, ty + 144f + 4f, 14f, textColor);
        }
    }

    private void drawAllerCentered(RenderBackend b, Stage st, String text, float cx, float y, float size, int argb) {
        float px = size * st.scale();
        float w = b.textWidthWithFont(ALLER_REGULAR_FONT, text, px, false, false);
        b.textWithFont(ALLER_REGULAR_FONT, text, st.x(cx) - w * 0.5f, st.y(y), px, argb, false, false, false);
    }

    private void drawPageNumber(RenderBackend b, Stage st, Button bt, boolean active) {
        int page = Integer.parseInt(bt.label().substring(1)) - 1;
        boolean current = page == slotPage;
        int color = current ? 0xFFBB5588 : active ? 0xFFCC6699 : 0xFFAAAAAA;   // selected / hover / idle colours
        drawAllerCentered(b, st, Integer.toString(page + 1), bt.x() + bt.w() * 0.5f, bt.y() + (bt.h() - 24f) / 2f, 24f, color);
    }

    private void drawHalogenCentered(RenderBackend b, Stage st, String text, float cx, float y, float size, int argb) {
        float px = size * st.scale();
        float w = b.textWidthWithFont(HALOGEN_FONT, text, px, false, false);
        b.textWithFont(HALOGEN_FONT, text, st.x(cx) - w * 0.5f, st.y(y), px, argb, false, false, false);
    }

    private void renderHelp(RenderBackend b, Stage st) {
        String[] lines = {
                "Click, Enter or Space — next line", "Right arrow — next line", "Ctrl (hold) — skip text",
                "Esc — game menu", "Right mouse button or H — hide/show interface",
                "Up / Down, Enter — move and choose in menus", "Mouse — choose answers and buttons"};
        for (int i = 0; i < lines.length; i++) Draw.centered(b, st, lines[i], 640, 170 + i * 56, 30, Theme.TEXT, false, false);
        for (int i = 0; i < buttons.size(); i++) drawBoxButton(b, st, buttons.get(i), i == focus || buttons.get(i).hit(hx, hy));
    }

    private void renderSliders(RenderBackend b, Stage st) {
        for (Slider slider : sliders) {
            float x = slider.x(), y = slider.y(), w = slider.w();
            drawSettingsHeading(b, st, slider.label(), x, y - 43f);
            drawOptionLabel(b, st, slider.valueText().get(), x + w - 58f, y - 34f, 17f);
            float t = Math.max(0f, Math.min(1f, slider.get().get()));
            boolean hovered = slider.hit(hx, hy) || dragging == slider;
            // style slider: ysize 18, base_bar Frame("gui/scrollbar/horizontal_poem_bar.png"), thumb gui/slider/horizontal_hover_thumb.png.
            String bar = "gui/scrollbar/horizontal_poem_bar.png", thumb = "gui/slider/horizontal_hover_thumb.png";
            float trackHeight = 18f;
            if (b.imageSize(bar) != null) b.image(bar, st.x(x), st.y(y), w * st.scale(), trackHeight * st.scale(), 1f);
            else Draw.rect(b, st, x, y + 5f, w, 8f, 0xFFF5DCE8);
            int[] thumbSize = b.imageSize(thumb);
            float thumbW = thumbSize != null ? thumbSize[0] : 30f, thumbH = thumbSize != null ? thumbSize[1] : 30f;
            float thumbX = x + (w - thumbW) * t;
            float thumbY = y + (trackHeight - thumbH) * 0.5f;
            if (thumbSize != null) b.image(thumb, st.x(thumbX), st.y(thumbY), thumbW * st.scale(), thumbH * st.scale(), 1f);
            else Draw.rect(b, st, thumbX + thumbW * 0.35f, y - 6f, thumbW * 0.3f, 18f, 0xFFBB5599);
        }
    }

    private void drawBoxButton(RenderBackend b, Stage st, Button bt, boolean active) {
        drawBoxButton(b, st, bt, active, 0f);
    }

    private void drawBoxButton(RenderBackend b, Stage st, Button bt, boolean active, float xOffset) {
        Draw.box(b, st, bt.x() + xOffset, bt.y(), bt.w(), bt.h(),
                active ? Theme.BUTTON_HOVER : Theme.BUTTON, Theme.BUTTON_BORDER, 3);
        float textX = bt.x() + xOffset + bt.w() / 2f;
        float textY = bt.y() + bt.h() / 2f - 15f;
        int edge = active ? 0xFFE188BE : 0xFFBB5599;
        String fontKey = boldMenuFont();
        float textWidth = fontKey == null ? Draw.width(b, st, bt.label(), 30, true, false)
                : b.textWidthWithFont(fontKey, bt.label(), 30 * st.scale(), true, false) / st.scale();
        float drawX = textX - textWidth * 0.5f;
        if (fontKey != null) b.textOutlinedWithFont(fontKey, bt.label(), st.x(drawX), st.y(textY),
                30 * st.scale(), 0xFFFFFFFF, edge, true, false, 1f, MENU_OUTLINE_PX * st.scale());
        else {
            float d = 30f / 22f;
            for (int ox = -1; ox <= 1; ox++) for (int oy = -1; oy <= 1; oy++)
                if (ox != 0 || oy != 0) Draw.text(b, st, bt.label(), drawX + ox * d, textY + oy * d,
                        30, edge, true, false, false);
            Draw.text(b, st, bt.label(), drawX, textY, 30, 0xFFFFFFFF, true, false, false);
        }
    }

    /** Text navigation labels use native Riffic Free Bold and the original heavy 4px pink outline (#bb5599, #e188be on hover). */
    private void drawTextButton(RenderBackend b, Stage st, Button bt, boolean active) {
        drawTextButton(b, st, bt, active, 1f, 0f);
    }

    private void drawTextButton(RenderBackend b, Stage st, Button bt, boolean active, float alpha, float xOffset) {
        MenuTheme.Buttons th = theme.buttons();
        float size = NAV_TEXT_SIZE, y = bt.y() + (bt.h() - size) / 2f;
        int outline = active ? NAV_HOVER_OUTLINE : NAV_IDLE_OUTLINE;
        String fontKey = boldMenuFont();
        if (fontKey != null) {
            b.textOutlinedWithFont(fontKey, bt.label(), st.x(bt.x() + xOffset), st.y(y),
                    size * st.scale(), 0xFFFFFFFF, outline, true, false, alpha, MENU_OUTLINE_PX * st.scale());
        } else {
            float sx = st.x(bt.x() + xOffset), sy = st.y(y), ss = size * st.scale();
            float d = Math.max(0.75f, ss / 22f);
            int stroke = Draw.withAlpha(outline, alpha);
            int fill = Draw.withAlpha(0xFFFFFFFF, alpha);
            for (int ox = -1; ox <= 1; ox++) for (int oy = -1; oy <= 1; oy++)
                if (ox != 0 || oy != 0) b.text(bt.label(), sx + ox * d, sy + oy * d, ss, stroke, true, false, false);
            b.text(bt.label(), sx, sy, ss, fill, true, false, false);
        }
    }
    private static String trim(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 1) + "…"; }
}
