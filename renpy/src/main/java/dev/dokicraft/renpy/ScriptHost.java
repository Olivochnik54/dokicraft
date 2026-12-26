package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;

public interface ScriptHost {
    default void showOnLayer(String layer) {}
    void scene(List<String> imageName, List<String> at);
    void show(List<String> imageName, String asTag, List<String> at, Integer zorder);
    default void showExpression(Object value, String asTag, List<String> at, Integer zorder) {
        if (value instanceof String path && !path.isBlank()) show(List.of(path), asTag, at, zorder);
        else log("show expression value is not supported by this host: " + Py.repr(value));
    }
    void hide(String tag);
    default void showLayer(String layer, List<String> at) { }
    default void window(boolean visible) { }
    double with(TransitionSpec t);
    void play(String channel, String file, double fadeIn, boolean loop, boolean queue);
    default void play(String channel, String file, double fadeIn, boolean loop, boolean queue,
                      double startAtSeconds, double loopStartSeconds) {
        play(channel, file, fadeIn, loop, queue);
    }
    void stop(String channel, double fadeOut);
    void defineImage(List<String> name, Object value);
    void defineTransform(String name, Map<String, Object> props);
    default void defineAnimatedTransform(String name, AtlProgram program) { defineTransform(name, program.evaluate(0)); }
    default void defineParameterizedTransform(String name, List<String> params, List<Expr> defaults,
                                              List<AtlStmt> atl, java.util.function.Function<Expr, Object> eval) {
        defineTransform(name, Map.of());
    }
    default void log(String msg) {}
}
