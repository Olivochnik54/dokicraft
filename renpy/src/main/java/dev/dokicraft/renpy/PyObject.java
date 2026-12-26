package dev.dokicraft.renpy;

public interface PyObject {
    Object getAttr(String name);
    void setAttr(String name, Object value);
}
