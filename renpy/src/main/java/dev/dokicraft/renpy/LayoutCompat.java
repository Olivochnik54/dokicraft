package dev.dokicraft.renpy;

public final class LayoutCompat implements PyObject {
    @Override public Object getAttr(String name) {
        return switch (name) {
            case "is_rtl", "is_rtl_language", "rtl_language", "is_right_to_left" -> (PyCallable) (a, k) -> Boolean.FALSE;
            case "rtl", "is_rtl_value" -> Boolean.FALSE;
            case "direction" -> "ltr";
            default -> (PyCallable) (a, k) -> null;
        };
    }

    @Override public void setAttr(String name, Object value) { }
}
