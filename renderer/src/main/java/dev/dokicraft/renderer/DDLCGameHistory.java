package dev.dokicraft.renderer;

import dev.dokicraft.renpy.Py;
import dev.dokicraft.renpy.PyObject;
import dev.dokicraft.renpy.RenPyVariables;
import dev.dokicraft.resources.ResourceProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Full-screen game-menu History body. The shared navigation/background is drawn by DDLCMenu. */
public final class DDLCGameHistory {
    private static final float PANEL_X = 390f, PANEL_Y = 112f, PANEL_W = 810f, PANEL_H = 555f;
    private static final float TRACK_X = 1178f, TRACK_Y = 142f, TRACK_H = 500f;
    private static final int VISIBLE_ENTRIES = 12;
    private static final String REGULAR = "gui/font/aller_rg.ttf";
    private static final String BOLD = "gui/font/aller_bd.ttf";
    private int olderOffset;

    public void openAtNewest() { olderOffset = 0; }
    public int olderOffset() { return olderOffset; }

    /** Positive wheel delta scrolls toward older entries. */
    public void scroll(double amount, List<?> entries) {
        if (amount == 0 || entries == null) return;
        int step = Math.max(1, (int) Math.ceil(Math.abs(amount) * 2.0));
        if (amount > 0) olderOffset = Math.min(Math.max(0, entries.size() - 1), olderOffset + step);
        else olderOffset = Math.max(0, olderOffset - step);
    }

    /** Returns true when the pointer is over the history viewport/scrollbar. */
    public boolean contains(Stage stage, float x, float y) {
        float vx = stage.vx(x), vy = stage.vy(y);
        return vx >= PANEL_X && vx <= PANEL_X + PANEL_W && vy >= PANEL_Y && vy <= PANEL_Y + PANEL_H;
    }

    public void render(RenderBackend backend, Stage stage, ResourceProvider resources, List<?> rawEntries) {
        List<?> entries = rawEntries == null ? List.of() : rawEntries;
        // A light translucent card is confined to the right pane; the game-menu
        // background and left navigation rail remain visible and interactive.
        Draw.box(backend, stage, PANEL_X, PANEL_Y, PANEL_W, PANEL_H,
                0xDDFDF8FB, 0x88B85F88, 2f);
        if (entries.isEmpty()) {
            text(backend, stage, REGULAR, "No dialogue history yet", PANEL_X + 34, PANEL_Y + 38,
                    20, 0xFF3B3039, false, 0xFF1A1A1A, 0.8f);
            renderScrollbar(backend, stage, 0, 0, 0);
            return;
        }

        int end = Math.max(0, entries.size() - olderOffset);
        int start = Math.max(0, end - VISIBLE_ENTRIES);
        float y = PANEL_Y + 22f;
        int rendered = 0;
        for (int i = start; i < end; i++) {
            Entry entry = read(entries.get(i));
            if (entry == null) continue;
            if (y > PANEL_Y + PANEL_H - 52f) break;
            if (!entry.who().isBlank()) {
                // Match the shared menu-title atlas and keep every speaker name white
                // with a crisp pink edge instead of creating one atlas per character tint.
                text(backend, stage, BOLD, entry.who(), PANEL_X + 30, y,
                        18f, 0xFFFFFFFF, true, 0xFFBB5599, 1.07f);
            }
            y += 24f;
            List<String> lines = wrap(backend, stage, entry.what(), PANEL_W - 82f, 18f);
            for (String line : lines) {
                if (y > PANEL_Y + PANEL_H - 24f) break;
                text(backend, stage, REGULAR, line, PANEL_X + 30, y,
                        17f, 0xFFFFFFFF, false, 0xFF1A1A1A, 1.59f);
                y += 21f;
            }
            y += 11f;
            rendered++;
        }
        if (rendered == 0) {
            text(backend, stage, REGULAR, "No readable history entries", PANEL_X + 30,
                    PANEL_Y + 40, 18f, 0xFFFFFFFF, false, 0xFF1A1A1A, 1.69f);
        }
        renderScrollbar(backend, stage, entries.size(), Math.max(0, entries.size() - VISIBLE_ENTRIES), olderOffset);
    }

    private static void renderScrollbar(RenderBackend backend, Stage stage, int count, int maxOffset, int olderOffset) {
        Draw.rect(backend, stage, TRACK_X, TRACK_Y, 6f, TRACK_H, 0x448D6A7E);
        float thumbH = count <= VISIBLE_ENTRIES ? TRACK_H
                : Math.max(34f, TRACK_H * VISIBLE_ENTRIES / (float) Math.max(VISIBLE_ENTRIES, count));
        float t = maxOffset <= 0 ? 0f : Math.max(0f, Math.min(1f, olderOffset / (float) maxOffset));
        float travel = Math.max(0f, TRACK_H - thumbH);
        Draw.box(backend, stage, TRACK_X - 1f, TRACK_Y + travel * t, 8f, thumbH,
                0xCCB65A82, 0xFF985071, 1f);
    }

    private static void text(RenderBackend backend, Stage stage, String font, String value,
                             float x, float y, float size, int fill, boolean bold,
                             int outline, float thickness) {
        backend.textOutlinedWithFont(font, value, stage.x(x), stage.y(y), size * stage.scale(),
                fill, outline, bold, false, 1f, thickness * stage.scale());
    }

    private record Entry(String who, String what, int whoColor) {}

    private static Entry read(Object object) {
        if (object == null) return null;
        try {
            Object who, what, color;
            if (object instanceof RenPyVariables.HistoryEntry history) {
                who = history.getAttr("who"); what = history.getAttr("what"); color = history.getAttr("who_color");
            } else if (object instanceof PyObject py) {
                who = py.getAttr("who"); what = py.getAttr("what");
                try { color = py.getAttr("who_color"); } catch (RuntimeException ignored) { color = null; }
            } else if (object instanceof Map<?, ?> map) {
                who = map.get("who"); what = map.get("what"); color = map.get("who_color");
            } else return null;
            int parsedColor = color instanceof Number n ? n.intValue() : 0xFFFFFFFF;
            return new Entry(who == null ? "" : Py.str(who), what == null ? "" : Py.str(what), parsedColor);
        } catch (RuntimeException ignored) { return null; }
    }

    private static List<String> wrap(RenderBackend backend, Stage stage, String text,
                                     float maxWidth, float fontSize) {
        List<String> result = new ArrayList<>();
        for (String paragraph : (text == null ? "" : text).replace("\r", "").split("\n", -1)) {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.split("\\s+")) {
                if (word.isEmpty()) continue;
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && backend.textWidthWithFont(REGULAR, candidate,
                        fontSize * stage.scale(), false, false) / stage.scale() > maxWidth) {
                    result.add(line.toString()); line.setLength(0); line.append(word);
                } else if (line.isEmpty()) line.append(word);
                else line.append(' ').append(word);
            }
            result.add(line.toString());
        }
        return result;
    }
}
