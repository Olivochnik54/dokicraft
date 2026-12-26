package dev.dokicraft.resources;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Joins RPC2 slot extraction with the inert protocol-2 pickle reader. */
public final class RpycCompiledScriptReader {
    private RpycCompiledScriptReader() {}

    public record CompiledSlot(int number, Map<?, ?> metadata, List<?> statements) {
        public CompiledSlot {
            statements = Collections.unmodifiableList(new ArrayList<>(statements));
        }
        public Map<String, Integer> statementClassCounts() {
            Map<String, Integer> counts = new TreeMap<>();
            for (Object statement : statements) {
                String name = statement instanceof RpycPickleReader.PyObject o ? o.className() : statement == null ? "None" : statement.getClass().getSimpleName();
                counts.merge(name, 1, Integer::sum);
            }
            return Collections.unmodifiableMap(counts);
        }
        public List<RpycPickleReader.PyObject> objects(String className) {
            List<RpycPickleReader.PyObject> out = new ArrayList<>();
            for (Object statement : statements)
                if (statement instanceof RpycPickleReader.PyObject object && object.className().equals(className)) out.add(object);
            return List.copyOf(out);
        }
    }

    /** Read every numbered slot. Slot order is preserved; no preferred slot is guessed. */
    public static List<CompiledSlot> read(byte[] rpc2) throws IOException {
        List<RpycContainerReader.Slot> rawSlots = RpycContainerReader.read(rpc2);
        List<CompiledSlot> result = new ArrayList<>(rawSlots.size());
        for (RpycContainerReader.Slot raw : rawSlots) {
            try {
                RpycPickleReader.ScriptData data = RpycPickleReader.readScript(raw.pickle());
                result.add(new CompiledSlot(raw.number(), data.metadata(), data.statements()));
            } catch (IOException e) {
                throw new IOException("Cannot decode RPC2 slot " + raw.number() + ": " + e.getMessage(), e);
            }
        }
        return List.copyOf(result);
    }


    /** Decode one chosen slot only; useful when loading a real game with two large RPC2 streams. */
    public static CompiledSlot readSlot(byte[] rpc2, int slotNumber) throws IOException {
        RpycContainerReader.Slot raw = RpycContainerReader.readSlot(rpc2, slotNumber);
        try {
            RpycPickleReader.ScriptData data = RpycPickleReader.readScript(raw.pickle());
            return new CompiledSlot(raw.number(), data.metadata(), data.statements());
        } catch (IOException e) {
            throw new IOException("Cannot decode RPC2 slot " + raw.number() + ": " + e.getMessage(), e);
        }
    }

    /** Small privacy-safe summary: class names and counts only, never dialogue or expressions. */
    public static String summarize(List<CompiledSlot> slots) {
        StringBuilder out = new StringBuilder("DokiCraft compiled-script summary\n");
        for (CompiledSlot slot : slots) {
            out.append("slot ").append(slot.number()).append(": ").append(slot.statements().size()).append(" top-level entries\n");
            slot.statementClassCounts().forEach((name, count) -> out.append("  ").append(name).append(" × ").append(count).append('\n'));
        }
        return out.toString();
    }
}
