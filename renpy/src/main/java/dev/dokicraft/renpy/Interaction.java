package dev.dokicraft.renpy;

import java.util.List;

/** То, на чём интерпретатор останавливается и ждёт хост. */
public sealed interface Interaction {
    /** Реплика. text уже с подставленными [переменными], теги {b} и т.п. сохранены. */
    record Say(CharacterDef speaker, String name, String text, boolean extend, int nodeId) implements Interaction {}
    /** Меню выбора. Индекс для RenPyInterpreter.choose() — позиция в choices. */
    record Menu(String caption, String captionName, List<String> choices, int nodeId) implements Interaction {}
    /** seconds < 0 — ждать клика. hard=true запрещает пропуск бессрочной паузы. */
    record Pause(double seconds, boolean transition, boolean hard, int nodeId) implements Interaction {
        /** Compatibility constructor used by ordinary AST pauses and transitions. */
        public Pause(double seconds, boolean transition, int nodeId) {
            this(seconds, transition, false, nodeId);
        }
    }
    /** Native DokiCraft implementation of DDLC's legacy poem minigame label. */
    record PoemGame(int nodeId) implements Interaction {}
    /**
     * A cooperative Ren'Py call_screen() interaction. The interpreter suspends the
     * Python statement at the call site until the host returns a value with
     * chooseCallScreen(), then resumes the same Python expression.
     */
    record CallScreen(String screenName, List<Object> args, java.util.Map<String, Object> kwargs,
                      int nodeId) implements Interaction {
        public CallScreen {
            screenName = screenName == null ? "" : screenName;
            args = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(args == null ? List.of() : args));
            kwargs = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(kwargs == null ? java.util.Map.of() : kwargs));
        }
    }
    /** Скрипт завершён (return из пустого стека). */
    record End() implements Interaction {}
}
