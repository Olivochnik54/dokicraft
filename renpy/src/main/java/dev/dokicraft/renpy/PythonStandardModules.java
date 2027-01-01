package dev.dokicraft.renpy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

public final class PythonStandardModules {
    private PythonStandardModules() {}

    public static final String DEFAULT_NONUNICODE = "░▒▓█▙▚▞▛▜▝▗▖▘■□▪▫◆◇※۞";

    static Object safeChoice(Random rng, Object sequence, RenPyVariables variables, String apiName) {
        if (sequence instanceof CharSequence chars) {
            int[] points = chars.toString().codePoints().toArray();
            if (points.length == 0) {
                variables.warn(apiName + " received an empty sequence; using '?' fallback");
                return "?";
            }
            return new String(Character.toChars(points[rng.nextInt(points.length)]));
        }
        if (sequence instanceof Collection<?> collection) {
            if (collection.isEmpty()) {
                variables.warn(apiName + " received an empty sequence; using '?' fallback");
                return "?";
            }
            int index = rng.nextInt(collection.size());
            if (collection instanceof List<?> list) return list.get(index);
            int i = 0;
            for (Object value : collection) if (i++ == index) return value;
        }
        if (sequence != null && sequence.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(sequence);
            if (length == 0) {
                variables.warn(apiName + " received an empty sequence; using '?' fallback");
                return "?";
            }
            return java.lang.reflect.Array.get(sequence, rng.nextInt(length));
        }
        variables.warn(apiName + " received a non-sequence value; using '?' fallback");
        return "?";
    }

    static void install(RenPyVariables variables) {
        Random rng = variables.random();
        NamespaceObj random = variables.registerInitModule("random");
        put(random, "random", (a, k) -> { count("random", a, k, 0); return rng.nextDouble(); });
        put(random, "randint", (a, k) -> {
            Object[] v = bind("randint", a, k, new String[]{"a", "b"}, 2);
            long low = integer(v[0], "randint"), high = integer(v[1], "randint");
            if (high < low) throw new RenPyException("ValueError: empty range for randrange()");
            long width = high - low + 1;
            if (width <= 0) return low + (long) Math.floor(rng.nextDouble() * (double) (high - low + 1));
            return low + (long) (rng.nextDouble() * width);
        });
        put(random, "randrange", (a, k) -> {
            Object[] v = bind("randrange", a, k, new String[]{"start", "stop", "step"}, 1);
            long start, stop, step;
            if (a.size() == 1 && !k.containsKey("stop")) { start = 0; stop = integer(v[0], "randrange"); }
            else { start = integer(v[0], "randrange"); stop = v[1] == null ? start : integer(v[1], "randrange"); }
            step = v[2] == null ? 1 : integer(v[2], "randrange");
            if (step == 0) throw new RenPyException("ValueError: zero step for randrange()");
            long count = step > 0 ? Math.max(0, (stop - start + step - 1) / step)
                    : Math.max(0, (start - stop - step - 1) / -step);
            if (count <= 0) throw new RenPyException("ValueError: empty range for randrange()");
            long index = (long) Math.floor(rng.nextDouble() * count);
            return start + index * step;
        });
        put(random, "uniform", (a, k) -> {
            Object[] v = bind("uniform", a, k, new String[]{"a", "b"}, 2);
            double x = Py.dbl(v[0]), y = Py.dbl(v[1]);
            return x + (y - x) * rng.nextDouble();
        });
        put(random, "choice", (a, k) -> {
            Object[] v = bind("choice", a, k, new String[]{"seq"}, 1);
            return safeChoice(rng, v[0], variables, "random.choice");
        });
        put(random, "shuffle", (a, k) -> {
            Object[] v = bind("shuffle", a, k, new String[]{"x"}, 1);
            if (!(v[0] instanceof List<?> list)) throw new RenPyException("TypeError: shuffle() expects a list");
            @SuppressWarnings("unchecked") List<Object> mutable = (List<Object>) list;
            Collections.shuffle(mutable, rng);
            return null;
        });
        put(random, "sample", (a, k) -> {
            Object[] v = bind("sample", a, k, new String[]{"population", "k"}, 2);
            if (!(v[0] instanceof List<?> list)) throw new RenPyException("TypeError: sample() expects a list");
            int n = (int) integer(v[1], "sample");
            if (n < 0 || n > list.size()) throw new RenPyException("ValueError: sample larger than population");
            List<Object> copy = new ArrayList<>(list);
            Collections.shuffle(copy, rng);
            return new ArrayList<>(copy.subList(0, n));
        });
        put(random, "seed", (a, k) -> {
            Object[] v = bind("seed", a, k, new String[]{"a"}, 0);
            if (v[0] == null) rng.setSeed(System.nanoTime());
            else if (v[0] instanceof Number number) rng.setSeed(number.longValue());
            else rng.setSeed(Py.str(v[0]).hashCode());
            return null;
        });

        NamespaceObj math = variables.registerInitModule("math");
        math.map.put("pi", Math.PI); math.map.put("e", Math.E); math.map.put("tau", Math.PI * 2.0);
        math.map.put("inf", Double.POSITIVE_INFINITY); math.map.put("nan", Double.NaN);
        unary(math, "ceil", Math::ceil); unary(math, "floor", Math::floor); unary(math, "sqrt", Math::sqrt);
        unary(math, "sin", Math::sin); unary(math, "cos", Math::cos); unary(math, "tan", Math::tan);
        unary(math, "asin", Math::asin); unary(math, "acos", Math::acos); unary(math, "atan", Math::atan);
        unary(math, "degrees", Math::toDegrees); unary(math, "radians", Math::toRadians);
        unary(math, "log", Math::log); unary(math, "log10", Math::log10); unary(math, "exp", Math::exp);
        unary(math, "fabs", Math::abs); unary(math, "trunc", x -> x < 0 ? Math.ceil(x) : Math.floor(x));
        binary(math, "pow", Math::pow); binary(math, "atan2", Math::atan2); binary(math, "hypot", Math::hypot);
        binary(math, "fmod", (x, y) -> x % y);
        put(math, "isnan", (a, k) -> { Object[] v = bind("isnan", a, k, new String[]{"x"}, 1); return Double.isNaN(Py.dbl(v[0])); });
        put(math, "isinf", (a, k) -> { Object[] v = bind("isinf", a, k, new String[]{"x"}, 1); return Double.isInfinite(Py.dbl(v[0])); });
        put(math, "factorial", (a, k) -> {
            Object[] v = bind("factorial", a, k, new String[]{"n"}, 1);
            long n = integer(v[0], "factorial");
            if (n < 0 || n > 20) throw new RenPyException("ValueError: factorial() only supports 0 <= n <= 20");
            long result = 1; for (long i = 2; i <= n; i++) result *= i;
            return result;
        });

        NamespaceObj subprocess = variables.registerInitModule("subprocess");
        put(subprocess, "check_output",
                (a, k) -> !a.isEmpty() && String.valueOf(a.get(0)).contains("wmic process") ? processList() : "");
        put(subprocess, "call", (a, k) -> 0L);
        variables.registerValue("process_list", new ArrayList<>());

        NamespaceObj os = variables.registerInitModule("os");
        os.map.put("name", System.getProperty("os.name", "unknown").toLowerCase().contains("win") ? "nt" : "posix");
        os.map.put("sep", java.io.File.separator); os.map.put("pathsep", java.io.File.pathSeparator);
        put(os, "getcwd", (a, k) -> { count("os.getcwd", a, k, 0); return System.getProperty("user.dir", "."); });
        put(os, "listdir", (a, k) -> { count("os.listdir", a, k, 1); return new ArrayList<>(); });
        os.map.put("environ", new java.util.LinkedHashMap<Object, Object>(System.getenv()));
        NamespaceObj path = new NamespaceObj(false);
        os.map.put("path", path);
        variables.systemModuleMap().put("os.path", path);
        put(path, "join", (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("TypeError: join() requires at least one path");
            String result = Py.str(a.get(0));
            for (int i = 1; i < a.size(); i++) result = java.nio.file.Paths.get(result, Py.str(a.get(i))).toString();
            return result;
        });
        put(path, "basename", (a, k) -> { Object[] v = bind("basename", a, k, new String[]{"path"}, 1); return java.nio.file.Paths.get(Py.str(v[0])).getFileName().toString(); });
        put(path, "dirname", (a, k) -> { Object[] v = bind("dirname", a, k, new String[]{"path"}, 1); java.nio.file.Path p = java.nio.file.Paths.get(Py.str(v[0])).getParent(); return p == null ? "" : p.toString(); });
        put(path, "splitext", (a, k) -> {
            Object[] v = bind("splitext", a, k, new String[]{"path"}, 1);
            String text = Py.str(v[0]); int slash = Math.max(text.lastIndexOf('/'), text.lastIndexOf('\\')); int dot = text.lastIndexOf('.');
            if (dot <= slash) dot = text.length();
            return new ArrayList<>(List.of(text.substring(0, dot), text.substring(dot)));
        });
        put(path, "normpath", (a, k) -> { Object[] v = bind("normpath", a, k, new String[]{"path"}, 1); return java.nio.file.Paths.get(Py.str(v[0])).normalize().toString(); });
        put(path, "isabs", (a, k) -> { Object[] v = bind("isabs", a, k, new String[]{"path"}, 1); return java.nio.file.Paths.get(Py.str(v[0])).isAbsolute(); });

        NamespaceObj time = variables.registerInitModule("time");
        put(time, "time", (a, k) -> { count("time.time", a, k, 0); return System.currentTimeMillis() / 1000.0; });
        put(time, "monotonic", (a, k) -> { count("time.monotonic", a, k, 0); return System.nanoTime() / 1_000_000_000.0; });
        put(time, "perf_counter", (a, k) -> { count("time.perf_counter", a, k, 0); return System.nanoTime() / 1_000_000_000.0; });
        put(time, "sleep", (a, k) -> {
            Object[] v = bind("sleep", a, k, new String[]{"seconds"}, 1);
            double seconds = Py.dbl(v[0]);
            if (!Double.isFinite(seconds) || seconds < 0) throw new RenPyException("ValueError: sleep length must be non-negative");
            variables.requestPause(seconds, false);
            return null;
        });

        NamespaceObj sys = variables.registerInitModule("sys");
        sys.map.put("platform", System.getProperty("os.name", "unknown").toLowerCase().contains("win") ? "win32" : "linux");
        sys.map.put("version", "DokiCraft Python compatibility runtime");
        sys.map.put("maxsize", Long.MAX_VALUE);
        sys.map.put("modules", variables.systemModuleMap());

        variables.registerInitValue("nonunicode", DEFAULT_NONUNICODE);
        variables.registerInitValue("glitchtext", (PyCallable) (args, kwargs) -> {
            Object[] values = bind("glitchtext", args, kwargs, new String[]{"length"}, 1);
            long length = integer(values[0], "glitchtext");
            if (length < 0 || length > 4096)
                throw new RenPyException("ValueError: glitchtext length must be between 0 and 4096");
            Object rawAlphabet;
            try { rawAlphabet = variables.eval("nonunicode"); }
            catch (RuntimeException ignored) { rawAlphabet = DEFAULT_NONUNICODE; }
            if (!(rawAlphabet instanceof CharSequence chars) || chars.length() == 0) {
                variables.warn("nonunicode is empty; using the built-in DDLC glitch alphabet");
                rawAlphabet = DEFAULT_NONUNICODE;
            }
            String alphabet = rawAlphabet.toString();
            StringBuilder result = new StringBuilder((int) length * 2);
            for (int i = 0; i < length; i++) result.append(safeChoice(rng, alphabet, variables, "glitchtext/random.choice"));
            return result.toString();
        });
    }

    private static void unary(NamespaceObj module, String name, java.util.function.DoubleUnaryOperator function) {
        put(module, name, (a, k) -> { Object[] v = bind(name, a, k, new String[]{"x"}, 1); return function.applyAsDouble(Py.dbl(v[0])); });
    }
    private static void binary(NamespaceObj module, String name, java.util.function.DoubleBinaryOperator function) {
        put(module, name, (a, k) -> { Object[] v = bind(name, a, k, new String[]{"x", "y"}, 2); return function.applyAsDouble(Py.dbl(v[0]), Py.dbl(v[1])); });
    }
    public static String processList() {
        StringBuilder names = new StringBuilder("Description\r\n");
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) appendTasklist(names);
        ProcessHandle.allProcesses().forEach(process -> process.info().command().ifPresent(command ->
                names.append(command.substring(Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\')) + 1))
                        .append("\r\n")));
        return names.toString();
    }

    private static void appendTasklist(StringBuilder names) {
        String root = System.getenv("SystemRoot");
        java.io.File output = null;
        try {
            output = java.io.File.createTempFile("dokicraft-tasks", ".csv");
            Process process = new ProcessBuilder(root == null ? "tasklist" : root + "\\System32\\tasklist.exe",
                    "/fo", "csv", "/nh").redirectErrorStream(true).redirectOutput(output).start();
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
            for (String line : java.nio.file.Files.readAllLines(output.toPath(), java.nio.charset.StandardCharsets.ISO_8859_1)) {
                int end = line.startsWith("\"") ? line.indexOf('"', 1) : -1;
                if (end > 1) names.append(line, 1, end).append("\r\n");
            }
        } catch (java.io.IOException ignored) {
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            if (output != null) output.delete();
        }
    }

    private static void put(NamespaceObj module, String name, PyCallable callable) { module.registerReservedAttribute(name, callable); }
    private static void count(String name, List<Object> args, Map<String, Object> kwargs, int expected) {
        if (args.size() != expected || !kwargs.isEmpty()) throw new RenPyException("TypeError: " + name + "() takes " + expected + " positional arguments");
    }
    private static Object[] bind(String name, List<Object> args, Map<String, Object> kwargs, String[] names, int minimum) {
        if (args.size() > names.length) throw new RenPyException("TypeError: " + name + "() takes at most " + names.length + " arguments");
        Object[] values = new Object[names.length];
        java.util.Arrays.fill(values, null);
        for (int i = 0; i < args.size(); i++) values[i] = args.get(i);
        for (Map.Entry<String, Object> entry : kwargs.entrySet()) {
            int index = -1; for (int i = 0; i < names.length; i++) if (names[i].equals(entry.getKey())) { index = i; break; }
            if (index < 0) throw new RenPyException("TypeError: " + name + "() got an unexpected keyword argument '" + entry.getKey() + "'");
            if (index < args.size()) throw new RenPyException("TypeError: " + name + "() got multiple values for argument '" + entry.getKey() + "'");
            values[index] = entry.getValue();
        }
        if (args.size() < minimum) for (int i = args.size(); i < minimum; i++) if (values[i] == null)
            throw new RenPyException("TypeError: " + name + "() missing required argument '" + names[i] + "'");
        return values;
    }
    private static long integer(Object value, String name) {
        if (!(value instanceof Number) && !(value instanceof Boolean)) throw new RenPyException("TypeError: " + name + "() integer argument expected");
        return (long) Py.dbl(value);
    }
}
