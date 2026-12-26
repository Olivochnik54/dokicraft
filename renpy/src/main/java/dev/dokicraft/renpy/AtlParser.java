package dev.dokicraft.renpy;

import java.util.*;

/**
 * Разбор подмножества ATL (Animation and Transformation Language): присваивание свойств, linear/ease/easein/easeout,
 * pause, repeat, parallel, block. Неподдерживаемые операторы пропускаются с предупреждением, а не роняют загрузку.
 */
public final class AtlParser {
    private static final Set<String> PROPS = Set.of("xpos", "ypos", "xalign", "yalign", "xanchor", "yanchor", "xcenter", "ycenter",
            "xoffset", "yoffset", "zoom", "alpha", "xzoom", "yzoom", "subpixel", "rotate",
            "xtile", "ytile", "additive", "xsize", "ysize");
    private static final Map<String, String[]> PAIRS = Map.of(
            "anchor", new String[]{"xanchor", "yanchor"}, "pos", new String[]{"xpos", "ypos"},
            "align", new String[]{"xalign", "yalign"}, "offset", new String[]{"xoffset", "yoffset"},
            "center", new String[]{"xcenter", "ycenter"},
            "size", new String[]{"xsize", "ysize"}, "xysize", new String[]{"xsize", "ysize"});
    private static final Set<String> WARPERS = Set.of("linear", "ease", "easein", "easeout",
            "easein_quad", "easeout_quad", "ease_quad", "easein_cubic", "easeout_cubic", "ease_cubic",
            "easein_quart", "easeout_quart", "ease_quart", "easein_quint", "easeout_quint", "ease_quint",
            "easein_expo", "easeout_expo", "easein_sine", "easeout_sine", "ease_sine",
            "easein_circ", "easeout_circ", "easein_back", "easeout_back", "easein_bounce", "easeout_bounce");

    public static List<AtlStmt> parse(List<LineReader.Line> lines, String file, List<String> warnings) {
        List<AtlStmt> out = new ArrayList<>();
        Expr repeatCount = null; boolean hasRepeat = false;
        for (int i = 0; i < lines.size(); i++) {
            LineReader.Line l = lines.get(i);
            if (l.text.equals("parallel:")) {
                List<List<AtlStmt>> blocks = new ArrayList<>();
                blocks.add(parse(l.children, file, warnings));
                while (i + 1 < lines.size() && lines.get(i + 1).text.equals("parallel:")) { i++; blocks.add(parse(lines.get(i).children, file, warnings)); }
                out.add(new AtlStmt.Parallel(blocks));
                continue;
            }
            if (l.text.equals("block:")) { out.addAll(parse(l.children, file, warnings)); continue; }

            TokStream ts = new TokStream(Tok.tokenize(l.text, file, l.no), file, l.no);
            String kw = ts.peek().t == Tok.T.NAME ? ts.peek().s : "";
            if (kw.equals("pause")) {
                ts.next(); out.add(new AtlStmt.Pause(PyParser.parseExpr(ts)));
            } else if (kw.equals("repeat")) {
                ts.next(); hasRepeat = true;
                repeatCount = ts.atEnd() ? null : PyParser.parseExpr(ts);
                if (i != lines.size() - 1) throw new RenPyException(file, l.no, "'repeat' must be the last statement of its block");
            } else if (WARPERS.contains(kw)) {
                ts.next(); Expr dur = PyParser.parseExpr(ts);
                Map<String, Expr> props = new LinkedHashMap<>();
                if (!parseProps(ts, props, file, l.no, warnings)) continue;
                if (props.isEmpty()) throw new RenPyException(file, l.no, "'" + kw + "' needs at least one property");
                out.add(new AtlStmt.Interp(kw, dur, props));
            } else if (PROPS.contains(kw) || PAIRS.containsKey(kw)) {
                Map<String, Expr> props = new LinkedHashMap<>();
                if (parseProps(ts, props, file, l.no, warnings)) out.add(new AtlStmt.Set(props));
            } else if (ts.peek().t == Tok.T.NUM) {
                out.add(new AtlStmt.Pause(PyParser.parseExpr(ts)));              // `7.8` == pause 7.8
            } else if (kw.equals("truecenter") && l.text.strip().equals(kw)) {
                out.add(new AtlStmt.Set(Map.of("xalign", new Expr.Lit(0.5), "yalign", new Expr.Lit(0.5))));
            } else if (kw.equals("dizzy") && DIZZY.matcher(l.text.strip()).matches()) {
                var m = DIZZY.matcher(l.text.strip()); m.matches();
                out.add(dizzy(Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)), file, warnings));
            } else if (l.text.strip().matches("heartbeat2\\(\\s*[0-9.]+\\s*\\)")) {
                double m = Double.parseDouble(l.text.replaceAll("^\\s*heartbeat2\\(|\\)\\s*$", "").trim());
                String beat = "truecenter\nparallel:\n    0.144\n    zoom " + (1 + 0.07 * m) + "\n    easein 0.250 zoom "
                        + (1 + 0.04 * m) + "\n    easeout 0.269 zoom " + (1 + 0.07 * m) + "\n    zoom 1.00\n    1.479\n    repeat\n"
                        + "parallel:\n    easeout_bounce 0.3 xalign " + (0.5 + 0.02 * m) + "\n    easeout_bounce 0.3 xalign "
                        + (0.5 - 0.02 * m) + "\n    repeat\n";
                out.addAll(parse(LineReader.read(beat, file), file, warnings));
            } else if (l.text.strip().matches("[A-Za-z_]\\w*\\s*\\+\\s*[0-9.]+")) {
                out.add(new AtlStmt.Pause(PyParser.parseExpr(ts)));                  // `t + 2.030`
            } else if (kw.matches("[A-Za-z_][A-Za-z_0-9]*") && l.text.strip().equals(kw)) {
                out.add(new AtlStmt.Ref(kw));                                     // another transform by name
            } else {
                warnings.add(file + ":" + l.no + ": ATL statement '" + l.text + "' is not supported and was skipped");
            }
        }
        return hasRepeat ? List.of(new AtlStmt.Loop(out, repeatCount)) : out;
    }

    private static final java.util.regex.Pattern DIZZY =
            java.util.regex.Pattern.compile("dizzy\\(\\s*([0-9.]+)\\s*,\\s*([0-9.]+)\\s*\\)");

    /** cgs.rpy `transform dizzy(m, t)`: two independent looping offsets. */
    private static AtlStmt dizzy(double m, double t, String file, List<String> warnings) {
        StringBuilder x = new StringBuilder("xoffset 0\n"), y = new StringBuilder("yoffset 0\n");
        for (int v : new int[]{10, 5, -5, -3, -10, 0, 5, 0})
            x.append("ease ").append(0.75 * t).append(" xoffset ").append(v * m).append('\n');
        y.append("ease ").append(t).append(" yoffset ").append(5 * m).append('\n')
                .append("ease ").append(2 * t).append(" yoffset ").append(-5 * m).append('\n')
                .append("easein ").append(t).append(" yoffset 0\n");
        return new AtlStmt.Parallel(List.of(parse(LineReader.read(x + "repeat\n", file), file, warnings),
                parse(LineReader.read(y + "repeat\n", file), file, warnings)));
    }

    /** Читает «имя значение [имя значение …]». false — встретилось неподдерживаемое свойство (оператор пропускается). */
    private static boolean parseProps(TokStream ts, Map<String, Expr> into, String file, int line, List<String> warnings) {
        while (!ts.atEnd()) {
            String name = ts.expectName();
            if (PAIRS.containsKey(name)) {
                Expr e = PyParser.parseExpr(ts);
                if (!(e instanceof Expr.ListLit ll) || ll.items().size() != 2) throw new RenPyException(file, line, "'" + name + "' expects (x, y)");
                String[] n = PAIRS.get(name);
                into.put(n[0], ll.items().get(0)); into.put(n[1], ll.items().get(1));
            } else if (PROPS.contains(name)) {
                into.put(name, PyParser.parseExpr(ts));
            } else {
                warnings.add(file + ":" + line + ": ATL property '" + name + "' is not supported; statement skipped");
                return false;
            }
        }
        return true;
    }
    private AtlParser() {}
}
