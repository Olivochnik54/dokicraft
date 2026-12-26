package dev.dokicraft.renpy;

import java.util.*;

/** Небольшой набор методов str/list/dict для сценариев. */
final class Methods {
    @SuppressWarnings("unchecked")
    static Object call(Object receiver, String name, List<Object> args) {
        return call(receiver, name, args, Map.of());
    }

    /** Python-like method dispatch; keyword arguments are kept for list.sort/index/pop. */
    @SuppressWarnings("unchecked")
    static Object call(Object r, String name, List<Object> a, Map<String, Object> kwargs) {
        Map<String, Object> kw = kwargs == null ? Map.of() : kwargs;
        if (r instanceof String s) {
            switch (name) {
                case "upper": return s.toUpperCase(Locale.ROOT);
                case "lower": return s.toLowerCase(Locale.ROOT);
                case "strip": return s.strip();
                case "capitalize": return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT);
                case "startswith": return s.startsWith((String) a.get(0));
                case "endswith": return s.endsWith((String) a.get(0));
                case "replace": return s.replace((String) a.get(0), (String) a.get(1));
                case "split": { List<Object> out = new ArrayList<>(); for (String part : (a.isEmpty() ? s.trim().split("\\s+") : s.split(java.util.regex.Pattern.quote((String) a.get(0)), -1))) out.add(part); return out; }
                case "join": { StringBuilder sb = new StringBuilder(); boolean first = true; for (Object o : (Iterable<?>) a.get(0)) { if (!first) sb.append(s); first = false; sb.append(Py.str(o)); } return sb.toString(); }
                case "format": throw new RenPyException("str.format is not supported; use [interpolation]");
            }
        } else if (r instanceof List<?> rawList) {
            List<Object> list = (List<Object>) rawList;
            switch (name) {
                case "append": {
                    requireArity(name, a, 1, 1, kw); list.add(a.get(0)); return null;
                }
                case "extend": {
                    requireArity(name, a, 1, 1, kw);
                    Object value = a.get(0);
                    if (value instanceof Iterable<?> iterable) for (Object item : iterable) list.add(item);
                    else if (value instanceof String text) for (int i = 0; i < text.length(); i++) list.add(String.valueOf(text.charAt(i)));
                    else throw new RenPyException("TypeError: '" + typeName(value) + "' object is not iterable");
                    return null;
                }
                case "insert": {
                    requireArity(name, a, 2, 2, kw);
                    long rawIndex = asIndex(a.get(0), name);
                    long size = list.size();
                    long normalized = rawIndex < 0 ? Math.max(0L, size + rawIndex) : Math.min(size, rawIndex);
                    list.add((int) normalized, a.get(1));
                    return null;
                }
                case "pop": {
                    if (a.size() > 1 || (!kw.isEmpty() && !kw.keySet().equals(Set.of("index"))))
                        throw new RenPyException("TypeError: pop() accepts at most one index argument");
                    if (!a.isEmpty() && kw.containsKey("index")) throw new RenPyException("TypeError: pop() got multiple values for argument 'index'");
                    long rawIndex = !a.isEmpty() ? asIndex(a.get(0), name)
                            : kw.containsKey("index") ? asIndex(kw.get("index"), name) : list.size() - 1L;
                    int index = normalizeExistingIndex(rawIndex, list.size(), name);
                    return list.remove(index);
                }
                case "remove": {
                    requireArity(name, a, 1, 1, kw);
                    for (int i = 0; i < list.size(); i++) if (Py.eq(list.get(i), a.get(0))) { list.remove(i); return null; }
                    throw new RenPyException("ValueError: list.remove(x): x not in list");
                }
                case "clear": {
                    requireArity(name, a, 0, 0, kw); list.clear(); return null;
                }
                case "count": {
                    requireArity(name, a, 1, 1, kw);
                    long count = 0;
                    for (Object item : list) if (Py.eq(item, a.get(0))) count++;
                    return count;
                }
                case "index": {
                    if (a.isEmpty() || a.size() > 3) throw new RenPyException("TypeError: index() expects value and optional start/end");
                    for (String key : kw.keySet()) if (!key.equals("start") && !key.equals("stop"))
                        throw new RenPyException("TypeError: index() got an unexpected keyword argument '" + key + "'");
                    if (a.size() > 1 && kw.containsKey("start") || a.size() > 2 && kw.containsKey("stop"))
                        throw new RenPyException("TypeError: index() got multiple values for a range argument");
                    long start = a.size() > 1 ? asIndex(a.get(1), name) : kw.containsKey("start") ? asIndex(kw.get("start"), name) : 0L;
                    long stop = a.size() > 2 ? asIndex(a.get(2), name) : kw.containsKey("stop") ? asIndex(kw.get("stop"), name) : list.size();
                    int from = normalizeSliceBound(start, list.size());
                    int to = normalizeSliceBound(stop, list.size());
                    for (int i = from; i < to; i++) if (Py.eq(list.get(i), a.get(0))) return (long) i;
                    throw new RenPyException("ValueError: " + Py.repr(a.get(0)) + " is not in list");
                }
                case "reverse": {
                    requireArity(name, a, 0, 0, kw); Collections.reverse(list); return null;
                }
                case "sort": {
                    if (!a.isEmpty()) throw new RenPyException("TypeError: sort() takes no positional arguments");
                    for (String key : kw.keySet()) if (!key.equals("reverse"))
                        throw new RenPyException("TypeError: sort() got an unexpected keyword argument '" + key + "'");
                    boolean reverse = Py.truthy(kw.get("reverse"));
                    list.sort(reverse ? (left, right) -> Py.compare(right, left) : Py::compare);
                    return null;
                }
            }
        } else if (r instanceof Map<?, ?> m) {
            Map<Object, Object> map = (Map<Object, Object>) m;
            switch (name) {
                case "get": return map.containsKey(a.get(0)) ? map.get(a.get(0)) : (a.size() > 1 ? a.get(1) : null);
                case "keys": return new ArrayList<>(map.keySet());
                case "values": return new ArrayList<>(map.values());
                case "items": { List<Object> out = new ArrayList<>(); map.forEach((k, v) -> out.add(new ArrayList<>(List.of(k, v == null ? "None" : v)))); return out; }
                case "pop": return map.remove(a.get(0));
            }
        }
        throw new RenPyException("AttributeError: " + Py.repr(r) + " has no method '" + name + "'");
    }

    private static void requireArity(String name, List<Object> args, int min, int max, Map<String, Object> kwargs) {
        if (!kwargs.isEmpty() || args.size() < min || args.size() > max)
            throw new RenPyException("TypeError: " + name + "() got invalid arguments");
    }
    private static long asIndex(Object value, String method) {
        if (!(value instanceof Number number)) throw new RenPyException("TypeError: " + method + "() indices must be integers");
        return number.longValue();
    }
    private static int normalizeExistingIndex(long index, int size, String method) {
        long normalized = index < 0 ? size + index : index;
        if (normalized < 0 || normalized >= size) throw new RenPyException("IndexError: list index out of range");
        return (int) normalized;
    }
    private static int normalizeSliceBound(long index, int size) {
        long normalized = index < 0 ? size + index : index;
        return (int) Math.max(0L, Math.min(size, normalized));
    }
    private static String typeName(Object value) {
        if (value == null) return "NoneType";
        if (value instanceof Number) return "int";
        if (value instanceof Boolean) return "bool";
        if (value instanceof Map<?, ?>) return "dict";
        return value.getClass().getSimpleName();
    }

    /** Минимальный "%s %d %f %%" форматтер. */
    static String percentFormat(String fmt, Object arg) {
        List<Object> args = arg instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>(List.of(arg == null ? "None" : arg));
        StringBuilder sb = new StringBuilder(); int k = 0;
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c != '%' || i + 1 >= fmt.length()) { sb.append(c); continue; }
            char t = fmt.charAt(++i);
            if (t == '%') { sb.append('%'); continue; }
            Object v = args.get(k++);
            switch (t) {
                case 's' -> sb.append(Py.str(v));
                case 'd' -> sb.append((long) Py.dbl(v));
                case 'f' -> sb.append(String.format(Locale.ROOT, "%f", Py.dbl(v)));
                default -> throw new RenPyException("Unsupported format %" + t);
            }
        }
        return sb.toString();
    }
    private Methods() {}
}
