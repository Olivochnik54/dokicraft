package dev.dokicraft.renpy;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A small Python-visible transform value used for DDLC's generated positional presets.
 * It is deliberately independent of the renderer module; the host registers the same
 * properties in its scene transform registry.
 */
public final class RenPyTransformValue implements PyObject {
    private final String name;
    private final Map<String, Object> properties = new LinkedHashMap<>();

    public RenPyTransformValue(String name, Map<String, Object> properties) {
        this.name = name;
        if (properties != null) this.properties.putAll(properties);
    }

    public String name() { return name; }
    public Map<String, Object> properties() { return Map.copyOf(properties); }

    @Override public Object getAttr(String attribute) {
        return switch (attribute) {
            case "name" -> name;
            case "properties", "props" -> properties();
            default -> {
                if (!properties.containsKey(attribute))
                    throw new RenPyException("AttributeError: transform '" + name + "' has no attribute '" + attribute + "'");
                yield properties.get(attribute);
            }
        };
    }

    @Override public void setAttr(String attribute, Object value) {
        if (attribute.equals("name") || attribute.equals("properties") || attribute.equals("props"))
            throw new RenPyException("AttributeError: transform '" + name + "' attribute '" + attribute + "' is read-only");
        properties.put(attribute, value);
    }

    @Override public String toString() { return "<transform " + name + ">"; }
}
