package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;

@FunctionalInterface
public interface PyCallable {
    Object call(List<Object> args, Map<String, Object> kwargs);
}
