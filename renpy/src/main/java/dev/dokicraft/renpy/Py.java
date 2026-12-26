package dev.dokicraft.renpy;

import java.util.*;

/** Семантика значений Python (truthiness, str/repr, сравнение). */
public final class Py {
    public static boolean truthy(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        if (o instanceof Long l) return l != 0;
        if (o instanceof Double d) return d != 0.0;
        if (o instanceof String s) return !s.isEmpty();
        if (o instanceof Collection<?> c) return !c.isEmpty();
        if (o instanceof Map<?, ?> m) return !m.isEmpty();
        if (o instanceof byte[] bytes) return bytes.length > 0;
        return true;
    }

    public static String str(Object o) {
        if (o == null) return "None";
        if (o instanceof String s) return s;
        if (o instanceof byte[] bytes) return "<" + bytes.length + " bytes>";
        // Ren'Py/DDLC builds dynamic label names from persistent.playthrough.
        // That value can be deserialized as an integral Double (for example 0.0),
        // while the actual compiled labels use integer suffixes ("_1", not "_1.0").
        // Keep repr() faithful to the float type, but normalize integral floats for
        // str() so dynamic labels and string concatenation use the expected name.
        if (o instanceof Double d && Double.isFinite(d)
                && d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString(d.longValue());
        }
        return repr(o);
    }

    public static String repr(Object o) {
        if (o == null) return "None";
        if (o instanceof Boolean b) return b ? "True" : "False";
        if (o instanceof String s) return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
        if (o instanceof byte[] bytes) return "b'<" + bytes.length + " bytes>'";
        if (o instanceof PythonSet) return o.toString();
        if (o instanceof Double d) {
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf(d.longValue()) + ".0";
            return String.valueOf(d);
        }
        if (o instanceof List<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < l.size(); i++) { if (i > 0) sb.append(", "); sb.append(repr(l.get(i))); }
            return sb.append("]").toString();
        }
        if (o instanceof Map<?, ?> m) {
            StringBuilder sb = new StringBuilder("{"); boolean f = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!f) sb.append(", "); f = false;
                sb.append(repr(e.getKey())).append(": ").append(repr(e.getValue()));
            }
            return sb.append("}").toString();
        }
        return String.valueOf(o);
    }

    public static boolean isNum(Object o) { return o instanceof Long || o instanceof Double; }
    public static double dbl(Object o) {
        if (o instanceof Long l) return l;
        if (o instanceof Double d) return d;
        if (o instanceof Boolean b) return b ? 1 : 0;
        throw new RenPyException("Expected a number but got " + repr(o));
    }

    public static boolean eq(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (isNum(a) && isNum(b)) return dbl(a) == dbl(b);
        if (a instanceof Boolean x && isNum(b)) return dbl(x) == dbl(b);
        if (b instanceof Boolean y && isNum(a)) return dbl(a) == dbl(y);
        return a.equals(b);
    }

    @SuppressWarnings("unchecked")
    public static int compare(Object a, Object b) {
        if (isNum(a) && isNum(b)) {
            if (a instanceof Long x && b instanceof Long y) return Long.compare(x, y);
            return Double.compare(dbl(a), dbl(b));
        }
        if (a instanceof String x && b instanceof String y) return x.compareTo(y);
        if (a instanceof Comparable<?> c && a.getClass() == b.getClass()) return ((Comparable<Object>) c).compareTo(b);
        throw new RenPyException("Cannot compare " + repr(a) + " and " + repr(b));
    }

    /** Разбор цвета «#rgb», «#rgba», «#rrggbb», «#rrggbbaa» (порядок Ren'Py) в ARGB. */
    public static int parseColor(String s) {
        // Ren'Py also accepts a bare "rrggbb" / 8-digit string (script-ch22.rpy: Solid("ff0000")).
        boolean bare = s != null && s.matches("[0-9a-fA-F]{6}([0-9a-fA-F]{2})?");
        if (s == null || !bare && !s.startsWith("#")) throw new RenPyException("Bad color: " + s);
        String h = bare ? s : s.substring(1);
        try {
            switch (h.length()) {
                case 3: { int r = Integer.parseInt(h.substring(0, 1), 16) * 17, g = Integer.parseInt(h.substring(1, 2), 16) * 17, b = Integer.parseInt(h.substring(2, 3), 16) * 17; return 0xFF000000 | r << 16 | g << 8 | b; }
                case 4: { int r = Integer.parseInt(h.substring(0, 1), 16) * 17, g = Integer.parseInt(h.substring(1, 2), 16) * 17, b = Integer.parseInt(h.substring(2, 3), 16) * 17, a = Integer.parseInt(h.substring(3, 4), 16) * 17; return a << 24 | r << 16 | g << 8 | b; }
                case 6: return 0xFF000000 | Integer.parseInt(h, 16);
                case 8: { int rgb = Integer.parseInt(h.substring(0, 6), 16), a = Integer.parseInt(h.substring(6, 8), 16); return a << 24 | rgb; }
                default: throw new NumberFormatException();
            }
        } catch (NumberFormatException e) { throw new RenPyException("Bad color: " + s); }
    }

    /** DokiCraft theme files keep their own «#aarrggbb» order. */
    public static int parseThemeColor(String s) {
        if (s != null && s.startsWith("#") && s.length() == 9) s = "#" + s.substring(3) + s.substring(1, 3);
        return parseColor(s);
    }

    private Py() {}
}
