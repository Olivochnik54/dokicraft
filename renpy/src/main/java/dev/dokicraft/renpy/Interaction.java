package dev.dokicraft.renpy;

import java.util.List;

public sealed interface Interaction {
    record Say(CharacterDef speaker, String name, String text, boolean extend, int nodeId) implements Interaction {}
    record Menu(String caption, String captionName, List<String> choices, int nodeId) implements Interaction {}
    record Pause(double seconds, boolean transition, boolean hard, int nodeId) implements Interaction {
        public Pause(double seconds, boolean transition, int nodeId) {
            this(seconds, transition, false, nodeId);
        }
    }
    record PoemGame(int nodeId) implements Interaction {}
    record CallScreen(String screenName, List<Object> args, java.util.Map<String, Object> kwargs,
                      int nodeId) implements Interaction {
        public CallScreen {
            screenName = screenName == null ? "" : screenName;
            args = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(args == null ? List.of() : args));
            kwargs = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(kwargs == null ? java.util.Map.of() : kwargs));
        }
    }
    record End() implements Interaction {}
}
