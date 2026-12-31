package dev.dokicraft.renderer;

import dev.dokicraft.renpy.Py;
import dev.dokicraft.renpy.PyObject;
import dev.dokicraft.renpy.RenPyVariables;
import dev.dokicraft.resources.ResourceProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class DDLCGameHistory {
    private static final float TOP = 130f, BOTTOM = 690f, VIEW = BOTTOM - TOP;
    private static final float NAME_RIGHT = 470f, TEXT_X = 490f, TEXT_WIDTH = 740f;
    private static final float NAME_SIZE = 28f, TEXT_SIZE = 24f, LINE = 29f, TEXT_DROP = 5f;
    private static final float BAR_X = 1250f, BAR_WIDTH = 12f;
    private static final int OUTLINE = 0xAA000000;
    private static final String REGULAR = "gui/font/aller_rg.ttf";

    private record Row(float y, float x, String text, float size, int color) {}

    private final List<Row> rows = new ArrayList<>();
    private Object builtFirst, builtLast;
    private int builtCount = -1;
    private float builtScale;
    private float contentHeight;
    private float fromBottom;
    private float dragAnchor = Float.NaN;
    private boolean draggingBar;

    public void openAtNewest() {
        fromBottom = 0f;
        builtCount = -1;
        release();
    }

    public void scroll(double amount, List<?> entries) { move((float) amount * 60f); }

    private float maxScroll() { return Math.max(0f, contentHeight - VIEW); }

    private void move(float delta) { fromBottom = Math.max(0f, Math.min(maxScroll(), fromBottom + delta)); }

    public void press(Stage stage, float x, float y) {
        float vx = stage.vx(x), vy = stage.vy(y);
        if (vy < TOP || vy > BOTTOM) return;
        draggingBar = vx >= BAR_X - 6f;
        dragAnchor = vy;
        if (draggingBar) jumpTo(vy);
    }

    public void drag(Stage stage, float y) {
        if (Float.isNaN(dragAnchor)) return;
        float vy = stage.vy(y);
        if (draggingBar) jumpTo(vy);
        else move(vy - dragAnchor);
        dragAnchor = vy;
    }

    public void release() {
        dragAnchor = Float.NaN;
        draggingBar = false;
    }

    private void jumpTo(float vy) {
        float share = Math.max(0f, Math.min(1f, (vy - TOP) / VIEW));
        fromBottom = maxScroll() * (1f - share);
    }

    public void render(RenderBackend backend, Stage stage, ResourceProvider resources, List<?> rawEntries) {
        List<?> entries = rawEntries == null ? List.of() : rawEntries;
        rebuild(backend, stage, entries);
        float offset = maxScroll() - Math.min(fromBottom, maxScroll());
        for (Row row : rows) {
            float y = row.y() - offset;
            if (y < 0f || y + LINE > VIEW + 4f) continue;
            backend.textOutlinedWithFont(REGULAR, row.text(), stage.x(row.x()), stage.y(TOP + y),
                    row.size() * stage.scale(), row.color(), OUTLINE, false, false, 1f, 2f * stage.scale());
        }
        if (maxScroll() > 0f) {
            float thumb = Math.max(40f, VIEW * VIEW / contentHeight);
            Draw.rect(backend, stage, BAR_X, TOP, BAR_WIDTH, VIEW, 0x66FFFFFF);
            Draw.rect(backend, stage, BAR_X, TOP + (VIEW - thumb) * offset / maxScroll(), BAR_WIDTH, thumb,
                    0xFFCC6699);
        }
    }

    private float width(RenderBackend backend, Stage stage, String value, float size) {
        return backend.textWidthWithFont(REGULAR, value, size * stage.scale(), false, false) / stage.scale();
    }

    private void rebuild(RenderBackend backend, Stage stage, List<?> entries) {
        Object first = entries.isEmpty() ? null : entries.get(0);
        Object last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
        if (entries.size() == builtCount && first == builtFirst && last == builtLast && stage.scale() == builtScale)
            return;
        builtCount = entries.size();
        builtFirst = first;
        builtLast = last;
        builtScale = stage.scale();
        rows.clear();
        float y = 0f;
        for (Object raw : entries) {
            Entry entry = read(raw);
            if (entry == null) continue;
            if (!entry.who().isBlank())
                rows.add(new Row(y, NAME_RIGHT - width(backend, stage, entry.who(), NAME_SIZE), entry.who(),
                        NAME_SIZE, entry.whoColor() | 0xFF000000));
            float textY = y + TEXT_DROP;
            for (String line : wrap(backend, stage, entry.what(), TEXT_WIDTH, TEXT_SIZE)) {
                rows.add(new Row(textY, TEXT_X, line, TEXT_SIZE, 0xFFFFFFFF));
                textY += LINE;
            }
            y = Math.max(y + LINE, textY);
        }
        if (entries.isEmpty()) {
            String message = "The dialogue history is empty.";
            rows.add(new Row(0f, 790f - width(backend, stage, message, NAME_SIZE) / 2f, message, NAME_SIZE,
                    0xFFFFFFFF));
            y = LINE;
        }
        contentHeight = y;
        fromBottom = Math.min(fromBottom, maxScroll());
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
