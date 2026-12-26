package dev.dokicraft.engine;

import dev.dokicraft.resources.RpycPickleReader;
import dev.dokicraft.resources.RpycPickleReader.PyObject;
import dev.dokicraft.resources.RpycPickleReader.Tuple;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;

/**
 * Builds the technical GUI-structure report (dokicraft-screen-audit.txt) while compiled scripts are imported:
 * Screen nodes with their SL2 element trees, Style definitions, menu_* / splash transforms with their ATL
 * (timings, warpers, properties), Image.atl blocks, gui.* defines and the splashscreen label's statement
 * structure. Only structure is recorded: Say dialogue and media payloads are never written.
 */
public final class ScreenAuditCollector {
    private static final int MAX_DEPTH = 48, MAX_LINES = 300000, MAX_TEXT = 240;
    private static final Set<String> SKIP_FIELDS = Set.of("location", "serial", "prepared", "constant", "constants",
            "has_keyword", "has_python", "has_pyexpr", "statement_name", "scope", "cache", "original_scope",
            "last_keyword", "atl_transform_cache", "rollback", "loadable", "next", "filename", "linenumber");

    private final List<String> lines = new ArrayList<>();
    private final List<String> sections = new ArrayList<>();
    private int total;

    public List<String> lines() { return Collections.unmodifiableList(lines); }
    public boolean isEmpty() { return lines.isEmpty(); }

    /** Called for every compiled node the importer walks (recursively through init blocks and labels). */
    public void offer(PyObject node, String file, int line) {
        String type = node.className();
        if (total > MAX_LINES) return;
        String lower = file == null ? "" : file.toLowerCase();
        boolean guiFile = lower.contains("screens") || lower.contains("splash") || lower.contains("gui");
        switch (type) {
            case "renpy.ast.Screen" -> {
                PyObject screen = node.field("screen") instanceof PyObject p ? p : null;
                String name = screen == null ? text(node.field("name")) : text(screen.field("name"));
                begin("SCREEN " + name + " | " + file + ":" + line);
                dump(screen == null ? node : screen, 1, new IdentityHashMap<>(), "");
            }
            case "renpy.ast.Style" -> {
                if (!guiFile) return;
                begin("STYLE " + firstText(node, "style_name", "name") + " | " + file + ":" + line);
                dumpFields(node, 1, new IdentityHashMap<>());
            }
            case "renpy.ast.Transform" -> {
                String name = text(node.field("varname"));
                if (name == null) name = text(node.field("name"));
                begin("TRANSFORM " + name + " | " + file + ":" + line);
                Object params = node.field("parameters");
                if (params != null) lines.add("  parameters: " + value(params, 0));
                dump(node.field("atl"), 1, new IdentityHashMap<>(), "atl");
            }
            case "renpy.ast.Image" -> {
                if (node.field("atl") == null) return;
                begin("IMAGE.ATL " + imageName(node.field("imgname")) + " | " + file + ":" + line);
                dump(node.field("atl"), 1, new IdentityHashMap<>(), "atl");
            }
            case "renpy.ast.Define", "renpy.ast.Default" -> {
                String store = text(node.field("store"));
                String var = text(node.field("varname"));
                if (var == null) return;
                boolean gui = var.startsWith("gui.") || ("store.gui".equals(store)) || (store != null && store.endsWith("gui"));
                if (!gui) return;
                String code = value(node.field("code"), 0);
                lines.add("DEFINE " + (store == null || store.equals("store") ? "" : store + ".") + var + " = " + code
                        + "   | " + file + ":" + line);
                total++;
            }
            case "renpy.ast.Label" -> {
                String name = text(node.field("name"));
                if (name == null) return;
                begin("LABEL " + name + " | " + file + ":" + line + "  (flow structure only)");
                labelBody(node.field("block"), 1, 0);
            }
            default -> { }
        }
    }

    private void begin(String title) {
        lines.add("");
        lines.add("== " + title + " ==");
        sections.add(title);
        total++;
    }

    public List<String> sectionTitles() { return sections; }

    // ----------------------------------------------------------------------- label bodies (no dialogue)
    private static final java.util.regex.Pattern PY_API = java.util.regex.Pattern.compile(
            "renpy\\.(show_screen|hide_screen|call_screen|show|hide|scene|pause|transition|call|jump|invoke_in_new_context|"
                    + "call_in_new_context|jump_out_of_context|quit|full_restart|restart_interaction|redraw|take_screenshot|"
                    + "unlink_save|save|load|autosave|music|sound|play|stop|queue|with_statement|get_screen|current_screen)\\b"
                    + "|\\b(ShowMenu|MainMenu|Start|Quit|Show|Hide|Call|Jump|Return|Pause)\\(\\s*\"?([A-Za-z_][A-Za-z0-9_]*)?"
                    + "|\\b(config\\.[a-z_]+)\\s*="
                    + "|\\b(persistent\\.[a-z_0-9]+)\\s*=");

    private void labelBody(Object block, int depth, int guard) {
        if (guard > 14 || depth > MAX_DEPTH) return;
        String indent = "  ".repeat(depth);
        int sayRun = 0;
        for (Object raw : RpycPickleReader.list(block)) {
            if (!(raw instanceof PyObject stmt)) continue;
            String type = shortName(stmt.className());
            if (type.equals("Say")) { sayRun++; continue; }
            if (sayRun > 0) { lines.add(indent + "Say x" + sayRun + " <dialogue omitted>"); total++; sayRun = 0; }
            switch (type) {
                case "Scene", "Show", "Hide" -> lines.add(indent + type + " " + imspec(stmt.field("imspec"))
                        + (stmt.field("atl") != null ? "  [inline ATL]" : "") + extra(stmt, "layer"));
                case "ShowLayerAt" -> lines.add(indent + "ShowLayerAt " + value(stmt.field("layer"), 0) + " at " + value(stmt.field("at_list"), 0));
                case "With" -> lines.add(indent + "With " + value(stmt.field("expr"), 0));
                case "Pause" -> lines.add(indent + "Pause " + value(stmt.field("delay"), 0));
                case "UserStatement" -> lines.add(indent + "User " + userStatement(text(stmt.field("line"))));
                case "Python", "EarlyPython" -> pythonApis(stmt, indent);
                case "If" -> {
                    lines.add(indent + "If");
                    for (Object entry : RpycPickleReader.list(stmt.field("entries"))) {
                        List<?> pair = RpycPickleReader.tuple(entry);
                        if (pair.size() >= 2) {
                            lines.add(indent + "  cond " + clip(value(pair.get(0), 0)));
                            labelBody(pair.get(1), depth + 2, guard + 1);
                        }
                    }
                }
                case "While" -> {
                    lines.add(indent + "While " + clip(value(stmt.field("condition"), 0)));
                    labelBody(stmt.field("block"), depth + 1, guard + 1);
                }
                case "Menu" -> {
                    List<?> items = RpycPickleReader.list(stmt.field("items"));
                    lines.add(indent + "Menu " + items.size() + " choices <choice text omitted>");
                    int i = 0;
                    for (Object item : items) {
                        List<?> triple = RpycPickleReader.tuple(item);
                        if (triple.size() >= 3) {
                            lines.add(indent + "  choice " + (i++) + " cond " + clip(value(triple.get(1), 0)));
                            labelBody(triple.get(2), depth + 2, guard + 1);
                        }
                    }
                }
                case "Call" -> lines.add(indent + "Call " + (Boolean.TRUE.equals(stmt.field("expression")) ? "<expr> " : "")
                        + firstText(stmt, "label", "target"));
                case "Jump" -> lines.add(indent + "Jump " + (Boolean.TRUE.equals(stmt.field("expression")) ? "<expr> " : "")
                        + firstText(stmt, "target", "label"));
                case "Return" -> lines.add(indent + "Return");
                case "Label" -> {   // nested label inside a block
                    lines.add(indent + "Label " + firstText(stmt, "name"));
                    labelBody(stmt.field("block"), depth + 1, guard + 1);
                }
                case "Pass", "Define", "Default", "Init", "Image", "Transform", "Screen", "Style" -> { /* reported separately */ }
                default -> lines.add(indent + type);
            }
            total++;
        }
        if (sayRun > 0) { lines.add(indent + "Say x" + sayRun + " <dialogue omitted>"); total++; }
    }

    /** show/scene/hide image specification: name words, tag, at-list, zorder, behind - never image contents. */
    private String imspec(Object spec) {
        if (spec == null) return "<none>";
        List<?> parts = spec instanceof Tuple t ? t.values() : RpycPickleReader.tuple(spec);
        if (parts.isEmpty()) return value(spec, 0);
        StringBuilder sb = new StringBuilder();
        Object nameWords = parts.get(0);
        List<?> words = nameWords instanceof Tuple t ? t.values() : RpycPickleReader.list(nameWords);
        if (words.isEmpty()) sb.append(value(nameWords, 0));
        for (Object word : words) sb.append(text(word) == null ? value(word, 0) : text(word)).append(' ');
        String[] labels = {"expr", "tag", "at", "layer", "zorder", "behind"};
        for (int i = 1; i < parts.size() && i <= labels.length; i++) {
            Object part = parts.get(i);
            if (part == null || (part instanceof List<?> l && l.isEmpty())) continue;
            sb.append(' ').append(labels[i - 1]).append('=').append(clip(value(part, 0)));
        }
        return sb.toString().trim();
    }

    /** `show screen x`, `call screen y`, `window hide`, `pause 1`, `play music ...` -> verbs and screen names only. */
    private static String userStatement(String line) {
        if (line == null) return "?";
        String l = line.trim();
        String[] words = l.split("\\s+");
        String verb = words.length > 0 ? words[0].toLowerCase(java.util.Locale.ROOT) : "";
        return switch (verb) {
            case "play", "queue", "stop" -> words.length > 1 ? verb + " " + words[1] + " <media omitted>" : verb;
            case "show", "hide", "call" -> words.length > 2 && words[1].equals("screen") ? words[0] + " screen " + words[2] : clip(l);
            default -> clip(l);
        };
    }

    private void pythonApis(PyObject stmt, String indent) {
        String code = value(stmt.field("code"), 0);
        java.util.LinkedHashSet<String> hits = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher m = PY_API.matcher(code);
        while (m.find() && hits.size() < 24) hits.add(m.group().replaceAll("\\s+", ""));
        lines.add(indent + shortName(stmt.className()) + (hits.isEmpty() ? "" : " apis: " + String.join(", ", hits)));
    }

    private String extra(PyObject stmt, String... names) {
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            Object v = stmt.field(n);
            if (v != null) sb.append(' ').append(n).append('=').append(clip(value(v, 0)));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------------------ generic tree dump
    private void dump(Object node, int depth, IdentityHashMap<Object, Boolean> seen, String label) {
        if (node == null || depth > MAX_DEPTH || total > MAX_LINES) return;
        String indent = "  ".repeat(depth);
        if (node instanceof PyObject object) {
            if (seen.put(object, Boolean.TRUE) != null) { lines.add(indent + label + " <cycle>"); return; }
            lines.add(indent + (label.isEmpty() ? "" : label + ": ") + shortName(object.className()) + inline(object));
            total++;
            // Nested structure follows, in stable field order.
            for (Map.Entry<?, ?> entry : orderedFields(object).entrySet()) {
                String key = String.valueOf(entry.getKey());
                Object child = entry.getValue();
                if (isStructural(child)) dump(child, depth + 1, seen, key);
            }
            seen.remove(object);
        } else if (node instanceof List<?> list) {
            if (list.isEmpty()) return;
            if (isKeywordList(list)) { lines.add(indent + label + ": " + keywordInline(list)); total++; return; }
            if (isSimpleList(list)) { lines.add(indent + label + ": " + value(list, 0)); total++; return; }
            lines.add(indent + label + " [" + list.size() + "]");
            int i = 0;
            for (Object o : list) dump(o, depth + 1, seen, "#" + (i++));
        } else if (node instanceof Tuple tuple) {
            if (isKeywordList(tuple.values()) || isSimpleList(tuple.values())) {
                lines.add(indent + label + ": " + value(tuple, 0)); total++;
            } else {
                lines.add(indent + label + " (" + tuple.values().size() + ")");
                int i = 0;
                for (Object o : tuple.values()) dump(o, depth + 1, seen, "#" + (i++));
            }
        } else {
            lines.add(indent + label + ": " + value(node, 0)); total++;
        }
    }

    private void dumpFields(PyObject object, int depth, IdentityHashMap<Object, Boolean> seen) {
        for (Map.Entry<?, ?> entry : orderedFields(object).entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object v = entry.getValue();
            if (v == null) continue;
            if (v instanceof Map<?, ?> map) {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<?, ?> e : map.entrySet())
                    sb.append(text(e.getKey()) == null ? String.valueOf(e.getKey()) : text(e.getKey()))
                            .append('=').append(clip(value(e.getValue(), 0))).append("; ");
                lines.add("  " + key + ": " + sb);
            } else dump(v, depth, seen, key);
            total++;
        }
    }

    private Map<Object, Object> orderedFields(PyObject object) {
        Map<Object, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : object.fields().entrySet()) {
            String key = text(e.getKey()) == null ? String.valueOf(e.getKey()) : text(e.getKey());
            if (SKIP_FIELDS.contains(key) || key.startsWith("_")) continue;
            out.put(key, e.getValue());
        }
        return out;
    }

    /** Simple scalar fields are printed on the object's own line. */
    private String inline(PyObject object) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Object, Object> e : orderedFields(object).entrySet()) {
            Object v = e.getValue();
            if (v == null || isStructural(v)) continue;
            sb.append("  ").append(e.getKey()).append('=').append(clip(value(v, 0)));
        }
        return sb.toString();
    }

    private boolean isStructural(Object v) {
        if (v instanceof PyObject p) return !isExprLike(p);
        if (v instanceof List<?> l) return !l.isEmpty() && !(isSimpleList(l) || isKeywordList(l)) || (isKeywordList(l) && !l.isEmpty());
        if (v instanceof Tuple t) return !(isSimpleList(t.values()) || isKeywordList(t.values()));
        if (v instanceof Map<?, ?>) return false;
        return false;
    }

    private boolean isSimpleList(List<?> l) {
        for (Object o : l) if (!(o instanceof String || o instanceof Number || o instanceof Boolean
                || o instanceof RpycPickleReader.ByteString || (o instanceof PyObject p && isExprLike(p)) || o == null))
            return false;
        return true;
    }

    /** SL2 keyword lists are [(name, PyExpr), ...]. */
    private boolean isKeywordList(List<?> l) {
        if (l.isEmpty()) return false;
        for (Object o : l) {
            if (!(o instanceof Tuple t) || t.values().size() != 2 || text(t.values().get(0)) == null) return false;
        }
        return true;
    }

    private String keywordInline(List<?> l) {
        StringBuilder sb = new StringBuilder();
        for (Object o : l) {
            List<Object> pair = ((Tuple) o).values();
            sb.append(text(pair.get(0))).append('=').append(clip(value(pair.get(1), 0))).append("  ");
        }
        return sb.toString().trim();
    }

    private static boolean isExprLike(PyObject p) {
        String n = p.className();
        return n.endsWith("PyExpr") || n.endsWith("PyCode");
    }

    // --------------------------------------------------------------------------------- value printing
    private String value(Object v, int depth) {
        if (v == null) return "None";
        if (v instanceof String s) return "\"" + clip(s) + "\"";
        if (v instanceof RpycPickleReader.ByteString b) return "\"" + clip(b.latin1()) + "\"";
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        if (v instanceof PyObject p) {
            if (isExprLike(p)) return clip(exprSource(p));
            return shortName(p.className()) + "{...}";
        }
        if (depth > 3) return "...";
        if (v instanceof List<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (Object o : l) sb.append(value(o, depth + 1)).append(", ");
            return sb.append(']').toString();
        }
        if (v instanceof Tuple t) {
            StringBuilder sb = new StringBuilder("(");
            for (Object o : t.values()) sb.append(value(o, depth + 1)).append(", ");
            return sb.append(')').toString();
        }
        if (v instanceof Map<?, ?> m) {
            StringBuilder sb = new StringBuilder("{");
            for (Map.Entry<?, ?> e : m.entrySet()) sb.append(value(e.getKey(), depth + 1)).append(": ").append(value(e.getValue(), depth + 1)).append(", ");
            return sb.append('}').toString();
        }
        return String.valueOf(v);
    }

    /** PyExpr / PyCode keep their source text in the constructor args or in the state tuple. */
    private String exprSource(PyObject p) {
        for (Object a : p.constructorArgs()) if (text(a) != null) return text(a);
        Object state = p.state();
        if (state instanceof Tuple t) for (Object part : t.values()) {
            if (text(part) != null && !text(part).isEmpty()) return text(part);
            if (part instanceof PyObject inner && isExprLike(inner)) return exprSource(inner);
        }
        if (text(state) != null) return text(state);
        return "<expr>";
    }

    private String imageName(Object imspec) {
        if (imspec instanceof PyObject p) {
            Object name = p.field("imgname");
            if (name != null) return value(name, 0);
        }
        if (imspec instanceof Tuple t && !t.values().isEmpty()) return value(t.values().get(0), 0);
        return value(imspec, 0);
    }

    private static String firstText(PyObject node, String... names) {
        for (String n : names) { String t = text(node.field(n)); if (t != null) return t; }
        return "?";
    }

    private static String text(Object v) { return RpycPickleReader.text(v); }
    private static String shortName(String type) { int dot = type.lastIndexOf('.'); return dot < 0 ? type : type.substring(dot + 1); }
    private static String clip(String s) {
        String flat = s.replace('\n', ' ').replace('\r', ' ');
        return flat.length() <= MAX_TEXT ? flat : flat.substring(0, MAX_TEXT) + "...";
    }

    /** Full report text with a header describing what it contains. */
    public String render(String version) {
        StringBuilder sb = new StringBuilder();
        sb.append("DokiCraft screen audit (").append(version).append(")\n");
        sb.append("Technical map of every compiled script: screens, styles, transforms and Image.atl with ATL timings,\n");
        sb.append("gui.* defines, and for EVERY label the flow (Scene/Show/Hide + at/with/zorder, With, Pause, show/call screen,\n");
        sb.append("Menu/If/While/Call/Jump, Python API calls). No dialogue, choice text, story text, images or audio.\n");
        sb.append("Sections: ").append(sections.size()).append("\n");
        for (String line : lines) sb.append(line).append('\n');
        return sb.toString();
    }
}
