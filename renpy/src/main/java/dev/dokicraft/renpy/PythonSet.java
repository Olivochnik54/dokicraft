package dev.dokicraft.renpy;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Ordered Python-compatible set/frozenset value for the restricted Ren'Py interpreter.
 * Values use Py.eq rather than Java hash equality so Python's True == 1 semantics hold.
 */
final class PythonSet extends AbstractSet<Object> implements PyObject, PyBinaryOperator {
    private final List<Object> values = new ArrayList<>();
    private final boolean frozen;

    private PythonSet(boolean frozen) { this.frozen = frozen; }

    static PythonSet mutable(Iterable<?> source) {
        return from(source, false);
    }

    static PythonSet immutable(Iterable<?> source) {
        return from(source, true);
    }

    static PythonSet empty(boolean frozen) { return new PythonSet(frozen); }

    private static PythonSet from(Iterable<?> source, boolean frozen) {
        PythonSet result = new PythonSet(frozen);
        if (source != null) for (Object value : source) result.addInternal(value);
        return result;
    }

    boolean frozen() { return frozen; }

    @Override public int size() { return values.size(); }

    @Override public boolean contains(Object candidate) {
        checkHashable(candidate);
        for (Object value : values) if (Py.eq(value, candidate)) return true;
        return false;
    }

    @Override public Iterator<Object> iterator() {
        return Collections.unmodifiableList(new ArrayList<>(values)).iterator();
    }

    @Override public boolean add(Object value) {
        requireMutable("add");
        checkHashable(value);
        return addInternal(value);
    }

    private boolean addInternal(Object value) {
        checkHashable(value);
        if (contains(value)) return false;
        values.add(value);
        return true;
    }

    @Override public boolean remove(Object value) {
        requireMutable("remove");
        for (int i = 0; i < values.size(); i++) {
            if (Py.eq(values.get(i), value)) {
                values.remove(i);
                return true;
            }
        }
        return false;
    }

    @Override public void clear() {
        requireMutable("clear");
        values.clear();
    }

    private void requireMutable(String method) {
        if (frozen) throw new RenPyException("AttributeError: 'frozenset' object has no attribute '" + method + "'");
    }

    private static void checkHashable(Object value) {
        if (value instanceof List<?> || value instanceof Map<?, ?>
                || value instanceof Collection<?> && !(value instanceof PythonSet set && set.frozen)) {
            throw new RenPyException("TypeError: unhashable type: '" + typeName(value) + "'");
        }
    }

    private static String typeName(Object value) {
        if (value == null) return "NoneType";
        if (value instanceof String) return "str";
        if (value instanceof Boolean) return "bool";
        if (value instanceof Number) return "int";
        if (value instanceof Map<?, ?>) return "dict";
        if (value instanceof List<?>) return "list";
        if (value instanceof Collection<?>) return value instanceof PythonSet set && set.frozen ? "frozenset" : "set";
        return value.getClass().getSimpleName();
    }

    Object discard(Object value) {
        requireMutable("discard");
        for (int i = 0; i < values.size(); i++) {
            if (Py.eq(values.get(i), value)) { values.remove(i); break; }
        }
        return null;
    }

    Object pop() {
        requireMutable("pop");
        if (values.isEmpty()) throw new RenPyException("KeyError: 'pop from an empty set'");
        return values.remove(values.size() - 1);
    }

    Object update(List<Object> iterables) {
        requireMutable("update");
        for (Object iterable : iterables) for (Object value : valuesOf(iterable, "update")) addInternal(value);
        return null;
    }

    PythonSet union(List<Object> iterables) {
        PythonSet result = copySet();
        for (Object iterable : iterables) for (Object value : valuesOf(iterable, "union")) result.addInternal(value);
        return result;
    }

    PythonSet intersection(List<Object> iterables) {
        PythonSet result = copySet();
        for (Object iterable : iterables) {
            List<Object> other = valuesOf(iterable, "intersection");
            result.values.removeIf(value -> !containsValue(other, value));
        }
        return result;
    }

    PythonSet difference(List<Object> iterables) {
        PythonSet result = copySet();
        for (Object iterable : iterables) {
            List<Object> other = valuesOf(iterable, "difference");
            result.values.removeIf(value -> containsValue(other, value));
        }
        return result;
    }

    PythonSet symmetricDifference(Object iterable) {
        List<Object> other = valuesOf(iterable, "symmetric_difference");
        PythonSet result = new PythonSet(frozen);
        for (Object value : values) if (!containsValue(other, value)) result.addInternal(value);
        for (Object value : other) if (!contains(value)) result.addInternal(value);
        return result;
    }

    boolean isSubsetOf(Object iterable) {
        List<Object> other = valuesOf(iterable, "issubset");
        for (Object value : values) if (!containsValue(other, value)) return false;
        return true;
    }

    boolean isSupersetOf(Object iterable) {
        for (Object value : valuesOf(iterable, "issuperset")) if (!contains(value)) return false;
        return true;
    }

    boolean isDisjointFrom(Object iterable) {
        for (Object value : valuesOf(iterable, "isdisjoint")) if (contains(value)) return false;
        return true;
    }

    boolean isSubsetOfSet(PythonSet other) { return isSubsetOf(other); }
    boolean isSupersetOfSet(PythonSet other) { return isSupersetOf(other); }

    @Override public int hashCode() {
        int hash = 0;
        for (Object value : values) {
            if (value instanceof Boolean || Py.isNum(value)) hash += Double.hashCode(Py.dbl(value));
            else if (value instanceof PythonSet nested) hash += nested.hashCode();
            else if (value instanceof byte[] bytes) hash += java.util.Arrays.hashCode(bytes);
            else hash += value == null ? 0 : value.hashCode();
        }
        return hash;
    }

    private PythonSet copySet() { return from(values, frozen); }

    private static boolean containsValue(List<?> values, Object needle) {
        for (Object value : values) if (Py.eq(value, needle)) return true;
        return false;
    }

    private static List<Object> valuesOf(Object value, String operation) {
        List<Object> result = new ArrayList<>();
        if (value instanceof String text) text.codePoints().forEach(cp -> result.add(new String(Character.toChars(cp))));
        else if (value instanceof Iterable<?> iterable) for (Object item : iterable) result.add(item);
        else if (value instanceof Map<?, ?> map) result.addAll(map.keySet());
        else if (value instanceof byte[] bytes) for (byte item : bytes) result.add((long) (item & 255));
        else throw new RenPyException("TypeError: '" + typeName(value) + "' object is not iterable");
        for (Object item : result) checkHashable(item);
        return result;
    }

    @Override public Object getAttr(String name) {
        return switch (name) {
            case "add" -> frozen ? missingMethod(name) : method(name, 1, 1, args -> { add(args.get(0)); return null; });
            case "remove" -> frozen ? missingMethod(name) : method(name, 1, 1, args -> {
                if (!remove(args.get(0))) throw new RenPyException("KeyError: " + Py.repr(args.get(0)));
                return null;
            });
            case "discard" -> frozen ? missingMethod(name) : method(name, 1, 1, args -> discard(args.get(0)));
            case "pop" -> frozen ? missingMethod(name) : method(name, 0, 0, args -> pop());
            case "clear" -> frozen ? missingMethod(name) : method(name, 0, 0, args -> { clear(); return null; });
            case "update" -> frozen ? missingMethod(name) : (PyCallable) (args, kwargs) -> {
                requireNoKeywords(name, kwargs);
                update(args);
                return null;
            };
            case "union" -> method(name, 0, Integer.MAX_VALUE, this::union);
            case "intersection" -> method(name, 0, Integer.MAX_VALUE, this::intersection);
            case "difference" -> method(name, 0, Integer.MAX_VALUE, this::difference);
            case "symmetric_difference" -> method(name, 1, 1, args -> symmetricDifference(args.get(0)));
            case "issubset" -> method(name, 1, 1, args -> isSubsetOf(args.get(0)));
            case "issuperset" -> method(name, 1, 1, args -> isSupersetOf(args.get(0)));
            case "isdisjoint" -> method(name, 1, 1, args -> isDisjointFrom(args.get(0)));
            case "copy" -> method(name, 0, 0, args -> copySet());
            case "intersection_update" -> frozen ? missingMethod(name) : (PyCallable) (args, kwargs) -> {
                requireNoKeywords(name, kwargs); PythonSet updated = intersection(args); values.clear(); values.addAll(updated.values); return null;
            };
            case "difference_update" -> frozen ? missingMethod(name) : (PyCallable) (args, kwargs) -> {
                requireNoKeywords(name, kwargs); PythonSet updated = difference(args); values.clear(); values.addAll(updated.values); return null;
            };
            case "symmetric_difference_update" -> frozen ? missingMethod(name) : method(name, 1, 1,
                    args -> { PythonSet updated = symmetricDifference(args.get(0)); values.clear(); values.addAll(updated.values); return null; });
            default -> throw new RenPyException("AttributeError: '" + (frozen ? "frozenset" : "set")
                    + "' object has no attribute '" + name + "'");
        };
    }

    @Override public void setAttr(String name, Object value) {
        throw new RenPyException("AttributeError: '" + (frozen ? "frozenset" : "set") + "' object has no attribute '" + name + "'");
    }

    private interface SetMethod { Object call(List<Object> args); }

    private static PyCallable missingMethod(String name) {
        throw new RenPyException("AttributeError: 'frozenset' object has no attribute '" + name + "'");
    }

    private static PyCallable method(String name, int min, int max, SetMethod callback) {
        return (args, kwargs) -> {
            requireNoKeywords(name, kwargs);
            if (args.size() < min || args.size() > max)
                throw new RenPyException("TypeError: " + name + "() takes " + min + " to " + max + " argument(s)");
            return callback.call(args);
        };
    }

    private static void requireNoKeywords(String name, Map<String, Object> kwargs) {
        if (!kwargs.isEmpty()) throw new RenPyException("TypeError: " + name + "() got an unexpected keyword argument '"
                + kwargs.keySet().iterator().next() + "'");
    }

    @Override public Object applyBinary(String operator, Object right) {
        return switch (operator) {
            case "|" -> union(Collections.singletonList(right));
            case "&" -> intersection(Collections.singletonList(right));
            case "-" -> difference(Collections.singletonList(right));
            case "^" -> symmetricDifference(right);
            default -> throw new RenPyException("Unsupported operand types for " + operator + " and set");
        };
    }

    @Override public String toString() {
        if (values.isEmpty()) return frozen ? "frozenset()" : "set()";
        StringBuilder text = new StringBuilder();
        if (frozen) text.append("frozenset(");
        text.append("{");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) text.append(", ");
            text.append(Py.repr(values.get(i)));
        }
        text.append("}");
        if (frozen) text.append(")");
        return text.toString();
    }
}
