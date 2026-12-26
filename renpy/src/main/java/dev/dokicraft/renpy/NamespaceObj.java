package dev.dokicraft.renpy;

import java.util.LinkedHashMap;
import java.util.Map;

public class NamespaceObj implements PyObject {
    public final Map<String, Object> map = new LinkedHashMap<>();
    private final Map<String, Object> reservedAttributes = new LinkedHashMap<>();
    private final boolean noneForMissing;
    public NamespaceObj(boolean noneForMissing) { this.noneForMissing = noneForMissing; }
    public boolean noneForMissing() { return noneForMissing; }
    public void registerReservedAttribute(String name, Object value) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("attribute name is blank");
        reservedAttributes.put(name, value);
        map.put(name, value);
    }
    public boolean hasRegisteredAttribute(String name) {
        return reservedAttributes.containsKey(name) || map.containsKey(name);
    }
    @Override public Object getAttr(String name) {
        if (reservedAttributes.containsKey(name)) return reservedAttributes.get(name);
        if (map.containsKey(name)) return map.get(name);
        if (name.equals("variant")) return (PyCallable) (args, kwargs) -> Boolean.FALSE;
        if (noneForMissing) return null;
        throw new RenPyException("AttributeError: no attribute '" + name + "'");
    }
    @Override public void setAttr(String name, Object value) { map.put(name, value); }
}
