package dev.dokicraft.renpy;

import java.util.*;
import java.util.function.Consumer;

/**
 * Хранилище переменных и вычислитель Python-подмножества.
 * <ul>
 *   <li>vars — сохраняемые переменные (default, присваивания через $);</li>
 *   <li>defined — константы define (не сохраняются, пересоздаются при запуске);</li>
 *   <li>persistent — переживает перезапуск игры.</li>
 * </ul>
 */
public final class RenPyVariables {
    /** Minimal Ren'Py dialogue-history object exposed to script code. */
    /**
     * Data-only representation of a Ren'Py screen action. Screens are interpreted by
     * the UI host; keeping action type/arguments as a first-class value means compiled
     * screen declarations can construct and pass actions without NameError or loss of
     * their payload. No arbitrary callback is executed while an action is constructed.
     */
    public static final class ScreenAction implements PyObject {
        private final String action;
        private final List<Object> arguments;
        private final Map<String, Object> keywords;

        public ScreenAction(String action, List<Object> arguments, Map<String, Object> keywords) {
            this.action = action;
            this.arguments = Collections.unmodifiableList(new ArrayList<>(arguments == null ? List.of() : arguments));
            this.keywords = Collections.unmodifiableMap(new LinkedHashMap<>(keywords == null ? Map.of() : keywords));
        }
        public String action() { return action; }
        public List<Object> arguments() { return arguments; }
        public Map<String, Object> keywords() { return keywords; }
        @Override public Object getAttr(String name) {
            return switch (name) {
                case "action", "name", "kind" -> action;
                case "args", "arguments" -> arguments;
                case "kwargs", "keywords" -> keywords;
                case "value" -> !arguments.isEmpty() ? arguments.get(0) : keywords.get("value");
                default -> throw new RenPyException("AttributeError: ScreenAction has no attribute '" + name + "'");
            };
        }
        @Override public void setAttr(String name, Object value) {
            throw new RenPyException("AttributeError: ScreenAction is immutable");
        }
        @Override public String toString() { return "<" + action + "Action " + arguments + ">"; }
    }

    public static final class HistoryEntry implements PyObject {
        private Object kind;
        private Object who;
        private Object what;
        private int whoColor;

        public HistoryEntry(Object who, Object what) { this("say", who, what, 0xFFFFFFFF); }
        public HistoryEntry(Object kind, Object who, Object what, int whoColor) {
            this.kind = kind == null ? "say" : kind;
            this.who = who;
            this.what = what;
            this.whoColor = whoColor;
        }

        @Override public Object getAttr(String name) {
            return switch (name) {
                case "kind" -> kind;
                case "who" -> who;
                case "what" -> what;
                case "who_color", "whoColor", "color" -> whoColor;
                default -> throw new RenPyException("AttributeError: HistoryEntry has no attribute '" + name + "'");
            };
        }

        @Override public void setAttr(String name, Object value) {
            switch (name) {
                case "kind" -> kind = value;
                case "who" -> who = value;
                case "what" -> what = value;
                case "who_color", "whoColor", "color" -> whoColor = value instanceof Number n ? n.intValue() : whoColor;
                default -> throw new RenPyException("AttributeError: HistoryEntry has no attribute '" + name + "'");
            }
        }
    }

    public final Map<String, Object> vars = new LinkedHashMap<>();
    public final Map<String, Object> defined = new LinkedHashMap<>();
    private final Map<String, Object> defaults = new LinkedHashMap<>();
    /** Values created by init-python code (functions, classes, and module globals).
     * Ren'Py keeps these for the lifetime of the process; a new game resets only the
     * ordinary store values, not the definitions installed during initialization.
     */
    private final Map<String, Object> initStore = new LinkedHashMap<>();
    private boolean initStoreCaptured;
    /** Immutable pre-init baseline used by full_restart/utter_restart before init is re-run. */
    private boolean preInitBaselineCaptured;
    private Map<String, Object> preInitVars = Map.of();
    private Map<String, Object> preInitDefined = Map.of();
    private Map<String, Object> preInitDefaults = Map.of();
    private Map<String, Object> preInitBuiltins = Map.of();
    private Map<String, Object> preInitSystemModules = Map.of();
    private Map<String, NamespaceObj> preInitNamespaces = Map.of();
    private final IdentityHashMap<NamespaceObj, Map<String, Object>> preInitNamespaceMaps = new IdentityHashMap<>();
    public final NamespaceObj persistent = new NamespaceObj(true);
    public final NamespaceObj config = new NamespaceObj(true);
    private final Map<String, Object> builtins = new HashMap<>();
    private final Map<String, NamespaceObj> namespaces = new HashMap<>();
    private NamespaceObj renpyStoreModule;
    /** Python sys.modules registry; the "renpy" entry aliases the live engine module object. */
    private final Map<String, Object> systemModules = new LinkedHashMap<>();
    /** Call-local scopes. The first entry is the innermost active Python function/class body. */
    private static final class Scope {
        final Map<String, Object> values = new LinkedHashMap<>();
        final Set<String> globals = new HashSet<>();
        Scope() {}
        Scope(Map<String, Object> initial) { values.putAll(initial); }
    }
    private final Deque<Scope> localScopes = new ArrayDeque<>();
    /** Cooperative pause requested by renpy.ui.interact() or renpy.pause() during a Python block. */
    public record PendingPause(double seconds, boolean hard) {}
    private PendingPause pendingPause;
    /** Cooperative yield used by RenPyInterpreter.display_menu(). */
    public static final class PyInteractionSignal extends RuntimeException {
        public PyInteractionSignal() { super(null, null, false, false); }
    }
    /** Python statement-list continuation: resume at the statement that requested a menu. */
    private record ResumeFrame(List<PyStmt> body, int statementIndex) {}
    private final Deque<ResumeFrame> suspendedPythonFrames = new ArrayDeque<>();
    private static final int MAX_PYTHON_LOOP_ITERATIONS = 1_000_000;
    private static final class ContinueSignal extends RuntimeException {
        ContinueSignal() { super(null, null, false, false); }
    }
    private static final class BreakSignal extends RuntimeException {
        BreakSignal() { super(null, null, false, false); }
    }
    private record SliceValue(Long start, Long stop, Long step) {}

    /** Missing references collected by an isolated init dry-run. Normal execution stays strict. */
    public record UnresolvedReference(String kind, String symbol, String file, int line,
                                      String context, String arguments) {
        public String location() { return (file == null ? "<script>" : file) + ":" + line; }
    }
    private boolean diagnosticMode;
    private String diagnosticFile;
    private int diagnosticLine;
    private String diagnosticContext = "init";
    private final LinkedHashMap<String, UnresolvedReference> unresolved = new LinkedHashMap<>();
    private record UnresolvedValue(String path) implements PyObject {
        @Override public Object getAttr(String name) { return new UnresolvedValue(path + "." + name); }
        @Override public void setAttr(String name, Object value) { }
        @Override public String toString() { return "<unresolved:" + path + ">"; }
    }
    /** Dedicated, stable Ren'Py gui module. Script variables named "gui" must never replace it. */
    private final GuiNamespace guiNamespace = new GuiNamespace();
    private final Random rng = new Random();
    private Consumer<String> warningSink = message -> System.err.println("[DokiCraft] " + message);

    public RenPyVariables() {
        namespaces.put("persistent", persistent);
        namespaces.put("config", config);
        namespaces.put("gui", guiNamespace);
        NamespaceObj renpyModule = new NamespaceObj(false);
        NamespaceObj renpyExports = new NamespaceObj(false);
        NamespaceObj sysModule = new NamespaceObj(false);
        renpyModule.map.put("exports", renpyExports);
        NamespaceObj renpyDisplayModule = new NamespaceObj(false);
        NamespaceObj renpyDrawModule = new NamespaceObj(false);
        NamespaceObj renpyCoreModule = new NamespaceObj(false);
        NamespaceObj renpyRenderModule = new NamespaceObj(false);
        NamespaceObj renpyInterface = new NamespaceObj(true);
        NamespaceObj renpyDisplayInterface = new NamespaceObj(true);

        // Ren'Py 6.99 exposes draw/core/interface/render as attributes of
        // renpy.display. These are host adapters, not a second renderer: the
        // DokiCraft scene renderer remains authoritative, while compatibility
        // calls made by DDLC's screen effects resolve to safe operations.
        renpyModule.map.put("display", renpyDisplayModule);
        renpyDisplayModule.map.put("draw", renpyDrawModule);
        renpyDisplayModule.map.put("core", renpyCoreModule);
        renpyDisplayModule.map.put("render", renpyRenderModule);
        renpyDisplayModule.map.put("interface", renpyDisplayInterface);
        renpyCoreModule.map.put("interface", renpyInterface);
        renpyDrawModule.map.put("info", new LinkedHashMap<>(Map.of(
                "renderer", "dokicraft", "resizable", Boolean.TRUE,
                "additive", Boolean.TRUE, "models", Boolean.FALSE)));
        renpyRenderModule.map.put("models", Boolean.FALSE);
        renpyRenderModule.map.put("per_frame", Boolean.FALSE);

        namespaces.put("renpy", renpyModule);
        namespaces.put("renpy.exports", renpyExports);
        namespaces.put("renpy.display", renpyDisplayModule);
        namespaces.put("renpy.display.draw", renpyDrawModule);
        namespaces.put("renpy.display.core", renpyCoreModule);
        namespaces.put("renpy.display.core.interface", renpyInterface);
        namespaces.put("renpy.display.interface", renpyDisplayInterface);
        namespaces.put("renpy.display.render", renpyRenderModule);
        namespaces.put("sys", sysModule);
        systemModules.put("renpy", renpyModule);
        systemModules.put("renpy.exports", renpyExports);
        systemModules.put("renpy.display", renpyDisplayModule);
        systemModules.put("renpy.display.draw", renpyDrawModule);
        systemModules.put("renpy.display.core", renpyCoreModule);
        systemModules.put("renpy.display.core.interface", renpyInterface);
        systemModules.put("renpy.display.interface", renpyDisplayInterface);
        systemModules.put("renpy.display.render", renpyRenderModule);
        systemModules.put("sys", sysModule);
        // Ren'Py scripts also use store aliases and imports through sys.modules.
        registerInitValue("display", renpyDisplayModule);
        registerInitValue("draw", renpyDrawModule);
        registerInitValue("core", renpyCoreModule);
        registerInitValue("render", renpyRenderModule);
        registerInitValue("interface", renpyDisplayInterface);
        sysModule.map.put("modules", systemModules);

        PyCallable noOp = (args, kwargs) -> null;
        PyCallable trueResult = (args, kwargs) -> Boolean.TRUE;
        PyCallable falseResult = (args, kwargs) -> Boolean.FALSE;
        for (String method : List.of("set_mode", "resize", "kill_textures", "kill_surfaces", "draw_screen"))
            renpyDrawModule.registerReservedAttribute(method, noOp);
        renpyDrawModule.registerReservedAttribute("init", trueResult);
        renpyDrawModule.registerReservedAttribute("update", falseResult);
        renpyDrawModule.registerReservedAttribute("should_redraw", falseResult);
        renpyDrawModule.registerReservedAttribute("can_block", trueResult);
        renpyDrawModule.registerReservedAttribute("get_vsync", trueResult);
        renpyDrawModule.registerReservedAttribute("get_texture_size", (PyCallable) (args, kwargs) -> List.of(0L, 0L));
        renpyDrawModule.registerReservedAttribute("get_mouse_pos", (PyCallable) (args, kwargs) -> {
            Object pos = renpyDrawModule.map.get("mouse_pos");
            return pos instanceof List<?> ? pos : List.of(640.0, 360.0);
        });
        renpyDrawModule.registerReservedAttribute("set_mouse_pos", (PyCallable) (args, kwargs) -> {
            if (args.size() == 2) renpyDrawModule.map.put("mouse_pos", List.of(args.get(0), args.get(1)));
            return null;
        });
        renpyDrawModule.registerReservedAttribute("screenshot", (PyCallable) (args, kwargs) -> null);
        for (String method : List.of("free_memory", "mutated_surface", "invalidate", "redraw"))
            renpyRenderModule.registerReservedAttribute(method, noOp);
        renpyRenderModule.registerReservedAttribute("render_screen", (PyCallable) (args, kwargs) -> null);
        renpyRenderModule.registerReservedAttribute("get_size", (PyCallable) (args, kwargs) -> List.of(1280L, 720L));
        for (NamespaceObj api : List.of(renpyInterface, renpyDisplayInterface)) {
            for (String method : List.of("restart_interaction", "show_mouse", "hide_mouse", "quit"))
                api.registerReservedAttribute(method, noOp);
            api.map.put("force_redraw", Boolean.FALSE);
            api.map.put("restart_interaction", Boolean.FALSE);
        }
        // The compiled splash reset path imports/looks up Ren'Py exports before the
        // VnSession has loaded any game script. Publish the member on both module
        // objects here, then let the live session replace this harmless bootstrap
        // callback with its storage-backed implementation during construction.
        PyCallable bootstrapUnlinkPersistent = (args, kwargs) -> {
            if (!args.isEmpty() || !kwargs.isEmpty())
                throw new RenPyException("TypeError: renpy.unlink_persistent() takes no arguments");
            return null;
        };
        renpyModule.registerReservedAttribute("unlink_persistent", bootstrapUnlinkPersistent);
        renpyExports.registerReservedAttribute("unlink_persistent", bootstrapUnlinkPersistent);
        Builtins.install(this);
        installScreenActionConstructors(renpyModule);
        PythonStandardModules.install(this);
        // Ren'Py exposes the result of the most recent `call` as store._return.
        // Declare it before any compiled script is imported so Act 2 can safely
        // read it immediately after `call poem`, including on a clean New Game.
        registerInitValue("_return", null);
        // DDLC's Act 2 scripts directly mutate Ren'Py's dialogue history list
        // (pop/slices) to remove unsettling lines. Keep this as an ordinary,
        // mutable store list; it is re-created for New Game and legacy saves.
        registerInitValue("_history_list", new ArrayList<>());
        registerInitValue("_history", Boolean.TRUE);
        PyCallable baseInitializer = (args, kwargs) -> null;
        PyClass objectClass = new PyClass("object", List.of());
        objectClass.attributes().put("__init__", baseInitializer);
        registerValue("object", objectClass);
        PyClass displayableClass = new PyClass("Displayable", List.of(objectClass));
        registerValue("renpy.Displayable", displayableClass);
        installRenPyBehaviorModules(objectClass, displayableClass);
        // Make the same mutable list visible through `store` and `renpy.store`
        // from the very beginning of init, before the first dialogue is shown.
        ensureHistoryState();
        registerFunction("super", (args, kwargs) -> {
            if (args.size() != 2 || !(args.get(0) instanceof PyClass owner) || !(args.get(1) instanceof PyInstance instance))
                throw new RenPyException("TypeError: super() in this compatibility runtime expects (class, instance)");
            if (!isSubclass(instance.type(), owner))
                throw new RenPyException("TypeError: super(type, obj): obj is not an instance of type");
            return new PySuper(owner, instance);
        });
    }

    /**
     * Ren'Py's stock screen actions are callable from global store, renpy.store and
     * ui namespaces. The screen renderer can interpret these immutable action values
     * later; construction itself is deliberately side-effect free.
     */
    private void installScreenActionConstructors(NamespaceObj renpyModule) {
        NamespaceObj storeModule = new NamespaceObj(true);
        renpyStoreModule = storeModule;
        NamespaceObj uiModule = new NamespaceObj(true);
        NamespaceObj renpyUi = new NamespaceObj(true);
        String[] actions = {"Return", "NullAction", "Show", "Hide", "Jump", "Call",
                "SetVariable", "ToggleVariable", "Function", "Quit"};
        for (String action : actions) {
            PyCallable constructor = (args, kwargs) -> {
                if (action.equals("Return") && args.size() > 1)
                    throw new RenPyException("TypeError: Return() accepts at most one value");
                if (action.equals("NullAction") && (!args.isEmpty() || !kwargs.isEmpty()))
                    throw new RenPyException("TypeError: NullAction() takes no arguments");
                return new ScreenAction(action, args, kwargs);
            };
            // Global `store` name used by compiled Python expressions.
            builtins.put(action, constructor);
            vars.putIfAbsent(action, constructor);
            storeModule.map.put(action, constructor);
            uiModule.map.put(action, constructor);
            renpyUi.map.put(action, constructor);
        }
        namespaces.put("renpy.store", storeModule);
        namespaces.put("renpy.ui", renpyUi);
        systemModules.put("renpy.store", storeModule);
        systemModules.put("renpy.ui", renpyUi);
        renpyModule.map.put("store", storeModule);
        renpyModule.map.put("ui", renpyUi);
        registerInitValue("store", storeModule);
        registerInitValue("ui", uiModule);
    }

    /**
     * Ren'Py's behavior module contains displayable behavior classes used by compiled
     * credits/screens code. DokiCraft does not run Ren'Py's SDL event stack, but it
     * must expose the same import paths and constructible class identities so code
     * such as renpy.display.behavior.clear_keymap_cache() remains safe.
     */
    private void installRenPyBehaviorModules(PyClass objectClass, PyClass displayableClass) {
        NamespaceObj behavior = new NamespaceObj(false);
        NamespaceObj renpy = namespaces.get("renpy");
        NamespaceObj display = namespaces.get("renpy.display");
        if (renpy == null || display == null) return;

        // Both public paths intentionally point at one module instance, matching
        // Ren'Py's compatibility alias and allowing imports through sys.modules.
        renpy.map.put("behavior", behavior);
        display.map.put("behavior", behavior);
        namespaces.put("renpy.behavior", behavior);
        namespaces.put("renpy.display.behavior", behavior);
        systemModules.put("renpy.behavior", behavior);
        systemModules.put("renpy.display.behavior", behavior);

        PyCallable initializer = (args, kwargs) -> {
            if (args.isEmpty() || !(args.get(0) instanceof PyObject instance))
                throw new RenPyException("TypeError: behavior displayable initializer requires an instance");
            List<Object> positional = new ArrayList<>(args.subList(1, args.size()));
            instance.setAttr("args", positional);
            instance.setAttr("kwargs", new LinkedHashMap<>(kwargs));
            for (Map.Entry<String, Object> entry : kwargs.entrySet())
                instance.setAttr(entry.getKey(), entry.getValue());
            return null;
        };
        PyCallable noOpMethod = (args, kwargs) -> null;

        PyClass behaviorClass = new PyClass("renpy.behavior.Behavior", List.of(displayableClass));
        behaviorClass.attributes().put("__init__", initializer);
        for (String method : List.of("event", "per_interact", "visit", "render", "focus", "unfocus",
                "unhover", "activate", "periodic", "should_redraw"))
            behaviorClass.attributes().put(method, noOpMethod);
        behavior.map.put("Behavior", behaviorClass);

        Map<String, PyClass> classes = new LinkedHashMap<>();
        classes.put("Button", new PyClass("renpy.behavior.Button", List.of(behaviorClass)));
        classes.put("ImageButton", new PyClass("renpy.behavior.ImageButton", List.of(behaviorClass)));
        classes.put("TextButton", new PyClass("renpy.behavior.TextButton", List.of(classes.get("Button"))));
        classes.put("Keymap", new PyClass("renpy.behavior.Keymap", List.of(behaviorClass)));
        classes.put("OnEvent", new PyClass("renpy.behavior.OnEvent", List.of(behaviorClass)));
        classes.put("Timer", new PyClass("renpy.behavior.Timer", List.of(behaviorClass)));
        classes.put("MouseArea", new PyClass("renpy.behavior.MouseArea", List.of(behaviorClass)));
        classes.put("AreaPicker", new PyClass("renpy.behavior.AreaPicker", List.of(behaviorClass)));
        for (Map.Entry<String, PyClass> entry : classes.entrySet()) {
            entry.getValue().attributes().put("__init__", initializer);
            behavior.map.put(entry.getKey(), entry.getValue());
        }
        behavior.map.put("keymap_cache", new ArrayList<>());
        behavior.map.put("keymap_cache_generation", 0L);
        PyCallable clearKeymapCache = (args, kwargs) -> {
            Object cache = behavior.map.get("keymap_cache");
            if (cache instanceof Collection<?> collection) collection.clear();
            behavior.map.put("keymap_cache", new ArrayList<>());
            Object generation = behavior.map.get("keymap_cache_generation");
            long next = generation instanceof Number number ? number.longValue() + 1L : 1L;
            behavior.map.put("keymap_cache_generation", next);
            return null;
        };
        behavior.registerReservedAttribute("clear_keymap_cache", clearKeymapCache);
        namespaces.put("renpy.behavior", behavior);
        namespaces.put("renpy.display.behavior", behavior);
    }

    private static boolean isSubclass(PyClass candidate, PyClass expected) {
        if (candidate == expected) return true;
        for (PyClass base : candidate.bases()) if (isSubclass(base, expected)) return true;
        return false;
    }

    /**
     * Creates a separate variable environment for an init audit. Built-ins are installed
     * afresh so closures such as ConditionSwitch and renpy.random point at the audit copy.
     * Runtime-only callbacks (quit/notify) are intentionally not copied.
     */
    public RenPyVariables forkForDiagnostics() {
        RenPyVariables copy = new RenPyVariables();
        copy.vars.putAll(copyProcessAwareValues(vars, copy));
        copy.initStore.putAll(copyProcessAwareValues(initStore, copy));
        copy.initStoreCaptured = initStoreCaptured;
        copy.defined.putAll(copyValues(defined));
        copy.defaults.putAll(copyValues(defaults));
        copy.persistent.map.putAll(copyValues(persistent.map));
        copy.config.map.putAll(copyValues(config.map));
        copy.guiNamespace.map.putAll(copyValues(guiNamespace.map));
        mergeDiagnosticNamespaces(namespaces, copy.namespaces);
        // Preserve project-specific builtin values, but keep the fresh implementations
        // of built-ins already installed by the new RenPyVariables constructor.
        for (Map.Entry<String, Object> e : builtins.entrySet())
            copy.builtins.putIfAbsent(e.getKey(), e.getValue());
        copy.diagnosticMode = true;
        return copy;
    }

    private Map<String, Object> copyProcessAwareValues(Map<String, Object> source, RenPyVariables target) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            // Standard modules are rebuilt by the target constructor. Reuse those
            // target-owned identities instead of deep-copying sys.modules' cyclic graph.
            if (systemModules.get(key) == value && target.systemModules.containsKey(key))
                result.put(key, target.systemModules.get(key));
            else result.put(key, copyDiagnosticValue(value));
        });
        return result;
    }

    private static Map<String, Object> copyValues(Map<String, Object> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((k, v) -> result.put(k, copyDiagnosticValue(v)));
        return result;
    }

    private static Object copyDiagnosticValue(Object value) {
        if (value instanceof NamespaceObj ns) {
            NamespaceObj cloned = new NamespaceObj(ns.noneForMissing());
            cloned.map.putAll(copyValues(ns.map));
            return cloned;
        }
        if (value instanceof List<?> list) {
            List<Object> cloned = new ArrayList<>();
            for (Object item : list) cloned.add(copyDiagnosticValue(item));
            return cloned;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> cloned = new LinkedHashMap<>();
            map.forEach((k, v) -> cloned.put(k, copyDiagnosticValue(v)));
            return cloned;
        }
        return value;
    }

    private static void mergeDiagnosticNamespaces(Map<String, NamespaceObj> source,
                                                   Map<String, NamespaceObj> target) {
        for (Map.Entry<String, NamespaceObj> entry : source.entrySet()) {
            String root = entry.getKey();
            if (root.equals("persistent") || root.equals("config") || root.equals("gui")) continue;
            NamespaceObj dst = target.get(root);
            if (dst == null) {
                dst = (NamespaceObj) copyDiagnosticValue(entry.getValue());
                target.put(root, dst);
                continue;
            }
            mergeNamespaceMap(entry.getValue().map, dst.map, root.equals("renpy"));
        }
    }

    private static void mergeNamespaceMap(Map<String, Object> source, Map<String, Object> target,
                                          boolean filterRuntimeCallbacks) {
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String name = entry.getKey();
            if (filterRuntimeCallbacks && (name.equals("quit") || name.equals("notify"))) continue;
            Object existing = target.get(name);
            Object incoming = entry.getValue();
            if (existing instanceof NamespaceObj dst && incoming instanceof NamespaceObj src) {
                mergeNamespaceMap(src.map, dst.map, false);
            } else if (!target.containsKey(name)) {
                target.put(name, copyDiagnosticValue(incoming));
            }
        }
    }

    public void setDiagnosticContext(String file, int line, String context) {
        diagnosticFile = file;
        diagnosticLine = line;
        diagnosticContext = context == null ? "init" : context;
    }

    public List<UnresolvedReference> unresolvedReferences() {
        return List.copyOf(unresolved.values());
    }

    private void recordUnresolved(String kind, String symbol, String context, String arguments) {
        if (!diagnosticMode) return;
        String key = kind + "|" + symbol + "|" + diagnosticFile + "|" + diagnosticLine;
        UnresolvedReference previous = unresolved.get(key);
        String chosenContext = context == null || context.isBlank() ? diagnosticContext : context;
        String chosenArguments = arguments == null ? "" : arguments;
        if (previous != null) {
            if (!chosenArguments.isBlank() || previous.arguments().isBlank())
                unresolved.put(key, new UnresolvedReference(kind, symbol, diagnosticFile, diagnosticLine,
                        chosenContext, chosenArguments));
            return;
        }
        unresolved.put(key, new UnresolvedReference(kind, symbol, diagnosticFile, diagnosticLine,
                chosenContext, chosenArguments));
    }

    // ---------------- точки расширения ----------------
    /** Регистрирует функцию: "len" или "renpy.random.randint" (точки создают вложенные пространства имён). */
    public void registerFunction(String dottedName, PyCallable fn) { registerValue(dottedName, fn); }

    /**
     * Registers an engine-owned callback on a module namespace. Unlike an ordinary
     * script attribute, the callback is resolved before the writable module map,
     * so init code or a transient store alias cannot hide core runtime services.
     */
    public void registerRuntimeFunction(String dottedName, PyCallable fn) {
        String[] parts = dottedName == null ? new String[0] : dottedName.split("\\.");
        NamespaceObj module;
        if (parts.length == 2 && parts[0].equals("renpy")) {
            module = namespaces.computeIfAbsent("renpy", k -> new NamespaceObj(false));
            systemModules.put("renpy", module);
        } else if (parts.length == 3 && parts[0].equals("renpy") && parts[1].equals("exports")) {
            module = (NamespaceObj) namespaces.computeIfAbsent("renpy.exports", k -> new NamespaceObj(false));
            NamespaceObj root = namespaces.computeIfAbsent("renpy", k -> new NamespaceObj(false));
            root.map.put("exports", module);
            systemModules.put("renpy", root);
            systemModules.put("renpy.exports", module);
        } else if (parts.length >= 3 && parts[0].equals("renpy")) {
            NamespaceObj root = namespaces.computeIfAbsent("renpy", k -> new NamespaceObj(false));
            systemModules.put("renpy", root);
            module = root;
            StringBuilder modulePath = new StringBuilder("renpy");
            for (int i = 1; i < parts.length - 1; i++) {
                modulePath.append('.').append(parts[i]);
                Object child = module.map.get(parts[i]);
                if (!(child instanceof NamespaceObj)) {
                    child = new NamespaceObj(false);
                    module.map.put(parts[i], child);
                }
                module = (NamespaceObj) child;
                namespaces.put(modulePath.toString(), module);
                systemModules.put(modulePath.toString(), module);
            }
        } else {
            throw new IllegalArgumentException("runtime functions must target renpy.<member> or a nested renpy module");
        }
        module.registerReservedAttribute(parts[parts.length - 1], fn);
    }

    /**
     * Registers a process-lifetime Python store value before script init runs.
     * Unlike a renderer-only definition, this is visible to eval()/init python,
     * is captured by the init-store baseline, and survives New Game/save restore.
     */
    public void registerInitValue(String name, Object value) {
        if (name == null || name.isBlank() || name.contains("."))
            throw new IllegalArgumentException("init value name must be a non-empty unqualified name");
        builtins.put(name, value);
        vars.putIfAbsent(name, value);
        if (renpyStoreModule != null && !name.equals("store"))
            renpyStoreModule.map.put(name, vars.get(name));
    }

    /**
     * Installs a process-lifetime standard module as a global store value and a
     * sys.modules entry. The init-store snapshot preserves it across New Game and
     * restoreVars() just like Ren'Py's imported module globals.
     */
    public NamespaceObj registerInitModule(String name) {
        if (name == null || name.isBlank() || name.contains("."))
            throw new IllegalArgumentException("module name must be a non-empty unqualified name");
        NamespaceObj module = namespaces.computeIfAbsent(name, key -> new NamespaceObj(false));
        systemModules.put(name, module);
        builtins.put(name, module);
        vars.putIfAbsent(name, module);
        return module;
    }

    /** Live sys.modules mapping shared with the sys module. */
    public Map<String, Object> systemModuleMap() { return systemModules; }

    public void registerValue(String dottedName, Object value) {
        String[] parts = dottedName.split("\\.");
        if (parts.length == 1) { builtins.put(parts[0], value); return; }
        NamespaceObj ns = parts[0].equals("gui") ? guiNamespace
                : namespaces.computeIfAbsent(parts[0], k -> new NamespaceObj(false));
        for (int i = 1; i < parts.length - 1; i++) {
            Object sub = ns.map.get(parts[i]);
            if (!(sub instanceof NamespaceObj)) { sub = new NamespaceObj(false); ns.map.put(parts[i], sub); }
            ns = (NamespaceObj) sub;
        }
        ns.map.put(parts[parts.length - 1], value);
    }

    /** True when a static renpy.* or store.* call currently resolves to a callable. */
    public boolean hasRegisteredCallablePath(String dottedName) {
        if (dottedName == null || dottedName.isBlank()) return false;
        String[] parts = dottedName.split("\\.");
        if (parts.length < 2 || !(parts[0].equals("renpy") || parts[0].equals("store"))) return false;
        Object value;
        int index = 1;
        if (parts[0].equals("renpy")) value = namespaces.get("renpy");
        else {
            value = vars.get("store");
            if (value == null) value = namespaces.get("renpy.store");
        }
        for (; index < parts.length; index++) {
            String member = parts[index];
            if (value instanceof NamespaceObj namespace) {
                if (namespace.hasRegisteredAttribute(member)) value = namespace.getAttr(member);
                else if (index == 1 && parts[0].equals("store")) {
                    value = vars.containsKey(member) ? vars.get(member)
                            : defined.containsKey(member) ? defined.get(member)
                            : defaults.containsKey(member) ? defaults.get(member) : builtins.get(member);
                } else return false;
            } else if (value instanceof Map<?, ?> map && map.containsKey(member)) {
                value = map.get(member);
            } else return false;
        }
        return value instanceof PyCallable;
    }

    public Random random() { return rng; }

    /** Installs the host log sink used by safe Python compatibility fallbacks. */
    public void setWarningSink(Consumer<String> sink) {
        warningSink = sink == null ? message -> System.err.println("[DokiCraft] " + message) : sink;
    }

    public void warn(String message) {
        warningSink.accept(message == null ? "Python compatibility warning" : message);
    }

    // ---------------- define / default ----------------
    public void define(String target, Object value) {
        if (target.contains(".")) { assignDotted(target, value); return; }
        defined.put(target, value);
        if (renpyStoreModule != null) renpyStoreModule.map.put(target, value);
    }
    public void setDefault(String target, Object value) {
        if (target.startsWith("persistent.")) {
            String k = target.substring("persistent.".length());
            if (!persistent.map.containsKey(k) || persistent.map.get(k) == null) persistent.map.putIfAbsent(k, value);
            return;
        }
        if (target.contains(".")) { assignDotted(target, value); return; }
        defaults.put(target, value);
        vars.putIfAbsent(target, deepCopy(value));
        if (renpyStoreModule != null) renpyStoreModule.map.put(target, vars.get(target));
    }
    private void assignDotted(String target, Object value) {
        String[] p = target.split("\\.", 2);
        NamespaceObj ns = p[0].equals("gui") ? guiNamespace
                : namespaces.computeIfAbsent(p[0], k -> new NamespaceObj(true));
        ns.map.put(p[1], value);
    }
    /**
     * Captures the Ren'Py store after all init/define/default code has executed.
     * Top-level Python functions and classes live in this store in Ren'Py, but are
     * not save-game data; keep a process-local baseline so New Game/load does not
     * accidentally erase them.
     */
    public void captureInitStore() {
        initStore.clear();
        vars.forEach((key, value) -> initStore.put(key, deepCopy(value)));
        initStoreCaptured = true;
    }

    /**
     * Captures all non-persistent globals and mutable module namespaces immediately
     * before the first script init pass. A full Ren'Py restart repeats init python,
     * so resetting only `store` is insufficient: config.layers and other module-level
     * lists/dicts may otherwise be mutated twice (for example list.remove at init).
     */
    public void capturePreInitBaseline() {
        if (preInitBaselineCaptured) return;
        preInitVars = copyMap(vars);
        preInitDefined = copyMap(defined);
        preInitDefaults = copyMap(defaults);
        preInitBuiltins = copyMap(builtins);
        preInitSystemModules = new LinkedHashMap<>(systemModules);
        preInitNamespaces = new LinkedHashMap<>(namespaces);
        preInitNamespaceMaps.clear();
        for (NamespaceObj namespace : new LinkedHashSet<>(namespaces.values())) {
            if (namespace == persistent) continue; // persistent deliberately survives all restarts.
            preInitNamespaceMaps.put(namespace, copyMap(namespace.map));
        }
        preInitBaselineCaptured = true;
    }

    /** Restores the process's pre-init state while leaving the persistent namespace untouched. */
    public void restorePreInitBaselineForRestart() {
        if (!preInitBaselineCaptured) {
            resetStoreForNewGame();
            return;
        }
        pendingPause = null;
        clearPythonContinuation();
        initStore.clear();
        initStoreCaptured = false;
        vars.clear(); vars.putAll(copyMap(preInitVars));
        defined.clear(); defined.putAll(copyMap(preInitDefined));
        defaults.clear(); defaults.putAll(copyMap(preInitDefaults));
        builtins.clear(); builtins.putAll(copyMap(preInitBuiltins));
        systemModules.clear(); systemModules.putAll(preInitSystemModules);
        namespaces.clear(); namespaces.putAll(preInitNamespaces);
        for (Map.Entry<NamespaceObj, Map<String, Object>> entry : preInitNamespaceMaps.entrySet()) {
            NamespaceObj namespace = entry.getKey();
            namespace.map.clear();
            namespace.map.putAll(copyMap(entry.getValue()));
        }
        // NamespaceObj reserved attributes are runtime-owned and intentionally remain
        // installed; their mirrored map entries were restored from the same baseline.
        ensureHistoryState();
    }

    private static Map<String, Object> copyMap(Map<String, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source != null) source.forEach((key, value) -> copy.put(key, deepCopy(value)));
        return copy;
    }

    /** Resets transient store data to its post-init baseline, then reapplies defaults. */
    public void resetStoreForNewGame() {
        pendingPause = null;
        clearPythonContinuation();
        vars.clear();
        if (initStoreCaptured)
            initStore.forEach((key, value) -> vars.put(key, deepCopy(value)));
        applyMissingDefaults();
        ensureHistoryState();
    }

    /** После загрузки сохранения: добавить новые default-переменные, которых не было в старом сохранении. */
    public void applyMissingDefaults() { defaults.forEach((k, v) -> vars.putIfAbsent(k, deepCopy(v))); }

    // ---------------- сериализация ----------------
    public Map<String, Object> snapshotVars() {
        Map<String, Object> out = new LinkedHashMap<>();
        vars.forEach((k, v) -> { if (isSerializable(v)) out.put(k, deepCopy(v)); });
        return out;
    }

    /** Python globals(): a dictionary view of the current Ren'Py store namespace. */
    public Map<String, Object> globalSnapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.putAll(defined);
        out.putAll(defaults);
        out.putAll(initStore);
        out.putAll(vars);
        out.putIfAbsent("persistent", persistent);
        out.putIfAbsent("config", config);
        out.putIfAbsent("gui", guiNamespace);
        // Module-level names (renpy, audio, sys, store, ui) are visible in globals().
        for (Map.Entry<String, NamespaceObj> entry : namespaces.entrySet())
            if (!entry.getKey().contains(".")) out.putIfAbsent(entry.getKey(), entry.getValue());
        builtins.forEach(out::putIfAbsent);
        return out;
    }

    /** Python locals(): current function/class locals, or the global store at module scope. */
    public Map<String, Object> localSnapshot() {
        if (localScopes.isEmpty()) return globalSnapshot();
        return new LinkedHashMap<>(localScopes.peek().values);
    }
    public void restoreVars(Map<String, Object> saved) {
        clearPythonContinuation();
        vars.clear();
        if (initStoreCaptured)
            initStore.forEach((k, v) -> vars.put(k, deepCopy(v)));
        saved.forEach((k, v) -> vars.put(k, deepCopy(v)));
        applyMissingDefaults();
        ensureHistoryState();
    }

    /** Repairs history globals in saves written before dialogue history existed. */
    private void ensureHistoryState() {
        if (!(vars.get("_history_list") instanceof List<?>))
            vars.put("_history_list", new ArrayList<>());
        vars.putIfAbsent("_history", Boolean.TRUE);
        syncHistoryNamespace();
    }

    /** Keep renpy.store and the global store view backed by the same live list instance. */
    private void syncHistoryNamespace() {
        if (renpyStoreModule == null) return;
        renpyStoreModule.map.put("_history_list", vars.get("_history_list"));
        renpyStoreModule.map.put("_history", vars.get("_history"));
    }

    /** Records one ordinary say interaction using the fields DDLC scripts expect. */
    public void addHistoryEntry(String who, String what) {
        addHistoryEntry("say", who, what, 0xFFFFFFFF);
    }

    @SuppressWarnings("unchecked")
    public HistoryEntry addHistoryEntry(Object kind, Object who, Object what, int whoColor) {
        if (!Py.truthy(vars.get("_history"))) return null;
        Object raw = vars.get("_history_list");
        if (!(raw instanceof List<?>)) {
            raw = new ArrayList<>();
            vars.put("_history_list", raw);
        }
        HistoryEntry entry = new HistoryEntry(kind, who, what, whoColor);
        ((List<Object>) raw).add(entry);
        syncHistoryNamespace();
        return entry;
    }
    public Map<String, Object> snapshotPersistent() {
        Map<String, Object> out = new LinkedHashMap<>();
        persistent.map.forEach((k, v) -> { if (isSerializable(v)) out.put(k, deepCopy(v)); });
        return out;
    }
    public void restorePersistent(Map<String, Object> saved) { persistent.map.putAll(saved); }

    public static boolean isSerializable(Object v) {
        if (v == null || v instanceof String || v instanceof Boolean || v instanceof Long || v instanceof Double) return true;
        if (v instanceof List<?> l) { for (Object o : l) if (!isSerializable(o)) return false; return true; }
        if (v instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) if (!(e.getKey() instanceof String) || !isSerializable(e.getValue())) return false;
            return true;
        }
        return false;
    }
    @SuppressWarnings("unchecked")
    static Object deepCopy(Object v) {
        if (v instanceof List<?> l) { List<Object> c = new ArrayList<>(); for (Object o : l) c.add(deepCopy(o)); return c; }
        if (v instanceof Map<?, ?> m) { Map<String, Object> c = new LinkedHashMap<>(); ((Map<String, Object>) m).forEach((k, x) -> c.put(k, deepCopy(x))); return c; }
        if (v instanceof PythonSet set) {
            PythonSet copy = set.frozen() ? PythonSet.immutable(set) : PythonSet.mutable(set);
            return copy;
        }
        return v;
    }

    // ---------------- выполнение ----------------
    /** True when {@code name} is a local of the Python function that is currently running. */
    public boolean hasLocal(String name) {
        Scope scope = localScopes.peek();
        return scope != null && scope.values.containsKey(name);
    }

    public Object eval(String src) { return eval(PyParser.parseExprString(src, null, 0)); }

    /** Requests a click-driven interaction after the active Python block completes. */
    public void requestUserInteraction() { requestPause(-1.0, false); }
    /** Requests a timed or click-driven pause, cooperatively yielded after the Python block. */
    public void requestPause(double seconds, boolean hard) {
        if (pendingPause == null) pendingPause = new PendingPause(seconds, hard);
    }
    /** Consumes pending pause metadata exactly once. */
    public PendingPause consumePauseRequest() {
        PendingPause requested = pendingPause;
        pendingPause = null;
        return requested;
    }
    /** Compatibility helper for older callers that only need to know whether a click wait exists. */
    public boolean consumeUserInteractionRequest() { return consumePauseRequest() != null; }
    /** Clears requests raised during init code, where no user interaction may be yielded. */
    public void clearUserInteractionRequest() { pendingPause = null; }

    /** Discards a suspended Python continuation when a script is restarted or abandoned. */
    public void clearPythonContinuation() { suspendedPythonFrames.clear(); }

    public void exec(List<PyStmt> body) {
        int start = 0;
        if (!diagnosticMode && !suspendedPythonFrames.isEmpty()) {
            ResumeFrame frame = suspendedPythonFrames.peek();
            if (frame.body() == body) {
                start = Math.max(0, Math.min(body.size(), frame.statementIndex()));
                suspendedPythonFrames.pop();
            }
        }
        for (int i = start; i < body.size(); i++) {
            PyStmt statement = body.get(i);
            if (!diagnosticMode) {
                try { exec(statement); }
                catch (PyInteractionSignal signal) {
                    // Frames are pushed while the signal unwinds: inner blocks first,
                    // then their parents. On resume the same AST path is replayed, but
                    // all statements before the call site are skipped.
                    suspendedPythonFrames.push(new ResumeFrame(body, i));
                    throw signal;
                }
            } else {
                try { exec(statement); }
                catch (RenPyException ignored) { /* Continue collecting independent init references. */ }
            }
        }
    }

    public void exec(PyStmt s) {
        switch (s) {
            case PyStmt.Pass p -> { }
            case PyStmt.ExprStmt e -> eval(e.e());
            case PyStmt.Assign a -> assign(a.target(), eval(a.value()));
            case PyStmt.AugAssign a -> assign(a.target(), binary(a.op(), eval(a.target()), eval(a.value())));
            case PyStmt.If i -> {
                if (diagnosticMode) {
                    // Audit every branch. A dry-run must not let the current platform's
                    // condition hide unresolved identifiers in another init branch.
                    for (Expr condition : i.conds()) {
                        try { eval(condition); } catch (RenPyException ignored) { }
                    }
                    for (List<PyStmt> branch : i.blocks()) exec(branch);
                    if (i.orelse() != null) exec(i.orelse());
                } else {
                    for (int k = 0; k < i.conds().size(); k++) if (Py.truthy(eval(i.conds().get(k)))) { exec(i.blocks().get(k)); return; }
                    if (i.orelse() != null) exec(i.orelse());
                }
            }
            case PyStmt.For f -> {
                Object it = eval(f.iter());
                if (it instanceof UnresolvedValue) {
                    if (diagnosticMode) { assign(f.target(), it); exec(f.body()); }
                    else throw new RenPyException("Not iterable: " + Py.repr(it));
                } else {
                    if (!(it instanceof Iterable<?> iter)) throw new RenPyException("Not iterable: " + Py.repr(it));
                    for (Object o : new ArrayList<Object>(toList(iter))) {
                        assign(f.target(), o);
                        try { exec(f.body()); }
                        catch (ContinueSignal ignored) { }
                        catch (BreakSignal stop) { break; }
                    }
                }
            }
            case PyStmt.While w -> {
                if (diagnosticMode) {
                    Object condition = eval(w.cond());
                    if (condition instanceof UnresolvedValue || Py.truthy(condition)) exec(w.body());
                } else {
                    int guard = 0;
                    while (Py.truthy(eval(w.cond()))) {
                        if (++guard > MAX_PYTHON_LOOP_ITERATIONS)
                            throw new RenPyException("Python while loop exceeded safety iteration limit");
                        try { exec(w.body()); }
                        catch (ContinueSignal ignored) { }
                        catch (BreakSignal stop) { break; }
                    }
                }
            }
            case PyStmt.FunctionDef f -> defineFunction(f);
            case PyStmt.ClassDef c -> defineClass(c);
            case PyStmt.Global g -> {
                if (!localScopes.isEmpty()) localScopes.peek().globals.addAll(g.names());
            }
            case PyStmt.Try t -> {
                try {
                    exec(t.body());
                } catch (ReturnSignal | ContinueSignal | BreakSignal | RenPyJumpSignal | PyInteractionSignal | RenPyRestartSignal controlFlow) {
                    // Script-level control flow must escape Python try/except blocks;
                    // it is not an ordinary Python exception to be handled by `except:`.
                    throw controlFlow;
                } catch (RuntimeException failure) {
                    if (t.handler() == null) throw failure;
                    exec(t.handler());
                }
            }
            case PyStmt.With w -> {
                Object context = eval(w.context());
                if (w.target() != null) assign(w.target(), context);
                try { exec(w.body()); }
                finally {
                    if (context instanceof AutoCloseable closeable) {
                        try { closeable.close(); }
                        catch (Exception e) { throw new RenPyException("Error closing Python with-resource: " + e.getMessage()); }
                    }
                }
            }
            case PyStmt.Delete d -> delete(d.target());
            case PyStmt.Return r -> {
                if (localScopes.isEmpty()) throw new RenPyException("SyntaxError: return outside function");
                throw new ReturnSignal(r.value() == null ? null : eval(r.value()));
            }
            case PyStmt.Continue ignored -> throw new ContinueSignal();
            case PyStmt.Break ignored -> throw new BreakSignal();
        }
    }
    private static List<Object> toList(Iterable<?> it) { List<Object> l = new ArrayList<>(); it.forEach(l::add); return l; }

    @SuppressWarnings("unchecked")
    private void delete(Expr target) {
        switch (target) {
            case Expr.Name name -> {
                if (!localScopes.isEmpty() && !localScopes.peek().globals.contains(name.id())) {
                    if (!localScopes.peek().values.containsKey(name.id()))
                        throw new RenPyException("NameError: name '" + name.id() + "' is not defined");
                    localScopes.peek().values.remove(name.id());
                } else if (vars.containsKey(name.id())) vars.remove(name.id());
                else if (defined.containsKey(name.id())) defined.remove(name.id());
                else if (builtins.containsKey(name.id())) builtins.remove(name.id());
                else throw new RenPyException("NameError: name '" + name.id() + "' is not defined");
            }
            case Expr.Index targetIndex -> {
                Object container = eval(targetIndex.obj());
                Object key = eval(targetIndex.index());
                if (container instanceof List<?> list && key instanceof Number number) {
                    ((List<Object>) list).remove(index(list.size(), number.longValue()));
                } else if (container instanceof List<?> list && key instanceof SliceValue slice) {
                    int[] bounds = sliceBounds(list.size(), slice);
                    List<Object> mutable = (List<Object>) list;
                    if (bounds[2] > 0) {
                        for (int i = bounds[1] - 1; i >= bounds[0]; i--) mutable.remove(i);
                    } else {
                        List<Integer> indexes = new ArrayList<>();
                        for (int i = bounds[0]; i > bounds[1]; i += bounds[2]) indexes.add(i);
                        indexes.sort(Comparator.reverseOrder());
                        for (int i : indexes) mutable.remove(i);
                    }
                } else if (container instanceof Map<?, ?> map) {
                    if (!map.containsKey(key)) throw new RenPyException("KeyError: " + Py.repr(key));
                    ((Map<Object, Object>) map).remove(key);
                } else {
                    throw new RenPyException("Cannot delete item from " + Py.repr(container)
                            + " while evaluating " + renderExpr(targetIndex.obj()) + "[" + renderExpr(targetIndex.index()) + "]");
                }
            }
            case Expr.Attr attribute -> {
                Object receiver = eval(attribute.obj());
                if (receiver instanceof NamespaceObj namespace) {
                    if (!namespace.map.containsKey(attribute.name()))
                        throw new RenPyException("AttributeError: no attribute '" + attribute.name() + "'");
                    namespace.map.remove(attribute.name());
                } else {
                    throw new RenPyException("Cannot delete attribute '" + attribute.name() + "'");
                }
            }
            default -> throw new RenPyException("Cannot delete target: " + renderExpr(target));
        }
    }

    private void assignName(String name, Object value) {
        if (localScopes.isEmpty() || localScopes.peek().globals.contains(name)) {
            vars.put(name, value);
            if (renpyStoreModule != null) renpyStoreModule.map.put(name, value);
            if (name.equals("_history_list") || name.equals("_history")) syncHistoryNamespace();
        } else localScopes.peek().values.put(name, value);
    }

    private void defineFunction(PyStmt.FunctionDef f) {
        List<Object> defaultsAtDefinition = new ArrayList<>(f.defaults().size());
        for (Expr defaultExpr : f.defaults())
            defaultsAtDefinition.add(defaultExpr == null ? MissingValue.INSTANCE : eval(defaultExpr));

        PyCallable function = (args, kwargs) -> {
            if (args.size() > f.params().size() && f.varArgs() == null)
                throw new RenPyException("TypeError: " + f.name() + "() takes " + f.params().size()
                        + " positional arguments but " + args.size() + " were given");

            Map<String, Object> remainingKeywords = new LinkedHashMap<>(kwargs);
            Scope locals = new Scope();
            for (int i = 0; i < f.params().size(); i++) {
                String parameter = f.params().get(i);
                boolean positional = i < args.size();
                boolean keyword = remainingKeywords.containsKey(parameter);
                if (positional && keyword)
                    throw new RenPyException("TypeError: " + f.name() + "() got multiple values for argument '" + parameter + "'");
                Object value;
                if (positional) value = args.get(i);
                else if (keyword) value = remainingKeywords.remove(parameter);
                else {
                    Object defaultValue = defaultsAtDefinition.get(i);
                    if (defaultValue == MissingValue.INSTANCE)
                        throw new RenPyException("TypeError: " + f.name() + "() missing required argument '" + parameter + "'");
                    value = defaultValue;
                }
                locals.values.put(parameter, value);
            }
            if (f.varArgs() != null) {
                List<Object> extra = new ArrayList<>();
                for (int i = f.params().size(); i < args.size(); i++) extra.add(args.get(i));
                locals.values.put(f.varArgs(), extra);
            }
            if (!remainingKeywords.isEmpty() && f.kwArgs() == null) {
                String keyword = remainingKeywords.keySet().iterator().next();
                throw new RenPyException("TypeError: " + f.name() + "() got an unexpected keyword argument '" + keyword + "'");
            }
            if (f.kwArgs() != null) locals.values.put(f.kwArgs(), remainingKeywords);

            localScopes.push(locals);
            try {
                exec(f.body());
                return null;
            } catch (ReturnSignal returned) {
                return returned.value;
            } finally {
                localScopes.pop();
            }
        };
        assignName(f.name(), function);
    }

    private void defineClass(PyStmt.ClassDef definition) {
        List<PyClass> bases = new ArrayList<>();
        for (Expr baseExpression : definition.bases()) {
            Object base = eval(baseExpression);
            if (base instanceof PyClass type) bases.add(type);
            else if (diagnosticMode && base instanceof UnresolvedValue unresolvedBase)
                bases.add(new PyClass(unresolvedBase.path(), List.of()));
            else throw new RenPyException("TypeError: class base must be a type, got " + Py.repr(base));
        }
        if (bases.isEmpty()) {
            Object object = builtins.get("object");
            if (object instanceof PyClass type) bases.add(type);
        }

        PyClass type = new PyClass(definition.name(), bases);
        Scope classScope = new Scope();
        localScopes.push(classScope);
        try {
            exec(definition.body());
        } finally {
            localScopes.pop();
        }
        type.attributes().putAll(classScope.values);
        assignName(definition.name(), type);
    }

    private enum MissingValue { INSTANCE }
    private static final class ReturnSignal extends RuntimeException {
        final Object value;
        ReturnSignal(Object value) { super(null, null, false, false); this.value = value; }
    }

    @SuppressWarnings("unchecked")
    private void assign(Expr target, Object value) {
        switch (target) {
            case Expr.ListLit tupleTarget -> {
                if (!(value instanceof List<?> values) || values.size() != tupleTarget.items().size())
                    throw new RenPyException("ValueError: unpacking assignment has incompatible number of values");
                for (int i = 0; i < tupleTarget.items().size(); i++) assign(tupleTarget.items().get(i), values.get(i));
            }
            case Expr.Name n -> assignName(n.id(), value);
            case Expr.Attr a -> {
                Object o = eval(a.obj());
                if (o instanceof PyObject po) po.setAttr(a.name(), value);
                else throw new RenPyException("Cannot set attribute '" + a.name() + "'");
            }
            case Expr.Index ix -> {
                Object o = eval(ix.obj()), k = eval(ix.index());
                if (o instanceof List<?> l && k instanceof Long i) ((List<Object>) l).set(index(l.size(), i), value);
                else if (o instanceof SliceValue) throw new RenPyException("Slice assignment is not supported");
                else if (o instanceof Map<?, ?> m) ((Map<Object, Object>) m).put(k, value);
                else throw new RenPyException("Cannot assign to item of " + Py.repr(o));
            }
            default -> throw new RenPyException("Cannot assign to expression");
        }
    }

    private static Long toSliceIndex(Object value) {
        if (value == null) return null;
        if (value instanceof Number number) return number.longValue();
        throw new RenPyException("TypeError: slice indices must be integers or None");
    }

    /** Returns normalized [start, stop, step] bounds using Python-like slice clamping. */
    private static int[] sliceBounds(int size, SliceValue slice) {
        long step = slice.step() == null ? 1L : slice.step();
        if (step == 0) throw new RenPyException("ValueError: slice step cannot be zero");
        long start = slice.start() == null ? (step > 0 ? 0 : size - 1L) : slice.start();
        long stop = slice.stop() == null ? (step > 0 ? size : -1L) : slice.stop();
        if (slice.start() != null && start < 0) start += size;
        if (slice.stop() != null && stop < 0) stop += size;
        if (step > 0) {
            start = Math.max(0, Math.min(size, start));
            stop = Math.max(0, Math.min(size, stop));
        } else {
            start = Math.max(-1, Math.min(size - 1L, start));
            stop = Math.max(-1, Math.min(size - 1L, stop));
        }
        return new int[]{(int) start, (int) stop, (int) step};
    }

    private static List<Object> sliceList(List<?> source, SliceValue slice) {
        int[] bounds = sliceBounds(source.size(), slice);
        List<Object> result = new ArrayList<>();
        if (bounds[2] > 0) for (int i = bounds[0]; i < bounds[1]; i += bounds[2]) result.add(source.get(i));
        else for (int i = bounds[0]; i > bounds[1]; i += bounds[2]) result.add(source.get(i));
        return result;
    }

    private static String sliceString(String source, SliceValue slice) {
        int[] bounds = sliceBounds(source.length(), slice);
        StringBuilder result = new StringBuilder();
        if (bounds[2] > 0) for (int i = bounds[0]; i < bounds[1]; i += bounds[2]) result.append(source.charAt(i));
        else for (int i = bounds[0]; i > bounds[1]; i += bounds[2]) result.append(source.charAt(i));
        return result.toString();
    }

    private static int index(int size, long i) {
        long r = i < 0 ? size + i : i;
        if (r < 0 || r >= size) throw new RenPyException("IndexError: " + i);
        return (int) r;
    }

    public Object eval(Expr e) {
        switch (e) {
            case Expr.Lit l: return l.value();
            case Expr.Name n: return lookup(n.id());
            case Expr.Attr a: {
                Object o = eval(a.obj());
                if (o instanceof UnresolvedValue unresolvedValue)
                    return new UnresolvedValue(unresolvedValue.path() + "." + a.name());
                if (o instanceof PyObject po) {
                    try { return po.getAttr(a.name()); }
                    catch (RenPyException ex) {
                        if (diagnosticMode && ex.getMessage() != null && ex.getMessage().contains("AttributeError")) {
                            String path = describeExprPath(a);
                            recordUnresolved("AttributeError", path, renderExpr(a), "");
                            return new UnresolvedValue(path);
                        }
                        throw ex;
                    }
                }
                String path = describeExprPath(a);
                if (diagnosticMode) {
                    recordUnresolved("AttributeError", path, renderExpr(a), "");
                    return new UnresolvedValue(path);
                }
                throw new RenPyException("AttributeError: " + Py.repr(o) + " has no attribute '" + a.name() + "'");
            }
            case Expr.Call c: return call(c);
            case Expr.Spread spread: throw new RenPyException("SyntaxError: starred expression is only valid in a call argument");
            case Expr.Index ix: {
                Object o = eval(ix.obj()), k = eval(ix.index());
                if (diagnosticMode && (o instanceof UnresolvedValue || k instanceof UnresolvedValue)) return unresolvedFrom(o, k);
                if (o instanceof List<?> l && k instanceof Long i) return l.get(index(l.size(), i));
                if (o instanceof String s && k instanceof Long i) return String.valueOf(s.charAt(index(s.length(), i)));
                if (k instanceof SliceValue slice && o instanceof List<?> l) return sliceList(l, slice);
                if (k instanceof SliceValue slice && o instanceof String value) return sliceString(value, slice);
                if (o instanceof Map<?, ?> m) { if (!m.containsKey(k)) throw new RenPyException("KeyError: " + Py.repr(k)); return m.get(k); }
                throw new RenPyException("Not subscriptable: " + Py.repr(o)
                        + " while evaluating " + renderExpr(ix.obj()) + "[" + renderExpr(ix.index()) + "]");
            }
            case Expr.Slice slice: {
                Long start = slice.start() == null ? null : toSliceIndex(eval(slice.start()));
                Long stop = slice.stop() == null ? null : toSliceIndex(eval(slice.stop()));
                Long step = slice.step() == null ? null : toSliceIndex(eval(slice.step()));
                if (step != null && step == 0L) throw new RenPyException("ValueError: slice step cannot be zero");
                return new SliceValue(start, stop, step);
            }
            case Expr.Comprehension comprehension: {
                Object iterableValue = eval(comprehension.iterable());
                if (!(iterableValue instanceof Iterable<?> iterable))
                    throw new RenPyException("TypeError: comprehension source is not iterable: " + Py.repr(iterableValue));
                List<Object> values = new ArrayList<>();
                int guard = 0;
                for (Object item : iterable) {
                    if (++guard > MAX_PYTHON_LOOP_ITERATIONS)
                        throw new RenPyException("Comprehension exceeded iteration safety limit");
                    Scope scope = new Scope();
                    localScopes.push(scope);
                    try {
                        assign(comprehension.target(), item);
                        if (comprehension.condition() == null || Py.truthy(eval(comprehension.condition())))
                            values.add(eval(comprehension.element()));
                    } finally {
                        localScopes.pop();
                    }
                }
                // Generator expressions are represented by an eager list in this
                // compact interpreter; all/any/sum and other iterable consumers
                // still receive the expected values in source order.
                return values;
            }
            case Expr.Unary u: {
                Object v = eval(u.e());
                if (diagnosticMode && v instanceof UnresolvedValue) return v;
                return switch (u.op()) {
                    case "not" -> !Py.truthy(v);
                    case "-" -> v instanceof Long l ? (Object) (-l) : (Object) (-Py.dbl(v));
                    default -> v;
                };
            }
            case Expr.Bin b: {
                Object left = eval(b.l()), right = eval(b.r());
                if (diagnosticMode && (left instanceof UnresolvedValue || right instanceof UnresolvedValue)) return unresolvedFrom(left, right);
                return binary(b.op(), left, right);
            }
            case Expr.Bool b: {
                Object l = eval(b.l());
                if (diagnosticMode && l instanceof UnresolvedValue) {
                    try { eval(b.r()); } catch (RenPyException ignored) { }
                    return l;
                }
                if (b.and()) return Py.truthy(l) ? eval(b.r()) : l;
                return Py.truthy(l) ? l : eval(b.r());
            }
            case Expr.Cmp c: {
                Object left = eval(c.first());
                Object unresolvedResult = left instanceof UnresolvedValue ? left : null;
                boolean unresolvedComparison = unresolvedResult != null;
                for (int i = 0; i < c.ops().size(); i++) {
                    Object right = eval(c.rest().get(i));
                    if (right instanceof UnresolvedValue) {
                        unresolvedComparison = true;
                        unresolvedResult = right;
                    }
                    if (!unresolvedComparison && !compare(c.ops().get(i), left, right)) return false;
                    left = right;
                }
                return unresolvedComparison ? unresolvedResult : true;
            }
            case Expr.Ternary t: {
                Object condition = eval(t.cond());
                if (diagnosticMode && condition instanceof UnresolvedValue) {
                    Object a = eval(t.a()); Object b = eval(t.b());
                    return unresolvedFrom(condition, a instanceof UnresolvedValue ? a : b);
                }
                return Py.truthy(condition) ? eval(t.a()) : eval(t.b());
            }
            case Expr.ListLit l: { List<Object> out = new ArrayList<>(); for (Expr x : l.items()) out.add(eval(x)); return out; }
            case Expr.DictLit d: {
                Map<Object, Object> out = new LinkedHashMap<>();
                for (int i = 0; i < d.keys().size(); i++) out.put(eval(d.keys().get(i)), eval(d.values().get(i)));
                return out;
            }
        }
    }

    private Object lookup(String name) {
        // Runtime modules are process-owned objects, not Python local variables. Resolve
        // `renpy` before function locals so a temporary/local `renpy` binding cannot hide
        // APIs registered by VnSession (notably unlink_persistent during the splash reset).
        if ((name.equals("renpy") || name.equals("sys")) && namespaces.containsKey(name))
            return namespaces.get(name);
        for (Scope scope : localScopes)
            if (scope.values.containsKey(name)) return scope.values.get(name);
        // The gui module has a stable identity; never resolve it from script locals/globals.
        if (name.equals("gui")) return guiNamespace;
        // Ren'Py module namespaces are runtime modules, not ordinary script variables.
        // A loose assignment/define named "gui" must not replace the module object and
        // hide helpers such as gui.variant during the later GUI bootstrap phase.
        if ((name.equals("gui") || name.equals("config") || name.equals("persistent")
                || name.equals("build")) && namespaces.containsKey(name)) return namespaces.get(name);
        if (vars.containsKey(name)) return vars.get(name);
        if (defined.containsKey(name)) return defined.get(name);
        if (builtins.containsKey(name)) return builtins.get(name);
        // Ren'Py's `define audio.track = ...` declarations are also addressable
        // by their short name in script statements such as `play music track`.
        // Keep ordinary store/builtin names higher priority, then consult audio.
        NamespaceObj audio = namespaces.get("audio");
        if (audio != null && audio.map.containsKey(name)) return audio.map.get(name);
        if (namespaces.containsKey(name)) return namespaces.get(name);
        if (diagnosticMode) {
            recordUnresolved("NameError", name, diagnosticContext, "");
            return new UnresolvedValue(name);
        }
        throw new RenPyException("NameError: name '" + name + "' is not defined");
    }

    private Object unresolvedFrom(Object first, Object second) {
        if (first instanceof UnresolvedValue u) return u;
        if (second instanceof UnresolvedValue u) return u;
        return new UnresolvedValue("<expression>");
    }

    @SuppressWarnings("unchecked")
    private Object call(Expr.Call c) {
        List<Object> args = new ArrayList<>();
        Map<String, Object> kw = new LinkedHashMap<>();
        for (Expr argument : c.args()) {
            if (argument instanceof Expr.Spread spread) {
                Object value = eval(spread.value());
                if (spread.keywords()) {
                    if (value instanceof Map<?, ?> map) {
                        for (Map.Entry<?, ?> entry : map.entrySet()) {
                            if (!(entry.getKey() instanceof String key)) throw new RenPyException("TypeError: **kwargs keys must be strings");
                            if (kw.putIfAbsent(key, entry.getValue()) != null) throw new RenPyException("TypeError: got multiple values for keyword argument '" + key + "'");
                        }
                    } else if (diagnosticMode && value instanceof UnresolvedValue) {
                        // The unresolved source is recorded by eval(); continue to inspect explicit args.
                    } else throw new RenPyException("TypeError: argument after ** must be a mapping");
                } else {
                    if (value instanceof Iterable<?> iterable) for (Object item : iterable) args.add(item);
                    else if (diagnosticMode && value instanceof UnresolvedValue) { /* already recorded */ }
                    else throw new RenPyException("TypeError: argument after * must be iterable");
                }
            } else args.add(eval(argument));
        }
        c.kwargs().forEach((k, v) -> {
            if (kw.containsKey(k)) throw new RenPyException("TypeError: got multiple values for keyword argument '" + k + "'");
            kw.put(k, eval(v));
        });
        if (c.fn() instanceof Expr.Attr at) {
            Object recv = eval(at.obj());
            if (diagnosticMode && recv instanceof UnresolvedValue unresolvedValue) {
                String path = unresolvedValue.path() + "." + at.name();
                recordUnresolved("AttributeError", path, renderExpr(c), renderArguments(c));
                return new UnresolvedValue(path);
            }
            if (!(recv instanceof PyObject)) {
                if (recv == null) {
                    if (diagnosticMode) {
                        String path = describeExprPath(c.fn());
                        recordUnresolved("AttributeError", path, renderExpr(c), renderArguments(c));
                        return new UnresolvedValue(path);
                    }
                    throw new RenPyException("AttributeError: None has no method '" + at.name()
                            + "' (receiver: " + describeExprPath(at.obj()) + ")");
                }
                try { return Methods.call(recv, at.name(), args, kw); }
                catch (RenPyException ex) {
                    if (diagnosticMode && ex.getMessage() != null && ex.getMessage().contains("AttributeError")) {
                        String path = describeExprPath(c.fn());
                        recordUnresolved("AttributeError", path, renderExpr(c), renderArguments(c));
                        return new UnresolvedValue(path);
                    }
                    throw ex;
                }
            }
            Object f;
            try { f = ((PyObject) recv).getAttr(at.name()); }
            catch (RenPyException ex) {
                if (diagnosticMode && ex.getMessage() != null && ex.getMessage().contains("AttributeError")) {
                    String path = describeExprPath(c.fn());
                    recordUnresolved("AttributeError", path, renderExpr(c), renderArguments(c));
                    return new UnresolvedValue(path);
                }
                throw ex;
            }
            if (f instanceof UnresolvedValue) return f;
            if (f instanceof PyCallable pc) return pc.call(args, kw);
            if (diagnosticMode) {
                String path = describeExprPath(c.fn());
                recordUnresolved("NotCallable", path, renderExpr(c), renderArguments(c));
                return new UnresolvedValue(path);
            }
            throw new RenPyException("Not callable: " + at.name());
        }
        Object f = eval(c.fn());
        if (f instanceof UnresolvedValue unresolvedValue) {
            recordUnresolved("NameError", unresolvedValue.path(), renderExpr(c), renderArguments(c));
            return unresolvedValue;
        }
        if (f instanceof PyCallable pc) return pc.call(args, kw);
        if (diagnosticMode) {
            String path = describeExprPath(c.fn());
            recordUnresolved("NotCallable", path, renderExpr(c), renderArguments(c));
            return new UnresolvedValue(path);
        }
        throw new RenPyException("Not callable: " + Py.repr(f));
    }

    private static String renderArguments(Expr.Call call) {
        List<String> values = new ArrayList<>();
        for (Expr arg : call.args()) values.add(renderExpr(arg));
        call.kwargs().forEach((name, value) -> values.add(name + "=" + renderExpr(value)));
        return String.join(", ", values);
    }

    private static String renderExpr(Expr expression) {
        return switch (expression) {
            case Expr.Lit literal -> Py.repr(literal.value());
            case Expr.Name name -> name.id();
            case Expr.Attr attr -> renderExpr(attr.obj()) + "." + attr.name();
            case Expr.Call call -> renderExpr(call.fn()) + "(" + renderArguments(call) + ")";
            case Expr.Spread spread -> (spread.keywords() ? "**" : "*") + renderExpr(spread.value());
            case Expr.Index index -> renderExpr(index.obj()) + "[" + renderExpr(index.index()) + "]";
            case Expr.Slice slice -> (slice.start() == null ? "" : renderExpr(slice.start())) + ":"
                    + (slice.stop() == null ? "" : renderExpr(slice.stop()))
                    + (slice.step() == null ? "" : ":" + renderExpr(slice.step()));
            case Expr.Comprehension comprehension -> "<comprehension>";
            case Expr.Unary unary -> unary.op() + " " + renderExpr(unary.e());
            case Expr.Bin binary -> "(" + renderExpr(binary.l()) + " " + binary.op() + " " + renderExpr(binary.r()) + ")";
            case Expr.Bool bool -> "(" + renderExpr(bool.l()) + (bool.and() ? " and " : " or ") + renderExpr(bool.r()) + ")";
            case Expr.Cmp cmp -> "<comparison>";
            case Expr.Ternary ternary -> "(" + renderExpr(ternary.a()) + " if " + renderExpr(ternary.cond()) + " else " + renderExpr(ternary.b()) + ")";
            case Expr.ListLit list -> (list.tuple() ? "(" : "[") + String.join(", ", list.items().stream().map(RenPyVariables::renderExpr).toList()) + (list.tuple() ? ")" : "]");
            case Expr.DictLit ignored -> "<dict>";
        };
    }

    /** Describes an expression's name/attribute path without exposing literal values. */
    private static String describeExprPath(Expr e) {
        return switch (e) {
            case Expr.Name n -> n.id();
            case Expr.Attr a -> describeExprPath(a.obj()) + "." + a.name();
            case Expr.Call c -> describeExprPath(c.fn()) + "(...)";
            case Expr.Spread s -> describeExprPath(s.value());
            case Expr.Index i -> describeExprPath(i.obj()) + "[...]";
            case Expr.Lit ignored -> "<literal>";
            default -> "<expression>";
        };
    }

    private boolean compare(String op, Object a, Object b) {
        if (a instanceof PythonSet left && b instanceof PythonSet right) {
            return switch (op) {
                case "<" -> left.isSubsetOfSet(right) && !left.equals(right);
                case ">" -> left.isSupersetOfSet(right) && !left.equals(right);
                case "<=" -> left.isSubsetOfSet(right);
                case ">=" -> left.isSupersetOfSet(right);
                default -> compareNonOrdering(op, a, b);
            };
        }
        return compareNonOrdering(op, a, b);
    }

    private boolean compareNonOrdering(String op, Object a, Object b) {
        return switch (op) {
            case "==" -> Py.eq(a, b);
            case "!=" -> !Py.eq(a, b);
            case "<" -> Py.compare(a, b) < 0;
            case ">" -> Py.compare(a, b) > 0;
            case "<=" -> Py.compare(a, b) <= 0;
            case ">=" -> Py.compare(a, b) >= 0;
            case "in" -> contains(b, a);
            case "not in" -> !contains(b, a);
            case "is" -> a == b || Py.eq(a, b);
            case "is not" -> !(a == b || Py.eq(a, b));
            default -> throw new RenPyException("Bad operator " + op);
        };
    }
    private static boolean contains(Object coll, Object x) {
        if (coll instanceof String s) return x instanceof String t && s.contains(t);
        if (coll instanceof Collection<?> c) { for (Object o : c) if (Py.eq(o, x)) return true; return false; }
        if (coll instanceof Map<?, ?> m) return m.containsKey(x);
        throw new RenPyException("Argument is not iterable");
    }

    @SuppressWarnings("unchecked")
    static Object binary(String op, Object a, Object b) {
        if (op.equals("+")) {
            if (a instanceof String x && b instanceof String y) return x + y;
            if (a instanceof List<?> x && b instanceof List<?> y) { List<Object> r = new ArrayList<>(x); r.addAll(y); return r; }
        }
        if (op.equals("*")) {
            if (a instanceof String s && b instanceof Long n) return s.repeat((int) Math.max(0, n));
            if (a instanceof Long n && b instanceof String s) return s.repeat((int) Math.max(0, n));
        }
        if (op.equals("%") && a instanceof String fmt) return Methods.percentFormat(fmt, b);
        if (a instanceof PyBinaryOperator custom) return custom.applyBinary(op, b);
        if (!(Py.isNum(a) || a instanceof Boolean) || !(Py.isNum(b) || b instanceof Boolean))
            throw new RenPyException("Unsupported operand types for " + op + ": " + Py.repr(a) + ", " + Py.repr(b));
        boolean ints = (a instanceof Long || a instanceof Boolean) && (b instanceof Long || b instanceof Boolean);
        if (ints) {
            long x = a instanceof Boolean ba ? (ba ? 1 : 0) : (Long) a, y = b instanceof Boolean bb ? (bb ? 1 : 0) : (Long) b;
            switch (op) {
                case "+": return x + y;
                case "-": return x - y;
                case "*": return x * y;
                case "/": if (y == 0) throw new RenPyException("ZeroDivisionError"); return (double) x / y;
                case "//": if (y == 0) throw new RenPyException("ZeroDivisionError"); return Math.floorDiv(x, y);
                case "%": if (y == 0) throw new RenPyException("ZeroDivisionError"); return Math.floorMod(x, y);
                case "|": return x | y;
                case "&": return x & y;
                case "^": return x ^ y;
                case "**": return y >= 0 ? (Object) (long) Math.pow(x, y) : (Object) Math.pow(x, y);
            }
        } else {
            double x = Py.dbl(a), y = Py.dbl(b);
            switch (op) {
                case "+": return x + y;
                case "-": return x - y;
                case "*": return x * y;
                case "/": if (y == 0) throw new RenPyException("ZeroDivisionError"); return x / y;
                case "//": return Math.floor(x / y);
                case "%": return x - Math.floor(x / y) * y;
                case "**": return Math.pow(x, y);
            }
        }
        throw new RenPyException("Bad operator " + op);
    }
    /**
     * Stable GUI module surface. Known methods are registered by Builtins; variant has a
     * fail-safe implementation because DDLC checks it during GUI bootstrap. Unknown GUI
     * configuration attributes default to null instead of aborting script initialization.
     */
    private static final class GuiNamespace extends NamespaceObj {
        GuiNamespace() { super(true); }

        @Override public Object getAttr(String name) {
            if (map.containsKey(name)) return map.get(name);
            if (name.equals("variant")) return (PyCallable) (args, kwargs) -> Boolean.FALSE;
            return null;
        }
    }

}
