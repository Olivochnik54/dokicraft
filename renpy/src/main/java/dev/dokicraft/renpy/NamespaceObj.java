package dev.dokicraft.renpy;

import java.util.LinkedHashMap;
import java.util.Map;

/** Простое пространство имён: renpy, renpy.random, config, persistent. */
public class NamespaceObj implements PyObject {
    public final Map<String, Object> map = new LinkedHashMap<>();
    /** Runtime-owned members take precedence over script assignments to the module. */
    private final Map<String, Object> reservedAttributes = new LinkedHashMap<>();
    private final boolean noneForMissing;
    public NamespaceObj(boolean noneForMissing) { this.noneForMissing = noneForMissing; }
    public boolean noneForMissing() { return noneForMissing; }
    public void registerReservedAttribute(String name, Object value) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("attribute name is blank");
        reservedAttributes.put(name, value);
        map.put(name, value);
    }
    /** Includes engine-reserved attributes even if a script reset the writable mirror map. */
    public boolean hasRegisteredAttribute(String name) {
        return reservedAttributes.containsKey(name) || map.containsKey(name);
    }
    @Override public Object getAttr(String name) {
        if (reservedAttributes.containsKey(name)) return reservedAttributes.get(name);
        if (map.containsKey(name)) return map.get(name);
        // Ren'Py exposes gui.variant(name) during GUI bootstrap. Some compiled
        // DDLC expressions reach this compatibility layer through an aliased
        // generic module namespace rather than the dedicated GuiNamespace. Keep
        // the fallback here too, but never override a real/script-defined member.
        if (name.equals("variant")) return (PyCallable) (args, kwargs) -> Boolean.FALSE;
        if (noneForMissing) return null;
        throw new RenPyException("AttributeError: no attribute '" + name + "'");
    }
    @Override public void setAttr(String name, Object value) { map.put(name, value); }
}
