package dev.dokicraft.resources;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Минимальный десериализатор pickle (протоколы 0–4, только то, что нужно для индекса RPA:
 * словарь «имя файла → список кортежей (смещение, длина[, префикс])»). Никакого исполнения кода:
 * неизвестные опкоды и GLOBAL, кроме _codecs.encode, приводят к ошибке.
 */
final class Unpickler {
    private static final Object MARK = new Object();
    private final byte[] b; private int p;
    private final List<Object> stack = new ArrayList<>();
    private final Map<Integer, Object> memo = new HashMap<>();
    private int memoCounter;

    Unpickler(byte[] data) { this.b = data; }

    Object load() {
        while (true) {
            int op = b[p++] & 0xFF;
            switch (op) {
                case 0x80 -> p++;                                      // PROTO
                case 0x95 -> p += 8;                                   // FRAME
                case '.' -> { return pop(); }                          // STOP
                case '}' -> push(new LinkedHashMap<Object, Object>());
                case ']' -> push(new ArrayList<Object>());
                case ')' -> push(List.of());
                case '(' -> push(MARK);
                case 'N' -> push(null);
                case 0x88 -> push(Boolean.TRUE);
                case 0x89 -> push(Boolean.FALSE);
                case 'K' -> push((long) (b[p++] & 0xFF));
                case 'M' -> { push((long) ((b[p] & 0xFF) | (b[p + 1] & 0xFF) << 8)); p += 2; }
                case 'J' -> { push((long) i32(p)); p += 4; }
                case 0x8a -> { int n = b[p++] & 0xFF; push(longN(n)); }
                case 0x8b -> { int n = i32(p); p += 4; push(longN(n)); }
                case 'X' -> { int n = i32(p); p += 4; push(new String(b, p, n, StandardCharsets.UTF_8)); p += n; }
                case 0x8c -> { int n = b[p++] & 0xFF; push(new String(b, p, n, StandardCharsets.UTF_8)); p += n; }
                case 'U' -> { int n = b[p++] & 0xFF; push(new String(b, p, n, StandardCharsets.UTF_8)); p += n; }
                case 'T' -> { int n = i32(p); p += 4; push(new String(b, p, n, StandardCharsets.UTF_8)); p += n; }
                case 'C' -> { int n = b[p++] & 0xFF; push(Arrays.copyOfRange(b, p, p + n)); p += n; }
                case 'B' -> { int n = i32(p); p += 4; push(Arrays.copyOfRange(b, p, p + n)); p += n; }
                case 0x85 -> { Object x = pop(); push(List.of(x)); }
                case 0x86 -> { Object y = pop(), x = pop(); push(Arrays.asList(x, y)); }
                case 0x87 -> { Object z = pop(), y = pop(), x = pop(); push(Arrays.asList(x, y, z)); }
                case 't' -> push(new ArrayList<>(popMark()));
                case 'l' -> push(new ArrayList<>(popMark()));
                case 'a' -> { Object x = pop(); list(top()).add(x); }
                case 'e' -> { List<Object> items = popMark(); list(top()).addAll(items); }
                case 's' -> { Object v = pop(), k = pop(); map(top()).put(k, v); }
                case 'u' -> { List<Object> items = popMark(); Map<Object, Object> m = map(top()); for (int i = 0; i + 1 < items.size(); i += 2) m.put(items.get(i), items.get(i + 1)); }
                case 'q' -> memo.put(b[p++] & 0xFF, top());
                case 'r' -> { memo.put(i32(p), top()); p += 4; }
                case 0x94 -> memo.put(memoCounter++, top());
                case 'h' -> push(memo.get(b[p++] & 0xFF));
                case 'j' -> { push(memo.get(i32(p))); p += 4; }
                case 'c' -> {
                    String mod = line(), name = line();
                    push(global(mod, name));
                }
                case 0x93 -> { Object name = pop(), mod = pop(); push(global(String.valueOf(mod), String.valueOf(name))); }
                case 'R' -> {
                    Object args = pop(), fn = pop();
                    List<?> a = (List<?>) args;
                    if ("_codecs.encode".equals(fn)) push(((String) a.get(0)).getBytes(StandardCharsets.ISO_8859_1)); // bytes как latin-1
                    else if ("bytes".equals(fn)) push(a.isEmpty() ? new byte[0] : a.get(0) instanceof byte[] bb ? bb : ((String) a.get(0)).getBytes(StandardCharsets.ISO_8859_1));
                    else throw new IllegalStateException("pickle: reduce not allowed");
                }
                case '0' -> pop();
                default -> throw new IllegalStateException("pickle: unsupported opcode 0x" + Integer.toHexString(op) + " at " + (p - 1));
            }
        }
    }

    /** Белый список: только то, что реально встречается в индексах RPA. */
    private static String global(String mod, String name) {
        if (mod.equals("_codecs") && name.equals("encode")) return "_codecs.encode";
        if ((mod.equals("__builtin__") || mod.equals("builtins")) && name.equals("bytes")) return "bytes";
        throw new IllegalStateException("pickle: global not allowed: " + mod + "." + name);
    }
    private void push(Object o) { stack.add(o); }
    private Object pop() { return stack.remove(stack.size() - 1); }
    private Object top() { return stack.get(stack.size() - 1); }
    private List<Object> popMark() {
        int m = stack.size() - 1;
        while (m >= 0 && stack.get(m) != MARK) m--;
        if (m < 0) throw new IllegalStateException("pickle: MARK not found");
        List<Object> items = new ArrayList<>(stack.subList(m + 1, stack.size()));
        while (stack.size() > m) stack.remove(stack.size() - 1);
        return items;
    }
    @SuppressWarnings("unchecked") private static List<Object> list(Object o) { return (List<Object>) o; }
    @SuppressWarnings("unchecked") private static Map<Object, Object> map(Object o) { return (Map<Object, Object>) o; }
    private int i32(int at) { return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24; }
    private long longN(int n) { long v = 0; for (int i = 0; i < n; i++) v |= (long) (b[p + i] & 0xFF) << (8 * i); if (n > 0 && n < 8 && (b[p + n - 1] & 0x80) != 0) v |= -1L << (8 * n); p += n; return v; }
    private String line() { int s = p; while (b[p] != '\n') p++; String r = new String(b, s, p - s, StandardCharsets.UTF_8); p++; return r; }
}
