package dev.dokicraft.renpy;

import java.util.ArrayList;
import java.util.List;

/** Токен и токенизатор одной логической строки (используется и для Python-выражений, и для команд Ren'Py). */
public final class Tok {
    public enum T { NUM, STR, NAME, OP, END }
    public final T t;
    public final String s;
    public final Object v;
    public Tok(T t, String s, Object v) { this.t = t; this.s = s; this.v = v; }
    public boolean isOp(String o) { return t == T.OP && s.equals(o); }
    public boolean isName(String n) { return t == T.NAME && s.equals(n); }
    @Override public String toString() { return t + ":" + s; }

    private static final String[] OPS3 = {"**=", "//=", "..."};
    private static final String[] OPS2 = {"==", "!=", "<=", ">=", "**", "//", "+=", "-=", "*=", "/=", "%=", "->"};

    public static List<Tok> tokenize(String src, String file, int line) {
        List<Tok> out = new ArrayList<>();
        int i = 0, n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\uFEFF') { i++; continue; }
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(src.charAt(i + 1)))) {
                // Image attributes such as `4r`, `2y5`, `3b` (show sayori 4r): digits glued to letters are a name.
                if (Character.isDigit(c)) {
                    int k = i;
                    while (k < n && Character.isDigit(src.charAt(k))) k++;
                    boolean radix = k == i + 1 && c == '0' && k < n && "xXoObB".indexOf(src.charAt(k)) >= 0;
                    boolean exponent = k + 1 < n && (src.charAt(k) == 'e' || src.charAt(k) == 'E')
                            && (Character.isDigit(src.charAt(k + 1)) || src.charAt(k + 1) == '+' || src.charAt(k + 1) == '-');
                    if (k < n && Character.isLetter(src.charAt(k)) && !radix && !exponent) {
                        while (k < n && (Character.isLetterOrDigit(src.charAt(k)) || src.charAt(k) == '_')) k++;
                        out.add(new Tok(T.NAME, src.substring(i, k), null));
                        i = k; continue;
                    }
                }
                int j = i; boolean flt = false;
                while (j < n && (Character.isDigit(src.charAt(j)) || src.charAt(j) == '.' )) {
                    if (src.charAt(j) == '.') {
                        // не съедать "1.real" как число с точкой, если дальше буква
                        if (j + 1 < n && Character.isLetter(src.charAt(j + 1))) break;
                        flt = true;
                    }
                    j++;
                }
                if (j < n && (src.charAt(j) == 'e' || src.charAt(j) == 'E')) {
                    int k = j + 1;
                    if (k < n && (src.charAt(k) == '+' || src.charAt(k) == '-')) k++;
                    if (k < n && Character.isDigit(src.charAt(k))) {
                        while (k < n && Character.isDigit(src.charAt(k))) k++;
                        j = k; flt = true;
                    }
                }
                String lit = src.substring(i, j);
                try {
                    out.add(new Tok(T.NUM, lit, flt ? (Object) Double.parseDouble(lit) : (Object) Long.parseLong(lit)));
                } catch (NumberFormatException e) {
                    throw new RenPyException(file, line, "Bad number: " + lit);
                }
                i = j; continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < n && (Character.isLetterOrDigit(src.charAt(j)) || src.charAt(j) == '_')) j++;
                String name = src.substring(i, j);
                // префиксы строк r"", u"" ...
                if (j < n && (src.charAt(j) == '"' || src.charAt(j) == '\'') && name.length() <= 2
                        && name.toLowerCase().chars().allMatch(ch -> "rubf".indexOf(ch) >= 0)) {
                    i = j; continue; // строку разберёт следующая итерация, префикс отбрасываем
                }
                out.add(new Tok(T.NAME, name, null));
                i = j; continue;
            }
            if (c == '"' || c == '\'') {
                StringBuilder sb = new StringBuilder();
                boolean triple = i + 2 < n && src.charAt(i + 1) == c && src.charAt(i + 2) == c;
                int delimiterLength = triple ? 3 : 1;
                int j = i + delimiterLength;
                boolean closed = false;
                while (j < n) {
                    char d = src.charAt(j);
                    if (d == '\\' && j + 1 < n) {
                        char e = src.charAt(j + 1);
                        // Python's backslash-newline in a triple-quoted literal joins
                        // physical lines without inserting a newline (common in DDLC poems).
                        if (triple && (e == '\n' || (e == '\r' && j + 2 < n && src.charAt(j + 2) == '\n'))) {
                            j += e == '\r' ? 3 : 2;
                            continue;
                        }
                        switch (e) {
                            case 'n' -> sb.append('\n');
                            case 't' -> sb.append('\t');
                            case '\\' -> sb.append('\\');
                            case '"' -> sb.append('"');
                            case '\'' -> sb.append('\'');
                            case ' ' -> sb.append(' ');
                            default -> sb.append('\\').append(e);
                        }
                        j += 2; continue;
                    }
                    if (triple) {
                        if (j + 2 < n && src.charAt(j) == c && src.charAt(j + 1) == c && src.charAt(j + 2) == c) {
                            closed = true; j += 3; break;
                        }
                    } else if (d == c) {
                        closed = true; j++; break;
                    }
                    sb.append(d); j++;
                }
                if (!closed) throw new RenPyException(file, line, "Unterminated string");
                out.add(new Tok(T.STR, sb.toString(), sb.toString()));
                i = j; continue;
            }
            String op = null;
            for (String o : OPS3) if (src.startsWith(o, i)) { op = o; break; }
            if (op == null) for (String o : OPS2) if (src.startsWith(o, i)) { op = o; break; }
            if (op == null) {
                if ("+-*/%<>=()[],.:{}@|&^~!;".indexOf(c) >= 0) op = String.valueOf(c);
                else throw new RenPyException(file, line, String.format("Unexpected character U+%04X '%s'", (int) c, c));
            }
            out.add(new Tok(T.OP, op, null));
            i += op.length();
        }
        out.add(new Tok(T.END, "", null));
        return out;
    }
}
