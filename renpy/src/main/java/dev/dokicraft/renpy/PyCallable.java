package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;

/** Функция, доступная из сценариев. Точка расширения: RenPyVariables.registerFunction. */
@FunctionalInterface
public interface PyCallable {
    Object call(List<Object> args, Map<String, Object> kwargs);
}
