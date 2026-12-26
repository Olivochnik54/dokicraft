package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;

/**
 * Интерфейс между интерпретатором и «движком представления».
 * Интерпретатор ничего не знает про Minecraft, Fabric или рендеринг.
 */
public interface ScriptHost {
    /** Layer of the `show` statement that follows. Not called for attribute changes made by dialogue lines. */
    default void showOnLayer(String layer) {}
    void scene(List<String> imageName, List<String> at);
    void show(List<String> imageName, String asTag, List<String> at, Integer zorder);
    /** Show a runtime-evaluated Ren'Py displayable expression. */
    default void showExpression(Object value, String asTag, List<String> at, Integer zorder) {
        if (value instanceof String path && !path.isBlank()) show(List.of(path), asTag, at, zorder);
        else log("show expression value is not supported by this host: " + Py.repr(value));
    }
    void hide(String tag);
    default void showLayer(String layer, List<String> at) { }
    /** Toggle the standard dialogue window without altering script progression. */
    default void window(boolean visible) { }
    /** Применить переход к накопленным изменениям сцены; вернуть длительность (0 = мгновенно). */
    double with(TransitionSpec t);
    void play(String channel, String file, double fadeIn, boolean loop, boolean queue);
    /** Playback metadata parsed from Ren'Py's <from ...> and <loop ...> directives. */
    default void play(String channel, String file, double fadeIn, boolean loop, boolean queue,
                      double startAtSeconds, double loopStartSeconds) {
        play(channel, file, fadeIn, loop, queue);
    }
    void stop(String channel, double fadeOut);
    void defineImage(List<String> name, Object value);
    void defineTransform(String name, Map<String, Object> props);
    /** Анимированный transform (ATL со временем). По умолчанию — состояние в нулевой момент, т.е. без анимации. */
    default void defineAnimatedTransform(String name, AtlProgram program) { defineTransform(name, program.evaluate(0)); }
    /**
     * A transform with parameters (dip(x, z), hop(x, z) ...). The host instantiates it when a Show
     * statement calls it with arguments; {@code eval} evaluates the ATL expressions.
     */
    default void defineParameterizedTransform(String name, List<String> params, List<Expr> defaults,
                                              List<AtlStmt> atl, java.util.function.Function<Expr, Object> eval) {
        defineTransform(name, Map.of());
    }
    default void log(String msg) {}
}
