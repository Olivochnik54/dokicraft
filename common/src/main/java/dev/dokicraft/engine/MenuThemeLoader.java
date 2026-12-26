package dev.dokicraft.engine;

import dev.dokicraft.renderer.MenuTheme;
import dev.dokicraft.renderer.Theme;
import dev.dokicraft.renpy.Py;
import dev.dokicraft.resources.ResourceProvider;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

/** Читает пользовательскую тему или автоматически собирает тему DDLC из реально найденных ресурсов. */
public final class MenuThemeLoader {
    public static final List<String> FILES = List.of("menu-theme.json", "dokicraft/menu-theme.json");
    private static final Set<String> MODES = Set.of("stretch", "cover", "tile", "menu");
    private static final Set<String> STYLES = Set.of("text", "box");
    private static final Set<String> AX = Set.of("left", "center", "right"), AY = Set.of("top", "center", "bottom");

    public static MenuTheme load(ResourceProvider res, Consumer<String> log) {
        for (String f : FILES) {
            Optional<byte[]> data = res.read(f);
            if (data.isEmpty()) continue;
            try {
                MenuTheme t = parse(new String(data.get(), StandardCharsets.UTF_8));
                log.accept("Menu theme loaded: " + f);
                return t;
            } catch (RuntimeException e) {
                log.accept("Menu theme " + f + " is invalid (" + e.getMessage() + ") — using the built-in fallback theme");
                return MenuTheme.defaults();
            }
        }
        MenuTheme ddlc = fromLocalDdlc(res);
        if (ddlc != null) {
            log.accept("DDLC menu resources found: using local RPA assets (no original files are bundled)");
            log.accept("Menu animation uses an in-engine timeline; exact original ATL timings still need confirmation from the local compiled screens.rpyc.");
            return ddlc;
        }
        log.accept("No DDLC menu assets found — using the built-in fallback theme");
        return MenuTheme.defaults();
    }

    /**
     * Фабрика проверяет существование каждого файла через ResourceProvider (в том числе RpaProvider).
     * Имена не строятся по предположениям: используются только точные пути из resource-index.txt.
     */
    public static MenuTheme fromLocalDdlc(ResourceProvider res) {
        // The regular title screen uses menu_bg.png. menu_bg_m.png is a special alternate screen
        // background and must not be selected merely because its dimensions are 16:9.
        String bg = existing(res, "gui/menu_bg.png");
        String bgMode = bg == null ? "stretch" : "menu";
        if (bg == null) bg = existing(res, "gui/menu_bg_m.png");
        // Some DDLC builds call this layer menu_nav; the indexed PC archive
        // exposes the same left navigation arc as gui/overlay/main_menu.png.
        String panel = firstExisting(res, "gui/menu_nav.png", "gui/overlay/main_menu.png");
        String logo = existing(res, "gui/logo.png");
        String particle = existing(res, "gui/menu_particle.png");
        String font = firstExisting(res, "gui/font/aller_rg.ttf", "gui/font/Aller_Rg.ttf");
        String music = existing(res, "bgm/1.ogg");
        String hover = existing(res, "gui/sfx/hover.ogg");
        String select = existing(res, "gui/sfx/select.ogg");
        if (bg == null && logo == null) return null;

        List<MenuTheme.CharacterArt> art = new ArrayList<>();
        // Virtual-screen placements and zoom factors follow the public DDLC mod-template layout.
        // Character artwork itself is still read only from the user's local RPA archive.
        // Back-to-front draw order: Yuri -> Natsuki -> Sayori -> Monika.
        // Sayori intentionally overlaps Yuri's left edge in the original menu composition.
        String[] files = {"gui/menu_art_y.png", "gui/menu_art_n.png", "gui/menu_art_s.png", "gui/menu_art_m.png"};
        float[] centersX = {600f, 750f, 510f, 1000f};
        float[] centersY = {335f, 385f, 500f, 640f};
        float[] zooms = {0.60f, 0.58f, 0.68f, 1.00f};
        for (int i = 0; i < files.length; i++) {
            String path = existing(res, files[i]);
            if (path != null) {
                float height = 1080f * zooms[i];
                float bottomY = centersY[i] + height / 2f;
                // DDLC art waits one second, rises over 1.0s, then finishes its zoom/side-settle.
                art.add(new MenuTheme.CharacterArt(path, centersX[i], bottomY, height,
                        1.0f, 1.0f, 0f, 4f));
            }
        }

        MenuTheme.Background background = bg == null ? null : new MenuTheme.Background(bg, bgMode);
        List<MenuTheme.Layer> layers = panel == null ? List.of()
                : List.of(new MenuTheme.Layer(panel, "left", "top", 0f, 0f, 1280f, 720f));
        MenuTheme.Buttons buttons = new MenuTheme.Buttons("text", 70f, 402f, 49f, 31f,
                0xFF704B68, 0xFFE45C98, 0xFFFFFFFF);
        MenuTheme.Animation animation = new MenuTheme.Animation(
                0.55f, 0f, 1.0f, 1.35f, 1.20f,
                0.55f, 0.075f, 0.28f, 20, 19f, 0f,
                0.40f, 0.90f);
        return new MenuTheme(0xFFFFFFFF, background, layers, buttons, logo, font, music,
                hover, select, particle, art, animation);
    }

    private static String existing(ResourceProvider res, String path) { return res.exists(path) ? path : null; }

    private static String firstExisting(ResourceProvider res, String... paths) {
        for (String path : paths) {
            String found = existing(res, path);
            if (found != null) return found;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public static MenuTheme parse(String json) {
        Map<String, Object> root = Json.parseObject(json);
        MenuTheme d = MenuTheme.defaults();
        int bg = root.containsKey("bgColor") ? color(root.get("bgColor"), "bgColor") : d.bgColor();

        MenuTheme.Background background = null;
        if (root.get("background") instanceof Map<?, ?> m) {
            Map<String, Object> b = (Map<String, Object>) m;
            String mode = str(b, "mode", "stretch");
            if (!MODES.contains(mode)) throw new IllegalArgumentException("background.mode must be one of " + MODES);
            if (b.get("image") instanceof String img) background = new MenuTheme.Background(img, mode);
        }

        List<MenuTheme.Layer> layers = new ArrayList<>();
        if (root.get("layers") instanceof List<?> l) {
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> lm)) throw new IllegalArgumentException("layers must be objects");
                Map<String, Object> m = (Map<String, Object>) lm;
                if (!(m.get("image") instanceof String img)) throw new IllegalArgumentException("layer needs \"image\"");
                String ax = str(m, "anchorX", "left"), ay = str(m, "anchorY", "top");
                if (!AX.contains(ax)) throw new IllegalArgumentException("anchorX must be one of " + AX);
                if (!AY.contains(ay)) throw new IllegalArgumentException("anchorY must be one of " + AY);
                layers.add(new MenuTheme.Layer(img, ax, ay, num(m, "x", 0), num(m, "y", 0), num(m, "w", 0), num(m, "h", 0)));
            }
        }

        MenuTheme.Buttons buttons = d.buttons();
        if (root.get("buttons") instanceof Map<?, ?> bm) {
            Map<String, Object> m = (Map<String, Object>) bm; MenuTheme.Buttons o = d.buttons();
            String style = str(m, "style", o.style());
            if (!STYLES.contains(style)) throw new IllegalArgumentException("buttons.style must be one of " + STYLES);
            float spacing = num(m, "spacing", o.spacing()), size = num(m, "size", o.size());
            if (spacing < 8 || size < 8) throw new IllegalArgumentException("buttons.spacing and buttons.size must be at least 8");
            buttons = new MenuTheme.Buttons(style, num(m, "x", o.x()), num(m, "y", o.y()), spacing, size,
                    m.containsKey("color") ? color(m.get("color"), "buttons.color") : o.color(),
                    m.containsKey("hover") ? color(m.get("hover"), "buttons.hover") : o.hover(),
                    m.containsKey("outline") ? color(m.get("outline"), "buttons.outline") : o.outline());
        }

        List<MenuTheme.CharacterArt> characters = new ArrayList<>();
        if (root.get("characters") instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> cm)) throw new IllegalArgumentException("characters must be objects");
                Map<String, Object> m = (Map<String, Object>) cm;
                if (!(m.get("image") instanceof String img)) throw new IllegalArgumentException("character needs image");
                characters.add(new MenuTheme.CharacterArt(img, num(m, "centerX", 640), num(m, "bottomY", 720),
                        num(m, "height", 560), num(m, "delay", 0), num(m, "duration", 0.6f),
                        num(m, "bobAmplitude", 0), num(m, "bobPeriod", 4)));
            }
        }

        MenuTheme.Animation a = MenuTheme.Animation.defaults();
        if (root.get("animation") instanceof Map<?, ?> am) {
            Map<String, Object> m = (Map<String, Object>) am;
            a = new MenuTheme.Animation(num(m, "backgroundDuration", a.backgroundDuration()),
                    num(m, "characterStagger", a.characterStagger()), num(m, "characterDuration", a.characterDuration()),
                    num(m, "logoDelay", a.logoDelay()), num(m, "logoDuration", a.logoDuration()),
                    num(m, "buttonsDelay", a.buttonsDelay()), num(m, "buttonStagger", a.buttonStagger()),
                    num(m, "buttonDuration", a.buttonDuration()), (int) num(m, "particleCount", a.particleCount()),
                    num(m, "particleSpeed", a.particleSpeed()), num(m, "backgroundDrift", a.backgroundDrift()),
                    num(m, "characterSettleDelay", a.characterSettleDelay()),
                    num(m, "characterSettleDuration", a.characterSettleDuration()));
        }

        return new MenuTheme(bg, background, List.copyOf(layers), buttons,
                optionalString(root, "logo"), optionalString(root, "font"), optionalString(root, "music"),
                optionalString(root, "hoverSound"), optionalString(root, "selectSound"), optionalString(root, "particle"),
                List.copyOf(characters), a);
    }

    /** Пример расширенной темы. Вручную подставлять пути не требуется для автоматической темы DDLC. */
    public static String exampleJson() {
        Map<String, Object> bg = new LinkedHashMap<>(); bg.put("image", "gui/menu_bg.png"); bg.put("mode", "menu");
        Map<String, Object> btn = new LinkedHashMap<>();
        btn.put("style", "text"); btn.put("x", 70L); btn.put("y", 402L); btn.put("spacing", 49L); btn.put("size", 31L);
        btn.put("color", "#704b68"); btn.put("hover", "#e45c98"); btn.put("outline", "#ffffff");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("_comment", "All paths below are checked against local folders and RPA archives. Original assets are not copied into the JAR.");
        root.put("bgColor", "#ffffff"); root.put("background", bg); root.put("buttons", btn);
        root.put("logo", "gui/logo.png"); root.put("font", "gui/font/aller_rg.ttf");
        root.put("music", "bgm/1.ogg"); root.put("hoverSound", "gui/sfx/hover.ogg"); root.put("selectSound", "gui/sfx/select.ogg");
        root.put("particle", "gui/menu_particle.png");
        root.put("characters", List.of(
                Map.of("image", "gui/menu_art_y.png", "centerX", 600L, "bottomY", 659L, "height", 648L, "delay", 1L, "duration", 1.0),
                Map.of("image", "gui/menu_art_n.png", "centerX", 750L, "bottomY", 698L, "height", 626L, "delay", 1L, "duration", 1.0),
                Map.of("image", "gui/menu_art_s.png", "centerX", 510L, "bottomY", 867L, "height", 734L, "delay", 1L, "duration", 1.0),
                Map.of("image", "gui/menu_art_m.png", "centerX", 1000L, "bottomY", 1180L, "height", 1080L, "delay", 1L, "duration", 1.0)));
        root.put("animation", Map.ofEntries(
                Map.entry("characterStagger", 0), Map.entry("characterDuration", 1.0),
                Map.entry("backgroundDuration", 0.55), Map.entry("logoDelay", 1.35),
                Map.entry("logoDuration", 1.20), Map.entry("buttonsDelay", 0.55),
                Map.entry("buttonStagger", 0.075), Map.entry("buttonDuration", 0.28),
                Map.entry("particleCount", 20L), Map.entry("particleSpeed", 19L),
                Map.entry("backgroundDrift", 0), Map.entry("characterSettleDelay", 0.40),
                Map.entry("characterSettleDuration", 0.90)));
        return Json.writePretty(root);
    }

    private static String optionalString(Map<String, Object> m, String k) {
        return m.get(k) instanceof String s && !s.isBlank() ? s : null;
    }
    private static String str(Map<String, Object> m, String k, String d) { return m.get(k) instanceof String s ? s : d; }
    private static float num(Map<String, Object> m, String k, float d) { return m.get(k) instanceof Number n ? n.floatValue() : d; }
    private static int color(Object o, String name) {
        if (!(o instanceof String s)) throw new IllegalArgumentException(name + " must be a color string like \"#rrggbb\"");
        try { return Py.parseThemeColor(s); } catch (RuntimeException e) { throw new IllegalArgumentException(name + ": bad color " + s); }
    }
    private MenuThemeLoader() {}
}
