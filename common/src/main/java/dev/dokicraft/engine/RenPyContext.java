package dev.dokicraft.engine;

import dev.dokicraft.renpy.PyCallable;
import dev.dokicraft.renpy.PyObject;
import dev.dokicraft.renpy.RenPyException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Mutable Ren'Py execution-context facade used by splash.rpy and later chapters.
 * Known fields are live views over the current session; unknown attributes are
 * retained in a per-context map so Python code may attach context-local metadata.
 */
public final class RenPyContext implements PyObject {
    private boolean rollback = true;
    private boolean forceCheckpoint;
    private final Supplier<Object> sceneLists;
    private final Supplier<Object> current;
    private final Supplier<Object> returnStack;
    private final Consumer<Object> returnStackSetter;
    private final Supplier<Object> popCall;
    private final Runnable clearRetain;
    private final BiConsumer<String, Object> onChange;
    private final Map<String, Object> extra = new LinkedHashMap<>();

    public RenPyContext(Supplier<Object> sceneLists,
                        Supplier<Object> current,
                        Supplier<Object> returnStack,
                        BiConsumer<String, Object> onChange) {
        this(sceneLists, current, returnStack, null, null, null, onChange);
    }

    public RenPyContext(Supplier<Object> sceneLists,
                        Supplier<Object> current,
                        Supplier<Object> returnStack,
                        Consumer<Object> returnStackSetter,
                        Supplier<Object> popCall,
                        Runnable clearRetain,
                        BiConsumer<String, Object> onChange) {
        this.sceneLists = sceneLists == null ? () -> Map.of() : sceneLists;
        this.current = current == null ? () -> null : current;
        this.returnStack = returnStack == null ? java.util.List::of : returnStack;
        this.returnStackSetter = returnStackSetter == null ? value -> { } : returnStackSetter;
        this.popCall = popCall == null ? () -> null : popCall;
        this.clearRetain = clearRetain == null ? () -> { } : clearRetain;
        this.onChange = onChange == null ? (name, value) -> { } : onChange;
    }

    @Override public Object getAttr(String name) {
        return switch (name) {
            case "rollback" -> rollback;
            case "force_checkpoint" -> forceCheckpoint;
            case "scene_lists" -> sceneLists.get();
            case "current" -> current.get();
            case "return_stack" -> returnStack.get();
            case "get_return_stack" -> (PyCallable) (args, kwargs) -> {
                requireNoArgs("context.get_return_stack", args, kwargs);
                return returnStack.get();
            };
            case "set_return_stack" -> (PyCallable) (args, kwargs) -> {
                if (args.size() != 1 || !kwargs.isEmpty())
                    throw new RenPyException("TypeError: context.set_return_stack() expects exactly one stack argument");
                returnStackSetter.accept(args.get(0));
                return null;
            };
            case "pop_call" -> (PyCallable) (args, kwargs) -> {
                requireNoArgs("context.pop_call", args, kwargs);
                return popCall.get();
            };
            case "clear_retain" -> (PyCallable) (args, kwargs) -> {
                // The runtime has no retained-screen layer yet; accept Ren'Py's layer/prefix
                // arguments and clear the corresponding compatibility state as a safe no-op.
                clearRetain.run();
                return null;
            };
            case "__dict__" -> attributesSnapshot();
            default -> extra.get(name);
        };
    }

    @Override public void setAttr(String name, Object value) {
        switch (name) {
            case "rollback" -> {
                rollback = truthy(value);
                onChange.accept(name, rollback);
            }
            case "force_checkpoint" -> {
                forceCheckpoint = truthy(value);
                onChange.accept(name, forceCheckpoint);
            }
            case "return_stack" -> returnStackSetter.accept(value);
            case "scene_lists", "current" ->
                    throw new RenPyException("AttributeError: renpy context field '" + name + "' is read-only");
            default -> extra.put(name, value);
        }
    }

    public boolean rollbackEnabled() { return rollback; }
    public boolean forceCheckpoint() { return forceCheckpoint; }

    public void blockRollback() { setAttr("rollback", Boolean.FALSE); }

    public void reset() {
        rollback = true;
        forceCheckpoint = false;
        extra.clear();
        onChange.accept("rollback", Boolean.TRUE);
        onChange.accept("force_checkpoint", Boolean.FALSE);
    }

    private Map<String, Object> attributesSnapshot() {
        Map<String, Object> values = new LinkedHashMap<>(extra);
        values.put("rollback", rollback);
        values.put("force_checkpoint", forceCheckpoint);
        values.put("scene_lists", sceneLists.get());
        values.put("current", current.get());
        values.put("return_stack", returnStack.get());
        return values;
    }

    private static void requireNoArgs(String name, java.util.List<Object> args, Map<String, Object> kwargs) {
        if (!args.isEmpty() || !kwargs.isEmpty())
            throw new RenPyException("TypeError: " + name + "() takes no arguments");
    }

    private static boolean truthy(Object value) {
        if (value == null || Boolean.FALSE.equals(value)) return false;
        if (value instanceof Number number) return number.doubleValue() != 0.0;
        if (value instanceof CharSequence chars) return !chars.isEmpty();
        return true;
    }
}
