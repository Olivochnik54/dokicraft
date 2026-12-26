package dev.dokicraft.resources;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Safe, inert reader for the protocol-2 pickle subset observed in DDLC RPC2 files.
 * GLOBAL references remain symbolic names. NEWOBJ creates only {@link PyObject};
 * REDUCE and all code-execution related opcodes are rejected.
 */
public final class RpycPickleReader {
    private static final int MAX_STREAM_BYTES = 256 * 1024 * 1024;
    private static final int MAX_OPCODES = 5_000_000;
    private static final int MAX_STACK_ITEMS = 2_000_000;
    private static final int MAX_CONTAINER_ITEMS = 1_000_000;
    private static final int MAX_MEMO_ITEMS = 2_000_000;

    private RpycPickleReader() {}

    /** Python-2 byte string, kept distinct from a Unicode string. */
    public static final class ByteString {
        private final byte[] bytes;
        public ByteString(byte[] bytes) { this.bytes = bytes.clone(); }
        public byte[] bytes() { return bytes.clone(); }
        public String latin1() { return new String(bytes, StandardCharsets.ISO_8859_1); }
        @Override public boolean equals(Object other) { return other instanceof ByteString value && java.util.Arrays.equals(bytes, value.bytes); }
        @Override public int hashCode() { return java.util.Arrays.hashCode(bytes); }
        @Override public String toString() { return "ByteString(" + bytes.length + " bytes)"; }
    }

    /** Immutable tuple wrapper (tuple contents may point to inert mutable objects). */
    public record Tuple(List<Object> values) {
        public Tuple { values = Collections.unmodifiableList(new ArrayList<>(values)); }
    }

    /** A symbolic Python class instance. No Java or Python constructor is ever called. */
    public static final class PyObject {
        private final String className;
        private final List<Object> constructorArgs;
        private Object state;

        private PyObject(String className, List<Object> constructorArgs) {
            this.className = className;
            this.constructorArgs = Collections.unmodifiableList(new ArrayList<>(constructorArgs));
        }
        public String className() { return className; }
        public List<Object> constructorArgs() { return constructorArgs; }
        public Object state() { return state; }

        /** Reads an attribute from the dictionary portion of BUILD state. */
        public Object field(String name) {
            if (state instanceof Map<?, ?> map) return lookup(map, name);
            if (state instanceof Tuple tuple) {
                // Ren'Py's common __getstate__ form is (slot_state, dict_state).
                for (int i = tuple.values().size() - 1; i >= 0; i--) {
                    Object part = tuple.values().get(i);
                    if (part instanceof Map<?, ?> map) {
                        Object value = lookup(map, name);
                        if (value != null || containsTextKey(map, name)) return value;
                    }
                }
            }
            return null;
        }

        private static Object lookup(Map<?, ?> map, String name) {
            if (map.containsKey(name)) return map.get(name);
            for (Map.Entry<?, ?> entry : map.entrySet())
                if (name.equals(RpycPickleReader.text(entry.getKey()))) return entry.getValue();
            return null;
        }

        private static boolean containsTextKey(Map<?, ?> map, String name) {
            for (Object key : map.keySet()) if (name.equals(RpycPickleReader.text(key))) return true;
            return false;
        }

        public Map<?, ?> fields() {
            if (state instanceof Map<?, ?> map) return map;
            if (state instanceof Tuple tuple) {
                for (int i = tuple.values().size() - 1; i >= 0; i--)
                    if (tuple.values().get(i) instanceof Map<?, ?> map) return map;
            }
            return Map.of();
        }

        private void applyState(Object value) { state = value; }
        @Override public String toString() { return "PyObject(" + className + ")"; }
    }

    public record ScriptData(Map<?, ?> metadata, List<?> statements) {}

    /** Decode one complete protocol-2 pickle stream into inert Java values. */
    public static Object read(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) throw new IOException("Empty pickle stream");
        if (bytes.length > MAX_STREAM_BYTES) throw new IOException("Pickle stream exceeds size limit");
        return new Decoder(bytes).decode();
    }

    /** Validate and expose the standard Ren'Py (metadata, statements) root tuple. */
    public static ScriptData readScript(byte[] bytes) throws IOException {
        Object root = read(bytes);
        if (!(root instanceof Tuple tuple) || tuple.values().size() != 2)
            throw new IOException("Unexpected Ren'Py pickle root: expected tuple[2]");
        Object metadata = tuple.values().get(0);
        Object statements = tuple.values().get(1);
        if (!(metadata instanceof Map<?, ?> map) || !(statements instanceof List<?> list))
            throw new IOException("Unexpected Ren'Py pickle root: expected (dict, list)");
        return new ScriptData(map, list);
    }

    public static String text(Object value) {
        if (value instanceof String s) return s;
        if (value instanceof ByteString b) return b.latin1();
        return null;
    }

    public static List<?> list(Object value) { return value instanceof List<?> l ? l : List.of(); }
    public static List<?> tuple(Object value) { return value instanceof Tuple t ? t.values() : List.of(); }
    public static String fieldText(PyObject object, String field) { return text(object.field(field)); }
    public static long fieldLong(PyObject object, String field, long fallback) {
        Object value = object.field(field);
        return value instanceof Number n ? n.longValue() : fallback;
    }

    private static final class GlobalRef {
        final String name;
        GlobalRef(String name) { this.name = name; }
    }

    private static final class Mark { private Mark() {} }
    private static final Mark MARK = new Mark();

    private static final class Decoder {
        private final byte[] data;
        private int p;
        private int operations;
        private final ArrayList<Object> stack = new ArrayList<>();
        private final Map<Integer, Object> memo = new HashMap<>();

        Decoder(byte[] data) { this.data = data; }

        Object decode() throws IOException {
            while (true) {
                if (++operations > MAX_OPCODES) throw error("Pickle opcode limit exceeded");
                int at = p;
                int op = u8();
                switch (op) {
                    case 0x80 -> {
                        int version = u8();
                        if (version != 2) throw error("Unsupported pickle protocol " + version);
                    }
                    case '.' -> {
                        Object result = pop();
                        if (!stack.isEmpty()) throw error("Unexpected values left on pickle stack");
                        return result;
                    }
                    case 'N' -> push(null);
                    case 0x88 -> push(Boolean.TRUE);
                    case 0x89 -> push(Boolean.FALSE);
                    case 'J' -> push((long) i32());
                    case 'K' -> push((long) u8());
                    case 'M' -> push((long) u16());
                    case 'U' -> push(new ByteString(take(u8())));
                    case 'T' -> push(new ByteString(take(length32())));
                    case 'X' -> push(new String(take(length32()), StandardCharsets.UTF_8));
                    case ')' -> push(new Tuple(List.of()));
                    case 0x85 -> push(new Tuple(Collections.singletonList(pop())));
                    case 0x86 -> {
                        Object b = pop(), a = pop();
                        push(new Tuple(java.util.Arrays.asList(a, b)));
                    }
                    case 0x87 -> {
                        Object c = pop(), b = pop(), a = pop();
                        push(new Tuple(java.util.Arrays.asList(a, b, c)));
                    }
                    case '(' -> push(MARK);
                    case 't' -> push(new Tuple(popMark()));
                    case ']' -> push(new ArrayList<>());
                    case 'a' -> {
                        Object value = pop();
                        list(top()).add(value);
                        checkContainer(list(top()).size());
                    }
                    case 'e' -> {
                        List<Object> values = popMark();
                        List<Object> target = list(top());
                        if ((long) target.size() + values.size() > MAX_CONTAINER_ITEMS) throw error("Pickle list exceeds item limit");
                        target.addAll(values);
                    }
                    case '}' -> push(new LinkedHashMap<>());
                    case 's' -> {
                        Object value = pop(), key = pop();
                        map(top()).put(key, value);
                        checkContainer(map(top()).size());
                    }
                    case 'u' -> {
                        List<Object> values = popMark();
                        if ((values.size() & 1) != 0) throw error("Odd number of dictionary items");
                        Map<Object, Object> target = map(top());
                        if ((long) target.size() + values.size() / 2 > MAX_CONTAINER_ITEMS) throw error("Pickle dictionary exceeds item limit");
                        for (int i = 0; i < values.size(); i += 2) target.put(values.get(i), values.get(i + 1));
                    }
                    case 'c' -> push(new GlobalRef(readLine() + "." + readLine()));
                    case 0x81 -> {
                        Object args = pop();
                        Object cls = pop();
                        if (!(cls instanceof GlobalRef ref)) throw error("NEWOBJ class is not a GLOBAL reference");
                        if (!(args instanceof Tuple tuple)) throw error("NEWOBJ arguments are not a tuple");
                        if (!ref.name.startsWith("renpy.")) throw error("Non-Ren'Py class reference rejected: " + ref.name);
                        push(new PyObject(ref.name, tuple.values()));
                    }
                    case 'b' -> {
                        Object state = pop();
                        Object object = top();
                        if (!(object instanceof PyObject instance)) throw error("BUILD target is not an inert object");
                        instance.applyState(state);
                    }
                    case 'q' -> memoPut(u8());
                    case 'r' -> memoPut(i32());
                    case 'h' -> memoGet(u8());
                    case 'j' -> memoGet(i32());
                    case '0' -> pop();
                    case '1' -> popMark();
                    case '2' -> push(top());
                    default -> throw new IOException("Unsupported pickle opcode 0x" + Integer.toHexString(op) + " at offset " + at);
                }
            }
        }

        private void push(Object value) throws IOException {
            if (stack.size() >= MAX_STACK_ITEMS) throw error("Pickle stack limit exceeded");
            stack.add(value);
        }
        private Object pop() throws IOException {
            if (stack.isEmpty()) throw error("Pickle stack underflow");
            return stack.remove(stack.size() - 1);
        }
        private Object top() throws IOException {
            if (stack.isEmpty()) throw error("Pickle stack underflow");
            return stack.get(stack.size() - 1);
        }
        private List<Object> popMark() throws IOException {
            int mark = stack.size() - 1;
            while (mark >= 0 && stack.get(mark) != MARK) mark--;
            if (mark < 0) throw error("Pickle MARK not found");
            List<Object> values = new ArrayList<>(stack.subList(mark + 1, stack.size()));
            while (stack.size() > mark) stack.remove(stack.size() - 1);
            return values;
        }
        @SuppressWarnings("unchecked")
        private List<Object> list(Object value) throws IOException {
            if (!(value instanceof List<?>)) throw error("Expected list on pickle stack");
            return (List<Object>) value;
        }
        @SuppressWarnings("unchecked")
        private Map<Object, Object> map(Object value) throws IOException {
            if (!(value instanceof Map<?, ?>)) throw error("Expected dictionary on pickle stack");
            return (Map<Object, Object>) value;
        }
        private void memoPut(int index) throws IOException {
            if (index < 0 || index >= MAX_MEMO_ITEMS) throw error("Invalid pickle memo index " + index);
            memo.put(index, top());
        }
        private void memoGet(int index) throws IOException {
            if (!memo.containsKey(index)) throw error("Unknown pickle memo index " + index);
            push(memo.get(index));
        }
        private void checkContainer(int size) throws IOException {
            if (size > MAX_CONTAINER_ITEMS) throw error("Pickle container exceeds item limit");
        }
        private int u8() throws IOException { require(1); return data[p++] & 0xff; }
        private int u16() throws IOException { require(2); int v = (data[p] & 0xff) | ((data[p + 1] & 0xff) << 8); p += 2; return v; }
        private int i32() throws IOException { require(4); int v = (data[p] & 0xff) | ((data[p + 1] & 0xff) << 8) | ((data[p + 2] & 0xff) << 16) | (data[p + 3] << 24); p += 4; return v; }
        private int length32() throws IOException { int n = i32(); if (n < 0 || n > MAX_STREAM_BYTES) throw error("Invalid pickle string length " + n); return n; }
        private byte[] take(int n) throws IOException { if (n < 0 || n > MAX_STREAM_BYTES) throw error("Invalid pickle byte length " + n); require(n); byte[] out = new byte[n]; System.arraycopy(data, p, out, 0, n); p += n; return out; }
        private String readLine() throws IOException {
            int start = p;
            while (p < data.length && data[p] != '\n') p++;
            if (p >= data.length) throw error("Unterminated GLOBAL line");
            String value = new String(data, start, p - start, StandardCharsets.ISO_8859_1);
            p++;
            return value;
        }
        private void require(int n) throws IOException { if (n < 0 || p > data.length - n) throw error("Truncated pickle stream"); }
        private IOException error(String message) { return new IOException(message + " near offset " + p); }
    }
}
