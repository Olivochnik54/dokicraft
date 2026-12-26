package dev.dokicraft.engine;

import dev.dokicraft.renpy.Py;
import dev.dokicraft.renpy.PyCallable;
import dev.dokicraft.renpy.PyObject;
import dev.dokicraft.renpy.RenPyException;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Ren'Py/Python-compatible file handle. Resource handles preserve raw bytes;
 * builtins.open handles honor text/binary mode and can write only to DokiCraft's sandbox.
 * Iteration/readline decode UTF-8 for text assets.
 */
public final class RenPyFile implements PyObject, Iterable<String>, AutoCloseable {
    private final String name;
    private byte[] data;
    private final boolean binaryMode;
    private final boolean readable;
    private final boolean writable;
    private final boolean appendMode;
    private final Path writeTarget;
    private int position;
    private boolean closed;

    /** Read-only Ren'Py resource handle. read() deliberately returns raw bytes. */
    public RenPyFile(String name, byte[] data) {
        this(name, data, null, null, true, true, false, false);
    }

    /** Python builtins.open() handle backed by the DokiCraft private data directory. */
    public RenPyFile(String name, byte[] data, String mode, Path writeTarget) {
        this(name, data, mode, writeTarget, mode != null && mode.contains("b"),
                mode != null && (mode.startsWith("r") || mode.contains("+")),
                mode != null && (mode.startsWith("w") || mode.startsWith("a") || mode.startsWith("x") || mode.contains("+")),
                mode != null && mode.startsWith("a"));
        if (appendMode) position = this.data.length;
    }

    private RenPyFile(String name, byte[] data, String mode, Path writeTarget,
                      boolean binaryMode, boolean readable, boolean writable, boolean appendMode) {
        this.name = name == null ? "<resource>" : name;
        this.data = data == null ? new byte[0] : data.clone();
        this.binaryMode = binaryMode;
        this.readable = readable;
        this.writable = writable;
        this.appendMode = appendMode;
        this.writeTarget = writeTarget;
    }

    @Override
    public Object getAttr(String attr) {
        return switch (attr) {
            case "read" -> (PyCallable) (args, kwargs) -> {
                ensureOpen();
                if (args.size() > 1 || !kwargs.isEmpty())
                    throw new RenPyException("TypeError: read() accepts at most one size argument");
                ensureReadable();
                byte[] result;
                if (args.isEmpty()) result = readBytes(data.length - position);
                else {
                    long requested = (long) Py.dbl(args.get(0));
                    result = readBytes(requested < 0 ? data.length - position : (int) Math.min(Integer.MAX_VALUE, requested));
                }
                return binaryMode ? result : new String(result, StandardCharsets.UTF_8);
            };
            case "readline" -> (PyCallable) (args, kwargs) -> {
                ensureNoArgs("readline", args, kwargs);
                ensureReadable();
                return readLine();
            };
            case "readlines" -> (PyCallable) (args, kwargs) -> {
                ensureNoArgs("readlines", args, kwargs);
                ensureReadable();
                List<Object> lines = new ArrayList<>();
                String line;
                while (!(line = readLine()).isEmpty()) lines.add(line);
                return lines;
            };
            case "close" -> (PyCallable) (args, kwargs) -> {
                ensureNoArgs("close", args, kwargs);
                close();
                return null;
            };
            case "write" -> (PyCallable) (args, kwargs) -> {
                ensureOpen();
                if (!writable) throw new RenPyException("OSError: file is not open for writing");
                if (args.size() != 1 || !kwargs.isEmpty())
                    throw new RenPyException("TypeError: write() expects exactly one value");
                Object value = args.get(0);
                byte[] bytes;
                int resultLength;
                if (value instanceof byte[] raw) {
                    bytes = raw.clone();
                    resultLength = raw.length;
                } else if (value instanceof String text) {
                    bytes = text.getBytes(StandardCharsets.UTF_8);
                    resultLength = text.length();
                } else {
                    throw new RenPyException("TypeError: write() argument must be str or bytes");
                }
                writeBytes(bytes);
                return (long) resultLength;
            };
            case "writelines" -> (PyCallable) (args, kwargs) -> {
                ensureOpen();
                if (!writable) throw new RenPyException("OSError: file is not open for writing");
                if (args.size() != 1 || !kwargs.isEmpty() || !(args.get(0) instanceof Iterable<?> lines))
                    throw new RenPyException("TypeError: writelines() expects one iterable");
                for (Object line : lines) {
                    if (line instanceof String text) writeBytes(text.getBytes(StandardCharsets.UTF_8));
                    else if (line instanceof byte[] raw) writeBytes(raw);
                    else throw new RenPyException("TypeError: writelines() items must be str or bytes");
                }
                return null;
            };
            case "flush" -> (PyCallable) (args, kwargs) -> {
                ensureNoArgs("flush", args, kwargs);
                ensureOpen();
                persist();
                return null;
            };
            case "truncate" -> (PyCallable) (args, kwargs) -> {
                ensureOpen();
                if (!writable) throw new RenPyException("OSError: file is not open for writing");
                if (args.size() > 1 || !kwargs.isEmpty())
                    throw new RenPyException("TypeError: truncate() accepts at most one size argument");
                int size = args.isEmpty() ? position : Math.max(0, (int) Math.min(Integer.MAX_VALUE, Py.dbl(args.get(0))));
                data = Arrays.copyOf(data, size);
                if (position > size) position = size;
                persist();
                return (long) size;
            };
            case "readable" -> (PyCallable) (args, kwargs) -> { ensureNoArgs("readable", args, kwargs); return readable; };
            case "writable" -> (PyCallable) (args, kwargs) -> { ensureNoArgs("writable", args, kwargs); return writable; };
            case "seekable" -> (PyCallable) (args, kwargs) -> { ensureNoArgs("seekable", args, kwargs); return Boolean.TRUE; };
            case "__enter__" -> (PyCallable) (args, kwargs) -> { ensureNoArgs("__enter__", args, kwargs); ensureOpen(); return this; };
            case "__exit__" -> (PyCallable) (args, kwargs) -> { close(); return Boolean.FALSE; };
            case "tell" -> (PyCallable) (args, kwargs) -> { ensureNoArgs("tell", args, kwargs); ensureOpen(); return (long) position; };
            case "seek" -> (PyCallable) (args, kwargs) -> {
                ensureOpen();
                if (args.isEmpty() || args.size() > 2 || !kwargs.isEmpty())
                    throw new RenPyException("TypeError: seek() expects offset and optional whence");
                long offset = (long) Py.dbl(args.get(0));
                long base = args.size() > 1 && (long) Py.dbl(args.get(1)) == 1 ? position
                        : args.size() > 1 && (long) Py.dbl(args.get(1)) == 2 ? data.length : 0;
                position = (int) Math.max(0, Math.min(data.length, base + offset));
                return (long) position;
            };
            case "name" -> name;
            case "closed" -> closed;
            default -> throw new RenPyException("AttributeError: file object has no attribute '" + attr + "'");
        };
    }

    @Override
    public void setAttr(String name, Object value) {
        throw new RenPyException("AttributeError: file object attributes are read-only");
    }

    private void ensureReadable() {
        ensureOpen();
        if (!readable) throw new RenPyException("OSError: file is not open for reading");
    }

    private void writeBytes(byte[] incoming) {
        ensureOpen();
        if (appendMode) position = data.length;
        long endLong = (long) position + incoming.length;
        if (endLong > Integer.MAX_VALUE) throw new RenPyException("OSError: file is too large");
        int end = (int) endLong;
        if (end > data.length) data = Arrays.copyOf(data, end);
        System.arraycopy(incoming, 0, data, position, incoming.length);
        position = end;
        persist();
    }

    private void persist() {
        if (writeTarget == null || !writable) return;
        try {
            Path parent = writeTarget.getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(writeTarget, data, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new RenPyException("IOError: could not write '" + name + "': " + e.getMessage());
        }
    }

    private byte[] readBytes(int requested) {
        int count = Math.max(0, Math.min(requested, data.length - position));
        byte[] result = new byte[count];
        System.arraycopy(data, position, result, 0, count);
        position += count;
        return result;
    }

    private String readLine() {
        ensureReadable();
        if (position >= data.length) return "";
        int end = position;
        while (end < data.length && data[end] != '\n') end++;
        if (end < data.length) end++;
        String result = new String(data, position, end - position, StandardCharsets.UTF_8);
        position = end;
        return result;
    }

    private void ensureOpen() {
        if (closed) throw new RenPyException("ValueError: I/O operation on closed file");
    }

    private static void ensureNoArgs(String method, List<Object> args, java.util.Map<String, Object> kwargs) {
        if (!args.isEmpty() || !kwargs.isEmpty())
            throw new RenPyException("TypeError: " + method + "() takes no arguments");
    }

    @Override
    public Iterator<String> iterator() {
        ensureReadable();
        return new Iterator<>() {
            private String next;
            private boolean fetched;
            @Override public boolean hasNext() {
                if (!fetched) { next = readLine(); fetched = true; }
                return !next.isEmpty();
            }
            @Override public String next() {
                if (!hasNext()) throw new NoSuchElementException();
                String result = next;
                next = null;
                fetched = false;
                return result;
            }
        };
    }

    @Override public void close() {
        if (closed) return;
        persist();
        closed = true;
    }

    @Override public String toString() { return "<RenPyFile " + name + ", " + data.length + " bytes>"; }
}
