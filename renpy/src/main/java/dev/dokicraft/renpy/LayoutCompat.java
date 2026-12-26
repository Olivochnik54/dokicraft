package dev.dokicraft.renpy;

/**
 * Stand-in for the legacy Ren'Py {@code layout} module that translated or modified gui.rpy files call
 * (for example {@code layout.is_rtl()} on gui.rpy:424). Direction queries answer "left to right"; every other
 * helper is an inert callable so an unknown layout.* call can never abort a script with a NameError/AttributeError.
 */
public final class LayoutCompat implements PyObject {
    @Override public Object getAttr(String name) {
        return switch (name) {
            case "is_rtl", "is_rtl_language", "rtl_language", "is_right_to_left" -> (PyCallable) (a, k) -> Boolean.FALSE;
            case "rtl", "is_rtl_value" -> Boolean.FALSE;
            case "direction" -> "ltr";
            default -> (PyCallable) (a, k) -> null;
        };
    }

    @Override public void setAttr(String name, Object value) { /* read-only compatibility shim */ }
}
