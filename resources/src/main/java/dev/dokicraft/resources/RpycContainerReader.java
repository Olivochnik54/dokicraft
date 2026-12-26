package dev.dokicraft.resources;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.InflaterInputStream;

/** Reads the RPC2 container and inflates its numbered zlib slots.
 *  It does not deserialize or execute the pickle payloads.
 */
public final class RpycContainerReader {
    private static final byte[] MAGIC = {'R','E','N','P','Y',' ','R','P','C','2'};
    private static final int HEADER_START = 10;
    private static final int ENTRY_SIZE = 12;
    private static final int MAX_SLOTS = 64;
    private static final int MAX_INFLATED_SLOT = 128 * 1024 * 1024;

    private RpycContainerReader() {}

    public record Slot(int number, int offset, int compressedLength, byte[] pickle) {
        public Slot {
            pickle = pickle.clone();
        }
        @Override public byte[] pickle() { return pickle.clone(); }
    }

    private record SlotEntry(int number, int offset, int length) {}

    public static List<Slot> read(byte[] file) throws IOException {
        return readInternal(file, null);
    }

    /** Inflates only the requested slot while validating the complete slot table. */
    public static Slot readSlot(byte[] file, int slotNumber) throws IOException {
        if (slotNumber <= 0) throw new IOException("RPC2 slot number must be positive");
        List<Slot> selected = readInternal(file, slotNumber);
        if (selected.isEmpty()) throw new IOException("RPC2 file has no slot " + slotNumber);
        return selected.get(0);
    }

    private static List<Slot> readInternal(byte[] file, Integer requestedSlot) throws IOException {
        if (file == null || file.length < HEADER_START + ENTRY_SIZE)
            throw new IOException("RPC2 file is shorter than its header");
        for (int i = 0; i < MAGIC.length; i++) {
            if (file[i] != MAGIC[i]) throw new IOException("Not a RENPY RPC2 container");
        }

        List<SlotEntry> entries = new ArrayList<>();
        int p = HEADER_START;
        boolean terminated = false;
        while (p + ENTRY_SIZE <= file.length && entries.size() < MAX_SLOTS) {
            int number = i32le(file, p);
            int offset = i32le(file, p + 4);
            int length = i32le(file, p + 8);
            p += ENTRY_SIZE;
            if (number == 0 && offset == 0 && length == 0) {
                terminated = true;
                break;
            }
            if (number <= 0 || offset < p || length <= 0)
                throw new IOException("Invalid RPC2 slot table entry: slot=" + number);
            long end = (long) offset + length;
            if (end > file.length) throw new IOException("RPC2 slot " + number + " extends beyond file");
            for (SlotEntry prior : entries) {
                long a0 = prior.offset(), a1 = a0 + prior.length();
                if (offset < a1 && a0 < end) throw new IOException("Overlapping RPC2 slots");
                if (prior.number() == number) throw new IOException("Duplicate RPC2 slot number " + number);
            }
            entries.add(new SlotEntry(number, offset, length));
        }
        if (!terminated) throw new IOException("RPC2 slot table has no zero terminator or exceeds limits");
        if (entries.isEmpty()) throw new IOException("RPC2 container has no slots");
        for (SlotEntry entry : entries)
            if (entry.offset() < p) throw new IOException("RPC2 slot " + entry.number() + " overlaps the slot table");

        List<Slot> slots = new ArrayList<>();
        for (SlotEntry entry : entries) {
            if (requestedSlot != null && entry.number() != requestedSlot) continue;
            byte[] compressed = new byte[entry.length()];
            System.arraycopy(file, entry.offset(), compressed, 0, entry.length());
            slots.add(new Slot(entry.number(), entry.offset(), entry.length(), inflate(compressed, entry.number())));
        }
        if (requestedSlot != null && slots.isEmpty()) throw new IOException("RPC2 file has no slot " + requestedSlot);
        return Collections.unmodifiableList(slots);
    }

    private static byte[] inflate(byte[] compressed, int slot) throws IOException {
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(compressed.length * 3, 1 << 20))) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buffer)) != -1) {
                total += n;
                if (total > MAX_INFLATED_SLOT) throw new IOException("RPC2 slot " + slot + " exceeds inflate limit");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IOException("Cannot inflate RPC2 slot " + slot + ": " + e.getMessage(), e);
        }
    }

    private static int i32le(byte[] b, int p) {
        return (b[p] & 255) | ((b[p + 1] & 255) << 8) | ((b[p + 2] & 255) << 16) | (b[p + 3] << 24);
    }
}
