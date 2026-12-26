package dev.dokicraft.resources;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.Inflater;

/**
 * Чтение архивов Ren'Py RPA-2.0 / RPA-3.0 (публично документированный формат).
 * Файл читается напрямую с диска пользователя; ничего не копируется и не кэшируется на диск.
 */
public final class RpaProvider implements ResourceProvider {
    private record Entry(long offset, long length, byte[] prefix) {}

    private final Path path;
    private final RandomAccessFile raf;
    private final Map<String, Entry> index = new LinkedHashMap<>();

    public RpaProvider(Path path) throws IOException {
        this.path = path;
        this.raf = new RandomAccessFile(path.toFile(), "r");
        try { readIndex(); } catch (IOException | RuntimeException e) { raf.close(); throw e instanceof IOException io ? io : new IOException(e); }
    }

    private void readIndex() throws IOException {
        String header = readLine();
        String[] h = header.trim().split(" ");
        long key = 0, offset;
        if (h[0].equals("RPA-3.0") && h.length >= 3) { offset = Long.parseUnsignedLong(h[1], 16); key = Long.parseUnsignedLong(h[2], 16); }
        else if (h[0].equals("RPA-2.0") && h.length >= 2) { offset = Long.parseUnsignedLong(h[1], 16); }
        else throw new IOException("Unsupported RPA header: " + h[0]);

        raf.seek(offset);
        byte[] comp = new byte[(int) (raf.length() - offset)];
        raf.readFully(comp);
        byte[] raw = inflate(comp);
        Object obj = new Unpickler(raw).load();
        if (!(obj instanceof Map<?, ?> m)) throw new IOException("RPA index is not a dict");
        for (Map.Entry<?, ?> e : m.entrySet()) {
            String name = e.getKey() instanceof byte[] kb ? new String(kb, StandardCharsets.UTF_8) : String.valueOf(e.getKey());
            List<?> parts = (List<?>) e.getValue();
            if (parts.isEmpty()) continue;
            List<?> t = parts.get(0) instanceof List<?> ? (List<?>) parts.get(0) : parts;
            long off = ((Number) t.get(0)).longValue() ^ key, len = ((Number) t.get(1)).longValue() ^ key;
            byte[] prefix = new byte[0];
            if (t.size() > 2) {
                Object pf = t.get(2);
                if (pf instanceof byte[] pb) prefix = pb;
                else if (pf instanceof String ps) prefix = ps.getBytes(StandardCharsets.ISO_8859_1);
            }
            index.put(ResourcePaths.normalize(name), new Entry(off, len, prefix));
        }
    }

    private String readLine() throws IOException {
        StringBuilder sb = new StringBuilder(); int c;
        while ((c = raf.read()) >= 0 && c != '\n' && sb.length() < 256) sb.append((char) c);
        return sb.toString();
    }

    private static byte[] inflate(byte[] data) throws IOException {
        Inflater inf = new Inflater();
        inf.setInput(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length * 4));
        byte[] buf = new byte[8192];
        try {
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                out.write(buf, 0, n);
            }
        } catch (java.util.zip.DataFormatException e) { throw new IOException("Corrupt RPA index", e); }
        finally { inf.end(); }
        return out.toByteArray();
    }

    @Override public String id() { return "rpa:" + path.getFileName(); }
    @Override public boolean exists(String p) { return index.containsKey(ResourcePaths.normalize(p)); }
    @Override public Collection<String> list() { return Collections.unmodifiableSet(index.keySet()); }
    @Override public synchronized Optional<byte[]> read(String p) {
        Entry e = index.get(ResourcePaths.normalize(p));
        if (e == null) return Optional.empty();
        try {
            long dataLen = e.length() - e.prefix().length;
            if (dataLen < 0 || e.length() > Integer.MAX_VALUE) return Optional.empty();
            byte[] out = new byte[(int) e.length()];
            System.arraycopy(e.prefix(), 0, out, 0, e.prefix().length);
            raf.seek(e.offset());
            raf.readFully(out, e.prefix().length, (int) dataLen);
            return Optional.of(out);
        } catch (IOException ex) { return Optional.empty(); }
    }
    @Override public void close() { try { raf.close(); } catch (IOException ignored) { } }
}
