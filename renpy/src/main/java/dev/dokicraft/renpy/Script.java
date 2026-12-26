package dev.dokicraft.renpy;

import java.util.*;

/** Скомпилированный сценарий (может состоять из нескольких файлов). */
public final class Script {
    public final List<Node> nodes = new ArrayList<>();
    public final Map<String, Node.Label> labels = new LinkedHashMap<>();
    /** Source file and RPC2 slot that supplied each compiled label (for the runtime audit). */
    public record LabelOrigin(String source, int slot) {}
    public final Map<String, LabelOrigin> labelOrigins = new LinkedHashMap<>();
    /** Best available executable-body score for duplicate compiled labels across RPC2 slots. */
    public final Map<String, Integer> labelBodyScores = new LinkedHashMap<>();
    public final List<Node> top = new ArrayList<>();
    /** Detached label bodies recovered from nested/unsupported compiled AST wrappers or alternate RPC2 slots. */
    private final List<List<Node>> detachedLabelBlocks = new ArrayList<>();
    public record InitEntry(int priority, Node node) {}
    public final List<InitEntry> init = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();

    <N extends Node> N add(N n, String file, int line) {
        n.id = nodes.size(); n.file = file; n.line = line; nodes.add(n); return n;
    }
    public Node node(int id) {
        if (id < 0 || id >= nodes.size()) throw new RenPyException("Bad node id " + id);
        return nodes.get(id);
    }
    /** Keeps a recovered label body linkable without making it fall through from script.top. */
    public void addDetachedLabelBlock(List<Node> block) {
        if (block != null && !block.isEmpty()) detachedLabelBlocks.add(block);
    }

    public boolean registerLabel(String name, Node.Label label, String source, int slot, int bodyScore) {
        Node.Label existing = labels.get(name);
        if (existing != null) {
            // Source .rpy labels (no score) are authoritative. For compiled labels,
            // allow a richer RPC2 slot to replace an empty/translation-only stub.
            Integer existingScore = labelBodyScores.get(name);
            if (existingScore == null || bodyScore <= existingScore) return false;
        }
        labels.put(name, label);
        labelOrigins.put(name, new LabelOrigin(source == null ? "<script>" : source, slot));
        labelBodyScores.put(name, Math.max(0, bodyScore));
        return true;
    }

    /** Вызывать после parse() всех файлов. */
    public void finish() {
        Node.linkBlock(top, null);
        for (List<Node> block : detachedLabelBlocks) Node.linkBlock(block, null);
        for (Node n : nodes) {
            if (n instanceof Node.Jump j && j.label != null && !labels.containsKey(j.label))
                warnings.add(n.file + ":" + n.line + ": jump to unknown label '" + j.label + "'");
            if (n instanceof Node.Call c && c.label != null && !labels.containsKey(c.label))
                warnings.add(n.file + ":" + n.line + ": call of unknown label '" + c.label + "'");
        }
    }
}
