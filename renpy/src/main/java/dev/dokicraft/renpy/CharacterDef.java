package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/** Результат Character(...) / DynamicCharacter(...), включая совместимый add_history(). */
public final class CharacterDef implements PyObject {
    /** For a dynamic character this stores the expression to evaluate at each say statement. */
    public final Object name;
    public final int color;
    public final String imageTag;
    public final String whatPrefix, whatSuffix;
    public final String whoPrefix, whoSuffix;
    public final boolean dynamicName;
    private final RenPyVariables historyStore;
    /** Ren'Py-compatible defaults passed to display_say for this character. */
    private final Map<String, Object> displayArgs;
    /** Mutable properties supplied to the who/what text widgets and say window. */
    private final Map<String, Object> whoArgs;
    private final Map<String, Object> whatArgs;
    private final Map<String, Object> windowArgs;
    /** Extra keyword arguments passed to the say screen/show function. */
    private final Map<String, Object> showArgs;
    /** Callback keyword arguments (the cb_* Character properties). */
    private final Map<String, Object> cbArgs;

    public CharacterDef(Object name, int color, String imageTag, String whatPrefix, String whatSuffix) {
        this(name, color, imageTag, whatPrefix, whatSuffix, false, null, null, null);
    }

    public CharacterDef(Object name, int color, String imageTag, String whatPrefix, String whatSuffix,
                        boolean dynamicName, String whoPrefix, String whoSuffix) {
        this(name, color, imageTag, whatPrefix, whatSuffix, dynamicName, whoPrefix, whoSuffix, null);
    }

    public CharacterDef(Object name, int color, String imageTag, String whatPrefix, String whatSuffix,
                        boolean dynamicName, String whoPrefix, String whoSuffix, RenPyVariables historyStore) {
        this(name, color, imageTag, whatPrefix, whatSuffix, dynamicName, whoPrefix, whoSuffix,
                historyStore, defaultDisplayArgs());
    }

    public CharacterDef(Object name, int color, String imageTag, String whatPrefix, String whatSuffix,
                        boolean dynamicName, String whoPrefix, String whoSuffix, RenPyVariables historyStore,
                        Map<String, Object> displayArgs) {
        this(name, color, imageTag, whatPrefix, whatSuffix, dynamicName, whoPrefix, whoSuffix,
                historyStore, displayArgs, defaultTextArgs(), defaultTextArgs(),
                Map.of(), Map.of(), Map.of());
    }

    public CharacterDef(Object name, int color, String imageTag, String whatPrefix, String whatSuffix,
                        boolean dynamicName, String whoPrefix, String whoSuffix, RenPyVariables historyStore,
                        Map<String, Object> displayArgs,
                        Map<String, Object> whoArgs, Map<String, Object> whatArgs,
                        Map<String, Object> windowArgs, Map<String, Object> showArgs,
                        Map<String, Object> cbArgs) {
        this.name = name;
        this.color = color;
        this.imageTag = imageTag;
        this.whatPrefix = whatPrefix == null ? "" : whatPrefix;
        this.whatSuffix = whatSuffix == null ? "" : whatSuffix;
        this.dynamicName = dynamicName;
        this.whoPrefix = whoPrefix == null ? "" : whoPrefix;
        this.whoSuffix = whoSuffix == null ? "" : whoSuffix;
        this.historyStore = historyStore;
        this.displayArgs = new LinkedHashMap<>(defaultDisplayArgs());
        if (displayArgs != null) this.displayArgs.putAll(displayArgs);
        this.whoArgs = mutableCopy(defaultTextArgs(), whoArgs);
        this.whatArgs = mutableCopy(defaultTextArgs(), whatArgs);
        this.windowArgs = mutableCopy(Map.of(), windowArgs);
        this.showArgs = mutableCopy(Map.of(), showArgs);
        this.cbArgs = mutableCopy(Map.of(), cbArgs);
    }

    private static Map<String, Object> mutableCopy(Map<String, Object> defaults, Map<String, Object> values) {
        Map<String, Object> result = new LinkedHashMap<>(defaults);
        if (values != null) result.putAll(values);
        return result;
    }

    /** Ren'Py defaults for the who/what text widgets. */
    public static Map<String, Object> defaultTextArgs() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("substitute", Boolean.FALSE);
        return values;
    }

    /**
     * Defaults corresponding to Ren'Py 6.99 ADVCharacter.display_args.
     * A mutable map is intentional: Ren'Py scripts may inspect or change it.
     */
    public static Map<String, Object> defaultDisplayArgs() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("interact", Boolean.TRUE);
        values.put("slow", Boolean.TRUE);
        values.put("afm", Boolean.FALSE);
        values.put("ctc", null);
        values.put("ctc_pause", null);
        values.put("ctc_timedpause", null);
        values.put("ctc_position", "nestled");
        values.put("all_at_once", Boolean.FALSE);
        values.put("with_none", null);
        values.put("callback", null);
        values.put("type", "say");
        return values;
    }

    public boolean isNarrator() { return name == null; }

    /** Ren'Py Character and DynamicCharacter expose add_history(kind, who, what, **kwargs). */
    @Override public Object getAttr(String attribute) {
        if ("add_history".equals(attribute)) return (PyCallable) this::addHistory;
        if ("display_args".equals(attribute)) return displayArgs;
        if ("who_args".equals(attribute)) return whoArgs;
        if ("what_args".equals(attribute)) return whatArgs;
        if ("window_args".equals(attribute)) return windowArgs;
        if ("show_args".equals(attribute)) return showArgs;
        if ("cb_args".equals(attribute)) return cbArgs;
        // These public fields are part of the Character interface in Ren'Py and
        // are useful to script helpers that inspect a character definition.
        if ("name".equals(attribute)) return name;
        if ("image_tag".equals(attribute)) return imageTag;
        if ("who_prefix".equals(attribute)) return whoPrefix;
        if ("who_suffix".equals(attribute)) return whoSuffix;
        if ("what_prefix".equals(attribute)) return whatPrefix;
        if ("what_suffix".equals(attribute)) return whatSuffix;
        if ("dynamic".equals(attribute)) return dynamicName;
        throw new RenPyException("AttributeError: " + (dynamicName ? "DynamicCharacter" : "ADVCharacter")
                + " has no attribute '" + attribute + "'");
    }

    private Object addHistory(List<Object> args, Map<String, Object> kwargs) {
        if (args.size() > 3)
            throw new RenPyException("TypeError: add_history() takes at most 3 positional arguments");
        Object kind = parameter(args, kwargs, 0, "kind", "say");
        Object who = parameter(args, kwargs, 1, "who", defaultWho());
        Object what = parameter(args, kwargs, 2, "what", "");
        if (who == null) who = defaultWho();
        if (what == null) what = "";
        if (historyStore != null)
            return historyStore.addHistoryEntry(kind, who, what, color);
        return new RenPyVariables.HistoryEntry(kind, who, what, color);
    }

    private Object defaultWho() {
        if (name == null) return null;
        Object resolved = name;
        if (dynamicName && historyStore != null && name instanceof String expression) {
            try { resolved = historyStore.eval(expression); }
            catch (RuntimeException ignored) { resolved = expression; }
        }
        return whoPrefix + Py.str(resolved) + whoSuffix;
    }

    private static Object parameter(List<Object> args, Map<String, Object> kwargs,
                                    int index, String name, Object fallback) {
        if (kwargs != null && kwargs.containsKey(name)) return kwargs.get(name);
        return args != null && args.size() > index ? args.get(index) : fallback;
    }

    @Override public void setAttr(String name, Object value) {
        throw new RenPyException("AttributeError: Character attributes are read-only");
    }

    @Override public String toString() { return (dynamicName ? "DynamicCharacter(" : "Character(") + name + ")"; }
}
