package dev.dokicraft.renpy;

import java.util.*;

public final class Script {
    public final List<Node> nodes = new ArrayList<>();
    public final Map<String, Node.Label> labels = new LinkedHashMap<>();
    public record LabelOrigin(String source, int slot) {}
    public final Map<String, LabelOrigin> labelOrigins = new LinkedHashMap<>();
    public final Map<String, Integer> labelBodyScores = new LinkedHashMap<>();
    public final List<Node> top = new ArrayList<>();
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
    public void addDetachedLabelBlock(List<Node> block) {
        if (block != null && !block.isEmpty()) detachedLabelBlocks.add(block);
    }

    public boolean registerLabel(String name, Node.Label label, String source, int slot, int bodyScore) {
        Node.Label existing = labels.get(name);
        if (existing != null) {
            Integer existingScore = labelBodyScores.get(name);
            if (existingScore == null || bodyScore <= existingScore) return false;
        }
        labels.put(name, label);
        labelOrigins.put(name, new LabelOrigin(source == null ? "<script>" : source, slot));
        labelBodyScores.put(name, Math.max(0, bodyScore));
        return true;
    }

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
