package dev.dokicraft.renpy;

import java.util.ArrayList;
import java.util.List;

/** Разбор текста .rpy на логические строки и дерево блоков по отступам. */
public final class LineReader {
    public static final class Line {
        public final int indent, no;
        public final String text;
        public final List<Line> children = new ArrayList<>();
        Line(int indent, int no, String text) { this.indent = indent; this.no = no; this.text = text; }
    }

    public static List<Line> read(String src, String file) {
        List<Line> flat = new ArrayList<>();
        String[] raw = src.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (int i = 0; i < raw.length; i++) {
            String ln = raw[i];
            if (i == 0 && ln.startsWith("\uFEFF")) ln = ln.substring(1);
            int startNo = i + 1;
            String body = stripComment(ln);
            // Python triple-quoted strings may span physical lines. Preserve their
            // contents verbatim; outside them, continue parenthesized/backslash lines.
            while ((insideTripleString(body) || bracketDepth(body) > 0 || endsWithContinuation(body))
                    && i + 1 < raw.length) {
                if (insideTripleString(body)) {
                    i++;
                    body = body + "\n" + raw[i];
                } else {
                    if (endsWithContinuation(body)) body = body.substring(0, body.stripTrailing().length() - 1);
                    i++;
                    body = body + " " + stripComment(raw[i]).trim();
                }
            }
            if (body.trim().isEmpty()) continue;
            int indent = 0;
            for (int k = 0; k < ln.length(); k++) {
                char c = ln.charAt(k);
                if (c == ' ') indent++; else if (c == '\t') indent += 4; else break;
            }
            flat.add(new Line(indent, startNo, body.trim()));
        }
        // дерево
        List<Line> roots = new ArrayList<>();
        java.util.ArrayDeque<Line> stack = new java.util.ArrayDeque<>();
        for (Line l : flat) {
            while (!stack.isEmpty() && stack.peek().indent >= l.indent) stack.pop();
            if (stack.isEmpty()) roots.add(l);
            else {
                Line parent = stack.peek();
                if (!parent.text.endsWith(":")) throw new RenPyException(file, l.no, "Unexpected indentation");
                parent.children.add(l);
            }
            stack.push(l);
        }
        return roots;
    }

    static String stripComment(String s) {
        char quote = 0;
        boolean triple = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (triple) {
                    if (i + 2 < s.length() && s.charAt(i) == quote
                            && s.charAt(i + 1) == quote && s.charAt(i + 2) == quote) {
                        quote = 0; triple = false; i += 2;
                    }
                } else if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                triple = i + 2 < s.length() && s.charAt(i + 1) == c && s.charAt(i + 2) == c;
                if (triple) i += 2;
            } else if (c == '#') return s.substring(0, i);
        }
        return s;
    }

    static int bracketDepth(String s) {
        int depth = 0;
        char quote = 0;
        boolean triple = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (triple) {
                    if (i + 2 < s.length() && s.charAt(i) == quote
                            && s.charAt(i + 1) == quote && s.charAt(i + 2) == quote) {
                        quote = 0; triple = false; i += 2;
                    }
                } else if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                triple = i + 2 < s.length() && s.charAt(i + 1) == c && s.charAt(i + 2) == c;
                if (triple) i += 2;
            } else if ("([{ ".indexOf(c) >= 0 && c != ' ') depth++;
            else if (")]}".indexOf(c) >= 0) depth--;
        }
        return depth;
    }

    private static boolean insideTripleString(String s) {
        char quote = 0;
        boolean triple = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (triple) {
                    if (i + 2 < s.length() && s.charAt(i) == quote
                            && s.charAt(i + 1) == quote && s.charAt(i + 2) == quote) {
                        quote = 0; triple = false; i += 2;
                    }
                } else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
                triple = i + 2 < s.length() && s.charAt(i + 1) == c && s.charAt(i + 2) == c;
                if (triple) i += 2;
            }
        }
        return quote != 0 && triple;
    }

    private static boolean endsWithContinuation(String s) {
        String trimmed = s.stripTrailing();
        if (!trimmed.endsWith("\\")) return false;
        // A slash inside a still-open string is content, not a physical-line join.
        char quote = 0;
        boolean triple = false;
        for (int i = 0; i < trimmed.length() - 1; i++) {
            char c = trimmed.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (triple) {
                    if (i + 2 < trimmed.length() && trimmed.charAt(i) == quote
                            && trimmed.charAt(i + 1) == quote && trimmed.charAt(i + 2) == quote) {
                        quote = 0; triple = false; i += 2;
                    }
                } else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
                triple = i + 2 < trimmed.length() && trimmed.charAt(i + 1) == c && trimmed.charAt(i + 2) == c;
                if (triple) i += 2;
            }
        }
        return quote == 0;
    }

    private LineReader() {}
}
