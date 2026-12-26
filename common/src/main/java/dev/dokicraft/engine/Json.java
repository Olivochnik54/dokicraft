package dev.dokicraft.engine;

import java.util.*;

/** Компактный JSON (без внешних зависимостей, чтобы common не привязывался к Minecraft/Gson). */
public final class Json {
    public static String write(Object o) { StringBuilder sb = new StringBuilder(); w(sb, o, 0, false); return sb.toString(); }
    public static String writePretty(Object o) { StringBuilder sb = new StringBuilder(); w(sb, o, 0, true); return sb.toString(); }

    @SuppressWarnings("unchecked")
    private static void w(StringBuilder sb, Object o, int ind, boolean pretty) {
        if (o == null) sb.append("null");
        else if (o instanceof Boolean || o instanceof Long || o instanceof Integer) sb.append(o);
        else if (o instanceof Double d) sb.append(d.isNaN() || d.isInfinite() ? "null" : d.toString());
        else if (o instanceof Number n) sb.append(n);
        else if (o instanceof String s) str(sb, s);
        else if (o instanceof Map<?, ?> m) {
            if (m.isEmpty()) { sb.append("{}"); return; }
            sb.append('{'); boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) m).entrySet()) {
                if (!first) sb.append(','); first = false;
                nl(sb, ind + 1, pretty); str(sb, e.getKey()); sb.append(pretty ? ": " : ":"); w(sb, e.getValue(), ind + 1, pretty);
            }
            nl(sb, ind, pretty); sb.append('}');
        } else if (o instanceof Collection<?> c) {
            if (c.isEmpty()) { sb.append("[]"); return; }
            sb.append('['); boolean first = true;
            for (Object x : c) { if (!first) sb.append(','); first = false; nl(sb, ind + 1, pretty); w(sb, x, ind + 1, pretty); }
            nl(sb, ind, pretty); sb.append(']');
        } else throw new IllegalArgumentException("Cannot serialize " + o.getClass());
    }
    private static void nl(StringBuilder sb, int ind, boolean pretty) { if (pretty) { sb.append('\n'); sb.append("  ".repeat(ind)); } }
    private static void str(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\""); case '\\' -> sb.append("\\\\"); case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r"); case '\t' -> sb.append("\\t");
                default -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        sb.append('"');
    }

    // ---- разбор ----
    public static Object parse(String s) {
        Parser p = new Parser(s); Object v = p.value(); p.ws();
        if (p.i != s.length()) throw new IllegalArgumentException("Trailing data in JSON at " + p.i);
        return v;
    }
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String s) {
        Object o = parse(s);
        if (!(o instanceof Map)) throw new IllegalArgumentException("JSON object expected");
        return (Map<String, Object>) o;
    }

    private static final class Parser {
        final String s; int i;
        Parser(String s) { this.s = s; }
        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        Object value() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("Unexpected end of JSON");
            char c = s.charAt(i);
            if (c == '{') {
                i++; Map<String, Object> m = new LinkedHashMap<>(); ws();
                if (s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws(); String k = string(); ws(); expect(':'); m.put(k, value()); ws();
                    if (s.charAt(i) == ',') { i++; continue; }
                    expect('}'); return m;
                }
            }
            if (c == '[') {
                i++; List<Object> l = new ArrayList<>(); ws();
                if (s.charAt(i) == ']') { i++; return l; }
                while (true) { l.add(value()); ws(); if (s.charAt(i) == ',') { i++; continue; } expect(']'); return l; }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int j = i;
            while (j < s.length() && "+-0123456789.eE".indexOf(s.charAt(j)) >= 0) j++;
            String num = s.substring(i, j);
            if (num.isEmpty()) throw new IllegalArgumentException("Bad JSON at " + i);
            i = j;
            if (num.contains(".") || num.contains("e") || num.contains("E")) return Double.parseDouble(num);
            return Long.parseLong(num);
        }
        void expect(char c) { if (i >= s.length() || s.charAt(i) != c) throw new IllegalArgumentException("Expected '" + c + "' at " + i); i++; }
        String string() {
            expect('"'); StringBuilder sb = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> sb.append('\n'); case 'r' -> sb.append('\r'); case 't' -> sb.append('\t');
                        case 'b' -> sb.append('\b'); case 'f' -> sb.append('\f');
                        case 'u' -> { sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                        default -> sb.append(e);
                    }
                } else sb.append(c);
            }
        }
    }
    private Json() {}
}
