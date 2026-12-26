package dev.dokicraft.renpy;

/** Подстановка [переменных] в текст реплик. «[[» означает литеральную «[». */
public final class Interpolation {
    public static String apply(String text, RenPyVariables vars, String file, int line) {
        if (text.indexOf('[') < 0) return text;
        StringBuilder out = new StringBuilder();
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (c != '[') { out.append(c); continue; }
            if (i + 1 < n && text.charAt(i + 1) == '[') { out.append('['); i++; continue; }
            int depth = 1, j = i + 1; char q = 0;
            while (j < n && depth > 0) {
                char d = text.charAt(j);
                if (q != 0) { if (d == q) q = 0; }
                else if (d == '"' || d == '\'') q = d;
                else if (d == '[') depth++;
                else if (d == ']') depth--;
                j++;
            }
            if (depth != 0) throw new RenPyException(file, line, "Unterminated [ in text: " + text);
            String expr = text.substring(i + 1, j - 1);
            String flag = null;
            int bang = expr.lastIndexOf('!');
            if (bang > 0 && expr.length() - bang <= 3 && expr.indexOf(']') < 0) { flag = expr.substring(bang + 1); expr = expr.substring(0, bang); }
            Object v;
            try { v = vars.eval(PyParser.parseExprString(expr, file, line)); }
            catch (RenPyException e) { throw new RenPyException(file, line, "In text interpolation [" + expr + "]: " + e.getMessage()); }
            String s = Py.str(v);
            if (flag != null && flag.contains("q")) s = s.replace("{", "{{").replace("[", "[[");
            out.append(s);
            i = j - 1;
        }
        return out.toString();
    }
    private Interpolation() {}
}
