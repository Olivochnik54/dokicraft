package dev.dokicraft.renpy;

import java.util.*;
import java.util.function.Function;

/**
 * Вычисленная ATL-программа. Чистая функция времени: evaluate(t) возвращает значения свойств через t секунд
 * после запуска, поэтому анимация не зависит от частоты кадров и тривиально воспроизводима в тестах.
 */
public final class AtlProgram {
    sealed interface Op {}
    record SetOp(Map<String, Object> props) implements Op {}
    record InterpOp(String warper, double dur, Map<String, Object> props) implements Op {}
    record PauseOp(double dur) implements Op {}
    record LoopOp(List<Op> body, int count) implements Op {}              // count < 0 — бесконечно
    record ParallelOp(List<List<Op>> blocks) implements Op {}
    record CallOp(String name) implements Op {}

    private final List<Op> ops;
    private AtlProgram(List<Op> ops) { this.ops = ops; }

    // ---------------------------------------------------------------- компиляция
    private static final java.util.Map<String, List<AtlStmt>> NAMED = new java.util.concurrent.ConcurrentHashMap<>();
    /** Ren'Py's built-in position transforms: {xalign, yalign}. */
    public static final Map<String, double[]> BUILTIN_POSITIONS = Map.of("truecenter", new double[]{0.5, 0.5},
            "topleft", new double[]{0.0, 0.0}, "topright", new double[]{1.0, 0.0}, "top", new double[]{0.5, 0.0});
    private static final ThreadLocal<Integer> REF_DEPTH = ThreadLocal.withInitial(() -> 0);
    /** Registers a transform's ATL so other transforms can reference it by name (credits_scroll_right -> credits_scroll). */
    public static void registerNamed(String name, List<AtlStmt> stmts) { if (name != null && stmts != null) NAMED.put(name, stmts); }

    public static AtlProgram compile(List<AtlStmt> stmts, Function<Expr, Object> eval) { return new AtlProgram(compileBlock(stmts, eval)); }

    private static List<Op> compileBlock(List<AtlStmt> stmts, Function<Expr, Object> ev) {
        List<Op> out = new ArrayList<>();
        for (AtlStmt s : stmts) {
            switch (s) {
                case AtlStmt.Set x -> out.add(new SetOp(values(x.props(), ev)));
                case AtlStmt.Interp x -> out.add(new InterpOp(x.warper(), seconds(ev.apply(x.duration())), values(x.props(), ev)));
                case AtlStmt.Pause x -> out.add(new PauseOp(seconds(ev.apply(x.duration()))));
                case AtlStmt.Loop x -> {
                    Object c = x.count() == null ? null : ev.apply(x.count());
                    if (c != null && !(c instanceof Long)) throw new RenPyException("repeat count must be an integer");
                    out.add(new LoopOp(compileBlock(x.body(), ev), c == null ? -1 : (int) (long) (Long) c));
                }
                case AtlStmt.Call x -> out.add(new CallOp(x.name()));
                case AtlStmt.Ref x -> {
                    List<AtlStmt> target = NAMED.get(x.name());
                    int depth = REF_DEPTH.get();
                    double[] at = BUILTIN_POSITIONS.get(x.name());
                    if (target == null && at != null) out.add(new SetOp(Map.of("xalign", at[0], "yalign", at[1])));
                    if (target != null && depth < 8) {
                        REF_DEPTH.set(depth + 1);
                        try { out.addAll(compileBlock(target, ev)); } finally { REF_DEPTH.set(depth); }
                    }
                }
                case AtlStmt.Parallel x -> { List<List<Op>> bs = new ArrayList<>(); for (List<AtlStmt> b : x.blocks()) bs.add(compileBlock(b, ev)); out.add(new ParallelOp(bs)); }
            }
        }
        return out;
    }
    private static Map<String, Object> values(Map<String, Expr> in, Function<Expr, Object> ev) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<String, Expr> e : in.entrySet()) {
            Object v = ev.apply(e.getValue());
            if (!(v instanceof Number) && !(v instanceof Boolean)) {
                // An unsupported non-numeric property (e.g. a tuple the engine has no axis for) must not abort the scene.
                System.err.println("[DokiCraft] ATL property '" + e.getKey() + "' ignored, unsupported value " + Py.repr(v));
                continue;
            }
            m.put(e.getKey(), v);
        }
        return m;
    }
    private static double seconds(Object v) {
        if (!(v instanceof Number n)) throw new RenPyException("ATL duration must be a number, got " + Py.repr(v));
        if (n.doubleValue() < 0) throw new RenPyException("ATL duration must not be negative");
        return n.doubleValue();
    }

    // ---------------------------------------------------------------- вычисление
    /** Состояние программы через t секунд после старта (только свойства, которые она задаёт). */
    public Map<String, Object> evaluate(double t) {
        return evaluate(t, Map.of());
    }

    /**
     * Evaluates ATL against the properties already supplied by the displayable.
     * Ren'Py interpolations begin at the current property value, not at an
     * assumed zero/one. This matters for ParameterizedText and images whose
     * declarations already provide xpos/ypos/xcenter/zoom before `at` is applied.
     */
    public Map<String, Object> evaluate(double t, Map<String, Object> initialProperties) {
        Map<String, Object> props = new LinkedHashMap<>();
        if (initialProperties != null) props.putAll(initialProperties);
        exec(ops, Math.max(0, t), props);
        return props;
    }

    /** true — программа только присваивает значения (без времени), т.е. обычный статический transform. */
    public boolean isStatic() { return duration(ops) == 0 && ops.stream().allMatch(o -> o instanceof SetOp); }

    /** True when the program calls a per-frame function (needs re-evaluation even with zero duration). */
    public boolean hasFunctions() { return hasCall(ops); }
    private static boolean hasCall(List<Op> list) {
        for (Op o : list) {
            if (o instanceof CallOp) return true;
            if (o instanceof LoopOp l && hasCall(l.body())) return true;
            if (o instanceof ParallelOp p) for (List<Op> b : p.blocks()) if (hasCall(b)) return true;
        }
        return false;
    }

    /** Длительность одного прохода; бесконечность — если есть бесконечный repeat. */
    public double duration() { return duration(ops); }

    private static double duration(List<Op> ops) {
        double d = 0;
        for (Op o : ops) {
            switch (o) {
                case SetOp x -> { }
                case CallOp x -> { }
                case PauseOp x -> d += x.dur();
                case InterpOp x -> d += x.dur();
                case LoopOp x -> d += x.count() < 0 ? Double.POSITIVE_INFINITY : x.count() * duration(x.body());
                case ParallelOp x -> { double m = 0; for (List<Op> b : x.blocks()) m = Math.max(m, duration(b)); d += m; }
            }
        }
        return d;
    }

    /** Возвращает оставшееся время, если блок завершился раньше t, и -1, если время кончилось внутри блока. */
    private static double exec(List<Op> ops, double t, Map<String, Object> props) {
        for (Op o : ops) {
            switch (o) {
                case SetOp x -> props.putAll(x.props());
                case CallOp x -> AtlFunctions.apply(x.name(), t, props);
                case PauseOp x -> { if (t < x.dur()) return -1; t -= x.dur(); }
                case InterpOp x -> {
                    if (x.dur() > 0 && t < x.dur()) {
                        double f = warp(x.warper(), t / x.dur());
                        Map<String, Object> next = new LinkedHashMap<>();
                        for (Map.Entry<String, Object> e : x.props().entrySet()) next.put(e.getKey(), lerp(props.get(e.getKey()), e.getValue(), f, e.getKey()));
                        props.putAll(next);
                        return -1;
                    }
                    props.putAll(x.props()); t -= x.dur();
                }
                case ParallelOp x -> {
                    boolean running = false; double minLeft = Double.POSITIVE_INFINITY;
                    Map<String, Object> merged = new LinkedHashMap<>();
                    for (List<Op> b : x.blocks()) {
                        Map<String, Object> branch = new LinkedHashMap<>(props);
                        double r = exec(b, t, branch);
                        if (r < 0) running = true; else minLeft = Math.min(minLeft, r);
                        branch.forEach((k, v) -> { if (!Objects.equals(props.get(k), v) || !props.containsKey(k)) merged.put(k, v); });
                    }
                    props.putAll(merged);
                    if (running) return -1;
                    t = Double.isInfinite(minLeft) ? t : minLeft;
                }
                case LoopOp x -> {
                    double r = loop(x, t, props);
                    if (r < 0) return -1;
                    t = r;
                }
            }
        }
        return t;
    }

    private static double loop(LoopOp lp, double t, Map<String, Object> props) {
        double cycle = duration(lp.body());
        if (cycle <= 0) { exec(lp.body(), t, props); return lp.count() < 0 ? -1 : t; }      // мгновенное тело: без зацикливания
        if (lp.count() >= 0) {
            for (int i = 0; i < lp.count(); i++) { double r = exec(lp.body(), t, props); if (r < 0) return -1; t = r; }
            return t;
        }
        if (Double.isInfinite(cycle)) { exec(lp.body(), t, props); return -1; }              // вложенный бесконечный цикл
        double r = exec(lp.body(), t, props);                                                // первый проход «как есть»
        if (r < 0) return -1;
        exec(lp.body(), r % cycle, props);                                                   // дальше — по модулю длины цикла
        return -1;
    }

    // ---------------------------------------------------------------- интерполяция
    /** Функции плавности из документации Ren'Py. */
    public static double warp(String name, double t) {
        double x = Math.max(0.0, Math.min(1.0, t));
        // Ren'Py naming: easein_* ENDS softly (decelerates, Penner "out"), easeout_* STARTS softly (accelerates,
        // Penner "in"), ease_* is symmetric. The plain easein/easeout follow the same rule.
        return switch (name) {
            case "linear" -> x;
            case "ease" -> 0.5 - Math.cos(Math.PI * x) / 2.0;
            case "easein" -> Math.sin(x * Math.PI / 2.0);
            case "easeout" -> 1.0 - Math.cos(x * Math.PI / 2.0);
            case "ease_quad" -> x < 0.5 ? 2.0 * x * x : 1.0 - Math.pow(-2.0 * x + 2.0, 2.0) / 2.0;
            case "ease_cubic" -> x < 0.5 ? 4.0 * x * x * x : 1.0 - Math.pow(-2.0 * x + 2.0, 3.0) / 2.0;
            case "ease_quart" -> x < 0.5 ? 8.0 * x * x * x * x : 1.0 - Math.pow(-2.0 * x + 2.0, 4.0) / 2.0;
            case "ease_quint" -> x < 0.5 ? 16.0 * Math.pow(x, 5.0) : 1.0 - Math.pow(-2.0 * x + 2.0, 5.0) / 2.0;
            case "ease_sine" -> -(Math.cos(Math.PI * x) - 1.0) / 2.0;
            case "easein_quad" -> 1.0 - Math.pow(1.0 - x, 2.0);
            case "easeout_quad" -> x * x;
            case "easein_cubic" -> 1.0 - Math.pow(1.0 - x, 3.0);
            case "easeout_cubic" -> x * x * x;
            case "easein_quart" -> 1.0 - Math.pow(1.0 - x, 4.0);
            case "easeout_quart" -> x * x * x * x;
            case "easein_quint" -> 1.0 - Math.pow(1.0 - x, 5.0);
            case "easeout_quint" -> x * x * x * x * x;
            case "easein_sine" -> Math.sin(x * Math.PI / 2.0);
            case "easeout_sine" -> 1.0 - Math.cos(x * Math.PI / 2.0);
            case "easein_expo" -> x == 1.0 ? 1.0 : 1.0 - Math.pow(2.0, -10.0 * x);
            case "easeout_expo" -> x == 0.0 ? 0.0 : Math.pow(2.0, 10.0 * x - 10.0);
            case "easein_circ" -> Math.sqrt(1.0 - (x - 1.0) * (x - 1.0));
            case "easeout_circ" -> 1.0 - Math.sqrt(1.0 - x * x);
            case "easein_back" -> 1.0 + 2.70158 * Math.pow(x - 1.0, 3.0) + 1.70158 * Math.pow(x - 1.0, 2.0);
            case "easeout_back" -> 2.70158 * x * x * x - 1.70158 * x * x;
            case "easein_bounce" -> bounceOut(x);
            case "easeout_bounce" -> 1.0 - bounceOut(1.0 - x);
            case "ease_bounce" -> x < 0.5
                    ? (1.0 - bounceOut(1.0 - 2.0 * x)) / 2.0
                    : (1.0 + bounceOut(2.0 * x - 1.0)) / 2.0;
            default -> x;
        };
    }

    public static boolean supportsWarper(String name) {
        return switch (name) {
            case "linear", "ease", "easein", "easeout", "ease_cubic",
                    "easein_quad", "easeout_quad", "easein_cubic", "easeout_cubic",
                    "easein_quart", "easeout_quart", "easein_quint", "easeout_quint",
                    "easein_sine", "easeout_sine", "easein_bounce", "easeout_bounce", "ease_bounce",
                    "easein_expo", "easeout_expo", "ease_quad", "ease_quart", "ease_quint", "ease_sine",
                    "easein_circ", "easeout_circ", "easein_back", "easeout_back" -> true;
            default -> false;
        };
    }

    private static double bounceOut(double x) {
        final double n = 7.5625, d = 2.75;
        if (x < 1.0 / d) return n * x * x;
        if (x < 2.0 / d) { x -= 1.5 / d; return n * x * x + 0.75; }
        if (x < 2.5 / d) { x -= 2.25 / d; return n * x * x + 0.9375; }
        x -= 2.625 / d; return n * x * x + 0.984375;
    }

    private static Object lerp(Object from, Object to, double f, String prop) {
        if (!(to instanceof Number tn)) return to;
        Object fr = from;
        if (!(fr instanceof Number)) fr = prop.equals("alpha") || prop.endsWith("zoom") ? (Object) 1.0 : (to instanceof Long ? (Object) 0L : (Object) 0.0);
        double a = ((Number) fr).doubleValue(), v = a + (tn.doubleValue() - a) * f;
        return (to instanceof Long && fr instanceof Long) ? (Object) Math.round(v) : (Object) v;
    }
}
