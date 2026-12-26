package dev.dokicraft.renpy;

/** Объект с атрибутами (persistent, renpy, renpy.random ...). */
public interface PyObject {
    Object getAttr(String name);
    void setAttr(String name, Object value);
}
