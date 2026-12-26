package dev.dokicraft.test;

import dev.dokicraft.engine.*;
import dev.dokicraft.engine.audio.*;
import dev.dokicraft.renderer.*;
import dev.dokicraft.renderer.scene.*;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Автономный набор проверок (без JUnit — запускается как обычная программа: ./gradlew :common:selfTest). */
public final class EngineSelfTest {
    static int passed, failed;
    static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.out.println("FAIL: " + name); } }
    static void eq(Object a, Object b, String name) { boolean ok = Objects.equals(a, b); if (!ok) System.out.println("   expected=" + b + " actual=" + a); check(ok, name); }
    static void throwsRenPy(Runnable r, String name, String contains) {
        try { r.run(); check(false, name + " (no exception)"); }
        catch (RenPyException e) { boolean ok = e.getMessage().contains(contains); if (!ok) System.out.println("   message: " + e.getMessage()); check(ok, name); }
    }

    static void deleteTree(Path root) throws Exception {
        if (root == null || !Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    // ---------------------------------------------------------------- вспомогательное
    static class Rec implements ScriptHost {
        final List<String> log = new ArrayList<>();
        final List<Double> stopFadeouts = new ArrayList<>();
        public void scene(List<String> n, List<String> at) { log.add("scene " + n); }
        public void show(List<String> n, String t, List<String> at, Integer z) { log.add("show " + n + (at == null ? "" : " at " + at)); }
        public void hide(String t) { log.add("hide " + t); }
        public double with(TransitionSpec t) { log.add("with " + (t == null ? "None" : t.kind())); return 0; }
        public void play(String c, String f, double fi, boolean l, boolean q) { log.add("play " + c + " " + f + (l ? " loop" : "")); }
        public void stop(String c, double fo) { log.add("stop " + c); stopFadeouts.add(fo); }
        public void defineImage(List<String> n, Object v) { log.add("image " + n); }
        public void defineTransform(String n, Map<String, Object> p) { log.add("transform " + n); }
    }

    static RenPyInterpreter make(String src, Rec host, RenPyVariables v) {
        Script sc = new Script(); new RenPyParser(sc).parse("t.rpy", src); sc.finish();
        RenPyInterpreter in = new RenPyInterpreter(sc, v, host); in.runInit(); return in;
    }
    static List<String> run(String src, Rec host, RenPyVariables v, int menuChoice) {
        RenPyInterpreter in = make(src, host, v); in.start("start");
        List<String> says = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            Interaction x = in.step();
            if (x instanceof Interaction.End) return says;
            if (x instanceof Interaction.Say s) says.add((s.name() == null ? "" : s.name() + ": ") + s.text());
            if (x instanceof Interaction.Menu) in.choose(menuChoice);
        }
        throw new AssertionError("script did not finish");
    }

    // ---------------------------------------------------------------- restart / mutable init-state isolation
    static void testPreInitRestartBaseline() {
        RenPyVariables vars = new RenPyVariables();
        vars.config.map.put("layers", new ArrayList<>(List.of("master", "screens", "overlay")));
        vars.config.map.put("nested", new LinkedHashMap<>(Map.of("enabled", Boolean.TRUE)));
        vars.capturePreInitBaseline();
        vars.eval("config.layers.remove('screens')");
        vars.vars.put("act3_only_list", new ArrayList<>(List.of("stale")));
        vars.defined.put("act3_only_define", "stale");
        ((Map<String, Object>) vars.config.map.get("nested")).put("enabled", Boolean.FALSE);
        vars.persistent.map.put("playthrough", 3L);
        vars.captureInitStore(); // A restart must also discard the previous init-store snapshot.
        vars.restorePreInitBaselineForRestart();
        eq(vars.config.map.get("layers"), List.of("master", "screens", "overlay"),
                "full_restart restores mutable config.layers before init python runs again");
        eq(vars.vars.get("act3_only_list"), null,
                "full_restart discards mutable store data created by the previous game session");
        eq(vars.defined.get("act3_only_define"), null,
                "full_restart clears transient define values before repeating init");
        eq(((Map<?, ?>) vars.config.map.get("nested")).get("enabled"), Boolean.TRUE,
                "full_restart deep-restores nested dictionaries in config namespaces");
        eq(vars.persistent.map.get("playthrough"), 3L,
                "full_restart preserves persistent progression while clearing transient globals");
        check(!vars.globalSnapshot().containsKey("act3_only_list"),
                "full_restart discards the old post-init store snapshot before rebuilding it");
        vars.eval("config.layers.remove('screens')");
        vars.restorePreInitBaselineForRestart();
        eq(vars.config.map.get("layers"), List.of("master", "screens", "overlay"),
                "repeated full_restart restores the same pristine init baseline each time");
    }

    // ---------------------------------------------------------------- тесты языка
    static void testLanguage() {
        eq(Py.parseColor("#222222FF"), 0xFF222222, "eight-digit Ren'Py colors parse as RGBA (alpha last)");
        eq(Py.parseColor("#22446680"), 0x80224466, "eight-digit translucent colors take the trailing alpha byte");
        RenPyVariables nullMethodVars = new RenPyVariables();
        eq(nullMethodVars.vars.get("_history_list"), new ArrayList<>(),
                "Ren'Py dialogue history starts as an empty mutable list");
        eq(nullMethodVars.vars.get("_history"), Boolean.TRUE,
                "Ren'Py history collection is enabled by default");
        check(nullMethodVars.eval("renpy.display") == nullMethodVars.eval("display"),
                "renpy.display is registered at interpreter bootstrap and exposed through the store alias");
        check(nullMethodVars.eval("renpy.behavior") == nullMethodVars.eval("renpy.display.behavior"),
                "renpy.behavior and renpy.display.behavior resolve to the same compatibility module");
        for (String behaviorType : List.of("Behavior", "ImageButton", "TextButton", "Button", "Keymap",
                "OnEvent", "Timer", "MouseArea", "AreaPicker")) {
            check(nullMethodVars.eval("renpy.display.behavior." + behaviorType) instanceof PyCallable,
                    "Ren'Py behavior class is constructible: " + behaviorType);
        }
        nullMethodVars.eval("renpy.display.behavior.clear_keymap_cache()");
        eq(nullMethodVars.eval("renpy.behavior.keymap_cache_generation"), 1L,
                "renpy.display.behavior.clear_keymap_cache is registered and clears the shared keymap cache");
        check(nullMethodVars.eval("renpy.display.behavior.TextButton('OK', clicked=True).clicked").equals(Boolean.TRUE),
                "behavior displayable constructor preserves keyword attributes");
        Object returnAction = nullMethodVars.eval("Return(None)");
        check(returnAction instanceof RenPyVariables.ScreenAction action
                        && action.action().equals("Return") && action.arguments().size() == 1
                        && action.arguments().get(0) == null,
                "global store Return(None) creates a safe screen action and preserves its None payload");
        check(nullMethodVars.eval("renpy.store.Return(23)") instanceof RenPyVariables.ScreenAction
                        && nullMethodVars.eval("ui.NullAction()") instanceof RenPyVariables.ScreenAction
                        && nullMethodVars.eval("renpy.ui.SetVariable('x', 2)") instanceof RenPyVariables.ScreenAction,
                "Ren'Py screen actions are available from renpy.store and ui/renpy.ui namespaces");
        for (String actionName : List.of("Return", "NullAction", "Show", "Hide", "Jump", "Call",
                "SetVariable", "ToggleVariable", "Function", "Quit"))
            check(nullMethodVars.eval(actionName) instanceof PyCallable,
                    "stock screen action constructor is registered: " + actionName);
        RenPyVariables introspectionVars = new RenPyVariables();
        introspectionVars.exec(PyParser.parseBlock(LineReader.read("""
store_probe = 42
def scope_probe(argument):
    local_probe = argument + 1
    return (globals().get("store_probe"), locals().get("local_probe"))
probe_result = scope_probe(6)
""", "globals-locals.py"), "globals-locals.py"));
        eq(introspectionVars.eval("probe_result"), List.of(42L, 7L),
                "globals() sees the store and locals() sees the active Python function scope");
        check(introspectionVars.eval("globals().get('store_probe')").equals(42L),
                "globals() returns a store dictionary usable by compiled splash.py code");

        RenPyVariables builtinVars = new RenPyVariables();
        eq(builtinVars.eval("map(None, ['a', 'b'])"), List.of("a", "b"),
                "map(None, iterable) copies a list input as Python 2 does");
        eq(builtinVars.eval("map(None, 'ab')"), List.of("a", "b"),
                "map(None, string) iterates individual characters");
        eq(builtinVars.eval("map(None, (1, 2))"), List.of(1L, 2L),
                "map(None, tuple) iterates tuple elements");
        eq(builtinVars.eval("map(max, [1, 5], [2, 4])"), List.of(2L, 5L),
                "map supports a callable with multiple iterable arguments");
        eq(builtinVars.eval("map(chr, [65, 66])"), List.of("A", "B"),
                "map invokes a registered Python callable for each iterable element");
        eq(builtinVars.eval("map(None, [1, 2], ['a'])"),
                Arrays.asList(List.of(1L, "a"), Arrays.asList(2L, null)),
                "map(None, multiple iterables) pads shorter input with None");
        eq(builtinVars.eval("filter(None, [0, 1, 2])"), List.of(1L, 2L),
                "filter(None, iterable) keeps truthy values");
        eq(builtinVars.eval("filter(None, 'abc')"), "abc",
                "filter preserves string input as a string");
        eq(builtinVars.eval("zip([1, 2], 'ab')"), List.of(List.of(1L, "a"), List.of(2L, "b")),
                "zip accepts lists and strings and stops at the shortest input");
        eq(builtinVars.eval("enumerate('ab', 3)"), List.of(List.of(3L, "a"), List.of(4L, "b")),
                "enumerate supports Unicode string iteration and a starting index");
        eq(builtinVars.eval("any('')"), Boolean.FALSE, "any accepts strings and returns false for an empty one");
        eq(builtinVars.eval("all('ab')"), Boolean.TRUE, "all accepts strings and returns true for non-empty truthy characters");
        eq(builtinVars.eval("sorted([3, 1, 2], reverse=True)"), List.of(3L, 2L, 1L),
                "sorted supports the reverse keyword");
        eq(builtinVars.eval("reversed('abc')"), List.of("c", "b", "a"),
                "reversed accepts a string and returns reverse iteration order");
        eq(builtinVars.eval("chr(255)"), "ÿ", "chr uses Python 2's one-byte character range");
        throwsRenPy(() -> builtinVars.eval("chr(256)"), "chr rejects values outside the byte range", "range(256)");
        throwsRenPy(() -> builtinVars.eval("chr(1.0)"), "chr requires an integer rather than an integral float", "integer argument expected");
        eq(builtinVars.eval("ord('☺')"), 9786L, "ord returns a Unicode code point");
        eq(builtinVars.eval("hex(255)"), "0xff", "hex formats integer values");
        eq(builtinVars.eval("bin(5)"), "0b101", "bin formats integer values");
        eq(Py.repr(builtinVars.eval("set([1, 2, 2])")), "{1, 2}",
                "set(iterable) removes duplicates and retains deterministic iteration order");
        eq(builtinVars.eval("len(set(iterable='abca'))"), 3L,
                "set supports the iterable keyword and iterates strings by character");
        eq(builtinVars.eval("sorted(list(set([3, 1, 2, 1])))"), List.of(1L, 2L, 3L),
                "set values support len/list/iteration and can be passed to sorted");
        check(Boolean.TRUE.equals(builtinVars.eval("2 in set([1, 2])"))
                        && Boolean.TRUE.equals(builtinVars.eval("4 not in set([1, 2])")),
                "set supports in and not in membership operations");
        eq(Py.repr(builtinVars.eval("set([1, 2]) | set([2, 3])")), "{1, 2, 3}",
                "set bitwise OR implements union");
        eq(Py.repr(builtinVars.eval("set([1, 2]) & set([2, 3])")), "{2}",
                "set bitwise AND implements intersection");
        eq(Py.repr(builtinVars.eval("set([1, 2]) - set([2, 3])")), "{1}",
                "set subtraction implements difference");
        eq(Py.repr(builtinVars.eval("set([1, 2]) ^ set([2, 3])")), "{1, 3}",
                "set bitwise XOR implements symmetric difference");
        eq(builtinVars.eval("set([1, 2]).issubset([1, 2, 3])"), Boolean.TRUE,
                "set.issubset accepts any iterable");
        eq(builtinVars.eval("set([1, 2]).issuperset([2])"), Boolean.TRUE,
                "set.issuperset accepts any iterable");
        eq(builtinVars.eval("set([1, 2]).isdisjoint([3, 4])"), Boolean.TRUE,
                "set.isdisjoint detects no shared members");
        eq(Py.repr(builtinVars.eval("frozenset([2, 1, 2])")), "frozenset({2, 1})",
                "frozenset constructor deduplicates values and preserves immutable type");
        eq(Py.repr(builtinVars.eval("frozenset([1, 2]) | frozenset([2, 3])")), "frozenset({1, 2, 3})",
                "frozenset supports immutable set algebra operators");
        eq(builtinVars.eval("frozenset([1, 2]).union([2, 3]).issuperset([1, 3])"), Boolean.TRUE,
                "frozenset exposes non-mutating set methods");
        eq(builtinVars.eval("set([1]) <= set([1, 2])"), Boolean.TRUE,
                "set supports non-strict subset comparison");
        eq(builtinVars.eval("set([1]) < set([1, 2])"), Boolean.TRUE,
                "set supports strict subset comparison");
        eq(builtinVars.eval("set([1, 2]) >= set([1])"), Boolean.TRUE,
                "set supports non-strict superset comparison");
        eq(builtinVars.eval("set([1]) | set([2])"), builtinVars.eval("set([2, 1])"),
                "set equality ignores insertion order");
        eq(builtinVars.eval("len(set([frozenset([1]), frozenset([1])]))"), 1L,
                "frozenset values remain hashable inside an outer set");
        eq(builtinVars.eval("(5 | 2, 5 & 1, 5 ^ 1)"), List.of(7L, 1L, 4L),
                "new bitwise parser precedence retains integer bitwise behavior");
        throwsRenPy(() -> builtinVars.eval("frozenset([1]).add(2)"),
                "frozenset rejects mutable set operations", "frozenset");
        RenPyVariables mutationVars = new RenPyVariables();
        mutationVars.vars.put("set_probe", mutationVars.eval("set([1, 2])"));
        mutationVars.eval("set_probe.add(3)");
        mutationVars.eval("set_probe.discard(2)");
        mutationVars.eval("set_probe.update([2, 4], 'a')");
        eq(Py.repr(mutationVars.eval("set_probe")), "{1, 3, 2, 4, 'a'}",
                "set add/discard/update mutate the collection and accept multiple iterables");
        mutationVars.eval("set_probe.remove(4)");
        eq(mutationVars.eval("set_probe.pop()"), "a", "set.pop removes and returns a member");
        mutationVars.vars.put("set_update_probe", mutationVars.eval("set([1, 2, 3])"));
        mutationVars.eval("set_update_probe.intersection_update([2, 3, 4])");
        mutationVars.eval("set_update_probe.difference_update([3])");
        mutationVars.eval("set_update_probe.symmetric_difference_update([2, 5])");
        eq(Py.repr(mutationVars.eval("set_update_probe")), "{5}",
                "set intersection_update/difference_update/symmetric_difference_update mutate in place");
        eq(Py.repr(mutationVars.eval("set([1, 2]).symmetric_difference([2, 3])")), "{1, 3}",
                "set.symmetric_difference returns the exclusive union");
        throwsRenPy(() -> mutationVars.eval("set_probe.remove(99)"),
                "set.remove raises KeyError for a missing member", "KeyError");
        mutationVars.eval("set_probe.clear()");
        eq(mutationVars.eval("len(set_probe)"), 0L, "set.clear empties the collection");
        throwsRenPy(() -> builtinVars.eval("set([[1, 2]])"),
                "set rejects unhashable members", "unhashable type");

        nullMethodVars.define("nullable_test_value", null);
        throwsRenPy(() -> nullMethodVars.eval("nullable_test_value.lower()"),
                "null method error identifies receiver path", "receiver: nullable_test_value");

        RenPyVariables v = new RenPyVariables(); v.registerValue("player", "Sam");
        Rec host = new Rec();
        List<String> says = run("""
define e = Character("Eve", color="#fff", image="eve")
default n = 0
label start:
    e "Hello, [player]!"
    $ n = 2 + 3 * 4
    e "n=[n]"
    $ n += 1 if n > 10 else 100
    e "n=[n] [[literal] {{tag}"
    if n == 15:
        e "fifteen"
    elif n == 16:
        e "sixteen"
    else:
        e "other"
    $ total = 0
    $ i = 0
    while i < 4:
        $ i += 1
        if i == 2:
            jump skip
        $ total += i
    label skip:
    e "total=[total] i=[i]"
    call twice(5)
    e "x=[x]"
    "Narrator line"
    "Anon" "Anonymous speaker"
    e happy "with attr"
    extend " more"
    return
label twice(a, b=2):
    $ x = a * b
    return
""", host, v, 0);
        eq(says.get(0), "Eve: Hello, Sam!", "say with interpolation");
        eq(says.get(1), "Eve: n=14", "arithmetic precedence");
        eq(says.get(2), "Eve: n=15 [literal] {{tag}", "ternary, [[ escape and {{ kept for renderer");
        eq(says.get(3), "Eve: fifteen", "if/elif/else");
        eq(says.get(4), "Eve: total=1 i=2", "jump out of while");
        eq(says.get(5), "Eve: x=10", "call with args/defaults and return");
        eq(says.get(6), "Narrator line", "narrator");
        eq(says.get(7), "Anon: Anonymous speaker", "string speaker");
        check(host.log.contains("show [eve, happy]"), "implicit show from say attrs");
        Rec stopHost = new Rec();
        run("label start:\n    stop music fadeout 2.5\n    return\n", stopHost, new RenPyVariables(), 0);
        check(stopHost.log.contains("stop music") && !stopHost.stopFadeouts.isEmpty()
                        && near(stopHost.stopFadeouts.get(0), 2.5, 0.0001),
                "the `stop music fadeout seconds` statement passes its duration to the runtime audio host");

        RenPyVariables historyVars = new RenPyVariables();
        run("""
define history_e = Character("History Eve")
label start:
    history_e "first entry"
    history_e "second entry"
    $ popped_history_entry = _history_list.pop()
    $ history_remaining = len(_history_list)
    return
""", new Rec(), historyVars, 0);
        eq(historyVars.eval("_history_list[0].who"), "History Eve",
                "ordinary say appends a HistoryEntry with the display name in who");
        eq(historyVars.eval("_history_list[0].what"), "first entry",
                "ordinary say appends the rendered dialogue text in what");
        eq(historyVars.vars.get("history_remaining"), 1L,
                "history list supports Python pop() and len() after multiple dialogue lines");
        historyVars.restoreVars(Map.of("legacy_save_value", 7L));
        eq(historyVars.vars.get("_history"), Boolean.TRUE,
                "loading a legacy save supplies the missing _history default");
        eq(historyVars.vars.get("_history_list"), new ArrayList<>(),
                "loading a legacy save creates a fresh mutable _history_list");
        historyVars.vars.put("_history", Boolean.FALSE);
        run("define h = Character(\"H\")\nlabel start:\n    h \"not recorded\"\n    return\n", new Rec(), historyVars, 0);
        eq(historyVars.vars.get("_history_list"), new ArrayList<>(),
                "_history=False prevents new dialogue history entries");

        // DynamicCharacter evaluates its name expression on every line, not at definition time.
        v = new RenPyVariables(); host = new Rec();
        says = run("""
define changing_speaker = DynamicCharacter("speaker_name", who_prefix="<<", who_suffix=">>", color="#aabbcc")
default speaker_name = "Maid"
label start:
    changing_speaker "first line"
    $ speaker_name = "Millie"
    changing_speaker "second line"
    return
""", host, v, 0);
        eq(says, List.of("<<Maid>>: first line", "<<Millie>>: second line"), "DynamicCharacter name expression is evaluated for each line");
        CharacterDef dynamicDef = (CharacterDef) v.eval("Character('speaker_name', dynamic=True)");
        check(dynamicDef.dynamicName, "Character(dynamic=True) uses dynamic name evaluation");

        // Python-level renpy.display_menu yields to the native choice screen and
        // resumes the same Python statement with the selected value, not its index.
        Script dynamicMenuScript = new Script();
        new RenPyParser(dynamicMenuScript).parse("dynamic-menu.rpy", """
label start:
    $ selected_value = renpy.display_menu([("Option A", 17), ("Option B", 29)], interact=True, screen="choice")
    "Selected [selected_value]"
    return
""");
        dynamicMenuScript.finish();
        RenPyVariables dynamicMenuVars = new RenPyVariables();
        RenPyInterpreter[] dynamicMenuHolder = new RenPyInterpreter[1];
        PyCallable displayMenuCall = (arguments, keywords) -> dynamicMenuHolder[0].displayMenu(arguments.get(0), null);
        dynamicMenuVars.registerRuntimeFunction("renpy.display_menu", displayMenuCall);
        dynamicMenuVars.registerRuntimeFunction("renpy.exports.display_menu", displayMenuCall);
        dynamicMenuHolder[0] = new RenPyInterpreter(dynamicMenuScript, dynamicMenuVars, new Rec());
        dynamicMenuHolder[0].runInit();
        dynamicMenuHolder[0].start("start");
        Interaction dynamicChoices = dynamicMenuHolder[0].step();
        check(dynamicChoices instanceof Interaction.Menu menu && menu.choices().equals(List.of("Option A", "Option B")),
                "renpy.display_menu renders the supplied captions as an interactive choice");
        dynamicMenuHolder[0].choose(1);
        Interaction dynamicSelected = dynamicMenuHolder[0].step();
        check(dynamicSelected instanceof Interaction.Say selectedSay && selectedSay.text().equals("Selected 29"),
                "renpy.display_menu returns the chosen original value into the Python script");

        // A dynamic expression may resolve to a callable that is invoked for each line.
        v = new RenPyVariables(); host = new Rec();
        RenPyVariables callableVars = v;
        v.registerFunction("dynamic_name_provider", (args, kwargs) -> callableVars.vars.get("speaker_name"));
        says = run("""
define callable_speaker = DynamicCharacter("dynamic_name_provider")
default speaker_name = "Clerk"
label start:
    callable_speaker "first"
    $ speaker_name = "Maid"
    callable_speaker "second"
    return
""", host, v, 0);
        eq(says, List.of("Clerk: first", "Maid: second"), "DynamicCharacter calls a function returned by its name expression");

        // меню, условия, python-блок
        v = new RenPyVariables(); host = new Rec();
        says = run("""
default score = 0
label start:
    python:
        items = ["a", "b"]
        items.append("c")
        for k in range(3):
            score += k
        d = {"x": 1}
        d["y"] = len(items)
    menu:
        "Pick":
            "chose first"
        "Hidden" if score > 100:
            "chose hidden"
        "Other":
            "chose other"
    "score=[score] items=[items] y=[d['y']]"
    return
""", host, v, 1);
        eq(says, List.of("chose other", "score=3 items=['a', 'b', 'c'] y=3"), "menu filtering + python block");

        // persistent и renpy.random
        v = new RenPyVariables(); host = new Rec();
        run("default persistent.runs = 0\nlabel start:\n    $ persistent.runs += 1\n    $ r = renpy.random.randint(4, 4)\n    return\n", host, v, 0);
        eq(v.persistent.map.get("runs"), 1L, "persistent default/increment");
        eq(v.vars.get("r"), 4L, "renpy.random.randint");

        // Act 2 glitch-name generation uses random.choice on a Unicode alphabet string.
        RenPyVariables choiceVars = new RenPyVariables();
        List<String> choiceWarnings = new ArrayList<>();
        choiceVars.setWarningSink(choiceWarnings::add);
        Object stringChoice = choiceVars.eval("random.choice('abcdef')");
        check(stringChoice instanceof String selected && selected.codePointCount(0, selected.length()) == 1
                        && "abcdef".contains(selected),
                "random.choice accepts CharSequence and returns one Unicode character");
        eq(choiceVars.eval("renpy.random.choice('Z')"), "Z", "renpy.random.choice accepts a one-character string");
        eq(choiceVars.eval("random.choice('')"), "?", "random.choice safely handles an empty string");
        eq(choiceVars.eval("renpy.random.choice([])"), "?", "renpy.random.choice safely handles an empty list");
        check(!choiceWarnings.isEmpty(), "empty random.choice fallbacks produce a warning instead of crashing");
        check(choiceVars.vars.get("nonunicode") instanceof String nonunicode && !nonunicode.isEmpty(),
                "nonunicode is initialized in the new-game store");
        Object glitchText = choiceVars.eval("glitchtext(24)");
        check(glitchText instanceof String glitch && glitch.codePointCount(0, glitch.length()) == 24,
                "glitchtext(length) is available and returns the requested number of glitch characters");
        choiceVars.vars.put("nonunicode", "");
        Object fallbackGlitch = choiceVars.eval("glitchtext(8)");
        check(fallbackGlitch instanceof String glitch && glitch.codePointCount(0, glitch.length()) == 8,
                "glitchtext restores a non-empty fallback alphabet when nonunicode is empty");

        // операторы вне блоков и ошибки с номерами строк
        throwsRenPy(() -> { RenPyVariables vv = new RenPyVariables(); run("label start:\n    $ y = undefined_name\n    return\n", new Rec(), vv, 0); }, "NameError has line", "t.rpy:2");
        throwsRenPy(() -> run("label start:\n    jump nowhere\n", new Rec(), new RenPyVariables(), 0), "jump unknown label", "nowhere");
        // A renpy.jump() raised from Python must escape a Python try/except and
        // transfer control to the target label, just like a native Ren'Py jump.
        RenPyVariables jumpVars = new RenPyVariables();
        jumpVars.registerFunction("renpy.file", (args, kwargs) -> { throw new RenPyException("FileNotFoundError"); });
        jumpVars.registerFunction("renpy.jump", (args, kwargs) -> {
            if (args.size() != 1) throw new RenPyException("renpy.jump expects one label");
            throw new RenPyJumpSignal(Py.str(args.get(0)));
        });
        Script pythonJump = new Script();
        new RenPyParser(pythonJump).parse("python-jump.rpy", """
label start:
    python:
        try:
            renpy.file("missing.chr")
        except:
            renpy.jump("landed")
    "This line must be skipped"
label landed:
    "Python jump landed"
    return
""");
        pythonJump.finish();
        RenPyInterpreter pythonJumpInterpreter = new RenPyInterpreter(pythonJump, jumpVars, new Rec());
        pythonJumpInterpreter.runInit(); pythonJumpInterpreter.start("start");
        Interaction jumpResult = pythonJumpInterpreter.step();
        check(jumpResult instanceof Interaction.Say jumpSay && jumpSay.text().equals("Python jump landed"),
                "renpy.jump from Python except transfers to the requested label");
        throwsRenPy(() -> { Script s = new Script(); new RenPyParser(s).parse("bad.rpy", "label start:\n    show\n"); }, "bad show syntax", "bad.rpy:2");
        throwsRenPy(() -> { Script s = new Script(); new RenPyParser(s).parse("bad.rpy", "label start:\n    frobnicate the thing\n"); }, "unknown statement", "bad.rpy:2");

        // DDLC builds route-exclusive label names with str(persistent.playthrough + 1).
        // Persistent JSON may contain an integral Double (0.0), while compiled labels
        // use integer suffixes (natsuki_exclusive_1, not natsuki_exclusive_1.0).
        eq(Py.str(1.0), "1", "str() normalizes integral Double values for dynamic labels");
        eq(Py.repr(1.0), "1.0", "repr() continues to preserve the float marker");
        RenPyVariables exclusiveVars = new RenPyVariables();
        exclusiveVars.persistent.map.put("playthrough", 0.0);
        Script exclusiveScript = new Script();
        new RenPyParser(exclusiveScript).parse("exclusive-route.rpy", """
default ch1_choice = "natsuki"
label start:
    call expression ch1_choice + "_exclusive_" + str(persistent.playthrough + 1)
    "Returned from exclusive scene"
    return
label natsuki_exclusive_1:
    scene bg natsuki_exclusive
    "Exclusive CG dialogue"
    return
""");
        exclusiveScript.finish();
        Rec exclusiveHost = new Rec();
        RenPyInterpreter exclusiveInterpreter = new RenPyInterpreter(exclusiveScript, exclusiveVars, exclusiveHost);
        exclusiveInterpreter.runInit(); exclusiveInterpreter.start("start");
        Interaction exclusiveFirst = exclusiveInterpreter.step();
        check(exclusiveFirst instanceof Interaction.Say s && s.text().equals("Exclusive CG dialogue"),
                "dynamic playthrough label resolves to the integer-suffixed Natsuki exclusive scene");
        check(exclusiveHost.log.contains("scene [bg, natsuki_exclusive]"),
                "exclusive CG remains a regular scene statement handled by the scene host");
        Interaction exclusiveReturn = exclusiveInterpreter.step();
        check(exclusiveReturn instanceof Interaction.Say s && s.text().equals("Returned from exclusive scene"),
                "exclusive CG dialogue returns to the calling first-act script");

        // DDLC defines audio aliases in the audio namespace, then references them by
        // their short name in statements such as `play music t2`.
        Rec audioAliasHost = new Rec();
        Script audioAliasScript = new Script();
        new RenPyParser(audioAliasScript).parse("audio-alias.rpy", """
                define audio.t2 = "<loop 4.499>bgm/2.ogg"
                label start:
                    play music t2
                    return
                """);
        audioAliasScript.finish();
        RenPyInterpreter audioAliasInterpreter = new RenPyInterpreter(
                audioAliasScript, new RenPyVariables(), audioAliasHost);
        audioAliasInterpreter.runInit();
        audioAliasInterpreter.start("start");
        audioAliasInterpreter.step();
        check(audioAliasHost.log.contains("play music bgm/2.ogg loop"),
                "audio namespace short alias resolves to its resource path and Ren'Py loop tag is stripped: " + audioAliasHost.log);

        Script parameterizedShow = new Script();
        new RenPyParser(parameterizedShow).parse("show-args.rpy", "label start:\n    show eve happy at face(0.7, y=0.5)\n    return\n");
        parameterizedShow.finish();
        check(parameterizedShow.nodes.stream().anyMatch(n -> n instanceof Node.Show show && show.at.contains("face")),
                "show with parameterized transform call is retained instead of skipped");
        check(parameterizedShow.warnings.stream().anyMatch(w -> w.contains("arguments for transform 'face'")),
                "ignored transform arguments are explicitly diagnosed");

        // DDLC poem code uses a runtime image expression and screen operations.
        Script poemDisplayScript = new Script();
        new RenPyParser(poemDisplayScript).parse("poem-display.rpy", """
label start:
    show expression "gui/poem_dismiss.png" as poem_dismiss
    show screen poem(poem, paper=paper)
    hide screen poem
    return
""");
        poemDisplayScript.finish();
        Node.Show expressionShow = poemDisplayScript.nodes.stream()
                .filter(n -> n instanceof Node.Show).map(n -> (Node.Show) n).findFirst().orElse(null);
        check(expressionShow != null && expressionShow.expression instanceof Expr.Lit literal
                        && "gui/poem_dismiss.png".equals(literal.value()) && "poem_dismiss".equals(expressionShow.asTag),
                "show expression with an alias is parsed as a runtime displayable");
        check(poemDisplayScript.nodes.stream().filter(n -> n instanceof Node.Pass).count() == 2,
                "show screen and hide screen preserve script flow as deferred nodes");
        check(poemDisplayScript.warnings.stream().anyMatch(w -> w.contains("show screen is deferred"))
                        && poemDisplayScript.warnings.stream().anyMatch(w -> w.contains("hide screen is deferred")),
                "unsupported poem screen operations are explicitly diagnosed");
        host = new Rec();
        run("label start:\n    show expression \"gui/poem_dismiss.png\" as poem_dismiss\n    return\n", host, new RenPyVariables(), 0);
        check(host.log.stream().anyMatch(x -> x.startsWith("show [gui/poem_dismiss.png]")),
                "show expression string reaches the host through the displayable adapter " + host.log);

        // with / scene / play команды доходят до хоста
        host = new Rec();
        run("image bg a = \"a.png\"\ntransform tl:\n    xalign 0.2\nlabel start:\n    scene bg a with dissolve\n    show x y at tl, right with fade\n    hide x\n    play music \"m.ogg\" fadein 2\n    stop music fadeout 1\n    pause 0\n    return\n", host, new RenPyVariables(), 0);
        eq(host.log, List.of("image [bg, a]", "transform tl", "scene [bg, a]", "with dissolve", "show [x, y] at [tl, right]", "with fade", "hide x", "play music m.ogg loop", "stop music"), "visual commands order");

        // сохранение/восстановление состояния интерпретатора
        v = new RenPyVariables(); host = new Rec();
        RenPyInterpreter in = make("label start:\n    call sub\n    \"after\"\n    return\nlabel sub:\n    \"inside\"\n    return\n", host, v);
        in.start("start"); in.step();
        RenPyInterpreter.ExecState st = in.state();
        RenPyInterpreter in2 = make("label start:\n    call sub\n    \"after\"\n    return\nlabel sub:\n    \"inside\"\n    return\n", new Rec(), new RenPyVariables());
        in2.restore(st);
        check(in2.step() instanceof Interaction.Say s1 && s1.text().equals("inside"), "restore re-issues interaction");
        check(in2.step() instanceof Interaction.Say s2 && s2.text().equals("after"), "return stack restored");
        check(in2.step() instanceof Interaction.End, "end of script");
    }

    static void testDdLcCompatibilityStubs() {
        RenPyVariables vars = new RenPyVariables();
        Rec host = new Rec();
        Script script = new Script();
        new RenPyParser(script).parse("compat.rpy", """
python early:
    import singleton
    instance = singleton.SingleInstance()
define style_ref = style.default
define localized_ref = _("Continue")
label start:
    call screen poemgame
    "continued after a skipped screen"
    return
""");
        script.finish();
        check(script.warnings.stream().anyMatch(w -> w.contains("call screen 'poemgame' skipped")),
                "call screen is recognized and reported as unsupported, not treated as a label");
        check(script.nodes.stream().noneMatch(n -> n instanceof Node.Call c && "screen".equals(c.label)),
                "call screen does not generate a call to label screen");
        RenPyInterpreter interpreter = new RenPyInterpreter(script, vars, host);
        interpreter.runInit();
        check(vars.vars.get("instance") instanceof NamespaceObj,
                "DDLC singleton.SingleInstance compatibility stub initializes without OS side effects");
        check(vars.defined.get("style_ref") instanceof PyObject,
                "Ren'Py style namespace is available as an inert compatibility object");
        eq(vars.defined.get("localized_ref"), "Continue",
                "Ren'Py _() translation helper preserves source text when no catalog is loaded");
        eq(vars.eval("_('New Game')"), "New Game",
                "Ren'Py _() is available as a callable expression");
        vars.define("eval_fixture_value", 17L);
        eq(vars.eval("eval('eval_fixture_value + 5')"), 22L,
                "Python eval() evaluates a string through the restricted Ren'Py expression parser");
        eq(vars.eval("eval(\"str(eval_fixture_value) + ' points'\")"), "17 points",
                "Python eval() supports nested builtin expressions in evaluated strings");
        throwsRenPy(() -> vars.eval("eval()"), "Python eval() requires an expression", "missing required argument 'expression'");
        throwsRenPy(() -> vars.eval("eval(123)"), "Python eval() rejects non-string expressions", "arg 1 must be a string");
        check(vars.eval("build") instanceof PyObject,
                "Ren'Py build module is available as a namespace");
        eq(vars.eval("build.archive('scripts', 'all')"), null,
                "Ren'Py build.archive is callable as inert runtime metadata");
        eq(vars.eval("build.classify('game/**.rpyc', 'scripts')"), null,
                "Ren'Py build.classify is callable as inert runtime metadata");
        eq(vars.eval("build.documentation('*.txt')"), null,
                "Ren'Py build.documentation is callable as inert runtime metadata");

        // DDLC's definitions.rpy registers a dedicated poem-music channel during init.
        // The channel is retained as metadata; actual playback remains in AudioMixer.
        check(vars.eval("renpy.music") instanceof PyObject,
                "Ren'Py music module is available as a namespace");
        check(vars.eval("renpy.display.draw") instanceof PyObject
                        && vars.eval("renpy.display.core.interface") instanceof PyObject
                        && vars.eval("renpy.display.render") instanceof PyObject,
                "Ren'Py 6.99 display/draw/core/interface/render submodules are available at bootstrap");
        eq(vars.eval("renpy.display.draw.set_mode(1280, 720)"), null,
                "legacy draw.set_mode is accepted by the display compatibility module");
        eq(vars.eval("renpy.music.register_channel('music_poem', mixer='music', tight=True)"), null,
                "Ren'Py music.register_channel accepts DDLC's init-time call");
        eq(vars.eval("renpy.music.channels['music_poem']['mixer']"), "music",
                "Ren'Py music channel preserves its mixer setting");
        eq(vars.eval("renpy.music.channels['music_poem']['tight']"), Boolean.TRUE,
                "Ren'Py music channel preserves its tight setting");
        throwsRenPy(() -> vars.eval("renpy.music.register_channel()"),
                "Ren'Py music.register_channel requires a channel name", "missing required argument 'name'");

        Object maskFile = vars.eval("renpy.displayable('images/bg/veinmask.png')");
        check(maskFile instanceof ImageValue.File,
                "Ren'Py displayable converts image-path strings to file displayables");
        eq(((ImageValue.File) maskFile).path(), "images/bg/veinmask.png",
                "Ren'Py displayable preserves the requested image path");
        vars.define("maskFile", maskFile);
        Object maskColor = vars.eval("renpy.displayable('#ffffff')");
        check(maskColor instanceof ImageValue.Solid,
                "Ren'Py displayable converts color strings to solid displayables");
        check(vars.eval("renpy.displayable(maskFile)") instanceof ImageValue.File,
                "Ren'Py displayable passes through an existing displayable");

        Script platformOptions = new Script();
        new RenPyParser(platformOptions).parse("options.rpy", """
init python:
    del(renpy.loadsave.location.locations[1])
    renpy.game.preferences.mobile = True
label start:
    return
""");
        platformOptions.finish();
        new RenPyInterpreter(platformOptions, vars, host).runInit();
        check(vars.eval("len(renpy.loadsave.location.locations)") .equals(1L),
                "Ren'Py loadsave location list supports the DDLC init-time delete");
        eq(vars.eval("renpy.game.preferences.mobile"), Boolean.TRUE,
                "Ren'Py game preferences provide writable nested namespaces");

        vars.define("null_index_target", null);
        throwsRenPy(() -> vars.eval("null_index_target[0]"),
                "non-subscriptable error identifies the failing expression", "null_index_target[0]");

        // ParameterizedText is a structured Ren'Py displayable constructor. Its
        // style may be positional or keyword-based; remaining keywords are style properties.
        Object parameterizedText = vars.eval("ParameterizedText('console', size=14, color='#ffffff', xalign=0.5)");
        check(parameterizedText instanceof ImageValue.ParameterizedText,
                "ParameterizedText creates a dedicated displayable value");
        ImageValue.ParameterizedText textDisplayable = (ImageValue.ParameterizedText) parameterizedText;
        eq(textDisplayable.style(), "console", "ParameterizedText preserves positional style");
        eq(textDisplayable.properties().get("size"), 14L, "ParameterizedText preserves numeric style properties");
        eq(textDisplayable.properties().get("color"), "#ffffff", "ParameterizedText preserves color property");
        eq(((ImageValue.ParameterizedText) vars.eval("ParameterizedText(style='small', size=12)")).style(),
                "small", "ParameterizedText accepts a named style");
        throwsRenPy(() -> vars.eval("ParameterizedText('one', 'two')"),
                "ParameterizedText rejects extra positional arguments", "at most one");

        Object fixedText = vars.eval("Text('>', style='console_text', anchor=(0, 0), xpos=5, ypos=10)");
        check(fixedText instanceof ImageValue.Text, "Text creates a dedicated fixed-content displayable");
        ImageValue.Text fixedTextValue = (ImageValue.Text) fixedText;
        eq(fixedTextValue.text(), ">", "Text preserves its literal content");
        eq(fixedTextValue.style(), "console_text", "Text preserves its style name");
        eq(fixedTextValue.properties().get("xpos"), 5L, "Text preserves positioning properties");
        eq(fixedTextValue.properties().get("anchor"), List.of(0L, 0L), "Text preserves tuple anchor");
        throwsRenPy(() -> vars.eval("Text()"), "Text requires content", "missing required argument");

        Object tiledChild = vars.eval("LiveTile('images/bg.png')");
        eq(tiledChild, "images/bg.png", "legacy LiveTile alias preserves its child displayable");
        eq(vars.eval("Tile('images/bg.png', style='tile')"), "images/bg.png",
                "modern Tile constructor accepts the documented child/style shape");
        throwsRenPy(() -> vars.eval("LiveTile()"), "LiveTile requires a child", "missing required argument");

        List<Object> declaredDisplayables = new ArrayList<>();
        Rec textCapture = new Rec() {
            @Override public void defineImage(List<String> name, Object value) { declaredDisplayables.add(value); }
        };
        Script consoleDefinition = new Script();
        new RenPyParser(consoleDefinition).parse("console.rpy",
                "image console_text = ParameterizedText(size=14, color=\"#ffffff\")\n"
              + "image console_caret = Text(\">\", style=\"console_text\", anchor=(0, 0), xpos=5, ypos=10)\n"
              + "label start:\n    return\n");
        consoleDefinition.finish();
        new RenPyInterpreter(consoleDefinition, vars, textCapture).runInit();
        check(declaredDisplayables.size() == 2 && declaredDisplayables.get(0) instanceof ImageValue.ParameterizedText
                        && declaredDisplayables.get(1) instanceof ImageValue.Text,
                "console.rpy-style ParameterizedText and Text image definitions load during init");
        Script buildOptions = new Script();
        new RenPyParser(buildOptions).parse("options-build.rpy", """
init python:
    build.archive("scripts", "all")
    build.archive("images", "all")
    build.classify("game/**.png", "images")
    build.documentation("*.txt")
    build.include_old_themes = False
label start:
    return
""");
        buildOptions.finish();
        new RenPyInterpreter(buildOptions, vars, host).runInit();
        eq(vars.eval("build.include_old_themes"), Boolean.FALSE,
                "DDLC-style init python build metadata block executes without aborting");

        TransitionSpec pause = (TransitionSpec) vars.eval("Pause(0.25)");
        eq(pause.kind(), "pause", "Ren'Py Pause creates a timed hold transition");
        eq(pause.total(), 0.25, "Pause duration is preserved");
        TransitionSpec full = (TransitionSpec) vars.eval("MultipleTransition([False, Dissolve(1.0), Solid('#000'), Pause(1.0), Solid('#000'), Dissolve(1.0), True])");
        eq(full.kind(), "fade", "DDLC MultipleTransition with a black hold maps to fade");
        eq(full.time(), 1.0, "MultipleTransition preserves fade-out duration");
        eq(full.hold(), 1.0, "MultipleTransition preserves black hold duration");
        eq(full.timeIn(), 1.0, "MultipleTransition preserves fade-in duration");
        eq(full.argb(), 0xFF000000, "MultipleTransition preserves Solid color");
        TransitionSpec closeEyes = (TransitionSpec) vars.eval("MultipleTransition([False, Dissolve(0.5), Solid('#000'), Pause(0.25), True])");
        eq(closeEyes.time(), 0.5, "DDLC close-eyes transition fade-out duration");
        eq(closeEyes.hold(), 0.25, "DDLC close-eyes transition holds black before switching");
        eq(closeEyes.timeIn(), 0.0, "DDLC close-eyes transition switches from black without a fade-in");
        TransitionSpec openEyes = (TransitionSpec) vars.eval("MultipleTransition([False, Dissolve(0.5), True])");
        eq(openEyes.kind(), "dissolve", "simple MultipleTransition keeps its direct transition");
        eq(openEyes.total(), 0.5, "simple MultipleTransition preserves duration");
        TransitionSpec trueBlack = (TransitionSpec) vars.eval("MultipleTransition([Solid('#000'), Pause(0.25), Solid('#000')])");
        eq(trueBlack.kind(), "fade", "DDLC trueblack sequence becomes a timed black overlay");
        eq(trueBlack.hold(), 0.25, "DDLC trueblack keeps the pause duration");
        TransitionSpec wipe = (TransitionSpec) vars.eval("ImageDissolve('images/menu/wipeleft.png', 0.5, ramplen=64)");
        eq(wipe.kind(), "dissolve", "ImageDissolve accepts DDLC mask and ramplen arguments");
        eq(wipe.total(), 0.5, "ImageDissolve preserves its duration");
        TransitionSpec wipeScene = (TransitionSpec) vars.eval("MultipleTransition([False, ImageDissolve('images/menu/wipeleft.png', 0.5, ramplen=64), Solid('#000'), Pause(0.25), Solid('#000'), ImageDissolve('images/menu/wipeleft.png', 0.5, ramplen=64), True])");
        eq(wipeScene.kind(), "fade", "DDLC wipeleft_scene sequence initializes as a fade fallback");
        eq(wipeScene.time(), 0.5, "DDLC wipeleft_scene preserves fade-out timing");
        eq(wipeScene.hold(), 0.25, "DDLC wipeleft_scene preserves black pause");
        eq(wipeScene.timeIn(), 0.5, "DDLC wipeleft_scene preserves fade-in timing");

        Script transitionDefines = new Script();
        new RenPyParser(transitionDefines).parse("ddlc-transitions.rpy", """
            define dissolve = Dissolve(0.25)
            define dissolve_cg = Dissolve(0.75)
            define dissolve_scene = Dissolve(1.0)
            define dissolve_scene_full = MultipleTransition([False, Dissolve(1.0), Solid("#000"), Pause(1.0), Solid("#000"), Dissolve(1.0), True])
            define dissolve_scene_half = MultipleTransition([Solid("#000"), Pause(1.0), Solid("#000"), Dissolve(1.0), True])
            define close_eyes = MultipleTransition([False, Dissolve(0.5), Solid("#000"), Pause(0.25), True])
            define open_eyes = MultipleTransition([False, Dissolve(0.5), True])
            define trueblack = MultipleTransition([Solid("#000"), Pause(0.25), Solid("#000")])
            define wipeleft = ImageDissolve("images/menu/wipeleft.png", 0.5, ramplen=64)
            define wipeleft_scene = MultipleTransition([False, ImageDissolve("images/menu/wipeleft.png", 0.5, ramplen=64), Solid("#000"), Pause(0.25), Solid("#000"), ImageDissolve("images/menu/wipeleft.png", 0.5, ramplen=64), True])
            define tpause = Pause(0.25)
            label start:
                return
            """);
        transitionDefines.finish();
        new RenPyInterpreter(transitionDefines, vars, host).runInit();
        check(vars.defined.get("dissolve_scene_full") instanceof TransitionSpec,
                "DDLC dissolve_scene_full define initializes through MultipleTransition");
        check(vars.defined.get("dissolve_scene_half") instanceof TransitionSpec,
                "DDLC dissolve_scene_half define initializes through MultipleTransition");
        check(vars.defined.get("close_eyes") instanceof TransitionSpec && vars.defined.get("open_eyes") instanceof TransitionSpec,
                "DDLC eye transitions initialize through MultipleTransition");
        check(vars.defined.get("trueblack") instanceof TransitionSpec && vars.defined.get("wipeleft") instanceof TransitionSpec
                        && vars.defined.get("wipeleft_scene") instanceof TransitionSpec,
                "DDLC trueblack and wipe transitions initialize through supported constructors");
        check(vars.defined.get("tpause") instanceof TransitionSpec tp && tp.kind().equals("pause"),
                "DDLC tpause define initializes through Pause");

        interpreter.start("start");
        Interaction interaction = interpreter.step();
        check(interaction instanceof Interaction.Say say && say.text().equals("continued after a skipped screen"),
                "script continues after unsupported call screen");
    }

    static List<Long> rangeValues(int count) {
        List<Long> values = new ArrayList<>();
        for (long i = 0; i < count; i++) values.add(i);
        return values;
    }

    static void testDateTime() {
        RenPyVariables variables = new RenPyVariables();
        variables.exec(PyParser.parseBlock(LineReader.read("""
import datetime
from datetime import datetime
now_value = datetime.now()
today_value = datetime.date.today()
stamp_value = now_value.strftime("%Y-%m-%d %H:%M:%S")
""", "python-datetime.py"), "python-datetime.py"));
        java.time.LocalDate today = java.time.LocalDate.now();
        eq(variables.eval("datetime.datetime.now().year"), (long) today.getYear(),
                "datetime.datetime.now exposes the current year");
        eq(variables.eval("datetime.date.today().year"), (long) today.getYear(),
                "datetime.date.today exposes the current year");
        eq(variables.eval("date.today().month"), (long) today.getMonthValue(),
                "from datetime import date compatibility alias exposes date attributes");
        eq(variables.eval("now_value.month"), (long) today.getMonthValue(),
                "from datetime import datetime compatibility alias exposes the current month");
        eq(variables.eval("today_value.day"), (long) today.getDayOfMonth(),
                "date.today exposes the current day");
        check(variables.eval("now_value.hour") instanceof Long
                        && variables.eval("now_value.minute") instanceof Long
                        && variables.eval("now_value.second") instanceof Long,
                "datetime exposes hour, minute and second fields");
        String expectedDate = today.toString();
        eq(variables.eval("datetime.datetime.now().strftime('%Y-%m-%d')"), expectedDate,
                "datetime.strftime supports date formatting directives");
        eq(variables.eval("datetime.date.today().strftime('%Y-%m-%d')"), expectedDate,
                "date.strftime supports date formatting directives");
        check(variables.eval("datetime.datetime.now().strftime('%H:%M:%S')") instanceof String,
                "datetime.strftime supports time formatting directives");

        RenPyVariables arithmetic = new RenPyVariables();
        arithmetic.exec(PyParser.parseBlock(LineReader.read("""
import datetime
first_dt = datetime.datetime.now()
second_dt = datetime.datetime.now()
dt_delta = second_dt - first_dt
negative_delta = first_dt - second_dt
date_delta = datetime.date.today() - datetime.date.today()
""", "python-datetime-subtraction.py"), "python-datetime-subtraction.py"));
        check(arithmetic.eval("dt_delta.total_seconds()") instanceof Double,
                "datetime subtraction returns a timedelta with total_seconds()");
        check(Py.dbl(arithmetic.eval("dt_delta.total_seconds()")) >= 0.0,
                "subtracting later datetime from earlier datetime gives a non-negative duration");
        check(arithmetic.eval("dt_delta.days") instanceof Long
                        && arithmetic.eval("dt_delta.seconds") instanceof Long
                        && arithmetic.eval("dt_delta.microseconds") instanceof Long,
                "timedelta exposes normalized days, seconds and microseconds fields");
        check(Py.dbl(arithmetic.eval("negative_delta.total_seconds()")) <= 0.0,
                "negative datetime subtraction is supported");
        eq(arithmetic.eval("date_delta.days"), 0L,
                "date subtraction returns a zero-day timedelta for the same date");
        eq(arithmetic.eval("date_delta.total_seconds()"), 0.0,
                "date subtraction exposes total_seconds()");
    }

    static void testPython() {
        String multilinePython = "poem_literal = \"\"\"\\\n"
                + "first line\nsecond # remains inside the string\nthird ) ( remain data\nfourth\"\"\"\n";
        List<LineReader.Line> multilineLines = LineReader.read(multilinePython, "python-triple-quoted.py");
        RenPyVariables multilineVars = new RenPyVariables();
        multilineVars.exec(PyParser.parseBlock(multilineLines, "python-triple-quoted.py"));
        eq(multilineVars.eval("poem_literal"),
                "first line\nsecond # remains inside the string\nthird ) ( remain data\nfourth",
                "Python triple-quoted strings preserve poem lines, comments, and bracket characters");

        RenPyVariables withVars = new RenPyVariables();
        withVars.define("test_word_lines", List.of("", "# comment", "happy,3,2,1", "calm,1,2,3"));
        withVars.exec(PyParser.parseBlock(LineReader.read("""
words = []
with test_word_lines as wordfile:
    for line in wordfile:
        if line == '' or line[0] == '#': continue
        parts = line.split(',')
        words.append(parts[0])
""", "python-with.py"), "python-with.py"));
        eq(withVars.eval("words"), List.of("happy", "calm"),
                "Python with-as context binding and continue support poem-word list loading");

        RenPyVariables sliceVars = new RenPyVariables();
        sliceVars.define("slice_text", "abcdef");
        sliceVars.define("slice_list", new ArrayList<>(List.of(0L, 1L, 2L, 3L, 4L, 5L)));
        eq(sliceVars.eval("slice_text[:3]"), "abc", "Python slice with an omitted start");
        eq(sliceVars.eval("slice_text[2:]"), "cdef", "Python slice with an omitted stop");
        eq(sliceVars.eval("slice_text[1:5:2]"), "bd", "Python slice with a step");
        sliceVars.exec(PyParser.parseBlock(LineReader.read("""
current_text = slice_text[:3]
consolehistory = [0, 1, 2, 3, 4, 5]
del consolehistory[5:]
del slice_list[2:]
""", "python-slice-delete.py"), "python-slice-delete.py"));
        eq(sliceVars.eval("current_text"), "abc", "DDLC console-style string slice");
        eq(sliceVars.eval("consolehistory"), List.of(0L, 1L, 2L, 3L, 4L), "DDLC console-history tail deletion");
        eq(sliceVars.eval("slice_list"), List.of(0L, 1L), "Python del with a tail slice");
        // _history_list is a real Ren'Py store global, so initialize the store slot
        // directly rather than registering a define constant with the same name.
        sliceVars.vars.put("_history_list", new ArrayList<>(rangeValues(40)));
        sliceVars.exec(PyParser.parseBlock(LineReader.read("del _history_list[-37:]", "python-negative-slice.py"), "python-negative-slice.py"));
        eq(sliceVars.eval("_history_list"), List.of(0L, 1L, 2L), "DDLC negative-start history slice deletion");

        RenPyVariables listMethodVars = new RenPyVariables();
        listMethodVars.vars.put("list_methods", new ArrayList<>(List.of(2L, 3L, 2L)));
        listMethodVars.eval("list_methods.insert(0, 1)");
        listMethodVars.eval("list_methods.insert(-1, 4)");
        listMethodVars.eval("list_methods.insert(99, 5)");
        eq(listMethodVars.eval("list_methods"), List.of(1L, 2L, 3L, 4L, 2L, 5L),
                "list.insert supports front, negative, and oversized positive indices");
        eq(listMethodVars.eval("list_methods.count(2)"), 2L, "list.count counts equal items");
        eq(listMethodVars.eval("list_methods.index(4, start=1)"), 3L,
                "list.index supports start keyword and negative-index normalization");
        eq(listMethodVars.eval("list_methods.pop(-2)"), 2L, "list.pop supports negative indices");
        listMethodVars.eval("list_methods.remove(3)");
        eq(listMethodVars.eval("list_methods"), List.of(1L, 2L, 4L, 5L), "list.remove deletes first matching value");
        listMethodVars.eval("list_methods.reverse()");
        eq(listMethodVars.eval("list_methods"), List.of(5L, 4L, 2L, 1L), "list.reverse mutates in place");
        listMethodVars.eval("list_methods.sort(reverse=True)");
        eq(listMethodVars.eval("list_methods"), List.of(5L, 4L, 2L, 1L), "list.sort(reverse=True) mutates in place");
        listMethodVars.eval("list_methods.clear()");
        eq(listMethodVars.eval("list_methods"), List.of(), "list.clear empties the original list");

        RenPyVariables comprehensionVars = new RenPyVariables();
        eq(comprehensionVars.eval("[x * 2 for x in range(4) if x > 1]"), List.of(4L, 6L),
                "Python list comprehension with a filter");
        eq(comprehensionVars.eval("sum(x for x in range(5) if x > 1)"), 9L,
                "Python generator expression passed directly to a function");
        eq(comprehensionVars.eval("all(x > 0 for x in range(1, 4))"), Boolean.TRUE,
                "Python all() accepts an eager generator-expression compatibility value");
        comprehensionVars.persistent.setAttr("clear", new ArrayList<>(List.of(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE)));
        eq(comprehensionVars.eval("all(clear for clear in persistent.clear)"), Boolean.TRUE,
                "DDLC script-ch40 persistent.clear generator expression");

        RenPyVariables keymapVars = new RenPyVariables();
        keymapVars.eval("config.keymap['game_menu'].remove('mouseup_3')");
        keymapVars.eval("config.keymap['hide_windows'].append('mouseup_3')");
        keymapVars.eval("config.keymap['dismiss'].remove('mouseup_1')");
        eq(keymapVars.eval("config.keymap['dismiss']"), List.of("K_RETURN", "K_SPACE", "K_KP_ENTER"),
                "Ren'Py config.keymap dismiss list is initialized and mutable");
        eq(keymapVars.eval("config.keymap['game_menu']"), List.of("K_ESCAPE", "K_MENU"),
                "Ren'Py config.keymap game_menu list is initialized and mutable");
        eq(keymapVars.eval("config.keymap['hide_windows']"), List.of("mouseup_2", "mouseup_3"),
                "Ren'Py config.keymap hide_windows list is initialized and mutable");

        RenPyVariables v = new RenPyVariables();
        List<LineReader.Line> functionLines = LineReader.read("""
def combine(a, b=2):
    local_value = a + b
    return local_value
def nested(x):
    def plus_one(y):
        return y + 1
    return plus_one(x)
def empty_return():
    return
while_counter = 0
while while_counter < 3:
    while_counter += 1
""", "python-functions.py");
        v.exec(PyParser.parseBlock(functionLines, "python-functions.py"));
        eq(v.eval("combine(3)"), 5L, "Python function positional/default args");
        eq(v.eval("combine(a=4, b=6)"), 10L, "Python function keyword args");
        eq(v.eval("nested(8)"), 9L, "nested Python function and return");
        eq(v.eval("empty_return()"), null, "Python return without value");
        eq(v.eval("while_counter"), 3L, "Python while loop");
        check(!v.vars.containsKey("local_value"), "Python function locals do not leak into script store");

        RenPyVariables classVars = new RenPyVariables();
        classVars.exec(PyParser.parseBlock(LineReader.read("""
class Base(object):
    def __init__(self, value=1, **properties):
        super(Base, self).__init__(**properties)
        self.value = value
class Child(Base):
    def __init__(self, value=2, *args, **properties):
        super(Child, self).__init__(value, **properties)
        self.extra = args
        self.options = properties
    def pair(self):
        return self.value, self.extra, self.options
class AnimatedMask(renpy.Displayable):
    def __init__(self, child, mask, maskb, oc, op, moving=True, speed=1.0, frequency=1.0, amount=0.5, **properties):
        super(AnimatedMask, self).__init__(**properties)
        self.child = child
        self.mask = mask
        self.maskb = maskb
        self.oc = oc
        self.op = op
        self.null = None
        self.size = None
        self.moving = moving
        self.speed = speed
        self.amount = amount
        self.frequency = frequency
    def render(self, width, height, st, at):
        if self.moving: self.result = self.oc
        else: self.result = self.op
        return self.result
    def render_pipeline(self, width, height, st, at):
        cr = renpy.render(self.child, width, height, st, at)
        mr = renpy.render(self.mask, width, height, st, at)
        mb = renpy.Render(width, height)
        if self.moving:
            mb.place(self.mask, ((-st * 50) % (width * 2)) - (width * 2), 0)
            mb.place(self.maskb, -width / 2, 0)
        else:
            mb.place(self.mask, 0, 0)
            mb.place(self.maskb, 0, 0)
        cw, ch = cr.get_size()
        mw, mh = mr.get_size()
        w = min(cw, mw)
        h = min(ch, mh)
        size = (w, h)
        if self.size != size:
            self.null = Null(w, h)
        nr = renpy.render(self.null, width, height, st, at)
        rv = renpy.Render(w, h, opaque=False)
        rv.operation = renpy.display.render.IMAGEDISSOLVE
        rv.operation_alpha = 1.0
        rv.operation_complete = self.oc + math.pow(math.sin(st * self.speed / 8), 64 * self.frequency) * self.amount
        rv.operation_parameter = self.op
        rv.blit(mb, (0, 0), focus=False, main=False)
        rv.blit(nr, (0, 0), focus=False, main=False)
        rv.blit(cr, (0, 0))
        renpy.redraw(self, 0)
        return rv
obj = Child(5, 6, 7, label='ok', count=2)
animatedMaskObj = AnimatedMask('child', 'mask', 'maskb', 0.15, 16, moving=False, subpixel=True)
animatedMaskResult = animatedMaskObj.render(100, 100, 1, 1)
classResult = obj.pair()
a, b = (9, 10)
total = 0
for left, right in [(1, 2), (3, 4)]:
    total += left + right
inline_for_total = 0
for inline_index in range(4): inline_for_total += inline_index
flag = 1
def set_flag():
    global flag
    flag = 11
set_flag()
def collect(first, *rest, **options):
    return rest, options
spreadResult = collect(1, *[2, 3], **{'enabled': True})
def inline_result(value):
    if value: return value
    else: return 42
inlineTrue = inline_result(3)
inlineFalse = inline_result(0)
try: missing_init_helper()
except: recovered = True
""", "python-classes.py"), "python-classes.py"));
        eq(classVars.eval("obj.value"), 5L, "Python class instance attribute lookup");
        eq(classVars.eval("animatedMaskObj.child"), "child", "DDLC AnimatedMask class inherits Ren'Py Displayable and accepts **properties");
        eq(classVars.vars.get("animatedMaskResult"), 16L, "DDLC AnimatedMask method executes with bound self and inline if/else suites");
        eq(classVars.vars.get("classResult"), List.of(5L, List.of(6L, 7L), Map.of("label", "ok", "count", 2L)),
                "Python classes support inheritance, methods, super(), variadic args and kwargs");
        eq(classVars.vars.get("a"), 9L, "Python tuple assignment first target");
        eq(classVars.vars.get("b"), 10L, "Python tuple assignment second target");
        eq(classVars.vars.get("total"), 10L, "Python for-loop tuple unpacking");
        eq(classVars.vars.get("inline_for_total"), 6L, "Python single-line for suite");
        eq(classVars.vars.get("flag"), 11L, "Python global declaration assigns to script globals");
        eq(classVars.vars.get("spreadResult"), List.of(List.of(2L, 3L), Map.of("enabled", true)),
                "Python calls expand *iterables and **keyword mappings");
        eq(classVars.vars.get("inlineTrue"), 3L, "Python single-line if/return suite");
        eq(classVars.vars.get("inlineFalse"), 42L, "Python single-line else/return suite");
        eq(classVars.vars.get("recovered"), true, "Python try/except compatibility suite");

        eq(v.eval("7 // 2"), 3L, "floor div"); eq(v.eval("-7 // 2"), -4L, "floor div negative"); eq(v.eval("-7 % 3"), 2L, "mod sign");
        eq(v.eval("7 / 2"), 3.5, "true div"); eq(v.eval("2 ** 10"), 1024L, "pow");
        eq(v.eval("'a' + 'b' * 2"), "abb", "str ops"); eq(v.eval("1 < 2 < 3"), true, "chained cmp");
        eq(v.eval("'x' in 'xyz' and not 3 in [1, 2]"), true, "in / not in / and");
        eq(v.eval("None is None"), true, "is None"); eq(v.eval("[1, 2, 3][-1]"), 3L, "negative index");
        eq(v.eval("'%s-%d' % ('a', 5)"), "a-5", "percent format"); eq(v.eval("max(3, 9, 4)"), 9L, "max");
        eq(Py.str(v.eval("[1, 'a', None, True, 2.5]")), "[1, 'a', None, True, 2.5]", "repr list");
        throwsRenPy(() -> v.eval("1 / 0"), "div zero", "ZeroDivision");
        eq(Interpolation.apply("[a!q]", varsWith("a", "[x]{y}"), "f", 1), "[[x]{{y}", "interpolation !q flag");
    }
    static RenPyVariables varsWith(String k, Object val) { RenPyVariables v = new RenPyVariables(); v.vars.put(k, val); return v; }

    // ---------------------------------------------------------------- ресурсы
    static Path tempCopy(String res, Path dir) throws Exception {
        try (InputStream in = EngineSelfTest.class.getResourceAsStream("/" + res)) { Path p = dir.resolve(res); Files.write(p, in.readAllBytes()); return p; }
    }
    static void testResources() throws Exception {
        Path tmp = Files.createTempDirectory("doki-res");
        for (String f : List.of("test-bytes.rpa", "test-str.rpa", "test-noprefix.rpa")) {
            try (RpaProvider p = new RpaProvider(tempCopy(f, tmp))) {
                eq(p.list().size(), 3, f + ": index size");
                byte[] sprite = p.read("Images/Test Sprite.PNG").orElseThrow();
                check(sprite.length == 11 && (sprite[0] & 0xFF) == 0x89 && new String(sprite, 1, 10, StandardCharsets.ISO_8859_1).equals("PNG-fake-1"), f + ": binary data + case-insensitive lookup");
                eq(new String(p.read("scripts/Hello.txt").orElseThrow(), StandardCharsets.UTF_8), "привет", f + ": utf-8 content");
                check(p.read("missing.png").isEmpty(), f + ": missing");
            }
        }
        // DirectoryProvider + Composite + автоимена по правилам images/
        Path game = Files.createDirectories(tmp.resolve("Install/game/images"));
        Files.write(game.resolve("Eve Happy.png"), PngWriter.encode(2, 2, new int[4]));
        Files.write(game.resolve("notes.txt"), new byte[]{1});
        Optional<Path> found = DDLCResourceLoader.findGameDir(tmp.resolve("Install"));
        check(found.isPresent(), "findGameDir");
        DDLCResourceLoader.Result r = DDLCResourceLoader.open(tmp.resolve("Install"), null, SampleAssets.provider());
        check(r.ddlcFound(), "loader found local copy");
        eq(DDLCResourceLoader.autoImages(r.provider()).get(List.of("eve", "happy")), "images/eve happy.png", "autoImages words (lower-cased)");
        MemoryProvider indexProbe = new MemoryProvider("index-probe")
                .put("images/bg/club.png", new byte[]{1})
                .put("images/cg/credits/10.png", new byte[]{1})
                .put("images/yuri/oneeye2.png", new byte[]{1})
                .put("hxppy thxughts.png", new byte[]{1})
                .put("gui/frame.png", new byte[]{1})
                .put("gui/poemgame/s_sticker_1.png", new byte[]{1});
        Map<List<String>, String> generatedNames = DDLCResourceLoader.autoImages(indexProbe);
        check("images/bg/club.png".equals(generatedNames.get(List.of("bg", "club")))
                        && "images/cg/credits/10.png".equals(generatedNames.get(List.of("cg", "credits", "10")))
                        && "images/yuri/oneeye2.png".equals(generatedNames.get(List.of("yuri", "oneeye2")))
                        && "gui/frame.png".equals(generatedNames.get(List.of("gui", "frame")))
                        && "hxppy thxughts.png".equals(generatedNames.get(List.of("hxppy", "thxughts")))
                        && "gui/poemgame/s_sticker_1.png".equals(generatedNames.get(List.of("gui", "poemgame", "s_sticker_1"))),
                "autoImages indexes all folder-aware image/gui names with extensions removed");
        check(r.provider().exists("images/bg classroom.png"), "fallback sample provider");
        DDLCResourceLoader.Result none = DDLCResourceLoader.open(tmp.resolve("nope"), null, SampleAssets.provider());
        check(!none.ddlcFound() && none.provider().exists("audio/theme.wav"), "loader without game files falls back to samples");
        check(Arrays.equals(ImageCodec.pngSize(PngWriter.encode(7, 5, new int[35])), new int[]{7, 5}), "pngSize from IHDR");
        int[] sz = ImageCodec.pngSize(SampleAssets.provider().read("images/hana happy.png").orElseThrow());
        eq(sz[0] + "x" + sz[1], "360x640", "sample sprite size");
        WavDecoder.Pcm pcm = WavDecoder.decode(SampleAssets.provider().read("audio/chime.wav").orElseThrow());
        check(pcm.channels() == 1 && pcm.sampleRate() == 22050 && pcm.samples().length > 1000, "wav roundtrip");
        // pickle без исполнения кода: чужой GLOBAL отклоняется
        byte[] evil = "cos\nsystem\n.".getBytes(StandardCharsets.ISO_8859_1);
        try { Class<?> c = Class.forName("dev.dokicraft.resources.Unpickler"); var ctor = c.getDeclaredConstructor(byte[].class); ctor.setAccessible(true); var m = c.getDeclaredMethod("load"); m.setAccessible(true); m.invoke(ctor.newInstance((Object) evil)); check(false, "unpickler rejects foreign globals"); }
        catch (java.lang.reflect.InvocationTargetException e) { check(e.getCause() instanceof IllegalStateException, "unpickler rejects foreign globals"); }
    }

    // ---------------------------------------------------------------- сцена, переходы, аудио
    static void testScene() {
        SceneState sc = new SceneState();
        Sprite bg = new Sprite("bg", List.of("bg", "a"), ImageSource.file("a.png"), true, new Transform());
        sc.scene(bg); sc.commit();
        Sprite ch = new Sprite("eve", List.of("eve", "happy"), ImageSource.file("e.png"), false, new Transform());
        sc.show(ch);
        double d = sc.transition(TransitionSpec.dissolve(1.0));
        eq(d, 1.0, "dissolve duration"); check(ch.alpha(sc.clock) == 0f, "new sprite starts transparent");
        sc.tick(0.5); check(Math.abs(ch.alpha(sc.clock) - 0.5f) < 0.01, "new sprite half way");
        sc.tick(0.6); check(ch.alpha(sc.clock) == 1f && !sc.transitioning(), "dissolve completes");
        sc.hide("eve");
        sc.transition(TransitionSpec.dissolve(1.0));
        check(sc.ghosts().size() == 1, "removed sprite becomes ghost");
        sc.hide("eve");
        check(sc.ghosts().isEmpty() && sc.find("eve") == null,
                "a repeated Ren'Py hide removes stale transition ghosts as well as the live displayable");
        sc.tick(1.1); check(sc.ghosts().isEmpty(), "ghost removed after transition");
        // fade: оверлей
        sc.show(new Sprite("eve", List.of("eve"), ImageSource.file("e.png"), false, new Transform()));
        sc.transition(TransitionSpec.fade(0.5, 0.2, 0.5, 0xFF000000));
        check(sc.overlay() != null, "fade overlay"); sc.tick(0.5); check(sc.overlay().alpha(sc.clock) >= 0.99f, "overlay opaque at midpoint");
        sc.tick(1.0); check(sc.overlay() == null, "overlay ends");
        // без with изменения не анимируются
        sc.hide("eve"); sc.commit(); sc.show(new Sprite("eve", List.of("eve"), ImageSource.file("e.png"), false, new Transform()));
        eq(sc.transition(null), 0.0, "cut is instant");
        eq(sc.transition(TransitionSpec.pause(0.25)), 0.25,
                "Pause transition waits even when the scene has no pending changes");
        eq(sc.transition(TransitionSpec.fade(0, 0.2, 0, 0xFF000000)), 0.2,
                "black-hold fade remains active without pending sprite changes");
        check(sc.overlay() != null, "black-hold fade creates an overlay without scene changes");
        Sprite explicitTop = new Sprite("monika", List.of("monika"), ImageSource.file("m.png"), false, new Transform());
        explicitTop.zorder = 4; sc.show(explicitTop); sc.commit();
        Sprite defaultPose = new Sprite("monika", List.of("monika", "idle"), ImageSource.file("m_idle.png"), false, new Transform());
        defaultPose.zorder = 1; sc.show(defaultPose);
        eq(sc.find("monika").zorder, 1, "replacement Show resets a previous explicit high zorder to the new script/default order");
        // позиционирование
        Transform.Placement p = new Transform().with("xalign", 0.5).with("yalign", 1.0).place(400, 600, 1280, 720, true);
        check(Math.abs(p.x() - 440) < 0.01 && Math.abs(p.y() - 120) < 0.01, "xalign/yalign placement");
        Transform.Placement p2 = new Transform().with("xpos", 100L).with("ypos", 0.5).place(10, 10, 1280, 720, false);
        check(p2.x() == 100 && p2.y() == 360, "int=pixels, float=fraction");
    }

    static void testAudio() {
        NullAudioBackend be = new NullAudioBackend(); VnSettings s = new VnSettings();
        AudioMixer m = new AudioMixer(be, s, SampleAssets.provider(), x -> {});
        m.play("music", "audio/theme.wav", 2.0, true, false);
        check(be.gains.get("music") == 0f, "fade-in starts silent"); m.tick(1.0); check(Math.abs(be.gains.get("music") - 0.35f) < 0.01, "fade-in half (volume 0.7)");
        m.play("music", "audio/chime.wav", 0, false, true);
        eq(m.currentFile("music"), "audio/theme.wav", "queue does not interrupt");
        be.finish("music"); m.tick(0.01); eq(m.currentFile("music"), "audio/chime.wav", "queued track starts after finish");
        m.stop("music", 1.0); m.tick(1.1); check(!be.isPlaying("music"), "fade-out stops");

        m.play("music", "audio/theme.wav", 0, true, false);
        m.tick(0.4);
        double beforePause = m.getPos("music");
        m.pause("music", 0);
        check(be.isPaused("music") && !be.isPlaying("music"), "immediate pause retains a paused backend source");
        check(Math.abs(m.getPos("music") - beforePause) < 0.001,
                "getPos remains available while a channel is paused");
        m.tick(0.8);
        check(Math.abs(m.getPos("music") - beforePause) < 0.001,
                "paused channel position does not advance during mixer ticks");
        m.unpause("music", 0.4);
        check(be.isPlaying("music") && !be.isPaused("music"), "unpause resumes the retained backend source");
        m.setPitch("music", 0.72);
        check(Math.abs(m.getPitch("music") - 0.72) < 0.001
                        && Math.abs(be.pitches.get("music") - 0.72f) < 0.001,
                "AudioMixer applies the slowed playback rate required by the Act 2 ghost-menu ambient");
        m.tick(0.2);
        check(be.gains.get("music") > 0f, "unpaused channel fades back in");

        m.pause("music", 0.25);
        m.tick(0.1);
        check(be.isPlaying("music"), "fadeout pause keeps channel playing during fade");
        m.tick(0.2);
        check(be.isPaused("music"), "fadeout pause pauses the backend after the fade completes");
        m.unpause("music", 0);
        check(be.isPlaying("music"), "unpause without fade resumes immediately after a fadeout pause");
        m.stop("music", 0);
        check(!be.isPlaying("music") && !be.isPaused("music"), "stop releases both playing and paused states");
    }

    // ---------------------------------------------------------------- сквозной тест движка
    static final class FakeBackend implements RenderBackend {
        final ResourceProvider res; int images, texts, fills;
        FakeBackend(ResourceProvider r) { res = r; }
        public int width() { return 1280; } public int height() { return 720; }
        public void fill(int a, int b, int c, int d, int col) { fills++; }
        public boolean image(String k, float x, float y, float w, float h, float al) { images++; return true; }
        public int[] imageSize(String k) { return res.read(k).map(ImageCodec::pngSize).orElse(null); }
        public void text(String s, float x, float y, float sz, int c, boolean b, boolean i, boolean sh) { texts++; }
        public float textWidth(String s, float sz, boolean b, boolean i) { return s.length() * sz * 0.5f; }
    }

    static String sig(VnSession s) {
        Interaction i = s.currentInteraction();
        return i == null ? "null" : i instanceof Interaction.Say x ? "say:" + x.text() : i instanceof Interaction.Menu m ? "menu:" + m.choices() : i.getClass().getSimpleName();
    }
    /** Двигает игру вперёд до смены взаимодействия (для меню кликает по верхнему варианту). */
    static boolean step(VnSession s, FakeBackend b) {
        String before = sig(s); Interaction was = s.currentInteraction();
        for (int tries = 0; tries < 6 && s.currentInteraction() == was && s.mode() == VnSession.Mode.GAME; tries++) {
            s.render(b, 0.05);
            if (was instanceof Interaction.Menu) { for (int y = 120; y < 620 && s.currentInteraction() == was; y += 8) s.mousePressed(640, y, 0); }
            else s.key(VnKey.ADVANCE);
        }
        s.render(b, 0.05);
        return s.currentInteraction() != was || s.mode() != VnSession.Mode.GAME;
    }

    static void testRenPyTracebackArtifact() throws Exception {
        Path install = Files.createTempDirectory("doki-traceback-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Path originalCharacters = Files.createDirectories(install.resolve("characters"));
        Files.write(originalCharacters.resolve("sayori.chr"), new byte[]{1, 2, 3});
        Files.writeString(game.getParent().resolve("script.rpy"), "label start:\n    return\n", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-traceback-data");
        VnSession session = new VnSession(new DokiConfig(game.getParent().toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, x -> {});
        Files.createDirectories(data.resolve("characters"));
        Files.write(data.resolve("characters/sayori.chr"), new byte[]{1, 2, 3});
        Files.delete(data.resolve("characters/sayori.chr"));
        throwsRenPy(() -> session.variables().eval("renpy.error('The first act has ended: Missing character file: sayori.chr')"),
                "renpy.error raises a RenPyException after creating the crash artifact", "The first act has ended");
        Path traceback = data.resolve("traceback.txt");
        check(Files.isRegularFile(traceback), "Act 1 renpy.error writes traceback.txt to the DokiCraft sandbox root");
        String contents = Files.readString(traceback, StandardCharsets.UTF_8);
        check(contents.contains("uncaught exception") && contents.contains("The first act has ended")
                        && contents.contains("Missing character file: sayori.chr"),
                "traceback.txt records the Ren'Py error and the removed Sayori character file");
        session.close();
    }

    static void testRenPyMusicAndSoundApi() throws Exception {
        Path install = Files.createTempDirectory("doki-audio-api-install");
        Path game = Files.createDirectories(install.resolve("game"));
        Files.createDirectories(game.resolve("images")); // DDLCResourceLoader's game-directory signature
        Path bgm = Files.createDirectories(game.resolve("bgm"));
        Path sfx = Files.createDirectories(game.resolve("sfx"));
        Files.write(bgm.resolve("one.ogg"), new byte[]{0x4f, 0x67, 0x67, 0x53, 1, 2, 3});
        Files.write(bgm.resolve("two.ogg"), new byte[]{0x4f, 0x67, 0x67, 0x53, 4, 5, 6});
        Files.write(bgm.resolve("three.ogg"), new byte[]{0x4f, 0x67, 0x67, 0x53, 7, 8, 9});
        Files.write(bgm.resolve("four.ogg"), new byte[]{0x4f, 0x67, 0x67, 0x53, 16, 17, 18});
        Files.write(bgm.resolve("poem.ogg"), new byte[]{0x4f, 0x67, 0x67, 0x53, 10, 11, 12});
        Files.write(sfx.resolve("click.ogg"), new byte[]{0x4f, 0x67, 0x67, 0x53, 13, 14, 15});
        Files.writeString(game.resolve("script.rpy"), "label start:\n    return\n", StandardCharsets.UTF_8);

        Path data = Files.createTempDirectory("doki-audio-api-data");
        NullAudioBackend backend = new NullAudioBackend();
        double[] movedCursor = {-1, -1};
        VnSession.Host mouseHost = new VnSession.Host() {
            @Override public void quit() { }
            @Override public void setMousePosition(double guiX, double guiY) {
                movedCursor[0] = guiX; movedCursor[1] = guiY;
            }
        };
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, backend, mouseHost, x -> {});
        RenPyVariables vars = session.variables();
        vars.define("audio.t5", "<loop 4.5>bgm/one.ogg");
        eq(vars.eval("renpy.display.set_mouse_pos(320, 180)"), null,
                "renpy.display.set_mouse_pos accepts virtual-canvas coordinates");
        eq(vars.eval("renpy.display.get_mouse_pos()"), List.of(320.0, 180.0),
                "renpy.display.get_mouse_pos returns the saved virtual pointer position");
        check(near(movedCursor[0], 320, 0.001) && near(movedCursor[1], 180, 0.001),
                "Ren'Py pointer coordinates are converted to Minecraft GUI-space on a 1280x720 canvas");
        session.mouseMoved(410, 225);
        eq(vars.eval("renpy.display.get_mouse_pos()"), List.of(410.0, 225.0),
                "get_mouse_pos tracks real pointer movement in the active virtual stage");

        eq(vars.eval("renpy.music.get_pos()"), null,
                "renpy.music.get_pos returns None before a channel starts playing");
        eq(vars.eval("renpy.music.play('<from 12.5>bgm/one.ogg', channel='music')"), null,
                "music playback accepts the Ren'Py <from seconds> prefix");
        eq(vars.eval("renpy.music.get_playing()"), "bgm/one.ogg",
                "the <from seconds> prefix is removed before resource lookup");
        check(Math.abs(((Number) vars.eval("renpy.music.get_pos()" )).doubleValue() - 12.5) < 0.001,
                "get_pos reports a track's requested starting offset");
        session.tickAudio(0.75);
        check(Math.abs(((Number) vars.eval("renpy.music.get_pos(channel='music')")).doubleValue() - 13.25) < 0.001,
                "get_pos advances with mixer ticks when the backend has no decoder clock");
        eq(vars.eval("renpy.music.pause()"), null,
                "renpy.music.pause accepts default channel and immediate-pause defaults");
        check(backend.isPaused("music"), "renpy.music.pause pauses the live music backend channel");
        double pausedPosition = ((Number) vars.eval("renpy.music.get_pos()")).doubleValue();
        session.tickAudio(0.75);
        check(Math.abs(((Number) vars.eval("renpy.music.get_pos()")).doubleValue() - pausedPosition) < 0.001,
                "music playback position remains fixed while paused");
        eq(vars.eval("renpy.music.unpause(fadein=0.4)"), null,
                "renpy.music.unpause accepts a named fadein argument");
        check(backend.isPlaying("music") && !backend.isPaused("music"),
                "renpy.music.unpause resumes the retained music source");
        session.tickAudio(0.2);
        check(backend.gains.get("music") > 0f, "renpy.music.unpause applies its fadein");
        eq(vars.eval("renpy.music.pause('music', 0.2)"), null,
                "renpy.music.pause accepts positional channel and fadeout arguments");
        session.tickAudio(0.25);
        check(backend.isPaused("music"), "music pause fadeout reaches a retained paused state");
        eq(vars.eval("renpy.music.unpause('music', 0)"), null,
                "renpy.music.unpause accepts positional channel and fadein arguments");
        check(backend.isPlaying("music"), "positional unpause resumes playback");
        eq(vars.eval("renpy.music.play('<loop 4.5><from 3.25>bgm/one.ogg', channel='music_poem')"), null,
                "music playback accepts combined loop and from directives");
        check(Math.abs(((Number) vars.eval("renpy.music.get_pos('music_poem')")).doubleValue() - 3.25) < 0.001,
                "custom music channels expose their own playback position");
        eq(vars.eval("renpy.music.stop('music_poem', 0)"), null,
                "stopping a channel clears its playback position");
        eq(vars.eval("renpy.music.get_pos('music_poem')"), null,
                "get_pos returns None after a channel is stopped");

        eq(vars.eval("renpy.music.play(audio.t5, fadeout=1.0, if_changed=True)"), null,
                "DDLC-style renpy.music.play(audio.t5, fadeout=..., if_changed=...) works");
        eq(vars.eval("renpy.music.get_playing()"), "bgm/one.ogg", "renpy.music.play resolves audio namespace aliases and strips loop metadata");
        eq(vars.eval("renpy.music.play(filename='bgm/one.ogg', channel='music', loop=False, fadeout=0, synchro_start=True, fadein=0, tight=True, if_changed=True, relative_volume=0.8)"),
                null, "renpy.music.play accepts filename alias and all named audio API arguments");
        eq(vars.eval("renpy.music.play('bgm/one.ogg', 'music', False, 0, True, 0, True, True)"),
                null, "renpy.music.play accepts positional arguments in Ren'Py signature order");

        eq(vars.eval("renpy.music.queue('bgm/two.ogg', channel='music', loop=False, clear_queue=True, fadein=0.2)"),
                null, "renpy.music.queue accepts named arguments and clear_queue");
        eq(vars.eval("renpy.music.queue('bgm/four.ogg', 'music', False, False, 0, True, 1.0)"),
                null, "renpy.music.queue accepts positional arguments in Ren'Py signature order");
        eq(vars.eval("renpy.music.get_playing('music')"), "bgm/one.ogg", "queued music does not interrupt the active track");
        backend.finish("music");
        session.tickAudio(0.1);
        eq(vars.eval("renpy.music.get_playing(channel='music')"), "bgm/two.ogg", "queued music starts after the active track finishes");
        session.tickAudio(0.25); // Finish the queued track's requested fadein before checking its gain.
        backend.finish("music");
        session.tickAudio(0.1);
        eq(vars.eval("renpy.music.get_playing(channel='music')"), "bgm/four.ogg", "queue(clear_queue=False) appends after existing queued tracks");

        eq(vars.eval("renpy.music.set_volume(0.25, delay=0, channel='music')"), null,
                "renpy.music.set_volume accepts named delay and channel");
        session.tickAudio(0.01);
        check(Math.abs(backend.gains.get("music") - 0.175f) < 0.001f,
                "renpy.music.set_volume applies per-channel volume using the music mixer");

        eq(vars.eval("renpy.music.play('bgm/three.ogg', 'music', False, 1.0, False, 0.5, True, False)"),
                null, "renpy.music.play accepts positional fadeout and fadein");
        eq(vars.eval("renpy.music.get_playing()"), null, "play with fadeout reports no active file while replacing the old track");
        session.tickAudio(1.05);
        eq(vars.eval("renpy.music.get_playing()"), "bgm/three.ogg", "new music starts after fadeout completes");
        session.tickAudio(0.25);
        check(Math.abs(backend.gains.get("music") - 0.0875f) < 0.002f,
                "music fadein progresses after a fadeout replacement");

        eq(vars.eval("renpy.music.register_channel('music_poem', mixer='music', tight=True)"), null,
                "music custom channel registration remains available");
        eq(vars.eval("renpy.music.play('<loop 4.5>bgm/poem.ogg', channel='music_poem')"), null,
                "music API accepts a Ren'Py audio alias with loop directives");
        eq(vars.eval("renpy.music.get_playing(channel='music_poem')"), "bgm/poem.ogg",
                "custom music channel strips loop metadata from the resource path");
        check(backend.gains.get("music_poem") != null
                        && Math.abs(backend.gains.get("music_poem") - 0.7f) < 0.001f,
                "registered music_poem channel uses the music mixer category");
        vars.eval("renpy.music.set_volume(0.5, 1.0, 'music_poem')");
        session.tickAudio(0.5);
        check(Math.abs(backend.gains.get("music_poem") - 0.525f) < 0.002f,
                "set_volume delay smoothly changes custom channel gain");

        eq(vars.eval("renpy.sound.play('sfx/click.ogg', 'sound', False, 0, False, 0, True, False)"), null,
                "renpy.sound.play accepts positional audio API arguments");
        eq(vars.eval("renpy.sound.play('sfx/click.ogg', channel='sound', loop=False, fadeout=0, fadein=0, if_changed=True, synchro_start=True, tight=True)"), null,
                "renpy.sound.play accepts named audio API arguments");
        eq(vars.eval("renpy.sound.get_playing()"), "sfx/click.ogg", "renpy.sound.play starts the sound channel");
        eq(vars.eval("renpy.sound.pause(channel='sound', fadeout=0)"), null,
                "renpy.sound.pause accepts named channel and fadeout arguments");
        check(backend.isPaused("sound"), "renpy.sound.pause pauses its sound channel");
        eq(vars.eval("renpy.sound.unpause('sound', 0)"), null,
                "renpy.sound.unpause accepts positional channel and fadein arguments");
        check(backend.isPlaying("sound"), "renpy.sound.unpause resumes its sound channel");
        eq(vars.eval("renpy.sound.stop('sound', 0)"), null, "renpy.sound.stop accepts positional arguments");
        eq(vars.eval("renpy.sound.play('sfx/click.ogg', channel='sound')"), null, "renpy.sound.play accepts default arguments");
        eq(vars.eval("renpy.sound.stop(channel='sound', fadeout=0)"), null, "renpy.sound.stop accepts named arguments");
        eq(vars.eval("renpy.sound.get_playing(channel='sound')"), null, "renpy.sound.stop stops the sound channel");

        eq(vars.eval("renpy.music.stop(channel='music_poem', fadeout=0)"), null,
                "renpy.music.stop accepts named channel and fadeout");
        eq(vars.eval("renpy.music.get_playing('music_poem')"), null, "renpy.music.stop stops a named custom channel");
        eq(vars.eval("renpy.music.stop('music', 0)"), null, "renpy.music.stop accepts positional arguments");
        eq(vars.eval("renpy.music.get_playing()"), null, "renpy.music.stop clears current playback state");

        throwsRenPy(() -> vars.eval("renpy.music.play('bgm/one.ogg', unexpected=True)"),
                "music.play rejects unknown keyword arguments", "unexpected keyword argument 'unexpected'");
        throwsRenPy(() -> vars.eval("renpy.sound.stop('sound', channel='sound')"),
                "sound.stop detects duplicate positional and keyword channel", "multiple values for argument 'channel'");
        session.close();
    }

    static void testRenPyListSavedGamesApi() throws Exception {
        Path install = Files.createTempDirectory("doki-list-saves-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Files.writeString(game.getParent().resolve("script.rpy"), "label start:\n    return\n", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-list-saves-data");
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, x -> {});
        RenPyVariables vars = session.variables();

        eq(vars.eval("renpy.list_saved_games()"), List.of(),
                "renpy.list_saved_games returns an empty list when no slots exist");
        eq(vars.eval("renpy.list_saved_games(regexp=r'.*', fast=True)"), List.of(),
                "list_saved_games fast mode is empty when there are no saves");

        DDLCStorage storage = new DDLCStorage(data);
        storage.writeSlot(1, new DDLCStorage.SaveData(DDLCStorage.VERSION, 1_800_000_000_000L,
                "Sayori poem", 12, List.of(2, 4), Map.of("chapter", 1L), List.of(), Map.of()));
        storage.writeSlot(3, new DDLCStorage.SaveData(DDLCStorage.VERSION, 1_800_000_100_000L,
                "Club meeting", 34, List.of(), Map.of("chapter", 2L), List.of(), Map.of()));
        storage.writeSlot(10, new DDLCStorage.SaveData(DDLCStorage.VERSION, 1_800_000_200_000L,
                "Extended slot", 44, List.of(), Map.of("chapter", 3L), List.of(), Map.of()));

        eq(vars.eval("renpy.list_saved_games(fast=True)"), List.of("slot-1", "slot-10", "slot-3"),
                "list_saved_games scans actual slot files and returns string-sorted names");
        eq(vars.eval("renpy.list_saved_games(r'^slot-3$', fast=True)"), List.of("slot-3"),
                "list_saved_games applies regular expression filters");
        Object rowsValue = vars.eval("renpy.list_saved_games(regexp=r'.*', fast=False)");
        check(rowsValue instanceof List<?> rows && rows.size() == 3,
                "list_saved_games normal mode returns one row per valid save slot");
        if (rowsValue instanceof List<?> rows && !rows.isEmpty() && rows.get(0) instanceof List<?> row) {
            eq(row.size(), 4, "list_saved_games tuple rows contain four Ren'Py-compatible fields");
            eq(row.get(0), "slot-1", "save row exposes the slot name");
            eq(row.get(1), "Sayori poem", "save row exposes the title as extra_info");
            eq(row.get(2), null, "save row exposes None for its not-yet-supported screenshot");
            check(row.get(3) instanceof Number n && n.doubleValue() > 0,
                    "save row exposes the modification time as epoch seconds");
        } else {
            check(false, "list_saved_games returns a tuple-like row collection");
        }
        eq(vars.eval("renpy.list_saved_games(None, True)"), List.of("slot-1", "slot-10", "slot-3"),
                "list_saved_games accepts None regexp and positional fast flag");
        session.close();
    }

    static void testSavePersistentPythonApi() throws Exception {
        Path install = Files.createTempDirectory("doki-persistent-api-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Path bgm = Files.createDirectories(install.resolve("game/bgm"));
        Files.write(bgm.resolve("test.ogg"), new byte[]{0x4f, 0x67, 0x67, 0x53, 1, 2, 3});
        Files.writeString(game.getParent().resolve("script.rpy"), """
label start:
    play music "bgm/test.ogg"
    $ persistent.current_playing_test = renpy.music.get_playing()
    $ persistent.seen_natsuki_cg = True
    $ persistent.seen_cg_names = ["n_cg1_base", "n_cg1_exp1"]
    $ renpy.save_persistent()
    "Persistent API test"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-persistent-api-data");
        DokiConfig cfg = new DokiConfig(install.toString(), "", "start", 1280, 720);
        VnSession session = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        session.newGame();
        check(session.currentInteraction() instanceof Interaction.Say say && say.text().equals("Persistent API test"),
                "script can call renpy.save_persistent and continue to the next dialogue");
        eq(session.variables().persistent.map.get("current_playing_test"), "bgm/test.ogg",
                "renpy.music.get_playing() returns the active music resource path");
        Object result = session.variables().eval("renpy.save_persistent()");
        eq(result, null, "renpy.save_persistent returns None");
        check(Files.isRegularFile(data.resolve("saves/persistent.json")),
                "renpy.save_persistent writes into the DokiCraft saves directory");
        session.close();

        VnSession reloaded = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        eq(reloaded.variables().persistent.map.get("seen_natsuki_cg"), true,
                "renpy.save_persistent persists the viewed-CG flag across sessions");
        eq(reloaded.variables().persistent.map.get("seen_cg_names"), List.of("n_cg1_base", "n_cg1_exp1"),
                "renpy.save_persistent preserves serializable persistent collections");
        Path legacyPersistent = data.resolve("persistent.json");
        Files.writeString(legacyPersistent, "{\"legacy\":true}", StandardCharsets.UTF_8);
        reloaded.variables().registerFunction("renpy.unlink_persistent", (a, k) -> "shadowed");
        eq(reloaded.variables().eval("sys.modules['renpy'].unlink_persistent()"), null,
                "sys.modules['renpy'] exposes the same reserved live unlink_persistent callback");
        check(reloaded.variables().persistent.map.isEmpty(),
                "renpy.unlink_persistent clears the in-memory persistent namespace");
        check(!Files.exists(data.resolve("saves/persistent.json")) && !Files.exists(legacyPersistent),
                "renpy.unlink_persistent removes both canonical and legacy persistent JSON files");
        check(Files.isRegularFile(data.resolve("saves/firstrun")),
                "unlink_persistent leaves the separate firstrun marker to the splash script");
        reloaded.close();
        check(!Files.exists(data.resolve("saves/persistent.json")),
                "shutdown autosave does not recreate persistent.json after an explicit unlink");
    }

    static void testDdlcPositionTransformPresets() {
        MemoryProvider resources = new MemoryProvider("test-ddlc-transforms");
        AudioMixer audio = new AudioMixer(new NullAudioBackend(), new VnSettings(), resources, x -> {});
        DDLCSceneManager manager = new DDLCSceneManager(resources, audio, x -> {});
        manager.defineImage(List.of("position_probe"), new ImageValue.Solid(0xFFFFFFFF));
        String[] families = {"t", "i", "f", "s", "h", "hf", "d", "l"};
        long[][] positions = {
                {640},
                {400, 880},
                {240, 640, 1040},
                {200, 493, 786, 1080}
        };
        int registered = 0;
        for (String family : families) {
            for (int group = 0; group < positions.length; group++) {
                for (int index = 0; index < positions[group].length; index++) {
                    String name = family + (group + 1) + (index + 1);
                    manager.show(List.of("position_probe"), "position_probe", List.of(name), null);
                    Sprite sprite = manager.scene.find("position_probe");
                    Object center = sprite == null ? null : sprite.transform.props.get("xcenter");
                    check(center instanceof Number n && n.longValue() == positions[group][index],
                            "DDLC position transform " + name + " is registered at the original 1280x720 x-center");
                    if (family.equals("f")) {
                        Object zoom = sprite == null ? null : sprite.transform.props.get("zoom");
                        Object yoffset = sprite == null ? null : sprite.transform.props.get("yoffset");
                        check(near(zoom, 0.75, 0.0001) && Objects.equals(yoffset, 0L)
                                        && near(sprite.transform.props.get("yanchor"), 1.0, 0.0001)
                                        && Objects.equals(sprite.transform.props.get("ypos"), 735L)
                                        && Boolean.TRUE.equals(sprite.transform.props.get("focusPreset")),
                                "DDLC f transform " + name + " exposes the 0.75 resting pose and bottom anchor");
                    }
                    registered++;
                }
            }
        }
        check(registered == 80, "all 80 DDLC t/i/f/s/h/hf/d/l position presets are covered");

        // at_list is retained by a character tag when a later Show only changes pose.
        manager.defineImage(List.of("natsuki", "1c"), new ImageValue.Solid(0xFFFFFFFF));
        manager.defineImage(List.of("natsuki", "2b"), new ImageValue.Solid(0xFFFFFFFF));
        manager.defineTransform("t22", Map.of("xcenter", 640L, "zoom", 0.75));
        manager.show(List.of("natsuki", "1c"), null, List.of("t22"), null);
        Sprite positioned = manager.scene.find("natsuki");
        Transform chosenTransform = positioned == null ? null : positioned.transform;
        check(positioned != null && positioned.atNames.equals(List.of("t22"))
                        && near(positioned.transform.props.get("xcenter"), 880, 0.0001),
                "a Show at t22 retains the two-character layout position");
        manager.show(List.of("natsuki", "2b"), null, null, null);
        Sprite changedPose = manager.scene.find("natsuki");
        check(changedPose != null && changedPose.transform == chosenTransform
                        && changedPose.atNames.equals(List.of("t22"))
                        && near(changedPose.transform.props.get("xcenter"), 880, 0.0001),
                "a pose-only Show preserves the existing transform object, ATL clock and x-position");

        Recording focusRecording = new Recording();
        focusRecording.sizes.put("images/sayori/1l.png", new int[]{100, 200});
        focusRecording.sizes.put("images/sayori/2l.png", new int[]{100, 200});
        focusRecording.sizes.put("images/natsuki/1l.png", new int[]{100, 200});
        SceneState focusScene = new SceneState();
        focusScene.show(new Sprite("sayori", List.of("sayori", "1l"),
                ImageSource.file("images/sayori/1l.png"), false,
                new Transform().with("xcenter", 640L).with("focusPreset", Boolean.TRUE)
                        .with("zoom", 0.75).with("yanchor", 1.0).with("ypos", 735L).with("yoffset", 0L)));
        focusScene.show(new Sprite("sayori face", List.of("sayori", "2l"),
                ImageSource.file("images/sayori/2l.png"), false,
                new Transform().with("xcenter", 640L).with("zoom", 0.75).with("yanchor", 1.0).with("ypos", 735L)));
        focusScene.show(new Sprite("natsuki", List.of("natsuki", "1l"),
                ImageSource.file("images/natsuki/1l.png"), false,
                new Transform().with("xcenter", 400L).with("zoom", 0.75).with("yanchor", 1.0).with("ypos", 735L)));
        focusScene.commit();
        DDLCCharacterRenderer focusRenderer = new DDLCCharacterRenderer();
        focusRenderer.render(focusRecording, Stage.fit(1280, 720, 1280, 720), focusScene, "sayori", 0.5);
        check(focusRecording.draws.size() == 3
                        && focusRecording.draws.get(0).equals("images/natsuki/1l.png@362,585 76x151")
                        && focusRecording.draws.get(1).equals("images/sayori/1l.png@600,570 80x159")
                        && focusRecording.draws.get(2).equals("images/sayori/2l.png@600,570 80x159"),
                "with two actors the active speaker receives zoom=0.7875/yoffset=-7 and all Sayori layers share one transform: " + focusRecording.draws);
        focusRecording.draws.clear(); focusRecording.events.clear();
        focusRenderer.render(focusRecording, Stage.fit(1280, 720, 1280, 720), focusScene, "sayori", 0.05);
        check(focusRecording.draws.contains("images/sayori/1l.png@600,570 80x159")
                        && focusRecording.draws.contains("images/sayori/2l.png@600,570 80x159"),
                "consecutive lines from the same speaker keep the focused size without restarting from rest: " + focusRecording.draws);
        focusRecording.draws.clear(); focusRecording.events.clear();
        focusRenderer.render(focusRecording, Stage.fit(1280, 720, 1280, 720), focusScene, null, 0.5);
        check(focusRecording.draws.contains("images/sayori/1l.png@602,585 76x151")
                        && focusRecording.draws.contains("images/sayori/2l.png@602,585 76x151"),
                "all layers of a character return together to zoom=0.75/yoffset=0: " + focusRecording.draws);

        Recording soloRecording = new Recording();
        soloRecording.sizes.put("images/sayori/1l.png", new int[]{100, 200});
        SceneState soloScene = new SceneState();
        soloScene.show(new Sprite("sayori", List.of("sayori", "1l"), ImageSource.file("images/sayori/1l.png"), false,
                new Transform().with("zoom", 0.75).with("focusPreset", Boolean.TRUE)
                        .with("xcenter", 640L).with("yanchor", 1.0).with("ypos", 735L)));
        soloScene.commit();
        new DDLCCharacterRenderer().render(soloRecording, Stage.fit(1280, 720, 1280, 720), soloScene, "sayori", 0.5);
        check(soloRecording.draws.contains("images/sayori/1l.png@602,570 76x151"),
                "a lone speaker stays at zoom=0.75 and only lifts by yoffset=-15: " + soloRecording.draws);

        Recording closeUpRecording = new Recording();
        closeUpRecording.sizes.put("images/yuri/1l.png", new int[]{100, 200});
        SceneState closeUpScene = new SceneState();
        closeUpScene.show(new Sprite("yuri", List.of("yuri", "1l"), ImageSource.file("images/yuri/1l.png"), false,
                new Transform().with("zoom", 1.48).with("xalign", 0.5).with("yalign", 0.0)
                        .with("closeUpPreset", Boolean.TRUE)));
        closeUpScene.commit();
        new DDLCCharacterRenderer().render(closeUpRecording, Stage.fit(1280, 720, 1280, 720),
                closeUpScene, "yuri", 0.5);
        check(closeUpRecording.draws.contains("images/yuri/1l.png@566,0 149x297"),
                "face/front close-up ignores dialogue focus lift and remains zoom=1.48 at the top edge: " + closeUpRecording.draws);

        Recording zorderRecording = new Recording();
        zorderRecording.sizes.put("images/sayori/1l.png", new int[]{100, 200});
        zorderRecording.sizes.put("images/monika/1l.png", new int[]{100, 200});
        SceneState zorderScene = new SceneState();
        zorderScene.show(new Sprite("sayori", List.of("sayori", "1l"), ImageSource.file("images/sayori/1l.png"), false,
                new Transform().with("zoom", 0.75).with("xcenter", 400L)));
        Sprite aboveTextbox = new Sprite("monika", List.of("monika", "1l"), ImageSource.file("images/monika/1l.png"), false,
                new Transform().with("zoom", 0.75).with("xcenter", 880L));
        aboveTextbox.zorder = 4;
        zorderScene.show(aboveTextbox); zorderScene.commit();
        DDLCCharacterRenderer splitRenderer = new DDLCCharacterRenderer();
        splitRenderer.renderBeforeUi(zorderRecording, Stage.fit(1280, 720, 1280, 720), zorderScene, null, 0.05);
        zorderRecording.events.add("dialogue-textbox");
        splitRenderer.renderAboveUi(zorderRecording, Stage.fit(1280, 720, 1280, 720), zorderScene);
        int textboxEvent = zorderRecording.events.indexOf("dialogue-textbox");
        int highCharacterEvent = -1;
        for (int i = 0; i < zorderRecording.events.size(); i++)
            if (zorderRecording.events.get(i).contains("images/monika/1l.png@")) highCharacterEvent = i;
        check(highCharacterEvent >= 0 && highCharacterEvent < textboxEvent,
                "character zorder>=3 remains strictly below dialogue/namebox UI");
    }

    static void testCgLayerRendering() {
        MemoryProvider cg = new MemoryProvider("test-cg")
                .put("images/cg/n_cg1_base.png", PngWriter.encode(8, 4, new int[32]))
                .put("images/cg/s_cg1.png", PngWriter.encode(8, 4, new int[32]))
                .put("images/cg/y_cg2_base.png", PngWriter.encode(8, 4, new int[32]))
                // Deliberately provide only the real RPA path. The historical cg/ alias
                // must resolve to this concrete path instead of returning a missing key.
                .put("images/cg/s_kill_early.png", PngWriter.encode(4, 9, new int[36]))
                .put("images/cg/s_kill.png", PngWriter.encode(8, 8, new int[64]))
                .put("images/cg/s_kill2.png", PngWriter.encode(8, 8, new int[64]))
                .put("images/cg/s_kill_bg.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/cg/s_kill_bg2.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/bg/splash-glitch.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/bg/splash-glitch2.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/bg/club.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/bg/class.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/monika/g1.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/monika/g2.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/sayori/glitch1.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/sayori/glitch2.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/natsuki/glitch1.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/yuri/glitch1.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/yuri/glitch2.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/yuri/oneeye.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/yuri/oneeye2.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/yuri/eyesfull.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/yuri/stab/6-eyes.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/bg/eyes.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/cg/y_cg2_bg1.png", PngWriter.encode(16, 9, new int[144]))
                .put("images/natsuki/glitch1.png", PngWriter.encode(4, 8, new int[32]))
                .put("gui/menu_art_s_ghost.png", PngWriter.encode(4, 8, new int[32]))
                .put("gui/menu_art_m_ghost.png", PngWriter.encode(4, 8, new int[32]))
                .put("gui/menu_art_n_ghost.png", PngWriter.encode(4, 8, new int[32]))
                .put("gui/menu_art_y_ghost.png", PngWriter.encode(4, 8, new int[32]))
                .put("images/cg/s_kill_late.png", PngWriter.encode(8, 4, new int[32]))
                .put("gui/end.png", PngWriter.encode(8, 4, new int[32]))
                .put("images/bg/noise1.jpg", new byte[]{1})
                .put("images/bg/noise2.jpg", new byte[]{1})
                .put("images/bg/noise3.jpg", new byte[]{1})
                .put("images/bg/noise4.jpg", new byte[]{1})
                .put("gui/font/s1.ttf", new byte[]{1, 2, 3})
                .put("gui/font/aller_rg.ttf", new byte[]{1, 2, 3});
        AudioMixer audio = new AudioMixer(new NullAudioBackend(), new VnSettings(), cg, x -> {});
        List<String> logs = new ArrayList<>();
        DDLCSceneManager manager = new DDLCSceneManager(cg, audio, logs::add);
        Stage stage = Stage.fit(1280, 720, 1280, 720);

        for (String alias : List.of("s_kill", "s_kill2", "s_kill_zoom", "s_kill2_zoom",
                "s_kill_bg_zoom", "s_kill_bg2_zoom", "splash_glitch", "splash_glitch2",
                "splash_glitch_m", "splash_glitch_n", "splash_glitch_y",
                "monika g1", "monika g2", "natsuki glitch1", "n_glitch", "yuri glitch2", "yuri oneeye2",
                "yuripupils", "blood_eye", "blood_eye2", "y_cg2_bg")) {
            manager.show(List.of(alias), alias, null, null);
            String expectedTag = Set.of("s_kill", "s_kill2", "s_kill_zoom", "s_kill2_zoom").contains(alias) ? "s_kill"
                    : alias.equals("yuripupils") ? "yuri" : alias;
            Sprite aliasSprite = manager.scene.find(expectedTag);
            check(aliasSprite != null && aliasSprite.source.path() != null,
                    "DDLC displayable alias " + alias + " resolves to an actual local RPA resource");
            if (alias.equals("s_kill_zoom") || alias.equals("s_kill2_zoom"))
                check(near(aliasSprite.transform.props.get("zoom"), 1.0, 0.0001),
                        "portrait zoom alias " + alias + " is forced to native square scale");
            else if (alias.endsWith("_zoom"))
                check(near(aliasSprite.transform.props.get("zoom"), 1.20, 0.0001),
                        "background zoom alias " + alias + " keeps its crop transform");
            manager.hide(expectedTag);
        }
        manager.show(List.of("blood_eye"), null, null, null);
        check(manager.scene.find("blood_eye") != null
                        && "images/bg/eyes.png".equals(manager.scene.find("blood_eye").source.path()),
                "legacy blood_eye alias resolves to indexed eyes artwork");
        manager.show(List.of("blood_eye2"), null, null, null);
        check(manager.scene.find("blood_eye2") != null
                        && "images/yuri/eyesfull.png".equals(manager.scene.find("blood_eye2").source.path()),
                "legacy blood_eye2 alias uses the neutral indexed Yuri eye fallback");
        manager.show(List.of("yuri", "stab_6_eyes"), null, null, null);
        check(manager.scene.find("yuri") != null
                        && "images/yuri/stab/6-eyes.png".equals(manager.scene.find("yuri").source.path()),
                "Yuri stab_6 eye layer resolves to the exact indexed stab/6-eyes texture");
        manager.show(List.of("yuri_eyes"), null, null, null);
        check(manager.scene.find("yuri") != null && manager.scene.find("yuri_eyes") == null,
                "yuri_eyes resolves into the shared Yuri scene slot");
        manager.show(List.of("y_glitch_head"), null, null, null);
        check(manager.scene.find("yuri") != null && manager.scene.find("y_glitch_head") == null,
                "y_glitch_head replaces the existing Yuri slot instead of duplicating the character");
        manager.show(List.of("yuri"), null, List.of("face"), null);
        check(manager.scene.find("yuri") != null
                        && manager.scene.sprites().stream().filter(sprite -> sprite.tag.equals("yuri")).count() == 1,
                "pose-only show yuri at face preserves one active character displayable");
        manager.show(List.of("blood"), null, null, null);
        check(manager.scene.find("blood") != null && manager.scene.find("blood").source.solid()
                        && manager.scene.find("blood").source.argb() == 0,
                "legacy blood effect name resolves to a transparent safe compatibility layer");
        manager.show(List.of("poem_y23"), null, null, null);
        check(manager.scene.find("poem_y23") != null && manager.scene.find("poem_y23").source.isText()
                        && "poem_glitch".equals(manager.scene.find("poem_y23").source.style())
                        && manager.scene.find("poem_y23").source.font().endsWith("y3.ttf"),
                "poem_y23 uses a centered text-only y3 font displayable");
        manager.show(List.of("bg", "club_day2"), null, null, null);
        check(manager.scene.find("bg") != null
                        && "images/bg/club.png".equals(manager.scene.find("bg").source.path()),
                "Act 2 bg club_day2 resolves to the real club.png resource");
        manager.scene(List.of("#000000"), null);
        manager.show(List.of("bg", "class_day2"), null, null, null);
        check(manager.scene.find("bg") != null
                        && "images/bg/class.png".equals(manager.scene.find("bg").source.path()),
                "generic bg *_day2 names resolve to an existing base background resource");
        manager.scene(List.of("#000000"), null);
        manager.show(List.of("bg", "splash_glitch"), null, null, null);
        check(manager.scene.find("bg") != null
                        && "images/bg/splash-glitch.png".equals(manager.scene.find("bg").source.path()),
                "known bg *_glitch names resolve to their real glitch background resources");
        manager.show(List.of("monika", "g2"), null, null, null);
        check(manager.scene.find("monika") != null
                        && "images/monika/g2.png".equals(manager.scene.find("monika").source.path()),
                "Act 2 Monika g2 alias resolves to its real sprite file");
        manager.show(List.of("sayori", "glitch"), null, null, null);
        check(manager.scene.find("sayori") != null
                        && "images/sayori/glitch1.png".equals(manager.scene.find("sayori").source.path()),
                "Act 2 Sayori glitch alias resolves to the first real glitch sprite");
        manager.show(List.of("sayori", "glitch2"), null, null, null);
        check("images/sayori/glitch2.png".equals(manager.scene.find("sayori").source.path()),
                "Act 2 Sayori glitch2 alias resolves to the second real glitch sprite");
        manager.show(List.of("natsuki", "glitch"), null, null, null);
        check("images/natsuki/glitch1.png".equals(manager.scene.find("natsuki").source.path()),
                "Act 2 Natsuki glitch alias resolves to its real sprite");
        manager.show(List.of("yuri", "glitch"), null, null, null);
        check("images/yuri/glitch1.png".equals(manager.scene.find("yuri").source.path()),
                "Act 2 Yuri glitch alias resolves to its real sprite");
        manager.show(List.of("yuri", "glitch2"), null, null, null);
        check("images/yuri/glitch2.png".equals(manager.scene.find("yuri").source.path()),
                "Act 2 Yuri glitch2 alias resolves to its real sprite");
        manager.show(List.of("yuri", "oneeye2"), null, null, null);
        check("images/yuri/oneeye2.png".equals(manager.scene.find("yuri").source.path()),
                "Act 2 Yuri oneeye2 alias resolves to its real sprite");
        manager.show(List.of("yuri", "oneeye2"), null, List.of("yuri"), null);
        check(manager.scene.find("yuri") != null && logs.stream().noneMatch(line -> line.contains("Unknown transform: yuri")),
                "choice transform name yuri resolves safely without an Unknown transform error");
        manager.show(List.of("yuripupils"), null, null, null);
        check(manager.scene.find("yuri") != null
                        && "images/yuri/eyesfull.png".equals(manager.scene.find("yuri").source.path())
                        && manager.scene.find("yuripupils") == null,
                "Yuri pupils alias resolves to eyesfull and replaces the same canonical Yuri slot");
        manager.show(List.of("y_cg2_bg"), null, null, null);
        check(manager.scene.find("y_cg2_bg") != null
                        && "images/cg/y_cg2_bg1.png".equals(manager.scene.find("y_cg2_bg").source.path()),
                "Yuri Act 2 CG background alias resolves to the real y_cg2_bg1 resource");
        manager.showExpression(new ImageValue.File("cg/y_cg2_bg.png"), "direct-cg-alias", null, null);
        check("images/cg/y_cg2_bg1.png".equals(manager.scene.find("direct-cg-alias").source.path()),
                "texture path resolver aliases missing cg/y_cg2_bg.png before file-not-found diagnostics");
        manager.showExpression(new ImageValue.File("yuripupils"), "direct-yuripupils-alias", null, null);
        check("images/yuri/eyesfull.png".equals(manager.scene.find("direct-yuripupils-alias").source.path()),
                "texture path resolver aliases bare yuripupils directly to the indexed eyesfull texture");
        manager.show(List.of("yuri", "1l"), null, List.of("face"), null);
        check(manager.scene.find("yuri") != null
                        && near(manager.scene.find("yuri").transform.props.get("zoom"), 1.48, 0.0001)
                        && near(manager.scene.find("yuri").transform.props.get("yalign"), 0.0, 0.0001)
                        && near(manager.scene.find("yuri").transform.props.get("yoffset"), 0, 0.0001)
                        && Boolean.TRUE.equals(manager.scene.find("yuri").transform.props.get("closeUpPreset")),
                "face close-up stays static at zoom 1.48 and aligns the crown with the top edge");
        manager.show(List.of("natsuki", "glitch1"), null, null, null);
        check("images/natsuki/glitch1.png".equals(manager.scene.find("natsuki").source.path()),
                "Act 2 Natsuki glitch1 alias resolves to its real sprite");
        manager.show(List.of("s_kill"), "s_kill", null, null);
        Recording killPortrait = new Recording();
        killPortrait.sizes.put("images/cg/s_kill.png", new int[]{960, 960});
        new DDLCBackgroundRenderer().render(killPortrait, stage, manager.scene);
        check(killPortrait.draws.contains("images/cg/s_kill.png@60,0 720x720"),
                "s_kill portrait keeps square aspect and is left-aligned to xcenter 420");
        manager.show(List.of("s_kill2"), "s_kill2", null, null);
        Recording killPortrait2 = new Recording();
        killPortrait2.sizes.put("images/cg/s_kill2.png", new int[]{960, 960});
        new DDLCBackgroundRenderer().render(killPortrait2, stage, manager.scene);
        check(killPortrait2.draws.contains("images/cg/s_kill2.png@60,0 720x720"),
                "s_kill2 replaces the shared s_kill slot and keeps square left alignment");
        manager.show(List.of("s_kill_zoom"), "s_kill_zoom", null, null);
        check(manager.scene.find("s_kill") != null && manager.scene.find("s_kill_zoom") == null
                        && manager.scene.find("s_kill").source.path().endsWith("/s_kill.png"),
                "s_kill_zoom resolves into the common s_kill slot instead of duplicating Sayori");
        manager.show(List.of("s_kill2_zoom"), "s_kill2_zoom", null, null);
        Recording killZoom = new Recording();
        killZoom.sizes.put("images/cg/s_kill2.png", new int[]{960, 960});
        new DDLCBackgroundRenderer().render(killZoom, stage, manager.scene);
        check(manager.scene.sprites().stream().filter(sprite -> sprite.tag.equals("s_kill")).count() == 1
                        && killZoom.draws.contains("images/cg/s_kill2.png@60,0 720x720"),
                "s_kill2_zoom replaces the same slot and is rendered as a native square at xcenter 420");
        Map<String, Float> expectedCenters = Map.of(
                "t21", 400f, "t22", 880f,
                "t31", 240f, "t32", 640f, "t33", 1040f,
                "t41", 200f, "t42", 493f, "t43", 786f, "t44", 1080f);
        for (Map.Entry<String, Float> expected : expectedCenters.entrySet()) {
            manager.show(List.of("yuri", "1l"), null, List.of(expected.getKey()), null);
            check(manager.scene.find("yuri") != null && manager.scene.find("yuri").centerX != null
                            && near(manager.scene.find("yuri").centerX, expected.getValue(), 0.0001),
                    "compiled character position " + expected.getKey() + " is stored directly as centerX");
        }
        manager.show(List.of("yuri", "1l"), null, List.of("t33"), null);
        manager.show(List.of("yuri", "1r"), null, null, null);
        check(manager.scene.find("yuri") != null && manager.scene.find("yuri").centerX != null
                        && near(manager.scene.find("yuri").centerX, 1040, 0.0001),
                "pose-only Show keeps the prior t33 centerX when the face/body expression changes");
        manager.scene(List.of("black"), null);
        check(manager.scene.sprites().size() == 1 && manager.scene.find("yuri") == null
                        && manager.scene.sprites().get(0).source.solid(),
                "scene black clears all character/CG sprites before the Act 1 ending choice");
        manager.hide("s_kill");

        manager.show(List.of("n_cg1_base"), null, null, null);
        Sprite natsuki = manager.scene.find("n_cg1_base");
        check(natsuki != null && natsuki.background,
                "n_cg CG layers are routed through the full-screen render pass");
        eq(natsuki == null ? null : natsuki.source.path(), "images/cg/n_cg1_base.png",
                "bare n_cg layer falls back to images/cg/<name>.png");
        manager.show(List.of("s_cg1"), null, null, null);
        Sprite sayori = manager.scene.find("s_cg1");
        check(sayori != null && sayori.background && "images/cg/s_cg1.png".equals(sayori.source.path()),
                "s_cg layers resolve and use full-screen geometry");
        manager.show(List.of("y_cg2_base"), null, null, null);
        Sprite yuri = manager.scene.find("y_cg2_base");
        check(yuri != null && yuri.background && "images/cg/y_cg2_base.png".equals(yuri.source.path()),
                "y_cg layers resolve and use full-screen geometry");

        // The early-ending CG is a portrait character-layer image, not a 16:9 scene.
        manager.scene(List.of("#ffffff"), null);
        manager.show(List.of("s_kill_early"), null, null, null);
        Sprite earlyEnd = manager.scene.find("s_kill_early");
        check(earlyEnd != null && !earlyEnd.background
                        && "images/cg/s_kill_early.png".equals(earlyEnd.source.path()),
                "s_kill_early resolves the physical images/cg path and stays in the foreground character pass");
        Recording earlyRecording = new Recording();
        earlyRecording.sizes.put("images/cg/s_kill_early.png", new int[]{4, 9});
        new DDLCCharacterRenderer().render(earlyRecording, stage, manager.scene);
        check(earlyRecording.draws.contains("images/cg/s_kill_early.png@240,0 320x720"),
                "s_kill_early keeps its native 4:9 aspect ratio at x=240 and fills the 720px canvas height");

        manager.show(List.of("s_kill_late"), null, null, null);
        Sprite lateEnd = manager.scene.find("s_kill_late");
        check(lateEnd != null && lateEnd.background && "images/cg/s_kill_late.png".equals(lateEnd.source.path()),
                "other s_kill-style CG layers remain full-screen backgrounds");
        Recording lateRecording = new Recording();
        new DDLCBackgroundRenderer().render(lateRecording, stage, manager.scene);
        check(lateRecording.draws.contains("images/cg/s_kill_late.png@0,0 1280x720"),
                "late END CG is rendered full-screen from images/cg/");

        manager.show(List.of("images/cg/s_kill_early.png"), "direct_early_cg", null, null);
        Sprite directCg = manager.scene.find("direct_early_cg");
        check(directCg != null && !directCg.background
                        && "images/cg/s_kill_early.png".equals(directCg.source.path()),
                "Show accepts a direct images/cg/*.png path as a foreground CG");
        manager.show(List.of("\"images/cg/s_kill_early.png\""), "quoted_direct_early_cg", null, null);
        Sprite quotedDirectCg = manager.scene.find("quoted_direct_early_cg");
        check(quotedDirectCg != null && !quotedDirectCg.background
                        && "images/cg/s_kill_early.png".equals(quotedDirectCg.source.path()),
                "Show strips preserved outer quotes before resolving the direct RPA path");

        manager.show(List.of("noise"), null, null, null);
        Sprite noiseSprite = manager.scene.find("noise");
        check(noiseSprite != null && noiseSprite.background && noiseSprite.source.animatedFrames(),
                "noise is registered as a full-screen animated displayable");
        eq(noiseSprite.source.frames(), List.of("images/bg/noise1.jpg", "images/bg/noise2.jpg",
                        "images/bg/noise3.jpg", "images/bg/noise4.jpg"),
                "noise registers the four actual JPG frames from images.rpa");
        check(Math.abs(noiseSprite.source.opacity() - 0.20f) < 0.0001f,
                "noise uses the DDLC translucent overlay opacity");
        Recording backgroundPass = new Recording();
        new DDLCBackgroundRenderer().render(backgroundPass, stage, manager.scene);
        check(backgroundPass.draws.stream().noneMatch(draw -> draw.contains("noise")),
                "noise is excluded from the background pass so it cannot hide foreground CG");

        manager.scene(List.of("#ffffff"), null);
        manager.show(List.of("images/cg/s_kill_early.png"), "ending_cg", null, null);
        manager.show(List.of("Text(\"Now everyone can be happy.\", style=\"sayori_text\")"),
                "sayori_ending_text", null, null);
        manager.show(List.of("noise"), null, null, null);
        Sprite textSprite = manager.scene.find("sayori_ending_text");
        check(textSprite != null && textSprite.source.isText()
                        && textSprite.source.text().equals("Now everyone can be happy.")
                        && textSprite.source.style().equals("sayori_text"),
                "raw Text(...) strings from compiled Show nodes become fixed text displayables");
        eq(textSprite == null ? null : textSprite.transform.props.get("xcenter"), 830L,
                "Sayori Text displayable is centered on x=830 to the right of the CG");
        eq(textSprite == null ? null : textSprite.transform.props.get("ycenter"), 350L,
                "Sayori Text displayable is vertically centered around y=350");
        eq(textSprite == null ? null : textSprite.source.textColor(), 0xFF222222,
                "Sayori ending text uses dark ARGB ink rather than white or red text");
        eq(textSprite == null ? null : textSprite.source.font(), "gui/font/s1.ttf",
                "Sayori ending text selects the handwritten local font from fonts.rpa");

        Recording layered = new Recording();
        layered.sizes.put("images/cg/s_kill_early.png", new int[]{4, 9});
        new DDLCBackgroundRenderer().render(layered, stage, manager.scene);
        new DDLCCharacterRenderer().render(layered, stage, manager.scene);
        new DDLCBackgroundRenderer().renderNoiseOverlays(layered, stage, manager.scene);
        check(layered.draws.contains("images/cg/s_kill_early.png@240,0 320x720"),
                "ending CG renders at native aspect and stays at the requested left position");
        check(layered.draws.contains("images/bg/noise1.jpg@0,0 1280x720"),
                "the first JPG noise frame renders as a full-canvas overlay");
        check(layered.imageAlphas.stream().anyMatch(alpha -> Math.abs(alpha - 0.20f) < 0.001f),
                "noise is submitted to the render backend with 20 percent opacity");
        int cgEvent = layered.events.indexOf("image:images/cg/s_kill_early.png@240,0 320x720");
        int textEvent = layered.events.stream().filter(event -> event.startsWith("text:Now everyone can be happy.@"))
                .mapToInt(layered.events::indexOf).findFirst().orElse(-1);
        int noiseEvent = layered.events.indexOf("image:images/bg/noise1.jpg@0,0 1280x720");
        check(cgEvent >= 0 && textEvent > cgEvent && noiseEvent > textEvent,
                "render order is white scene -> portrait CG -> Sayori text -> translucent noise");

        Recording missingSize = new Recording();
        new DDLCCharacterRenderer().render(missingSize, stage, manager.scene);
        check(missingSize.draws.stream().noneMatch(draw -> draw.startsWith("images/cg/s_kill_early.png@0,0 1280x720")),
                "early-ending CG is never stretched to 16:9 when native dimensions are temporarily unavailable");
        manager.scene.tick(0.11);
        Recording secondFrame = new Recording();
        new DDLCBackgroundRenderer().renderNoiseOverlays(secondFrame, stage, manager.scene);
        check(secondFrame.draws.contains("images/bg/noise2.jpg@0,0 1280x720"),
                "noise advances to the next frame as scene time progresses");
        Recording textRecording = new Recording();
        new DDLCCharacterRenderer().render(textRecording, stage, manager.scene);
        String sayoriDraw = textRecording.textDraws.stream()
                .filter(x -> x.startsWith("Now everyone can be happy.@"))
                .findFirst().orElse("");
        boolean sayoriPlacedRight = false;
        if (!sayoriDraw.isEmpty()) {
            try {
                String[] xy = sayoriDraw.substring(sayoriDraw.indexOf('@') + 1).split(",");
                int textX = Integer.parseInt(xy[0]);
                int textY = Integer.parseInt(xy[1]);
                sayoriPlacedRight = textX >= 560 && textX <= 680 && textY >= 300 && textY <= 370;
            } catch (RuntimeException ignored) { /* malformed recording is a test failure below */ }
        }
        check(sayoriPlacedRight, "sayori_text renders on the right half of the 1280x720 canvas");
        check(logs.stream().noneMatch(x -> x.contains("Image file not found") || x.contains("Unknown image")),
                "CG path fallback and noise registration produce no missing-image warning: " + logs);

        manager.show(List.of("end"), null, null, null);
        Sprite endLogo = manager.scene.find("end");
        check(endLogo != null && endLogo.background && "gui/end.png".equals(endLogo.source.path()),
                "end image resolves to the local GUI END lettering when available");
        manager.scene(List.of("images/cg/n_cg1_base.png"), null);
        Sprite directPath = manager.scene.sprites().get(0);
        check(directPath.background && "images/cg/n_cg1_base.png".equals(directPath.source.path()),
                "explicit images/cg path resolves directly as a full-screen scene");
        manager.scene(List.of("#000000"), null);
        Sprite blackScene = manager.scene.sprites().get(0);
        check(blackScene.background && blackScene.source.solid()
                        && blackScene.source.argb() == 0xFF000000,
                "scene #000000 resolves to a full-canvas black solid without an RPA lookup");
        manager.show(List.of("#ffffff"), "white_fill", null, null);
        Sprite whiteShow = manager.scene.find("white_fill");
        check(whiteShow != null && whiteShow.background && whiteShow.source.solid()
                        && whiteShow.source.argb() == 0xFFFFFFFF,
                "show #ffffff resolves to a full-canvas white solid without an RPA lookup");
        manager.show(List.of("#11223380"), "alpha_fill", null, null);
        Sprite alphaShow = manager.scene.find("alpha_fill");
        check(alphaShow != null && alphaShow.background && alphaShow.source.solid()
                        && alphaShow.source.argb() == 0x80112233,
                "8-digit hex colors preserve alpha and use the full-canvas renderer");
        RenPyVariables solidVars = new RenPyVariables();
        Object solidDisplayable = solidVars.eval("Solid('#334455')");
        manager.showExpression(solidDisplayable, "solid_expression", null, null);
        Sprite solidExpression = manager.scene.find("solid_expression");
        check(solidExpression != null && solidExpression.background && solidExpression.source.solid()
                        && solidExpression.source.argb() == 0xFF334455,
                "Solid() displayables are routed through the full-canvas renderer");

        // A new white scene must remove a still-active black transition overlay.
        manager.scene(List.of("#000000"), null);
        manager.with(TransitionSpec.fade(0.5, 0.5, 0.5, 0xFF000000));
        manager.scene.tick(0.1);
        check(manager.scene.transitioning(), "test fixture has an in-progress black scene transition");
        manager.scene(List.of("#ffffff"), null);
        check(manager.scene.ghosts().isEmpty() && manager.scene.overlay() == null,
                "new scene cancels stale transition ghosts and fade overlay");

        String disclaimer = "This game is not suitable for children or those who are easily disturbed.";
        DDLCSceneManager warningManager = new DDLCSceneManager(cg,
                new AudioMixer(new NullAudioBackend(), new VnSettings(), cg, x -> {}), x -> {});
        warningManager.installStartupImageFallbacks(disclaimer);
        warningManager.scene(List.of("#ffffff"), null);
        warningManager.show(List.of("splash_warning", "\"[splash_message]\""), null, null, null);
        Sprite warning = warningManager.scene.find("splash_warning");
        check(warning != null && warning.source.isText()
                        && warning.source.text().equals("This game is not suitable for children or those who\nare easily disturbed."),
                "splash warning automatically wraps the original disclaimer into two balanced lines");
        eq(warning == null ? null : warning.source.font(), "gui/font/aller_rg.ttf",
                "splash warning uses the local DDLC sans font when available");
        Recording warningRecording = new Recording();
        new DDLCCharacterRenderer().render(warningRecording, stage, warningManager.scene);
        check(warningRecording.textDraws.size() == 2,
                "wrapped splash disclaimer is rendered as two separate centered text rows");
        boolean centeredDisclaimer = warningRecording.textDraws.size() == 2;
        for (String draw : warningRecording.textDraws) {
            try {
                int at = draw.lastIndexOf('@');
                String line = draw.substring(0, at);
                int x = Integer.parseInt(draw.substring(at + 1).split(",")[0]);
                float center = x + warningRecording.textWidth(line, warning.source.textSize(), false, false) / 2f;
                if (Math.abs(center - 640f) > 1f) centeredDisclaimer = false;
            } catch (RuntimeException ex) { centeredDisclaimer = false; }
        }
        check(centeredDisclaimer, "each splash-warning line is individually centered on x=640");
    }

    static void testRenderUsesFullFrameDelta() throws Exception {
        Path tmp = Files.createTempDirectory("doki-frame-delta");
        DokiConfig cfg = new DokiConfig(tmp.resolve("missing-ddlc-install").toString(), "", "start", 1280, 720);
        VnSession session = new VnSession(cfg, Files.createTempDirectory("doki-frame-delta-data"), null,
                new NullAudioBackend(), () -> {}, ignored -> {});
        session.newGame();
        double before = session.sceneManager().scene.clock;
        session.render(new Cap(1280, 720), 0.275);
        double advanced = session.sceneManager().scene.clock - before;
        check(Math.abs(advanced - 0.275) < 0.0001,
                "VnSession forwards the full frame delta to ATL scene time without a 100ms clamp");
        session.close();
    }

    static void testSession() throws Exception {
        Path tmp = Files.createTempDirectory("doki-sess");
        List<String> logs = new ArrayList<>(); boolean[] quit = {false};
        NullAudioBackend audio = new NullAudioBackend();
        // Tests must use the built-in sample game even when DDLC is installed on the developer PC.
        // An explicit missing path disables DDLCResourceLoader's automatic Steam-path discovery.
        DokiConfig cfg = new DokiConfig(tmp.resolve("no-ddlc-install").toString(), "", "start", 1280, 720);
        VnSession s = new VnSession(cfg, tmp, null, audio, () -> quit[0] = true, logs::add);
        FakeBackend fb = new FakeBackend(s.resources());
        s.render(fb, 0.05); check(fb.texts > 0, "main menu renders text"); eq(s.mode(), VnSession.Mode.MENU, "starts in menu");
        click(s, "New Game");
        eq(s.mode(), VnSession.Mode.GAME, "New Game starts the sample game");
        check(sig(s).startsWith("say:This is the DokiCraft sample"), "first line of sample script");

        // History opens only from an explicit button, never from the mouse wheel.
        Interaction historyLine = s.currentInteraction();
        check(!s.mouseScrolled(1) && !s.mouseScrolled(-1),
                "mouse wheel up/down does not open History or trigger rollback");
        check(s.currentInteraction() == historyLine && s.mode() == VnSession.Mode.GAME,
                "wheel scrolling preserves the yielded dialogue without opening an overlay");
        // The compact quick-menu row is centered on the lower textbox edge;
        // click its History item rather than the old bottom-right legacy button.
        s.mousePressed(493, 693, 0);
        s.key(VnKey.ADVANCE);
        check(s.currentInteraction() == historyLine && s.mode() == VnSession.Mode.GAME,
                "quick-menu History button opens and closes without advancing dialogue");
        s.key(VnKey.MENU);
        eq(s.mode(), VnSession.Mode.GAME_MENU, "pause menu opens before History selection");
        float[] historyButton = s.menu().buttonCenter("History");
        check(historyButton != null, "pause menu exposes a History button");
        s.mouseMoved(historyButton[0], historyButton[1]);
        s.mousePressed(historyButton[0], historyButton[1], 0);
        s.key(VnKey.ADVANCE);
        check(s.mode() == VnSession.Mode.GAME_MENU && s.currentInteraction() == historyLine,
                "pause-menu History closes back to the same paused interaction");
        s.key(VnKey.MENU);
        eq(s.mode(), VnSession.Mode.GAME, "Esc resumes after closing the pause-menu History overlay");

        List<String> seen = new ArrayList<>(); String saved = null; int guard = 0;
        while (s.mode() == VnSession.Mode.GAME && guard++ < 200) {
            seen.add(sig(s));
            if (seen.size() == 8) {   // сохраняемся посреди сцены и запоминаем, что будет дальше
                s.save(1); saved = sig(s);
            }
            if (!step(s, fb)) break;
        }
        check(guard < 200, "sample game terminates");
        eq(s.mode(), VnSession.Mode.MENU, "game returns to main menu at the end");
        check(fb.images > 0, "backgrounds/sprites were drawn");
        check(seen.stream().anyMatch(x -> x.contains("Run number 1")), "persistent interpolation in dialogue");
        check(seen.stream().anyMatch(x -> x.contains("This line continues")), "extend: first part shown");
        check(seen.stream().anyMatch(x -> x.contains("Today's activity: stargazing!")), "call with args from sample");
        check(seen.stream().anyMatch(x -> x.contains("Counted to 3")), "while loop in sample");
        check(logs.stream().noneMatch(l -> l.contains("not found") || l.contains("Unknown")), "no missing assets/images in sample: " + logs);
        check(audio.started.containsKey("music") && audio.started.containsKey("sound"), "music + sound played");

        // загрузка из слота: следующее взаимодействие совпадает с сохранённым
        click(s, "Load Game");
        s.render(fb, 0.05);
        s.load(1);
        eq(s.mode(), VnSession.Mode.GAME, "load switches to game");
        eq(sig(s), saved, "loaded interaction equals saved one");
        // после загрузки переменные те же, игра доигрывается до конца
        int g2 = 0; while (s.mode() == VnSession.Mode.GAME && g2++ < 200) if (!step(s, fb)) break;
        eq(s.mode(), VnSession.Mode.MENU, "loaded game plays to the end");

        // персистент пережил «перезапуск»
        s.close();
        VnSession s2 = new VnSession(cfg, tmp, null, new NullAudioBackend(), () -> {}, x -> {});
        eq(s2.variables().persistent.map.get("sample_runs"), 1L, "persistent survives restart");
        click(s2, "New Game");
        eq(s2.variables().persistent.map.get("sample_runs"), 2L, "persistent keeps counting after restart");
        s2.close();

        // пауза-меню и Esc
        Path s3dir = Files.createTempDirectory("doki-s3");
        VnSession s3 = new VnSession(cfg, s3dir, null, new NullAudioBackend(), () -> quit[0] = true, x -> {});
        click(s3, "New Game"); s3.key(VnKey.MENU); eq(s3.mode(), VnSession.Mode.GAME_MENU, "Esc opens game menu");
        s3.key(VnKey.MENU); eq(s3.mode(), VnSession.Mode.GAME, "Esc closes game menu");
        Cap uiBeforeHide = new Cap(1280, 720);
        s3.render(uiBeforeHide, 0.01);
        check(uiBeforeHide.fontTexts.stream().anyMatch(t -> t.endsWith("|History")),
                "quick-menu is visible before toggling the interface HUD");
        s3.mousePressed(10, 10, 1);
        check(s3.mode() == VnSession.Mode.GAME && s3.isInterfaceHidden(),
                "right click hides the textbox/namebox/quick-menu without opening GameMenu");
        Cap uiHidden = new Cap(1280, 720);
        s3.render(uiHidden, 0.01);
        check(uiHidden.fontTexts.stream().noneMatch(t -> t.endsWith("|History"))
                        && uiHidden.fontTexts.stream().noneMatch(t -> t.startsWith("gui/font/aller_rg.ttf|")),
                "hidden interface suppresses both quick-menu and dialogue text render passes");
        s3.toggleInterfaceHidden();
        check(!s3.isInterfaceHidden(), "right-click UI hide state can be restored by the H-key action");
        s3.quit(); check(quit[0], "quit callback");
        // тест настроек
        s3.settings.cps = 77; s3.settingsChanged(); DDLCStorage st = new DDLCStorage(s3dir); VnSettings loaded = new VnSettings(); st.loadSettings(loaded);
        eq(loaded.cps, 77, "settings persisted to disk");
        s3.close();
    }

    static void testJsonAndStorage() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>(); m.put("a", 1L); m.put("b", List.of(1.5, "x\n\"q\"", true)); m.put("c", null);
        Map<String, Object> back = Json.parseObject(Json.write(m));
        eq(back.get("a"), 1L, "json long"); eq(back.get("b"), List.of(1.5, "x\n\"q\"", true), "json list/escapes"); check(back.containsKey("c") && back.get("c") == null, "json null");
        eq(Json.parseObject(Json.writePretty(m)).get("a"), 1L, "json pretty roundtrip");
        Path tmp = Files.createTempDirectory("doki-st"); DDLCStorage st = new DDLCStorage(tmp);
        Map<String, Object> vars = new LinkedHashMap<>(); vars.put("score", 5L); vars.put("name", "Анна");
        st.writeSlot(3, new DDLCStorage.SaveData(1, 123L, "title", 42, List.of(7, 9), vars, List.of(), new LinkedHashMap<>()));
        DDLCStorage.SaveData d = st.readSlot(3).orElseThrow();
        eq(d.nodeId(), 42, "save node"); eq(d.stack(), List.of(7, 9), "save stack"); eq(d.vars().get("name"), "Анна", "save unicode vars");
        check(st.readSlot(4).isEmpty(), "empty slot");
        Files.writeString(tmp.resolve("saves/slot-5.json"), "{broken"); check(st.readSlot(5).isEmpty(), "corrupt save is ignored, not fatal");

        Path legacyDir = Files.createTempDirectory("doki-persistent-legacy");
        Files.writeString(legacyDir.resolve("persistent.json"), Json.write(Map.of("legacy_seen_cg", true)));
        DDLCStorage legacy = new DDLCStorage(legacyDir);
        eq(legacy.loadPersistent().get("legacy_seen_cg"), true, "persistent data from the old root path remains readable");
        legacy.savePersistent(legacy.loadPersistent());
        check(Files.isRegularFile(legacyDir.resolve("saves/persistent.json")),
                "persistent data migrates to the saves directory on the next write");
    }


    // ---------------------------------------------------------------- составные изображения (этап 1)
    static final class Recording implements RenderBackend {
        final Map<String, int[]> sizes = new HashMap<>(); final List<String> draws = new ArrayList<>();
        final List<String> textDraws = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        final List<Integer> fillColors = new ArrayList<>();
        final List<Integer> textColors = new ArrayList<>();
        final List<Float> imageAlphas = new ArrayList<>();
        final List<String> compositeDraws = new ArrayList<>();
        boolean bakeComposites;
        public int width() { return 1280; } public int height() { return 720; }
        public void fill(int a, int b, int c, int d, int col) { fillColors.add(col); events.add("fill:" + Integer.toHexString(col)); }
        public boolean image(String k, float x, float y, float w, float h, float al) {
            String draw = k + "@" + Math.round(x) + "," + Math.round(y) + " " + Math.round(w) + "x" + Math.round(h);
            draws.add(draw); imageAlphas.add(al); events.add("image:" + draw); return true;
        }
        @Override public boolean imageWithAlphaTexture(String k, float x, float y, float w, float h, float al) {
            String draw = k + "@" + Math.round(x) + "," + Math.round(y) + " " + Math.round(w) + "x" + Math.round(h);
            draws.add(draw); imageAlphas.add(al); events.add("alpha-image:" + draw); return true;
        }
        public int[] imageSize(String k) { return sizes.get(k); }
        @Override public boolean imageComposite(List<ImageSource.Layer> layers, int canvasWidth, int canvasHeight,
                                                float x, float y, float width, float height, float alpha) {
            if (!bakeComposites) return false;
            compositeDraws.add(canvasWidth + "x" + canvasHeight + ":" + layers.size() + " layers");
            return true;
        }
        public void text(String s, float x, float y, float sz, int c, boolean b, boolean i, boolean sh) {
            String draw = s + "@" + Math.round(x) + "," + Math.round(y);
            textDraws.add(draw); textColors.add(c); events.add("text:" + draw);
        }
        public float textWidth(String s, float sz, boolean b, boolean i) { return s.length() * sz * 0.5f; }
    }

    static void testComposite() {
        // ConditionSwitch keeps conditions lazy and re-evaluates them when its image is shown.
        RenPyVariables switchVars = new RenPyVariables();
        switchVars.vars.put("use_alternate_condition_switch_test", Boolean.FALSE);
        Object switchValue = switchVars.eval("ConditionSwitch('use_alternate_condition_switch_test', 'alternate.png', 'True', 'default.png', predict_all=False)");
        check(switchValue instanceof ImageValue.ConditionSwitch, "ConditionSwitch creates a conditional image value");
        ImageValue.ConditionSwitch conditional = (ImageValue.ConditionSwitch) switchValue;
        eq(conditional.select(), "default.png", "ConditionSwitch chooses the first true branch");
        switchVars.vars.put("use_alternate_condition_switch_test", Boolean.TRUE);
        eq(conditional.select(), "alternate.png", "ConditionSwitch reevaluates conditions after variables change");
        throwsRenPy(() -> switchVars.eval("ConditionSwitch('True')"), "ConditionSwitch rejects an incomplete pair", "even number");

        // разбор: LiveComposite, im.Composite, размер None
        RenPyVariables v = new RenPyVariables(); Rec host = new Rec(); List<Object> defined = new ArrayList<>();
        Rec capture = new Rec() { @Override public void defineImage(List<String> n, Object val) { defined.add(val); } };
        run("image a one = LiveComposite((100, 200), (0, 0), \"base.png\", (50, 100), \"face.png\")\n"
          + "image a two = im.Composite(None, (5, 6), im.Image(\"x.png\"))\nlabel start:\n    return\n", capture, v, 0);
        ImageValue.Composite c1 = (ImageValue.Composite) defined.get(0), c2 = (ImageValue.Composite) defined.get(1);
        check(c1.w() == 100 && c1.h() == 200 && c1.layers().size() == 2 && c1.layers().get(1).x() == 50 && c1.layers().get(1).path().equals("face.png"), "LiveComposite parsed");
        check(c2.w() == 0 && c2.layers().get(0).y() == 6 && c2.layers().get(0).path().equals("x.png"), "im.Composite with size None");
        throwsRenPy(() -> run("image a bad = LiveComposite((10, 10), (0, 0))\nlabel start:\n    return\n", new Rec(), new RenPyVariables(), 0), "composite needs pairs", "pairs");
        throwsRenPy(() -> run("image a bad = LiveComposite((10, 10))\nlabel start:\n    return\n", new Rec(), new RenPyVariables(), 0), "composite needs a layer", "at least one layer");

        // отрисовка: слои масштабируются вместе с zoom и позицией спрайта
        Recording rb = new Recording(); rb.sizes.put("base.png", new int[]{100, 200}); rb.sizes.put("face.png", new int[]{10, 20});
        SceneState sc = new SceneState();
        Sprite sp = new Sprite("a", List.of("a", "one"), ImageSource.composite(100, 200, List.of(new ImageSource.Layer(0, 0, "base.png"), new ImageSource.Layer(50, 100, "face.png"))), false,
                new Transform().with("xalign", 0.0).with("yalign", 0.0).with("zoom", 2.0));
        sc.show(sp); sc.commit();
        new DDLCCharacterRenderer().render(rb, Stage.fit(1280, 720, 1280, 720), sc);
        eq(rb.draws, List.of("base.png@0,0 200x400", "face.png@100,200 20x40"), "composite layers scale with zoom");
        // тот же спрайт на экране в 2 раза меньше (масштабирование под разрешение)
        rb.draws.clear();
        new DDLCCharacterRenderer().render(rb, Stage.fit(640, 360, 1280, 720), sc);
        eq(rb.draws, List.of("base.png@0,0 100x200", "face.png@50,100 10x20"), "composite scales with the screen");
        // размер None берётся у первого слоя; отсутствующий слой пропускается
        rb.draws.clear(); rb.sizes.remove("face.png");
        Sprite sp2 = new Sprite("b", List.of("b"), ImageSource.composite(0, 0, List.of(new ImageSource.Layer(0, 0, "base.png"), new ImageSource.Layer(1, 1, "face.png"))), false, new Transform().with("xalign", 0.0).with("yalign", 0.0));
        SceneState sc2 = new SceneState(); sc2.show(sp2); sc2.commit();
        new DDLCCharacterRenderer().render(rb, Stage.fit(1280, 720, 1280, 720), sc2);
        eq(rb.draws, List.of("base.png@0,0 100x200"), "size from first layer, missing layer skipped");
        // Character poses are submitted as one native 960x960 image before GPU scaling.
        Recording baked = new Recording(); baked.bakeComposites = true;
        ImageSource yuriPose = ImageSource.composite(960, 960, List.of(
                new ImageSource.Layer(0, 0, "images/yuri/1l.png"),
                new ImageSource.Layer(0, 0, "images/yuri/1r.png"),
                new ImageSource.Layer(0, 0, "images/yuri/2l.png")));
        Composite.draw(baked, yuriPose, 100, 100, 480, 480, 1f);
        eq(baked.compositeDraws, List.of("960x960:3 layers"),
                "Yuri's split character pose is baked into one 960x960 texture before scaling");
        check(baked.draws.isEmpty(), "character composite rendering does not submit individual texture layers");

        // фон-композиция растягивается на сцену
        rb.draws.clear(); rb.sizes.put("face.png", new int[]{10, 20});
        SceneState sc3 = new SceneState();
        sc3.scene(new Sprite("bg", List.of("bg"), ImageSource.composite(640, 360, List.of(new ImageSource.Layer(0, 0, "base.png"))), true, new Transform())); sc3.commit();
        new DDLCBackgroundRenderer().render(rb, Stage.fit(1280, 720, 1280, 720), sc3);
        eq(rb.draws, List.of("base.png@0,0 200x400"), "composite background layer geometry");

        // xcenter / ycenter и правила слияния
        Transform.Placement p = new Transform().with("xcenter", 640L).with("ycenter", 360L).place(100, 100, 1280, 720, true);
        check(p.x() == 590 && p.y() == 310, "xcenter/ycenter place the image centre");
        Transform.Placement q = new Transform().with("xcenter", 0.5).with("ycenter", 1.0).place(200, 100, 1280, 720, true);
        check(q.x() == 540 && q.y() == 670, "fractional xcenter/ycenter");
        Transform left = new Transform().with("xalign", 0.0).with("yalign", 1.0);
        Transform merged = left.merged(new Transform().with("xcenter", 300L));
        check(merged.props.containsKey("xcenter") && !merged.props.containsKey("xalign") && merged.props.containsKey("yalign"), "xcenter replaces xalign, keeps y");
        check(!new Transform().with("xcenter", 1L).merged(new Transform().with("xalign", 1.0)).props.containsKey("xcenter"), "xalign replaces xcenter");

        // сквозной случай: transform с center, composite-изображение, show и композиция в SceneManager
        MemoryProvider mp = new MemoryProvider("t").put("images/base.png", PngWriter.encode(100, 200, new int[20000])).put("images/face.png", PngWriter.encode(10, 20, new int[200]));

        // The fixed Text displayable used by DDLC's console caret is rendered as
        // text with the displayable's own anchor/xpos/ypos, not as an image path.
        AudioMixer textMixer = new AudioMixer(new NullAudioBackend(), new VnSettings(), mp, x -> {});
        DDLCSceneManager textManager = new DDLCSceneManager(mp, textMixer, x -> {});
        Script textScript = new Script();
        new RenPyParser(textScript).parse("console.rpy",
                "image console_caret = Text(\">\", style=\"console_text\", anchor=(0, 0), xpos=5, ypos=10)\n"
              + "label start:\n    show console_caret\n    \"ready\"\n    return\n");
        textScript.finish();
        RenPyInterpreter textInterpreter = new RenPyInterpreter(textScript, new RenPyVariables(), textManager);
        textInterpreter.runInit(); textInterpreter.start("start"); textInterpreter.step();
        Sprite caret = textManager.scene.find("console_caret");
        check(caret != null && caret.source.isText() && caret.source.text().equals(">"),
                "Text displayable reaches the scene as fixed text content");
        Recording textBackend = new Recording();
        new DDLCCharacterRenderer().render(textBackend, Stage.fit(1280, 720, 1280, 720), textManager.scene);
        eq(textBackend.textDraws, List.of(">@5,10"), "Text displayable is drawn at its Ren'Py anchor and position");

        RenPyVariables consoleVars = new RenPyVariables();
        consoleVars.vars.put("consolehistory", new ArrayList<>(List.of("first line", "second line")));
        consoleVars.vars.put("text", "current command");
        DDLCSceneManager consoleManager = new DDLCSceneManager(mp, textMixer, x -> {}, consoleVars);
        consoleManager.show(List.of("console_bg"), null, null, null);
        consoleManager.show(List.of("console_text", "[text]"), null, null, null);
        Sprite consoleBackground = consoleManager.scene.find("console_bg");
        Sprite consoleText = consoleManager.scene.find("console_text");
        check(consoleBackground != null && consoleBackground.source.solid(),
                "console_bg resolves to a procedural translucent panel without an image file");
        check(consoleText != null && consoleText.source.isText()
                        && consoleText.source.text().contains("first line")
                        && consoleText.source.text().contains("second line")
                        && consoleText.source.text().contains("current command")
                        && "console_text".equals(consoleText.source.style()),
                "console_text renders consolehistory plus interpolated current text as a mono displayable");
        check(consoleText.transform.props.get("xpos") instanceof Number x && x.intValue() == 15
                        && consoleText.transform.props.get("ypos") instanceof Number y && y.intValue() == 15,
                "console_text is placed at the requested 15x15 inset");

        consoleVars.vars.put("username", "Monika");
        Script parameterizedScript = new Script();
        new RenPyParser(parameterizedScript).parse("parameterized-text.rpy", """
image console_text = ParameterizedText(size=15, color="#ffffff", xpos=15, ypos=15)
image hint_text = ParameterizedText(style="small", size=18, color="#ffffff", xpos=40, ypos=30)
label start:
    show console_text "Typed by [username]"
    show hint_text "Generic [username]"
    return
""");
        parameterizedScript.finish();
        RenPyInterpreter parameterizedInterpreter = new RenPyInterpreter(parameterizedScript, consoleVars, consoleManager);
        parameterizedInterpreter.runInit();
        parameterizedInterpreter.start("start");
        check(parameterizedInterpreter.step() instanceof Interaction.End,
                "a show-time ParameterizedText literal is parsed without skipping the display command");
        Sprite dynamicConsoleText = consoleManager.scene.find("console_text");
        check(dynamicConsoleText != null && dynamicConsoleText.source.isText()
                        && "Typed by Monika".equals(dynamicConsoleText.source.text())
                        && "console_text".equals(dynamicConsoleText.source.style()),
                "show console_text interpolates variables and draws the procedural console text");
        check(dynamicConsoleText.transform.props.get("xpos") instanceof Number px && px.intValue() == 15
                        && dynamicConsoleText.transform.props.get("ypos") instanceof Number py && py.intValue() == 15,
                "show-time ParameterizedText preserves the displayable's top-left inset");

        Sprite genericParameterizedText = consoleManager.scene.find("hint_text");
        check(genericParameterizedText != null && genericParameterizedText.source.isText()
                        && "Generic Monika".equals(genericParameterizedText.source.text())
                        && "small".equals(genericParameterizedText.source.style())
                        && genericParameterizedText.transform.props.get("xpos") instanceof Number gx && gx.intValue() == 40,
                "any named ParameterizedText displayable accepts show-time text and keeps its style/placement");

        AudioMixer mixer = new AudioMixer(new NullAudioBackend(), new VnSettings(), mp, x -> {});
        List<String> logs = new ArrayList<>();
        DDLCSceneManager mgr = new DDLCSceneManager(mp, mixer, logs::add);
        Script script = new Script();
        new RenPyParser(script).parse("c.rpy", "image k idle = LiveComposite((100, 200), (0, 0), \"base.png\", (40, 60), \"face.png\")\n"
                + "transform mid:\n    center (0.5, 1.0)\nlabel start:\n    show k idle at mid\n    \"hi\"\n    return\n");
        script.finish();
        RenPyInterpreter in = new RenPyInterpreter(script, new RenPyVariables(), mgr); in.runInit(); in.start("start"); in.step();
        Sprite shown = mgr.scene.find("k");
        check(shown != null && shown.source.composite() && shown.source.layers().get(1).path().equals("images/face.png"), "composite resolved through images/ prefix");
        check(shown.transform.props.containsKey("xcenter") && shown.transform.props.containsKey("ycenter"), "ATL center pair parsed");
        Recording r3 = new Recording(); r3.sizes.put("images/base.png", new int[]{100, 200}); r3.sizes.put("images/face.png", new int[]{10, 20});
        new DDLCCharacterRenderer().render(r3, Stage.fit(1280, 720, 1280, 720), mgr.scene);
        eq(r3.draws, List.of("images/base.png@590,620 100x200", "images/face.png@630,680 10x20"), "end-to-end composite sprite position");
        check(logs.isEmpty(), "no warnings: " + logs);

        // End-to-end ConditionSwitch selection through image definition and SceneManager.
        RenPyVariables switchRuntime = new RenPyVariables();
        switchRuntime.vars.put("switch_flag", Boolean.TRUE);
        DDLCSceneManager switchMgr = new DDLCSceneManager(mp,
                new AudioMixer(new NullAudioBackend(), new VnSettings(), mp, x -> {}), x -> {});
        Script switchScript = new Script();
        new RenPyParser(switchScript).parse("condition.rpy",
                "image cg conditional = ConditionSwitch('switch_flag', 'base.png', 'True', 'face.png')\n"
              + "label start:\n    show cg conditional\n    \"first\"\n    $ switch_flag = False\n    show cg conditional\n    \"second\"\n    return\n");
        switchScript.finish();
        RenPyInterpreter switchInterpreter = new RenPyInterpreter(switchScript, switchRuntime, switchMgr);
        switchInterpreter.runInit(); switchInterpreter.start("start"); switchInterpreter.step();
        Sprite firstSwitchSprite = switchMgr.scene.find("cg");
        check(firstSwitchSprite != null && firstSwitchSprite.source.path().equals("images/base.png"),
                "ConditionSwitch resolves the first matching image branch through SceneManager");
        switchInterpreter.step();
        Sprite secondSwitchSprite = switchMgr.scene.find("cg");
        check(secondSwitchSprite != null && secondSwitchSprite.source.path().equals("images/face.png"),
                "ConditionSwitch re-evaluates after a later script variable change and re-show");

        // сохранение/загрузка сцены с композицией
        List<Object> snap = mgr.snapshot(); mgr.restore(snap);
        check(mgr.scene.find("k") != null && mgr.scene.find("k").source.composite(), "composite sprite survives save/restore");
    }


    // ---------------------------------------------------------------- анимированный ATL (этап 2)
    static Map<String, AtlProgram> compileAtl(String src, List<String> warnings) {
        Map<String, AtlProgram> progs = new LinkedHashMap<>();
        Rec host = new Rec() { @Override public void defineAnimatedTransform(String n, AtlProgram p) { progs.put(n, p); } };
        Script sc = new Script(); new RenPyParser(sc).parse("atl.rpy", src); sc.finish();
        new RenPyInterpreter(sc, new RenPyVariables(), host).runInit();
        warnings.addAll(sc.warnings);
        return progs;
    }
    static boolean near(Object v, double expected, double eps) { return v instanceof Number n && Math.abs(n.doubleValue() - expected) <= eps; }

    static void testAtl() {
        for (String[] sample : List.of(
                // Ren'Py: easein_* decelerates (ends softly), easeout_* accelerates (starts softly).
                new String[]{"easein_quad", "0.75"},
                new String[]{"easeout_quad", "0.25"},
                new String[]{"easein_quint", "0.96875"},
                new String[]{"easeout_quint", "0.03125"})) {
            AtlProgram easing = AtlProgram.compile(
                    List.of(new AtlStmt.Interp(sample[0], new Expr.Lit(1.0), Map.of("xalign", new Expr.Lit(1.0)))),
                    expression -> ((Expr.Lit) expression).value());
            double actual = ((Number) easing.evaluate(0.5).get("xalign")).doubleValue();
            check(Math.abs(actual - Double.parseDouble(sample[1])) < 0.00001, "ATL " + sample[0] + " warper");
        }
        List<String> warn = new ArrayList<>();
        Map<String, AtlProgram> p = compileAtl("""
transform slide:
    xalign 0.0
    linear 2.0 xalign 1.0
transform eases:
    ease 1.0 yoffset 100
transform ein:
    easein 1.0 yoffset 100
transform eout:
    easeout 1.0 yoffset 100
transform bob:
    yoffset 0
    linear 1.0 yoffset -10
    linear 1.0 yoffset 0
    repeat
transform twice:
    linear 1.0 xoffset 10
    linear 1.0 xoffset 0
    repeat 2
transform wobble:
    parallel:
        linear 1.0 xoffset 10
    parallel:
        linear 2.0 yoffset 20
transform moving:
    linear 1.0 pos (100, 200)
transform waits:
    alpha 0.0
    pause 1.0
    linear 1.0 alpha 1.0
transform multi:
    linear 1.0 xalign 1.0 yalign 0.5 zoom 2.0
transform grouped:
    block:
        linear 1.0 xoffset 10
        repeat 2
    linear 1.0 yoffset 5
""", warn);
        AtlProgram s = p.get("slide");
        Map<String, Object> initial = new LinkedHashMap<>();
        initial.put("xpos", 0.2); initial.put("zoom", 0.5);
        AtlProgram fromExisting = AtlProgram.compile(List.of(new AtlStmt.Interp("linear", new Expr.Lit(1.0),
                Map.of("xpos", new Expr.Lit(1.0), "zoom", new Expr.Lit(1.0)))),
                expression -> ((Expr.Lit) expression).value());
        Map<String, Object> midpoint = fromExisting.evaluate(0.5, initial);
        check(near(midpoint.get("xpos"), 0.6, 1e-9) && near(midpoint.get("zoom"), 0.75, 1e-9),
                "ATL linear interpolation begins from the displayable's existing xpos/zoom properties");
        AtlProgram easeFromExisting = AtlProgram.compile(List.of(new AtlStmt.Interp("ease", new Expr.Lit(1.0),
                Map.of("xpos", new Expr.Lit(1.0)))), expression -> ((Expr.Lit) expression).value());
        check(near(easeFromExisting.evaluate(0.5, Map.of("xpos", 0.2)).get("xpos"), 0.6, 1e-9),
                "ATL ease interpolation uses the actual initial position at its midpoint");
        check(near(s.evaluate(0).get("xalign"), 0.0, 1e-9) && near(s.evaluate(1).get("xalign"), 0.5, 1e-9) && near(s.evaluate(2).get("xalign"), 1.0, 1e-9) && near(s.evaluate(99).get("xalign"), 1.0, 1e-9), "linear interpolation + clamps after end");
        eq(p.get("eases").evaluate(0.5).get("yoffset"), 50L, "ease midpoint");
        eq(p.get("eases").evaluate(0.25).get("yoffset"), 15L, "ease quarter (integer pixels)");
        eq(p.get("ein").evaluate(0.5).get("yoffset"), 71L, "easein midpoint");
        eq(p.get("eout").evaluate(0.5).get("yoffset"), 29L, "easeout midpoint");
        AtlProgram bob = p.get("bob");
        check(near(bob.evaluate(0.5).get("yoffset"), -5, 1e-9) && near(bob.evaluate(1.0).get("yoffset"), -10, 1e-9) && near(bob.evaluate(1.5).get("yoffset"), -5, 1e-9), "first cycle of an infinite repeat");
        check(near(bob.evaluate(2.5).get("yoffset"), -5, 1e-9) && near(bob.evaluate(3.0).get("yoffset"), -10, 1e-9) && near(bob.evaluate(1002.5).get("yoffset"), -5, 1e-6), "infinite repeat keeps cycling (also far in the future)");
        check(Double.isInfinite(bob.duration()) && !bob.isStatic(), "infinite duration reported");
        AtlProgram two = p.get("twice");
        check(near(two.evaluate(1.5).get("xoffset"), 5, 1e-9) && near(two.evaluate(2.5).get("xoffset"), 5, 1e-9) && near(two.evaluate(50).get("xoffset"), 0, 1e-9), "repeat 2 stops after two cycles");
        check(two.duration() == 4.0, "finite repeat duration");
        AtlProgram w = p.get("wobble");
        check(near(w.evaluate(1.0).get("xoffset"), 10, 1e-9) && near(w.evaluate(1.0).get("yoffset"), 10, 1e-9), "parallel branches run together");
        check(near(w.evaluate(5).get("xoffset"), 10, 1e-9) && near(w.evaluate(5).get("yoffset"), 20, 1e-9), "parallel finishes with the longest branch");
        AtlProgram m = p.get("moving");
        check(near(m.evaluate(0.5).get("xpos"), 50, 0.5) && near(m.evaluate(0.5).get("ypos"), 100, 0.5), "pos pair expands to xpos/ypos");
        AtlProgram wt = p.get("waits");
        check(near(wt.evaluate(0.5).get("alpha"), 0.0, 1e-9) && near(wt.evaluate(1.5).get("alpha"), 0.5, 1e-9) && near(wt.evaluate(3).get("alpha"), 1.0, 1e-9), "pause delays interpolation");
        AtlProgram mu = p.get("multi");
        check(near(mu.evaluate(0.5).get("xalign"), 0.5, 1e-9) && near(mu.evaluate(0.5).get("yalign"), 0.25, 1e-9) && near(mu.evaluate(0.5).get("zoom"), 1.5, 1e-9), "several properties in one interpolation (zoom starts at 1)");
        AtlProgram g = p.get("grouped");
        check(near(g.evaluate(0.5).get("xoffset"), 5, 1e-9) && near(g.evaluate(1.5).get("xoffset"), 10, 1e-9) && Objects.equals(g.evaluate(2.5).get("yoffset"), 3L) && near(g.evaluate(2.5).get("xoffset"), 10, 1e-9), "block with repeat (2nd pass 10->10), then continues; int targets round to pixels");

        // предупреждения вместо падения; ошибки с номерами строк
        List<String> w2 = new ArrayList<>();
        Map<String, AtlProgram> q = compileAtl("transform odd:\n    linear 1.0 xalign 1.0\n    function foo\n    linear 1.0 crop (0, 0, 1, 1)\n    on hide:\n        linear 1 alpha 0\n", w2);
        check(q.containsKey("odd") && w2.size() == 3 && w2.get(0).contains("function"), "unsupported ATL is skipped with warnings: " + w2);
        throwsRenPy(() -> compileAtl("transform bad:\n    repeat\n    linear 1.0 xalign 1.0\n", new ArrayList<>()), "repeat must be last", "atl.rpy:2");
        throwsRenPy(() -> compileAtl("transform bad:\n    linear 1.0\n", new ArrayList<>()), "interpolation needs a property", "at least one property");
        throwsRenPy(() -> compileAtl("transform bad:\n    linear -1.0 xalign 1.0\n", new ArrayList<>()), "negative duration", "negative");
        // статический transform по-прежнему идёт старым путём
        Rec rec = new Rec(); run("transform st:\n    xalign 0.3\n    yalign 1.0\nlabel start:\n    return\n", rec, new RenPyVariables(), 0);
        check(rec.log.contains("transform st"), "static transform stays static");

        // в сцене: анимация идёт по часам сцены и не перезапускается при show без at
        MemoryProvider mp = new MemoryProvider("t").put("images/k.png", PngWriter.encode(100, 100, new int[10000]));
        DDLCSceneManager mgr = new DDLCSceneManager(mp, new AudioMixer(new NullAudioBackend(), new VnSettings(), mp, x -> {}), x -> {});
        Script sc = new Script();
        new RenPyParser(sc).parse("a.rpy", "image k a = \"k.png\"\nimage k b = \"k.png\"\ntransform slide:\n    xalign 0.0\n    yalign 0.0\n    linear 2.0 xalign 1.0\nlabel start:\n    show k a at slide\n    \"1\"\n    show k b\n    \"2\"\n    show k a at slide\n    \"3\"\n    return\n");
        sc.finish();
        RenPyInterpreter in = new RenPyInterpreter(sc, new RenPyVariables(), mgr); in.runInit(); in.start("start");
        Recording rb = new Recording(); rb.sizes.put("images/k.png", new int[]{100, 100}); Stage stg = Stage.fit(1280, 720, 1280, 720);
        in.step(); mgr.scene.commit();
        Sprite sp = mgr.scene.find("k"); check(sp.transform.animated(), "sprite got an animated transform");
        new DDLCCharacterRenderer().render(rb, stg, mgr.scene);
        eq(rb.draws.get(0), "images/k.png@0,0 100x100", "animation starts at the left edge");
        mgr.scene.tick(1.0); rb.draws.clear(); new DDLCCharacterRenderer().render(rb, stg, mgr.scene);
        eq(rb.draws.get(0), "images/k.png@590,0 100x100", "halfway after 1 second of scene time");
        in.step(); mgr.scene.commit(); mgr.scene.tick(0.5);      // show k b — без at: transform тот же, анимация идёт дальше
        rb.draws.clear(); new DDLCCharacterRenderer().render(rb, stg, mgr.scene);
        eq(rb.draws.get(0), "images/k.png@885,0 100x100", "attribute change keeps the animation running");
        in.step(); mgr.scene.commit();                          // show k a at slide — новый показ с at: перезапуск
        rb.draws.clear(); new DDLCCharacterRenderer().render(rb, stg, mgr.scene);
        eq(rb.draws.get(0), "images/k.png@0,0 100x100", "explicit 'at' restarts the animation");
        // сложение: статический left + анимированный bob
        Transform comb = new Transform().with("xalign", 0.0).with("yalign", 1.0).merged(Transform.animated(bob));
        Transform.Placement pl = comb.place(100, 100, 1280, 720, true, 1.0);
        check(pl.x() == 0 && pl.y() == 720 - 100 - 10, "static position + animated yoffset combine");
        // сохранение/загрузка сцены не теряет анимированный transform
        mgr.restore(mgr.snapshot()); check(mgr.scene.find("k").transform.animated(), "animated transform survives save/restore");
    }


    // ---------------------------------------------------------------- главное меню (этап 3)
    static void click(VnSession s, String label) { float[] c = s.menu().buttonCenter(label); check(c != null, "button exists: " + label); if (c != null) s.mousePressed(c[0], c[1], 0); }

    static final class Cap implements RenderBackend {
        final int w, h; final Map<String, int[]> sizes = new HashMap<>(); ResourceProvider res;
        final List<String> draws = new ArrayList<>(), texts = new ArrayList<>(), fontTexts = new ArrayList<>(), fontPositions = new ArrayList<>();
        final List<Float> fontSizes = new ArrayList<>();
        record OutlinedCall(String fontKey, String text, float sizePx, int fillArgb,
                            int outlineArgb, float outlineWidthPx, boolean bold) {}
        final List<OutlinedCall> outlinedCalls = new ArrayList<>();
        final List<Integer> fillColors = new ArrayList<>(); int fills;
        Cap(int w, int h) { this.w = w; this.h = h; }
        public int width() { return w; } public int height() { return h; }
        public void fill(int a, int b, int c, int d, int col) { fills++; fillColors.add(col); }
        public boolean image(String k, float x, float y, float iw, float ih, float al) { draws.add(k + "@" + Math.round(x) + "," + Math.round(y) + " " + Math.round(iw) + "x" + Math.round(ih)); return true; }
        public int[] imageSize(String k) { if (sizes.containsKey(k)) return sizes.get(k); return res == null ? null : res.read(k).map(ImageCodec::pngSize).orElse(null); }
        public void text(String t, float x, float y, float sz, int c, boolean b, boolean i, boolean sh) { texts.add(t); }
        public float textWidth(String t, float sz, boolean b, boolean i) { return t.length() * sz * 0.5f; }
        public void textWithFont(String key, String t, float x, float y, float sz, int c, boolean b, boolean i, boolean sh) {
            fontTexts.add(key + "|" + t);
            fontPositions.add(key + "|" + t + "@" + Math.round(x) + "," + Math.round(y));
            fontSizes.add(sz);
        }
        @Override public void textOutlinedWithFont(String key, String t, float x, float y, float sz,
                                                   int fill, int outline, boolean b, boolean i,
                                                   float alpha, float outlineWidth) {
            outlinedCalls.add(new OutlinedCall(key, t, sz, fill, outline, outlineWidth, b));
            fontTexts.add(key + "|" + t);
            fontPositions.add(key + "|" + t + "@" + Math.round(x) + "," + Math.round(y));
            fontSizes.add(sz);
        }
        public float textWidthWithFont(String key, String t, float sz, boolean b, boolean i) { return textWidth(t, sz, b, i); }
        void clear() { draws.clear(); texts.clear(); fontTexts.clear(); fontPositions.clear(); fontSizes.clear(); outlinedCalls.clear(); fillColors.clear(); fills = 0; }
    }
    static final class MenuProbe implements DDLCMenu.Listener, DDLCMenu.SlotProvider {
        boolean newGame, quit; int loaded = -1;
        public void newGame() { newGame = true; } public void load(int s) { loaded = s; } public void save(int s) { }
        boolean returnedToMinecraft;
        public void resume() { } public void toMain() { } public void quit() { quit = true; }
        public void returnToMinecraft() { returnedToMinecraft = true; }
        public void settingsChanged() { }
        public int slotCount() { return 9; } public DDLCMenu.SlotInfo info(int s) { return new DDLCMenu.SlotInfo(true, "", ""); }
    }

    static void testMenuTheme() {
        MenuTheme t = MenuThemeLoader.parse("{\"bgColor\":\"#102030\",\"background\":{\"image\":\"a.png\",\"mode\":\"tile\"},"
                + "\"layers\":[{\"image\":\"b.png\",\"anchorX\":\"right\",\"anchorY\":\"bottom\",\"x\":-10,\"w\":200}],"
                + "\"buttons\":{\"style\":\"box\",\"x\":5,\"y\":6,\"spacing\":70,\"size\":30,\"color\":\"#fff\"}}");
        check(t.bgColor() == 0xFF102030 && t.background().mode().equals("tile") && t.layers().size() == 1 && t.layers().get(0).anchorX().equals("right"), "theme parsed");
        check(t.buttons().style().equals("box") && t.buttons().spacing() == 70 && t.buttons().color() == 0xFFFFFFFF && t.buttons().hover() == MenuTheme.defaults().buttons().hover(), "buttons parsed, defaults filled in");
        check(MenuThemeLoader.parse("{}").layers().isEmpty() && MenuThemeLoader.parse("{}").background() == null, "empty theme = defaults");
        for (String bad : new String[]{"{\"background\":{\"image\":\"a.png\",\"mode\":\"zoom\"}}", "{\"bgColor\":\"red\"}", "{\"layers\":[{\"anchorX\":\"left\"}]}",
                "{\"layers\":[{\"image\":\"a.png\",\"anchorX\":\"mid\"}]}", "{\"buttons\":{\"style\":\"round\"}}", "{\"buttons\":{\"size\":1}}", "{broken"}) {
            try { MenuThemeLoader.parse(bad); check(false, "invalid theme rejected: " + bad); } catch (RuntimeException e) { check(true, ""); }
        }
        MenuTheme ex = MenuThemeLoader.parse(MenuThemeLoader.exampleJson());
        check(ex.background() != null && ex.background().mode().equals("menu") && ex.logo().equals("gui/logo.png")
                && ex.characters().size() == 4 && ex.animation().particleCount() == 20
                && ex.characters().get(0).centerX() == 600f && ex.characters().get(3).height() == 1080f,
                "example theme contains main-menu placements and timeline settings");
        MemoryProvider localMenu = new MemoryProvider("rpa:images.rpa")
                .put("gui/menu_bg_m.png", new byte[]{1})
                .put("gui/menu_bg.png", new byte[]{1})
                .put("gui/overlay/main_menu.png", new byte[]{1})
                .put("gui/logo.png", new byte[]{1})
                .put("gui/menu_particle.png", new byte[]{1})
                .put("gui/menu_art_s.png", new byte[]{1})
                .put("gui/menu_art_n.png", new byte[]{1})
                .put("gui/menu_art_y.png", new byte[]{1})
                .put("gui/menu_art_m.png", new byte[]{1})
                .put("gui/font/aller_rg.ttf", new byte[]{1})
                .put("bgm/1.ogg", new byte[]{1})
                .put("gui/sfx/hover.ogg", new byte[]{1})
                .put("gui/sfx/select.ogg", new byte[]{1});
        MenuTheme localTheme = MenuThemeLoader.load(localMenu, x -> {});
        check(localTheme.background().image().equals("gui/menu_bg.png")
                && localTheme.background().mode().equals("menu") && localTheme.layers().size() == 1
                && localTheme.characters().size() == 4 && localTheme.logo().equals("gui/logo.png")
                && localTheme.font().equals("gui/font/aller_rg.ttf"),
                "automatic DDLC theme selects the regular title background and local overlay");
        check(localTheme.characters().get(0).image().equals("gui/menu_art_y.png")
                && localTheme.characters().get(1).image().equals("gui/menu_art_n.png")
                && localTheme.characters().get(2).image().equals("gui/menu_art_s.png")
                && localTheme.characters().get(3).image().equals("gui/menu_art_m.png"),
                "automatic menu art draws back-to-front Yuri, Natsuki, Sayori, Monika");
        DDLCMenu orderMenu = new DDLCMenu(new MenuProbe(), new MenuProbe(), new VnSettings());
        orderMenu.setTheme(localTheme); orderMenu.update(4.0);
        Cap orderCap = new Cap(1280, 720);
        for (String path : List.of("gui/menu_bg.png", "gui/overlay/main_menu.png", "gui/logo.png",
                "gui/menu_art_y.png", "gui/menu_art_n.png", "gui/menu_art_s.png", "gui/menu_art_m.png"))
            orderCap.sizes.put(path, new int[]{1280, 720});
        orderMenu.render(orderCap, Stage.fit(1280, 720, 1280, 720));
        List<String> renderedCharacterOrder = orderCap.draws.stream()
                .filter(d -> d.startsWith("gui/menu_art_"))
                .map(d -> d.substring(0, d.indexOf('@'))).toList();
        eq(renderedCharacterOrder, List.of("gui/menu_art_y.png", "gui/menu_art_n.png",
                "gui/menu_art_s.png", "gui/menu_art_m.png"),
                "DDLCMenu paints character sprites in strict back-to-front overlap order");
        check(localTheme.characters().stream().allMatch(a -> Math.abs(a.delay() - 1.0f) < 0.001f
                    && Math.abs(a.duration() - 1.0f) < 0.001f)
                && Math.abs(localTheme.animation().logoDelay() - 1.35f) < 0.001f
                && Math.abs(localTheme.animation().logoDelay() + localTheme.animation().logoDuration() - 2.55f) < 0.001f
                && Math.abs(localTheme.animation().buttonsDelay() - 0.55f) < 0.001f
                && Math.abs(localTheme.animation().characterSettleDelay() - 0.40f) < 0.001f
                && Math.abs(localTheme.animation().characterSettleDuration() - 0.90f) < 0.001f
                && localTheme.animation().buttonsDelay() + 4 * localTheme.animation().buttonStagger()
                    + localTheme.animation().buttonDuration() <= 1.20f,
                "DDLC menu art, logo and button entrances use their staggered reference timings");
        MenuProbe fontProbe = new MenuProbe();
        DDLCMenu fontMenu = new DDLCMenu(fontProbe, fontProbe, new VnSettings());
        fontMenu.setTheme(localTheme);
        Cap fontCap = new Cap(1280, 720);
        fontMenu.render(fontCap, Stage.fit(1280, 720, 1280, 720));
        check(List.of("New Game", "Load Game", "Settings", "Minecraft", "Quit").stream()
                        .allMatch(label -> fontCap.fontTexts.contains("gui/font/aller_bd.ttf|" + label)),
                "main-menu labels use Aller Bold (with a local Regular fallback) and expose Minecraft instead of Help");
        check(Math.abs(StartupIntroRenderer.TEAM_CARD_END_SECONDS - 2.75) < 0.001
                && Math.abs(StartupIntroRenderer.WARNING_CARD_START_SECONDS - 3.10) < 0.001
                && Math.abs(StartupIntroRenderer.WARNING_CARD_END_SECONDS - 5.85) < 0.001
                && Math.abs(StartupIntroRenderer.MENU_START_SECONDS - 6.10) < 0.001
                && Math.abs(StartupIntroRenderer.MENU_DROP_SECONDS - 2.75) < 0.001
                && Math.abs(StartupIntroRenderer.DURATION_SECONDS - 8.85) < 0.001,
                "startup cards and menu entrance follow the supplied capture (8.85 seconds)");
        Cap startupCap = new Cap(1280, 720);
        Stage startupStage = Stage.fit(1280, 720, 1280, 720);
        startupCap.sizes.put("images/bg/splash.png", new int[]{1280, 720});
        StartupIntroRenderer.render(startupCap, startupStage, 1.0, "gui/font/aller_rg.ttf");
        check(startupCap.draws.contains("images/bg/splash.png@0,0 1280x720"),
                "startup draws the actual indexed DDLC splash at native virtual size");
        startupCap.clear();
        startupCap.sizes.clear();
        StartupIntroRenderer.render(startupCap, startupStage, 1.0, "gui/font/aller_rg.ttf");
        check(startupCap.fontTexts.contains("gui/font/aller_rg.ttf|TEAM SALVATO"),
                "Team Salvato splash fallback uses the local DDLC font when available");
        startupCap.clear();
        StartupIntroRenderer.render(startupCap, startupStage, 2.90, null);
        check(!startupCap.texts.contains("TEAM SALVATO")
                && !startupCap.texts.contains("This game is not suitable for children"),
                "short white gap separates the splash and content warning");
        startupCap.clear();
        StartupIntroRenderer.render(startupCap, startupStage, 3.40, "gui/font/aller_rg.ttf");
        check(startupCap.fontTexts.contains("gui/font/aller_rg.ttf|This game is not suitable for children")
                && startupCap.fontTexts.contains("gui/font/aller_rg.ttf|or those who are easily disturbed."),
                "content warning uses the local DDLC Aller font instead of Minecraft's font");
        startupCap.clear();
        StartupIntroRenderer.render(startupCap, startupStage, 6.00, null);
        check(!startupCap.texts.contains("This game is not suitable for children"),
                "content warning has faded before the menu transition");
        check(localTheme.music().equals("bgm/1.ogg") && localTheme.hoverSound().equals("gui/sfx/hover.ogg")
                && localTheme.selectSound().equals("gui/sfx/select.ogg"), "menu audio paths are resolved through local resources");
        String menuReport = MenuResourceInspector.inspect(localMenu);
        check(menuReport.contains("[MENU IMAGES]") && menuReport.contains("gui/menu_bg.png")
                && menuReport.contains("[COMPILED MENU SCRIPT STRINGS"), "menu inspector reports real resource metadata without extraction");
        List<String> logs = new ArrayList<>();
        MemoryProvider bad = new MemoryProvider("m").put("menu-theme.json", "{\"buttons\":{\"style\":\"round\"}}".getBytes(StandardCharsets.UTF_8));
        check(MenuThemeLoader.load(bad, logs::add).equals(MenuTheme.defaults()) && logs.size() == 1 && logs.get(0).contains("invalid"), "broken theme file falls back and logs");
        MemoryProvider good = new MemoryProvider("m").put("dokicraft/menu-theme.json", MenuThemeLoader.exampleJson().getBytes(StandardCharsets.UTF_8));
        check(MenuThemeLoader.load(good, x -> {}).background() != null, "theme found in dokicraft/ subfolder");
    }

    static void testMenuRender() {
        MenuProbe probe = new MenuProbe(); VnSettings set = new VnSettings(); DDLCMenu menu = new DDLCMenu(probe, probe, set);
        Cap cap = new Cap(1280, 720); Stage st = Stage.fit(1280, 720, 1280, 720);
        menu.render(cap, st);
        check(cap.texts.containsAll(List.of("New Game", "Load Game", "Settings", "Minecraft", "Quit", "DokiCraft")) && cap.draws.isEmpty() && cap.fills > 20, "built-in menu: all five buttons, procedural art, no images");
        eq(menu.buttonLabels(), List.of("New Game", "Load Game", "Settings", "Minecraft", "Quit"), "button order");
        menu.show(DDLCMenu.Screen.PAUSE);
        check(menu.buttonLabels().contains("Minecraft") && !menu.buttonLabels().contains("Help"),
                "pause menu offers Minecraft and no longer exposes the unused Help button");
        float[] minecraftButton = menu.buttonCenter("Minecraft");
        menu.press(st, minecraftButton[0], minecraftButton[1]);
        check(probe.returnedToMinecraft, "Minecraft menu action reaches the runtime listener");
        menu.show(DDLCMenu.Screen.MAIN);
        menu.setActTwo(true); menu.setGlitchNewGame(true); menu.update(0.6);
        String glitchLabel = menu.buttonLabels().get(0);
        check(glitchLabel.length() == 12 && !glitchLabel.equals("New Game"),
                "Act 2 New Game label is replaced by a dynamic 12-character glitch string");
        menu.setGlitchNewGame(false); menu.setActTwo(false); menu.show(DDLCMenu.Screen.MAIN);
        menu.setStatus("OggS".repeat(4000) + "\u0000\nRuntime error");
        cap.clear(); menu.render(cap, st);
        String boundedStatus = cap.texts.stream().filter(t -> t.startsWith("OggS")).findFirst().orElse("");
        check(boundedStatus.codePointCount(0, boundedStatus.length()) <= 513
                        && boundedStatus.indexOf('\u0000') < 0 && boundedStatus.endsWith("…"),
                "menu status strips control bytes and truncates oversized runtime errors before rendering");
        menu.setStatus("");

        cap.sizes.put("bg.png", new int[]{1280, 720});
        menu.setTheme(new MenuTheme(0xFF000000, new MenuTheme.Background("bg.png", "cover"), List.of(), MenuTheme.defaults().buttons()));
        cap.clear(); menu.render(new CapView(cap), Stage.fit(1920, 1080, 1280, 720)); 
        eq(cap.draws, List.of("bg.png@0,0 1920x1080"), "cover: 16:9 screen");
        cap.clear(); Cap wide = new Cap(2560, 1080); wide.sizes.putAll(cap.sizes); menu.render(wide, Stage.fit(2560, 1080, 1280, 720));
        eq(wide.draws, List.of("bg.png@0,-180 2560x1440"), "cover: ultra-wide screen crops instead of leaving bars");
        Cap lb = new Cap(1600, 720); lb.sizes.putAll(cap.sizes); menu.setTheme(new MenuTheme(0xFF000000, new MenuTheme.Background("bg.png", "stretch"), List.of(), MenuTheme.defaults().buttons()));
        menu.render(lb, Stage.fit(1600, 720, 1280, 720));
        eq(lb.draws, List.of("bg.png@160,0 1280x720"), "stretch: letterboxed in the scene");
        check(lb.fills >= 1, "letterbox bars are filled");
        Cap tile = new Cap(1280, 720); tile.sizes.put("t.png", new int[]{640, 360});
        menu.setTheme(new MenuTheme(0xFFFFFFFF, new MenuTheme.Background("t.png", "tile"), List.of(), MenuTheme.defaults().buttons()));
        menu.render(tile, Stage.fit(1280, 720, 1280, 720)); eq(tile.draws.size(), 4, "tile: 2x2 cells");

        Cap lay = new Cap(1280, 720); lay.sizes.put("hero.png", new int[]{400, 600});
        menu.setTheme(new MenuTheme(0xFFFFFFFF, null, List.of(new MenuTheme.Layer("hero.png", "right", "bottom", -50, 0, 0, 0)), MenuTheme.defaults().buttons()));
        menu.render(lay, Stage.fit(1280, 720, 1280, 720)); eq(lay.draws, List.of("hero.png@830,120 400x600"), "layer anchored bottom-right at natural size");
        lay.clear(); menu.setTheme(new MenuTheme(0xFFFFFFFF, null, List.of(new MenuTheme.Layer("hero.png", "right", "bottom", -50, 0, 200, 0)), MenuTheme.defaults().buttons()));
        menu.render(lay, Stage.fit(1280, 720, 1280, 720)); eq(lay.draws, List.of("hero.png@1030,420 200x300"), "layer width given: height keeps aspect");
        lay.clear(); menu.render(lay, Stage.fit(640, 360, 1280, 720)); 
        lay.clear(); Cap half = new Cap(640, 360); half.sizes.put("hero.png", new int[]{400, 600}); menu.render(half, Stage.fit(640, 360, 1280, 720));
        eq(half.draws, List.of("hero.png@515,210 100x150"), "layers scale with the screen");
        menu.show(DDLCMenu.Screen.SETTINGS); lay.clear(); menu.render(lay, Stage.fit(1280, 720, 1280, 720)); check(lay.draws.isEmpty(), "layers only on the main screen");
        menu.show(DDLCMenu.Screen.MAIN);
        Cap missing = new Cap(1280, 720);   // фон из темы недоступен -> встроенное оформление, без падений
        menu.setTheme(new MenuTheme(0xFFFFFFFF, new MenuTheme.Background("nope.png", "cover"), List.of(), MenuTheme.defaults().buttons()));
        menu.render(missing, Stage.fit(1280, 720, 1280, 720)); check(missing.draws.isEmpty() && missing.texts.contains("DokiCraft"), "missing theme image falls back to the built-in art");

        // Normal Act 2 menu keeps the pink DDLC presentation and colored M/N/Y art;
        // only Sayori's original slot is replaced by the real indexed break texture.
        MenuTheme actTwoTheme = new MenuTheme(0xFFFFFFFF,
                new MenuTheme.Background("gui/menu_bg.png", "menu"),
                List.of(new MenuTheme.Layer("gui/overlay/main_menu.png", "left", "top", 0, 0, 1280, 720)),
                new MenuTheme.Buttons("text", 70, 402, 49, 31, 0xFF704B68, 0xFFE45C98, 0xFFFFFFFF),
                "gui/logo.png", "gui/font/aller_rg.ttf", "bgm/1.ogg", "gui/sfx/hover.ogg", "gui/sfx/select.ogg",
                "gui/menu_particle.png",
                List.of(new MenuTheme.CharacterArt("gui/menu_art_y.png", 600, 659, 648, 0, 1, 0, 4),
                        new MenuTheme.CharacterArt("gui/menu_art_n.png", 750, 698, 626, 0, 1, 0, 4),
                        new MenuTheme.CharacterArt("gui/menu_art_s.png", 510, 867, 734, 0, 1, 0, 4),
                        new MenuTheme.CharacterArt("gui/menu_art_m.png", 1000, 1180, 1080, 0, 1, 0, 4)),
                MenuTheme.Animation.defaults());
        menu.setTheme(actTwoTheme);
        menu.setActTwo(true);
        menu.setGhostMenu(false);
        menu.show(DDLCMenu.Screen.MAIN);
        menu.update(3.0);
        Cap actTwo = new Cap(1280, 720);
        actTwo.sizes.put("gui/menu_bg.png", new int[]{1380, 1320});
        actTwo.sizes.put("gui/overlay/main_menu.png", new int[]{310, 720});
        actTwo.sizes.put("gui/logo.png", new int[]{400, 120});
        actTwo.sizes.put("gui/menu_art_y.png", new int[]{300, 600});
        actTwo.sizes.put("gui/menu_art_n.png", new int[]{300, 600});
        actTwo.sizes.put("gui/menu_art_s.png", new int[]{300, 600});
        actTwo.sizes.put("gui/menu_art_s_break.png", new int[]{300, 600});
        actTwo.sizes.put("gui/menu_art_m.png", new int[]{300, 600});
        actTwo.sizes.put("gui/menu_particle.png", new int[]{16, 16});
        menu.render(actTwo, Stage.fit(1280, 720, 1280, 720));
        List<String> actTwoText = new ArrayList<>(actTwo.texts);
        actTwoText.addAll(actTwo.fontTexts);
        check(actTwo.draws.stream().anyMatch(x -> x.startsWith("gui/menu_bg.png@"))
                        && actTwo.draws.stream().anyMatch(x -> x.startsWith("gui/overlay/main_menu.png@"))
                        && actTwo.draws.stream().anyMatch(x -> x.startsWith("gui/logo.png@"))
                        && actTwo.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_m.png@"))
                        && actTwo.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_n.png@"))
                        && actTwo.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_y.png@"))
                        && actTwo.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_s_break.png@"))
                        && actTwo.draws.stream().noneMatch(x -> x.contains("splash-glitch") || x.contains("menu_art_ghost")
                                || x.startsWith("gui/menu_art_s.png@"))
                        && actTwoText.stream().allMatch(t -> List.of("New Game", "Load Game", "Settings", "Minecraft", "Quit")
                                .stream().anyMatch(t::contains)),
                "normal Act 2 main menu keeps pink background/panel/logo and colored M/N/Y with Sayori break art");

        // The 1/64 ghost easter egg shows all four monochrome portraits on white,
        // then briefly zooms Monika before the automatic quit callback.
        menu.setGhostMenu(true);
        menu.show(DDLCMenu.Screen.MAIN);
        menu.setActTwo(true);
        Cap ghost = new Cap(1280, 720);
        ghost.sizes.put("gui/menu_art_s_ghost.png", new int[]{300, 600});
        ghost.sizes.put("gui/menu_art_m_ghost.png", new int[]{300, 600});
        ghost.sizes.put("gui/menu_art_n_ghost.png", new int[]{300, 600});
        ghost.sizes.put("gui/menu_art_y_ghost.png", new int[]{300, 600});
        menu.render(ghost, Stage.fit(1280, 720, 1280, 720));
        check(ghost.fillColors.contains(0xFFFFFFFF) && ghost.draws.size() == 4
                        && ghost.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_s_ghost.png@"))
                        && ghost.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_m_ghost.png@"))
                        && ghost.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_n_ghost.png@"))
                        && ghost.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_y_ghost.png@"))
                        && ghost.texts.isEmpty(),
                "ghost menu is a clean white screen with all four portraits and no UI text/buttons");
        menu.update(4.0); ghost.clear(); menu.render(ghost, Stage.fit(1280, 720, 1280, 720));
        check(ghost.draws.size() == 1 && ghost.draws.get(0).startsWith("gui/menu_art_m_ghost.png@"),
                "ghost menu briefly zooms only Monika's ghost portrait");
        menu.update(0.8);
        check(probe.quit, "ghost menu closes automatically after the Monika zoom");
        menu.setGhostMenu(false);
        menu.setActTwo(false);

        int[] rolls = {0};
        Random ghostRoll = new Random() { @Override public int nextInt(int bound) { rolls[0]++; return 0; } };
        check(VnSession.shouldUseGhostMenu(1, ghostRoll) && rolls[0] == 1,
                "Act 2 ghost menu performs exactly one 1-in-64 roll for the session");
        Random noGhostRoll = new Random() { @Override public int nextInt(int bound) { return bound - 1; } };
        check(!VnSession.shouldUseGhostMenu(1, noGhostRoll)
                        && !VnSession.shouldUseGhostMenu(0, noGhostRoll)
                        && !VnSession.shouldUseGhostMenu(2, noGhostRoll),
                "ghost menu is limited to playthrough 1 and absent on ordinary sessions");

        // «box»-стиль и справка
        menu.setTheme(new MenuTheme(0xFFFFFFFF, null, List.of(), new MenuTheme.Buttons("box", 0, 0, 58, 38, 0xFFFFFFFF, 0xFFFFFFFF, 0xFF000000)));
        float[] c = menu.buttonCenter("Quit"); check(c != null && c[0] == 970, "box style layout");
        menu.setTheme(null); menu.show(DDLCMenu.Screen.HELP); Cap help = new Cap(1280, 720); menu.render(help, Stage.fit(1280, 720, 1280, 720));
        check(help.texts.stream().anyMatch(t -> t.contains("skip")) && help.texts.contains("Back"), "help screen lists controls");
    }
    static void testAnimatedMenuPresentation() {
        MenuProbe probe = new MenuProbe();
        DDLCMenu menu = new DDLCMenu(probe, probe, new VnSettings());
        int[] sounds = {0, 0};
        menu.setAudioHooks(() -> sounds[0]++, () -> sounds[1]++);
        menu.moveFocus(1);
        check(sounds[0] == 1, "menu focus change triggers hover sound hook");
        menu.activate();
        check(sounds[1] == 1 && menu.screen() == DDLCMenu.Screen.LOAD, "menu activation triggers select sound hook");

        menu.show(DDLCMenu.Screen.MAIN);
        // The original navigation panel waits 1.5s, then slides in over the next 1.0s.
        Cap panelProbe = new Cap(1280, 720);
        panelProbe.sizes.put("main_menu_overlay.png", new int[]{1280, 720});
        MenuTheme panelTheme = new MenuTheme(0xFFFFFFFF, null,
                List.of(new MenuTheme.Layer("main_menu_overlay.png", "left", "top", 0, 0, 1280, 720)),
                MenuTheme.defaults().buttons(), null, "gui/font/aller_rg.ttf", null, null, null, null,
                List.of(), MenuTheme.Animation.defaults());
        menu.setTheme(panelTheme);
        menu.update(0.0);
        menu.render(panelProbe, Stage.fit(1280, 720, 1280, 720));
        check(panelProbe.draws.contains("main_menu_overlay.png@-500,0 1280x720")
                        && panelProbe.fontPositions.contains("gui/font/aller_bd.ttf|New Game@-404,447"),
                "menu panel and all navigation buttons start together behind the left edge");
        menu.update(1.5);
        panelProbe.clear();
        menu.render(panelProbe, Stage.fit(1280, 720, 1280, 720));
        check(panelProbe.draws.contains("main_menu_overlay.png@-500,0 1280x720")
                        && panelProbe.fontPositions.contains("gui/font/aller_bd.ttf|New Game@-404,447"),
                "menu panel and buttons remain off-screen for their shared 1.5-second delay");
        menu.update(1.0);
        panelProbe.clear();
        menu.render(panelProbe, Stage.fit(1280, 720, 1280, 720));
        check(panelProbe.draws.contains("main_menu_overlay.png@0,0 1280x720")
                        && panelProbe.fontPositions.contains("gui/font/aller_bd.ttf|New Game@96,447"),
                "menu panel and buttons finish their entrance at the same 2.5-second boundary");
        check(panelProbe.outlinedCalls.stream().anyMatch(call ->
                        call.fontKey().equals("gui/font/aller_bd.ttf")
                                && call.text().equals("New Game")
                                && (call.outlineArgb() == 0xFFBB5599 || call.outlineArgb() == 0xFFE188BE)
                                && Math.abs(call.outlineWidthPx() - 3.5f) < 0.01f),
                "main navigation text uses a single atlas-baked 3.5px outline blit per glyph");

        menu.show(DDLCMenu.Screen.MAIN);
        MenuTheme.Animation timeline = new MenuTheme.Animation(0.2f, 0.1f, 0.3f,
                0.1f, 0.3f, 0.2f, 0.05f, 0.2f, 3, 10f, 0f, 0.1f, 0.2f);
        MenuTheme animated = new MenuTheme(0xFFFFFFFF, new MenuTheme.Background("bg.png", "cover"), List.of(),
                MenuTheme.defaults().buttons(), "logo.png", "font.ttf", null, null, null, "petal.png",
                List.of(new MenuTheme.CharacterArt("face.png", 500f, 720f, 300f, 0f, 0.3f, 3f, 3f)), timeline);
        menu.setTheme(animated);
        menu.update(2.7);
        Cap cap = new Cap(1280, 720);
        cap.sizes.put("bg.png", new int[]{1280, 720});
        cap.sizes.put("logo.png", new int[]{400, 400});
        cap.sizes.put("face.png", new int[]{300, 500});
        cap.sizes.put("petal.png", new int[]{16, 16});
        menu.render(cap, Stage.fit(1280, 720, 1280, 720));
        check(cap.draws.contains("bg.png@0,0 1280x720") && cap.draws.stream().anyMatch(x -> x.startsWith("face.png@"))
                && cap.draws.contains("logo.png@115,20 265x265")
                && cap.draws.stream().filter(x -> x.startsWith("petal.png@" )).count() == 3,
                "animated menu renders character cascade, Bounce Out logo at x=115 y=20 size 265x265, and particles");

        // GameMenu uses its own left navigation arc and a complete eight-item column.
        menu.show(DDLCMenu.Screen.PAUSE);
        Cap pauseMenu = new Cap(1280, 720);
        pauseMenu.sizes.put("gui/overlay/game_menu.png", new int[]{1280, 720});
        menu.render(pauseMenu, Stage.fit(1280, 720, 1280, 720));
        check(pauseMenu.draws.contains("gui/overlay/game_menu.png@0,0 1280x720"),
                "GameMenu renders the dedicated full-screen pause overlay with its left pink arc");
        eq(menu.buttonLabels(), List.of("Resume", "History", "Save", "Load", "Settings", "Main Menu", "Minecraft", "Quit"),
                "GameMenu exposes all eight pause actions");
        boolean pauseColumnFits = true;
        for (int i = 0; i < 8; i++) {
            float[] center = menu.buttonCenter(List.of("Resume", "History", "Save", "Load", "Settings", "Main Menu", "Minecraft", "Quit").get(i));
            if (center == null || Math.abs(center[1] - (278f + 42f * i)) > 0.01f) pauseColumnFits = false;
        }
        check(pauseColumnFits, "GameMenu's eight buttons use y=260 with 42px vertical spacing and stay on-screen");
        menu.show(DDLCMenu.Screen.MAIN);

        MenuTheme actTheme = new MenuTheme(0xFFFFFFFF, null, List.of(), MenuTheme.defaults().buttons(), null,
                null, null, null, null, null, List.of(
                new MenuTheme.CharacterArt("gui/menu_art_s.png", 260, 720, 600, 0, 0.1f, 0, 1),
                new MenuTheme.CharacterArt("gui/menu_art_n.png", 520, 720, 600, 0, 0.1f, 0, 1),
                new MenuTheme.CharacterArt("gui/menu_art_y.png", 780, 720, 600, 0, 0.1f, 0, 1),
                new MenuTheme.CharacterArt("gui/menu_art_m.png", 1040, 720, 600, 0, 0.1f, 0, 1)),
                MenuTheme.Animation.defaults());
        Cap actMenu = new Cap(1280, 720);
        for (String path : List.of("gui/menu_art_s.png", "gui/menu_art_s_break.png", "gui/menu_art_n.png",
                "gui/menu_art_y.png", "gui/menu_art_m.png")) actMenu.sizes.put(path, new int[]{300, 600});
        menu.setTheme(actTheme);
        menu.setActTwo(false); menu.setMonikaVisible(true); menu.show(DDLCMenu.Screen.MAIN);
        menu.render(actMenu, Stage.fit(1280, 720, 1280, 720));
        check(actMenu.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_s.png@"))
                        && actMenu.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_m.png@"))
                        && actMenu.draws.stream().noneMatch(x -> x.startsWith("gui/menu_art_s_break.png@")),
                "Act 1 main menu shows the complete Sayori, Yuri, Natsuki and Monika artwork");
        actMenu.clear(); menu.setActTwo(true); menu.setMonikaVisible(true); menu.show(DDLCMenu.Screen.MAIN);
        menu.render(actMenu, Stage.fit(1280, 720, 1280, 720));
        check(actMenu.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_s_break.png@"))
                        && actMenu.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_m.png@")),
                "Act 2 main menu alone uses the broken Sayori portrait and retains Monika");
        actMenu.clear(); menu.setActTwo(false); menu.setMonikaVisible(false); menu.show(DDLCMenu.Screen.MAIN);
        menu.render(actMenu, Stage.fit(1280, 720, 1280, 720));
        check(actMenu.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_s.png@"))
                        && actMenu.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_n.png@"))
                        && actMenu.draws.stream().anyMatch(x -> x.startsWith("gui/menu_art_y.png@"))
                        && actMenu.draws.stream().noneMatch(x -> x.startsWith("gui/menu_art_m.png@"))
                        && actMenu.draws.stream().noneMatch(x -> x.startsWith("gui/menu_art_s_break.png@")),
                "Act 4 main menu restores Sayori and hides Monika completely");
    }

    /** Тонкая обёртка: тот же Cap, но с экраном 1920x1080. */
    static final class CapView implements RenderBackend {
        final Cap c; CapView(Cap c) { this.c = c; }
        public int width() { return 1920; } public int height() { return 1080; }
        public void fill(int a, int b, int d, int e, int f) { c.fill(a, b, d, e, f); }
        public boolean image(String k, float x, float y, float w, float h, float a) { return c.image(k, x, y, w, h, a); }
        public int[] imageSize(String k) { return c.imageSize(k); }
        public void text(String t, float x, float y, float s, int col, boolean b, boolean i, boolean sh) { c.text(t, x, y, s, col, b, i, sh); }
        public float textWidth(String t, float s, boolean b, boolean i) { return c.textWidth(t, s, b, i); }
    }

    static void testMenuInput() throws Exception {
        boolean[] quit = {false};
        Path menuData = Files.createTempDirectory("doki-menu");
        VnSession s = new VnSession(new DokiConfig(menuData.resolve("no-ddlc-install").toString(), "", "start", 1280, 720), menuData, null, new NullAudioBackend(), () -> quit[0] = true, x -> {});
        Cap cap = new Cap(1280, 720); cap.res = s.resources();
        s.render(cap, 0.05);
        eq(s.menu().focusIndex(), 0, "focus starts on New Game");
        s.key(VnKey.DOWN); s.key(VnKey.DOWN); eq(s.menu().focusIndex(), 2, "Down moves focus");
        s.key(VnKey.ADVANCE); eq(s.menuScreen(), DDLCMenu.Screen.SETTINGS, "Enter opens Settings");
        s.key(VnKey.MENU); eq(s.menuScreen(), DDLCMenu.Screen.MAIN, "Esc goes back to the main menu");
        eq(s.menu().focusIndex(), 2, "Back restores the highlighted button");
        s.key(VnKey.UP); s.key(VnKey.UP); eq(s.menu().focusIndex(), 0, "Up moves focus"); s.key(VnKey.UP); eq(s.menu().focusIndex(), 4, "Up from the first button wraps to the last");
        // «Load Game» без сохранений
        click(s, "Load Game"); eq(s.menuScreen(), DDLCMenu.Screen.LOAD, "Load Game opens the saves screen");
        cap.clear(); s.render(cap, 0.05); check(cap.texts.contains("No saved games found."), "empty load screen shows a message");
        float[] slot1 = s.menu().buttonCenter("#1"); s.mousePressed(slot1[0], slot1[1], 0);
        cap.clear(); s.render(cap, 0.05); check(s.menuScreen() == DDLCMenu.Screen.LOAD && cap.texts.contains("Slot 1 is empty"), "clicking an empty slot does nothing but says so");
        click(s, "Back"); eq(s.menuScreen(), DDLCMenu.Screen.MAIN, "Back returns");
        click(s, "Minecraft");
        check(s.isSuspendedToMinecraft(), "Minecraft menu action suspends the VN session without resetting its interaction");
        s.resumeFromMinecraft(); check(!s.isSuspendedToMinecraft(), "VN session can resume after returning from Minecraft");
        click(s, "Settings"); eq(s.menuScreen(), DDLCMenu.Screen.SETTINGS, "Settings opens by mouse"); s.key(VnKey.MENU);
        // Quit с клавиатуры
        for (int i = 0; i < 5 && s.menu().focusIndex() != 4; i++) s.key(VnKey.DOWN);
        eq(s.menu().focusIndex(), 4, "focus on Quit"); s.key(VnKey.ADVANCE); check(quit[0], "Quit closes the game via host");
        // New Game с клавиатуры, потом выбор ответа стрелками
        Path gameData = Files.createTempDirectory("doki-menu2");
        VnSession g = new VnSession(new DokiConfig(gameData.resolve("no-ddlc-install").toString(), "", "start", 1280, 720), gameData, null, new NullAudioBackend(), () -> {}, x -> {});
        Cap gc = new Cap(1280, 720); gc.res = g.resources(); g.render(gc, 0.05);
        g.key(VnKey.ADVANCE); eq(g.mode(), VnSession.Mode.GAME, "Enter on New Game starts the script at 'start'");
        int guard = 0; FakeBackend fb = new FakeBackend(g.resources());
        while (!(g.currentInteraction() instanceof Interaction.Menu) && guard++ < 60) step(g, fb);
        check(g.currentInteraction() instanceof Interaction.Menu, "reached the first choice");
        g.key(VnKey.ADVANCE); check(g.currentInteraction() instanceof Interaction.Menu, "Enter without a highlighted answer does nothing");
        g.key(VnKey.DOWN); g.key(VnKey.DOWN); g.key(VnKey.ADVANCE);
        check(sig(g).contains("Oh... okay"), "arrow keys + Enter pick the second answer: " + sig(g));
    }

    static void testInitPythonGlobalsSurviveGameReset() throws Exception {
        Path install = Files.createTempDirectory("doki-init-store-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Files.writeString(game.getParent().resolve("definitions.rpy"), """
init python:
    def restore_all_characters():
        global restore_test_count
        restore_test_count = restore_test_count + 1
    restore_test_count = 0
""", StandardCharsets.UTF_8);
        Files.writeString(game.getParent().resolve("script.rpy"), """
label start:
    $ restore_all_characters()
    "First scene after init function"
    return
""", StandardCharsets.UTF_8);

        Path data = Files.createTempDirectory("doki-init-store-data");
        DokiConfig cfg = new DokiConfig(install.toString(), "", "start", 1280, 720);
        VnSession session = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        check(session.variables().eval("restore_all_characters") instanceof PyCallable,
                "init-python function is registered before New Game");
        check(Objects.equals(session.variables().eval("random.randint(7, 7)"), 7L)
                        && near(session.variables().eval("math.sqrt(81)"), 9.0, 0.00001)
                        && Objects.equals(session.variables().eval("os.path.basename('folder/file.txt')"), "file.txt")
                        && session.variables().eval("time.time()") instanceof Number
                        && Objects.equals(session.variables().eval("sys.modules['random'].randint(5, 5)"), 5L),
                "random/math/os/time/sys are installed as global store modules before script execution");

        session.newGame();
        check(Objects.equals(session.variables().eval("random.randint(3, 3)"), 3L)
                        && near(session.variables().eval("math.pi"), Math.PI, 0.000001)
                        && Objects.equals(session.variables().eval("os.path.basename('x/y')"), "y")
                        && session.variables().eval("time.monotonic()") instanceof Number
                        && Objects.equals(session.variables().eval("sys.modules['math'].sqrt(16)"), 4.0),
                "standard modules stay available as store globals after New Game");
        check(session.currentInteraction() instanceof Interaction.Say say
                        && say.text().equals("First scene after init function"),
                "init-python function remains callable when the new game starts");
        eq(session.variables().eval("restore_test_count"), 1L,
                "init-python function body executes after the new-game store reset");

        Map<String, Object> save = session.variables().snapshotVars();
        session.variables().restoreVars(save);
        check(Objects.equals(session.variables().eval("random.randint(9, 9)"), 9L)
                        && near(session.variables().eval("math.sqrt(25)"), 5.0, 0.00001)
                        && Objects.equals(session.variables().eval("os.path.basename('a/b')"), "b")
                        && session.variables().eval("time.time()") instanceof Number
                        && session.variables().eval("sys.modules['time']") instanceof NamespaceObj,
                "standard modules survive restoring an existing save snapshot");
        check(session.variables().eval("restore_all_characters") instanceof PyCallable,
                "init-python function survives restoring a save snapshot");
        session.variables().eval("restore_all_characters()");
        eq(session.variables().eval("restore_test_count"), 2L,
                "init-python function remains executable after save restoration");
        session.close();
    }

    static void testWindowShowHide() throws Exception {
        Path install = Files.createTempDirectory("doki-window-show-hide-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Path gui = Files.createDirectories(install.resolve("game/gui"));
        Files.write(gui.resolve("textbox.png"), PngWriter.encode(8, 2, new int[16]));
        Files.write(gui.resolve("namebox.png"), PngWriter.encode(8, 2, new int[16]));
        Files.writeString(game.getParent().resolve("window-test.rpy"), """
label start:
    window hide
    "Hidden line while the window is hidden."
    window show
    "Visible line after window show."
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-window-show-hide-data");
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, x -> {});
        check(Boolean.TRUE.equals(session.variables().eval("_window"))
                        && Boolean.FALSE.equals(session.variables().eval("_window_auto")),
                "the store exposes Ren'Py's initial _window and _window_auto state");
        check(session.variables().eval("renpy._window_hide") instanceof PyCallable
                        && session.variables().eval("renpy.exports._window_hide") instanceof PyCallable
                        && session.variables().eval("_window_hide") instanceof PyCallable,
                "_window_hide is registered in renpy, renpy.exports, and the global store");
        session.variables().eval("renpy._window_hide(trans=None, auto=True)");
        check(!session.sceneManager().windowVisible()
                        && Boolean.FALSE.equals(session.variables().eval("_window"))
                        && Boolean.TRUE.equals(session.variables().eval("_window_auto")),
                "renpy._window_hide accepts trans/auto and updates the textbox plus store state");
        check(session.variables().eval("renpy._window_show") instanceof PyCallable
                        && session.variables().eval("renpy.exports._window_show") instanceof PyCallable
                        && session.variables().eval("_window_show") instanceof PyCallable,
                "_window_show is registered in renpy, renpy.exports, and the global store");
        session.variables().eval("renpy.exports._window_show(auto=False)");
        check(session.sceneManager().windowVisible()
                        && Boolean.TRUE.equals(session.variables().eval("_window"))
                        && Boolean.FALSE.equals(session.variables().eval("_window_auto")),
                "renpy.exports._window_show restores the textbox and clears _window_auto");
        session.variables().eval("store._window_hide(None, True)");
        check(Boolean.FALSE.equals(session.variables().eval("_window"))
                        && Boolean.TRUE.equals(session.variables().eval("_window_auto")),
                "store._window_hide positional arguments share the same implementation");
        session.variables().eval("_window_show(trans=None, auto=False)");
        check(Boolean.TRUE.equals(session.variables().eval("_window"))
                        && session.sceneManager().windowVisible(),
                "global _window_show is registered alongside the module aliases");
        session.newGame();
        check(session.sceneManager().windowVisible()
                        && session.currentInteraction() instanceof Interaction.Say first
                        && first.text().equals("Hidden line while the window is hidden."),
                "a narrator Say implicitly restores the window after window hide");
        Cap cap = new Cap(1280, 720); cap.res = session.resources();
        session.render(cap, 0.05);
        check(cap.draws.contains("gui/textbox.png@232,564 816x146"),
                "the narrator's first line after window hide renders the textbox automatically");
        session.key(VnKey.ADVANCE); session.key(VnKey.ADVANCE);
        check(session.currentInteraction() instanceof Interaction.Say say
                        && say.text().equals("Visible line after window show.")
                        && session.sceneManager().windowVisible(),
                "explicit window show remains compatible after automatic narrator restore");
        cap.clear(); session.render(cap, 0.05);
        check(cap.draws.contains("gui/textbox.png@232,564 816x146"),
                "window show keeps the authentic textbox visible");
        session.close();
    }

    static void testResourceIndex() throws Exception {
        CompositeProvider comp = new CompositeProvider();
        comp.add(new MemoryProvider("mem:one").put("gui/menu_bg.png", new byte[1]).put("gui/fonts/Test Font.ttf", new byte[1]).put("images/eve happy.png", new byte[1]).put("audio/a.ogg", new byte[1]));
        comp.add(SampleAssets.provider());
        String r = ResourceIndexReport.build(comp);
        check(r.contains("== mem:one — 4 files ==") && !r.contains("== sample"), "report lists real sources, skips built-in samples");
        check(r.contains("gui (2)") && r.contains("png (2)") && r.contains("ogg (1)"), "folder and extension statistics");
        int fonts = r.indexOf("Fonts (1):"), hits = r.indexOf("Images whose path contains");
        check(fonts >= 0 && r.indexOf("gui/fonts/test font.ttf", fonts) > fonts && r.indexOf("gui/menu_bg.png", hits) > hits, "fonts and keyword matches are called out");
        check(ResourceIndexReport.build(new CompositeProvider()).contains("no local game files"), "report explains when nothing is connected");
    }


    static void testAct1CharacterGuardAndPythonJump() throws Exception {
        Path install = Files.createTempDirectory("doki-act1-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Path originalCharacters = Files.createDirectories(install.resolve("characters"));
        byte[] monikaCharacterData = new byte[]{0x4f, 0x67, 0x67, 0x53, 0x00, (byte) 0xff, 0x13, 0x0a};
        Files.write(originalCharacters.resolve("monika.chr"), monikaCharacterData);
        Files.writeString(game.getParent().resolve("script-ch0.rpy"), """
label ch0_main:
    python:
        try:
            character_data = renpy.file("../characters/monika.chr").read()
            if len(character_data) == 0:
                renpy.jump("ch0_kill")
        except:
            renpy.jump("ch0_kill")
    "Act 1 first scene"
    return
label ch0_kill:
    "Character file missing route"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-act1-data");
        DokiConfig cfg = new DokiConfig(install.toString(), "", "ch0_main", 1280, 720);
        VnSession first = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        first.newGame();
        check(first.currentInteraction() instanceof Interaction.Say say && say.text().equals("Act 1 first scene"),
                "Act 1 character guard reads the sandbox copy and continues to the first scene");
        Path sandboxCharacter = data.resolve("characters/monika.chr");
        check(Files.isRegularFile(sandboxCharacter), "Act 1 guard's source character file was seeded in DokiCraft workspace");
        Object binaryCharacterData = first.variables().eval("renpy.file('../characters/monika.chr').read()");
        check(binaryCharacterData instanceof byte[] bytes && Arrays.equals(bytes, monikaCharacterData),
                "renpy.file(...).read() preserves binary .chr bytes exactly, including non-UTF-8 values");
        first.close();

        // The saves/firstrun marker makes story deletion persistent: do not restore
        // the file from the original install on the next launch. The script must jump.
        Files.delete(sandboxCharacter);
        VnSession afterDeletion = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        afterDeletion.newGame();
        check(afterDeletion.currentInteraction() instanceof Interaction.Say say && say.text().equals("Character file missing route"),
                "missing sandbox character file triggers renpy.jump to the story's alternate label");
        throwsRenPy(() -> afterDeletion.variables().eval("open('characters/monika.chr', 'rb')"),
                "builtins.open never falls back to original characters after sandbox deletion", "FileNotFoundError");
        check(Files.isRegularFile(originalCharacters.resolve("monika.chr")),
                "story character deletion leaves the original installation file untouched");
        afterDeletion.close();
    }


    static void testFirstRunMarkerAndCharacterReset() throws Exception {
        Path install = Files.createTempDirectory("doki-firstrun-install");
        Files.createDirectories(install.resolve("game/images"));
        Path sourceCharacters = Files.createDirectories(install.resolve("characters"));
        Files.writeString(sourceCharacters.resolve("monika.chr"), "monika-original\n", StandardCharsets.UTF_8);
        Files.writeString(sourceCharacters.resolve("sayori.chr"), "sayori-original\n", StandardCharsets.UTF_8);
        Files.writeString(sourceCharacters.resolve("natsuki.chr"), "natsuki-original\n", StandardCharsets.UTF_8);
        Files.writeString(sourceCharacters.resolve("yuri.chr"), "yuri-original\n", StandardCharsets.UTF_8);

        Path data = Files.createTempDirectory("doki-firstrun-data");
        // Remove the obsolete duplicate location produced by an earlier prototype.
        Path legacyGameMarker = Files.createDirectories(data.resolve("game")).resolve("firstrun");
        Files.writeString(legacyGameMarker, "duplicate\n", StandardCharsets.UTF_8);
        DokiConfig cfg = new DokiConfig(install.toString(), "", "start", 1280, 720);
        VnSession fresh = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        check(!Files.exists(legacyGameMarker) && !Files.exists(data.resolve("game")),
                "legacy dokicraft/game/firstrun duplicate is removed; saves/firstrun is the only marker path");
        check(Boolean.FALSE.equals(fresh.variables().eval("renpy.loadable('firstrun')")),
                "renpy.loadable('firstrun') is false before the first persistent save");
        throwsRenPy(() -> fresh.variables().eval("renpy.file('firstrun').read()"),
                "renpy.file('firstrun') is unavailable before the marker is created", "FileNotFoundError");
        fresh.variables().eval("open(config.gamedir + '/firstrun', 'w').write('DDLC started')");
        check(Files.isRegularFile(data.resolve("saves/firstrun")),
                "config.gamedir/firstrun writes are redirected to dokicraft/saves/firstrun");
        check(!Files.exists(install.resolve("game/firstrun")),
                "first-run marker writes never modify the original DDLC installation");
        fresh.variables().eval("open(config.basedir + '/game/firstrun', 'w').write('basedir alias')");
        check(Files.isRegularFile(data.resolve("saves/firstrun"))
                        && !Files.exists(data.resolve("game/firstrun")),
                "config.basedir/game/firstrun writes are redirected to the sole saves/firstrun marker");
        Object firstRunBytes = fresh.variables().eval("renpy.file('firstrun').read()");
        check(firstRunBytes instanceof byte[] markerBytes
                        && Arrays.equals(markerBytes, "basedir alias".getBytes(StandardCharsets.UTF_8)),
                "renpy.file('firstrun') reads the same private marker bytes written through config.basedir");
        eq(fresh.variables().eval("open(config.gamedir + '/firstrun', 'r').read()"), "basedir alias",
                "config.gamedir/firstrun reads are redirected to the private marker");
        check(Boolean.TRUE.equals(fresh.variables().eval("renpy.loadable('firstrun')")),
                "renpy.loadable('firstrun') becomes true immediately after the marker is written");
        check(Boolean.TRUE.equals(fresh.variables().eval("renpy.loadable('../characters/monika.chr')")),
                "renpy.loadable recognizes a seeded character sandbox file");
        eq(Files.readString(data.resolve("characters/monika.chr")), "monika-original\n",
                "a newly created character workspace copies the original character files");
        Files.writeString(data.resolve("characters/.dokicraft-seeded"), "legacy marker\n", StandardCharsets.UTF_8);
        fresh.close();

        Files.writeString(data.resolve("characters/monika.chr"), "story-modified\n", StandardCharsets.UTF_8);
        Files.delete(data.resolve("characters/sayori.chr"));
        VnSession continued = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        eq(Files.readString(data.resolve("characters/monika.chr")), "story-modified\n",
                "an existing character workspace preserves story changes");
        check(!Files.exists(data.resolve("characters/sayori.chr")),
                "an existing character workspace preserves a story-deleted character");
        check(!Files.exists(data.resolve("characters/.dokicraft-seeded")),
                "the obsolete per-character seed marker is cleaned up");
        check(Boolean.TRUE.equals(continued.variables().eval("renpy.loadable('firstrun')")),
                "firstrun remains loadable on later launches");
        continued.close();

        // The script's loadable/file check must follow the physical marker only,
        // even when a persistent.json from an earlier playthrough is still present.
        check(Files.isRegularFile(data.resolve("saves/persistent.json")),
                "persistent.json exists before testing a marker-only reset");
        Files.delete(data.resolve("saves/firstrun"));
        VnSession markerOnlyReset = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        check(Boolean.FALSE.equals(markerOnlyReset.variables().eval("renpy.loadable('firstrun')")),
                "deleting only saves/firstrun makes renpy.loadable false even while persistent.json remains");
        throwsRenPy(() -> markerOnlyReset.variables().eval("renpy.file('firstrun').read()"),
                "renpy.file firstrun refuses to fall back to persistent.json", "FileNotFoundError");
        throwsRenPy(() -> markerOnlyReset.variables().eval("open(config.gamedir + '/firstrun', 'r')"),
                "reading config.gamedir/firstrun does not recreate a deleted marker", "FileNotFoundError");
        throwsRenPy(() -> markerOnlyReset.variables().eval("open('firstrun', 'r')"),
                "short-name open('firstrun') cannot fall back to a packed resource", "FileNotFoundError");
        check(!Files.exists(data.resolve("saves/firstrun")),
                "read-only first-run probes do not recreate saves/firstrun");
        markerOnlyReset.close();
        Files.deleteIfExists(data.resolve("saves/firstrun"));

        // Removing the two persistent reset files must not recreate characters while
        // the private characters/ directory still exists: absence is story state.
        Files.deleteIfExists(data.resolve("saves/firstrun"));
        Files.deleteIfExists(data.resolve("saves/persistent.json"));
        Files.deleteIfExists(data.resolve("persistent.json"));
        VnSession resetMarkerOnly = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        check(Boolean.FALSE.equals(resetMarkerOnly.variables().eval("renpy.loadable('firstrun')")),
                "removing firstrun and persistent.json makes the persistent marker unavailable");
        eq(Files.readString(data.resolve("characters/monika.chr")), "story-modified\n",
                "missing persistent.json does not overwrite an existing character workspace");
        check(!Files.exists(data.resolve("characters/sayori.chr")),
                "missing persistent.json does not restore a deleted .chr file");
        resetMarkerOnly.variables().eval("restore_all_characters()");
        for (String name : List.of("monika.chr", "sayori.chr", "natsuki.chr", "yuri.chr")) {
            check(Files.isRegularFile(data.resolve("characters").resolve(name)),
                    "restore_all_characters restores missing private " + name);
            eq(Files.readString(data.resolve("characters").resolve(name)),
                    name.replace(".chr", "-original\n"),
                    "restore_all_characters copies canonical " + name + " from the local DDLC install");
        }
        eq(Files.readString(sourceCharacters.resolve("monika.chr")), "monika-original\n",
                "restore_all_characters leaves the original DDLC character file unchanged");
        resetMarkerOnly.close();

        // To reseed the canonical source files, the user must remove the whole workspace.
        try (var paths = Files.walk(data.resolve("characters"))) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
        Files.deleteIfExists(data.resolve("saves/firstrun"));
        Files.deleteIfExists(data.resolve("saves/persistent.json"));
        Files.deleteIfExists(data.resolve("persistent.json"));
        VnSession newWorkspace = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, x -> {});
        eq(Files.readString(data.resolve("characters/monika.chr")), "monika-original\n",
                "removing the entire private workspace seeds a clean monika.chr copy");
        eq(Files.readString(data.resolve("characters/sayori.chr")), "sayori-original\n",
                "removing the entire private workspace restores the canonical sayori.chr copy");
        check(!Files.exists(data.resolve("saves/firstrun")),
                "a new character workspace does not create persistent marker until a persistent save");
        newWorkspace.variables().eval("renpy.save_persistent()");
        check(Files.isRegularFile(data.resolve("saves/firstrun")),
                "saving persistent after a clean workspace creates a new firstrun marker");
        newWorkspace.close();

        // An already-existing empty directory is also intentional and must not be seeded.
        Path emptyData = Files.createTempDirectory("doki-existing-empty-character-workspace");
        Files.createDirectories(emptyData.resolve("characters"));
        VnSession emptyWorkspace = new VnSession(cfg, emptyData, null, new NullAudioBackend(), () -> {}, x -> {});
        check(!Files.exists(emptyData.resolve("characters/sayori.chr")),
                "an existing empty characters directory is not populated from the original install");
        emptyWorkspace.close();
    }

    static void testUnlinkPersistentDuringSplashStartup() throws Exception {
        Path install = Files.createTempDirectory("doki-splash-unlink-persistent-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Files.writeString(game.getParent().resolve("splash.rpy"), """
label before_main_menu:
    python:
        import sys
        sys.modules["renpy"].unlink_persistent()
    return
label start:
    "ready"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-splash-unlink-persistent-data");
        Path saves = Files.createDirectories(data.resolve("saves"));
        Files.writeString(saves.resolve("persistent.json"), "{\"prior_run\":true}", StandardCharsets.UTF_8);
        List<String> logs = new ArrayList<>();
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, logs::add);
        check(!Files.exists(saves.resolve("persistent.json")),
                "renpy.unlink_persistent is available inside splash.rpy before the main menu");
        check(session.variables().persistent.map.isEmpty(),
                "splash-time renpy.unlink_persistent clears the live persistent module");
        check(logs.stream().anyMatch(x -> x.contains("Ren'Py persistent state removed")),
                "splash-time persistent unlink reaches the VnSession storage callback");
        session.close();
    }

    static void testStartupSystemLabels() throws Exception {
        Path install = Files.createTempDirectory("doki-startup-labels-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Path logoDirectory = Files.createDirectories(install.resolve("game/gui"));
        Path splashDirectory = Files.createDirectories(install.resolve("game/bg"));
        Files.write(logoDirectory.resolve("logo.png"), PngWriter.encode(8, 8, new int[64]));
        Files.write(splashDirectory.resolve("splash.png"), PngWriter.encode(8, 8, new int[64]));
        Files.writeString(game.getParent().resolve("startup.rpy"), """
define splash_message = "Startup warning from local DDLC."
label before_main_menu:
    $ persistent.before_main_menu_ran = True
    return
label splashscreen:
    scene #ffffff
    show intro
    $ persistent.intro_seen = True
    pause 0.1
    hide intro
    show splash_warning
    $ persistent.warning_seen = True
    pause 0.1
    hide splash_warning
    $ persistent.splashscreen_ran = persistent.before_main_menu_ran
    return
label start:
    "normal new game"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-startup-labels-data");
        List<String> logs = new ArrayList<>();
        VnSession normal = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, logs::add);
        check(Boolean.TRUE.equals(normal.variables().persistent.map.get("before_main_menu_ran")),
                "before_main_menu runs automatically before the DDLC menu");
        check(Boolean.TRUE.equals(normal.variables().persistent.map.get("intro_seen")),
                "real splashscreen executes the intro displayable before the menu");
        check(normal.mode() == VnSession.Mode.GAME && normal.startupLabelsActive()
                        && normal.currentInteraction() instanceof Interaction.Pause,
                "real splashscreen remains active during its authored pause instead of skipping to DDLCMenu");
        Sprite intro = normal.sceneManager().scene.find("intro");
        check(intro != null && intro.source.path().equals("bg/splash.png"),
                "intro fallback prefers the local Team Salvato bg/splash.png over gui/logo.png");
        Cap splashCap = new Cap(1280, 720); splashCap.res = normal.resources();
        normal.render(splashCap, 0.1);
        check(Boolean.TRUE.equals(normal.variables().persistent.map.get("warning_seen")),
                "real splashscreen advances from intro to the warning displayable");
        Sprite warning = normal.sceneManager().scene.find("splash_warning");
        check(warning != null && warning.source.isText()
                        && warning.source.text().contains("Startup warning from local DDLC."),
                "splash_warning renders the local splash_message as a text displayable");
        normal.sceneManager().show(List.of("splash_warning", "\"[splash_message]\""), null, List.of(), null);
        Sprite compositeWarning = normal.sceneManager().scene.find("splash_warning");
        check(compositeWarning != null && compositeWarning.source.isText()
                        && compositeWarning.source.text().equals("Startup warning from local DDLC."),
                "combined splash_warning [splash_message] displayable resolves to the evaluated warning text");
        normal.sceneManager().show(List.of("splash_warning \"[splash_message]\""), "splash_warning", List.of(), null);
        Sprite singleTokenWarning = normal.sceneManager().scene.find("splash_warning");
        check(singleTokenWarning != null && singleTokenWarning.source.isText()
                        && singleTokenWarning.source.text().equals("Startup warning from local DDLC."),
                "single-token compiled splash_warning [splash_message] is normalized to the warning displayable");
        check(normal.mode() == VnSession.Mode.GAME && normal.startupLabelsActive(),
                "warning remains part of the actual splashscreen interaction, not a second Java intro");
        normal.render(splashCap, 0.1);
        check(Boolean.TRUE.equals(normal.variables().persistent.map.get("splashscreen_ran")),
                "splashscreen finishes after its own authored interactions");
        eq(normal.mode(), VnSession.Mode.MENU, "normal system-label returns leave the session at the main menu");
        check(!normal.startupLabelsActive() && !normal.startupOverride(),
                "successful system-label sequence completes before the menu is displayed");
        normal.close();

        Path quickInstall = Files.createTempDirectory("doki-startup-quick-ending-install");
        Path quickGame = Files.createDirectories(quickInstall.resolve("game/images/cg"));
        Files.write(quickGame.resolve("s_kill_early.png"), PngWriter.encode(8, 4, new int[32]));
        Path quickCharacters = Files.createDirectories(quickInstall.resolve("characters"));
        Files.writeString(quickCharacters.resolve("monika.chr"), "monika exists\n", StandardCharsets.UTF_8);
        Files.writeString(quickGame.getParent().resolve("splash.rpy"), """
image s_kill_early = "images/cg/s_kill_early.png"
label before_main_menu:
    python:
        try:
            open("../characters/sayori.chr", "rb")
        except:
            renpy.jump("s_kill_early")
    return
label s_kill_early:
    show s_kill_early
    pause
    return
label splashscreen:
    $ persistent.splashscreen_must_not_run = True
    return
label start:
    "normal new game"
    return
""", StandardCharsets.UTF_8);
        Path quickData = Files.createTempDirectory("doki-startup-quick-ending-data");
        // Pre-create the private folder but do not add sayori.chr: startup must not reseed it.
        Files.createDirectories(quickData.resolve("characters"));
        VnSession quick = new VnSession(new DokiConfig(quickInstall.toString(), "", "start", 1280, 720),
                quickData, null, new NullAudioBackend(), () -> {}, logs::add);
        check(quick.startupOverride(), "a before_main_menu jump activates the alternate startup route");
        check(quick.mode() == VnSession.Mode.GAME && quick.currentInteraction() instanceof Interaction.Pause,
                "the quick-ending label remains active before the main menu");
        check(quick.sceneManager().scene.find("s_kill_early") != null
                        && !quick.sceneManager().scene.find("s_kill_early").background,
                "s_kill_early is loaded as a native-aspect foreground CG before DDLCMenu");
        eq(quick.sceneManager().scene.find("s_kill_early").source.path(), "images/cg/s_kill_early.png",
                "the END image is resolved from the local images/cg archive path");
        check(!quick.variables().persistent.map.containsKey("splashscreen_must_not_run"),
                "splashscreen is skipped when before_main_menu redirects to the quick ending");
        quick.key(VnKey.ADVANCE);
        check(!quick.startupLabelsActive() && quick.startupOverride() && quick.mode() == VnSession.Mode.GAME,
                "returning from the quick-ending label completes startup without switching to DDLCMenu");
        check(!quick.variables().persistent.map.containsKey("splashscreen_must_not_run"),
                "splashscreen remains skipped after the quick-ending label returns");
        quick.close();

        Path failingInstall = Files.createTempDirectory("doki-startup-quick-ending-error-install");
        Path failingCg = Files.createDirectories(failingInstall.resolve("game/images/cg"));
        Files.write(failingCg.resolve("s_kill_early.png"), PngWriter.encode(8, 4, new int[32]));
        Files.writeString(failingInstall.resolve("game/splash.rpy"), """
image s_kill_early = "images/cg/s_kill_early.png"
label before_main_menu:
    jump s_kill_early
label s_kill_early:
    show s_kill_early
    pause
    $ missing_after_quick_ending()
    return
label splashscreen:
    $ persistent.splashscreen_must_not_run = True
    return
label start:
    "normal new game"
    return
""", StandardCharsets.UTF_8);
        Path failingData = Files.createTempDirectory("doki-startup-quick-ending-error-data");
        Files.createDirectories(failingData.resolve("characters"));
        List<String> failureLogs = new ArrayList<>();
        VnSession failingQuick = new VnSession(new DokiConfig(failingInstall.toString(), "", "start", 1280, 720),
                failingData, null, new NullAudioBackend(), () -> {}, failureLogs::add);
        check(failingQuick.startupOverride() && failingQuick.mode() == VnSession.Mode.GAME
                        && failingQuick.currentInteraction() instanceof Interaction.Pause,
                "quick-ending route is active before its post-END script error");
        check(failingQuick.sceneManager().scene.find("s_kill_early") != null,
                "END CG is displayed before the intentional post-ending error");
        failingQuick.key(VnKey.ADVANCE);
        check(failingQuick.mode() == VnSession.Mode.GAME
                        && failingQuick.currentInteraction() instanceof Interaction.Pause hard
                        && hard.hard() && hard.seconds() < 0,
                "an error after entering s_kill_early freezes the END scene instead of showing DDLCMenu");
        check(failingQuick.sceneManager().scene.find("s_kill_early") != null
                        && failureLogs.stream().anyMatch(x -> x.contains("suppressing DDLCMenu")),
                "quick-ending error preserves the END image and records the suppressed-menu diagnostic");
        failingQuick.key(VnKey.ADVANCE); failingQuick.key(VnKey.MENU); failingQuick.setSkipping(true);
        check(failingQuick.mode() == VnSession.Mode.GAME
                        && failingQuick.sceneManager().scene.find("s_kill_early") != null,
                "quick-ending END screen remains locked after the error");
        failingQuick.close();
    }

    static void testDdlcPositionPresetRuntimeBindings() throws Exception {
        Path install = Files.createTempDirectory("doki-position-bindings-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Files.writeString(game.getParent().resolve("transforms-test.rpy"),
                "init python:\n    transform_init_probe = i11\nlabel start:\n    $ transform_runtime_probe = i11\n    \"ready\"\n    return\n", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-position-bindings-data");
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, x -> {});
        String[] families = {"t", "i", "f", "s", "h", "hf", "d", "l"};
        long[][] positions = {{640}, {400, 880}, {240, 640, 1040}, {200, 493, 786, 1080}};
        int registered = 0;
        for (String family : families) {
            for (int group = 0; group < positions.length; group++) {
                for (int index = 0; index < positions[group].length; index++) {
                    String name = family + (group + 1) + (index + 1);
                    Object value = session.variables().eval(name);
                    check(value instanceof RenPyTransformValue,
                            "Python init scope exposes transform object " + name);
                    Object xcenter = session.variables().eval(name + ".xcenter");
                    check(xcenter instanceof Number number && number.longValue() == positions[group][index],
                            "Python transform object " + name + " exposes its exact original x-center");
                    registered++;
                }
            }
        }
        check(registered == 80, "all 80 generated positional transforms are available to Python eval");
        check(session.variables().eval("transform_init_probe") instanceof RenPyTransformValue,
                "a transform object is available while init python is executing");
        session.newGame();
        check(session.variables().eval("transform_runtime_probe") instanceof RenPyTransformValue,
                "runtime Python can evaluate a registered positional transform after New Game");
        check(session.variables().eval("i11") instanceof RenPyTransformValue,
                "position transform objects survive New Game store reset");
        check(Math.abs(Py.dbl(session.variables().eval("i11.zoom")) - 0.75) < 0.0001
                        && Py.dbl(session.variables().eval("i11.yanchor")) == 1.0
                        && Py.dbl(session.variables().eval("i11.ypos")) == 735.0,
                "ordinary position transform exposes the 0.75 bottom-anchored resting pose");
        check(Math.abs(Py.dbl(session.variables().eval("f11.zoom")) - 0.75) < 0.0001
                        && Py.dbl(session.variables().eval("f11.yoffset")) == 0.0,
                "focus transform starts at rest and the renderer animates it only for the active speaker");
        check(session.variables().eval("front") instanceof RenPyTransformValue
                        && Math.abs(Py.dbl(session.variables().eval("front.zoom")) - 1.48) < 0.0001
                        && Py.dbl(session.variables().eval("front.yalign")) == 0.0,
                "front transform is registered as the static top-aligned 1.48 close-up preset");
        String[] standardPositions = {"truecenter", "center", "left", "right", "top", "bottom",
                "topleft", "topright", "bottomleft", "bottomright", "offscreenleft", "offscreenright", "reset", "default"};
        for (String position : standardPositions) {
            check(session.variables().eval(position) instanceof RenPyTransformValue,
                    "standard Ren'Py position is available in store: " + position);
            check(session.variables().eval("renpy.store." + position) instanceof RenPyTransformValue
                            && session.variables().eval("renpy.exports." + position) instanceof RenPyTransformValue,
                    "standard Ren'Py position is exported from public namespaces: " + position);
        }
        check(Py.dbl(session.variables().eval("truecenter.xalign")) == 0.5
                        && Py.dbl(session.variables().eval("truecenter.yalign")) == 0.5,
                "truecenter is the native 640x360 screen position");
        session.close();
    }

    static void testSessionLocalCopy() throws Exception {
        Path tmp = Files.createTempDirectory("doki-local");
        Path game = Files.createDirectories(tmp.resolve("Install/game/images")); Files.createDirectories(tmp.resolve("Install/game/gui"));
        Path originalCharacters = Files.createDirectories(tmp.resolve("Install/characters"));
        Files.writeString(originalCharacters.resolve("monika.chr"), "original-monika-data\n", StandardCharsets.UTF_8);
        Files.writeString(originalCharacters.resolve("remove-probe.chr"), "original-remove-probe\n", StandardCharsets.UTF_8);
        Files.write(game.resolve("menu_x.png"), PngWriter.encode(4, 4, new int[16]));
        Files.write(tmp.resolve("Install/game/gui/foo.ttf"), new byte[]{1, 2, 3});
        Files.writeString(game.getParent().resolve("config-path-test.rpy"),
                "define test_config_basedir = config.basedir.lower()\nlabel start:\n    return\n");
        Files.copy(tempCopy("test-bytes.rpa", tmp), tmp.resolve("Install/game/test-bytes.rpa"));
        Path pack = Files.createDirectories(tmp.resolve("pack")); Path data = tmp.resolve("data");
        Files.writeString(pack.resolve("menu-theme.json"), "{\"background\":{\"image\":\"images/bg classroom.png\",\"mode\":\"cover\"},\"layers\":[{\"image\":\"images/hana happy.png\",\"anchorX\":\"right\",\"x\":-40}]}");
        List<String> logs = new ArrayList<>();
        DokiConfig localCopyConfig = new DokiConfig(tmp.resolve("Install").toString(), "", "start", 1280, 720);
        VnSession s = new VnSession(localCopyConfig, data, pack, new NullAudioBackend(), () -> {}, logs::add);
        Path sandboxMonika = data.resolve("characters/monika.chr");
        check(Files.isRegularFile(sandboxMonika), "local character .chr is copied into DokiCraft workspace");
        eq(Files.readString(sandboxMonika), "original-monika-data\n", "character sandbox starts as a copy of the local game file");
        Object openedCharacter = s.variables().eval("renpy.file('../characters/monika.chr')");
        check(openedCharacter instanceof RenPyFile && openedCharacter instanceof Iterable<?>,
                "renpy.file returns a readable, iterable file handle for DDLC character files");
        eq(s.variables().eval("len(renpy.file('../characters/monika.chr').read())"),
                (long) "original-monika-data\n".getBytes(StandardCharsets.UTF_8).length,
                "renpy.file(...).read() returns the raw bytes of the sandbox character file");
        check(((Iterable<?>) openedCharacter).iterator().hasNext(),
                "renpy.file file handles support line iteration for poemwords.txt-style scripts");
        Files.writeString(sandboxMonika, "sandbox-only-change\n", StandardCharsets.UTF_8);
        eq(Files.readString(originalCharacters.resolve("monika.chr")), "original-monika-data\n",
                "changing a character workspace copy never modifies the original installation");
        String expectedBaseDir = data.toAbsolutePath().normalize().toString();
        eq(s.variables().config.getAttr("basedir"), expectedBaseDir, "Ren'Py config.basedir points to the writable DokiCraft data directory");
        eq(s.variables().config.getAttr("gamedir"), tmp.resolve("Install/game").toAbsolutePath().normalize().toString(), "Ren'Py config.gamedir is game directory");
        eq(s.variables().eval("renpy.config.basedir"), s.variables().config.getAttr("basedir"), "renpy.config aliases the config namespace");
        check(s.variables().eval("renpy.windows") instanceof Boolean && s.variables().eval("renpy.android") instanceof Boolean
                && s.variables().eval("renpy.mobile") instanceof Boolean, "Ren'Py platform flags are initialized");
        check(s.variables().config.getAttr("archives") instanceof List<?> archives && archives.contains("test-bytes"), "Ren'Py config.archives contains local RPA basenames");
        eq(s.variables().eval("config.basedir.lower()"), expectedBaseDir.toLowerCase(Locale.ROOT), "Ren'Py config.basedir supports string methods");
        eq(s.variables().defined.get("test_config_basedir"), expectedBaseDir.toLowerCase(Locale.ROOT),
                "config.basedir is initialized before compiled/source init code executes");
        Object binaryViaBuiltin = s.variables().eval("open('characters/monika.chr', 'rb').read()");
        check(binaryViaBuiltin instanceof byte[] bytes && Arrays.equals(bytes, "sandbox-only-change\n".getBytes(StandardCharsets.UTF_8)),
                "builtins.open reads character files from the private workspace in binary mode");
        Object binaryViaBasedir = s.variables().eval("open(config.basedir + '/characters/monika.chr', 'rb').read()");
        check(binaryViaBasedir instanceof byte[] bytes && Arrays.equals(bytes, "sandbox-only-change\n".getBytes(StandardCharsets.UTF_8)),
                "absolute config.basedir/characters paths are redirected to the same sandbox copy");
        Object binaryViaLegacyPath = s.variables().eval("open('../characters/monika.chr', 'rb').read()");
        check(binaryViaLegacyPath instanceof byte[] bytes && Arrays.equals(bytes, "sandbox-only-change\n".getBytes(StandardCharsets.UTF_8)),
                "legacy ../characters paths are redirected into the private workspace");
        Object writtenCount = s.variables().eval("open(config.basedir + '/CAN YOU HEAR ME.txt', 'w').write('Can you hear me?')");
        eq(writtenCount, 16L, "builtins.open supports writing files to the DokiCraft data root");
        eq(Files.readString(data.resolve("CAN YOU HEAR ME.txt")), "Can you hear me?",
                "new game-created text files are stored under DokiCraft, not the original install");
        check(!Files.exists(tmp.resolve("Install/CAN YOU HEAR ME.txt")),
                "builtins.open never creates game-generated text in the original DDLC install");
        s.variables().eval("open(config.basedir + '/CAN YOU HEAR ME.txt', 'a').write(' Again')");
        s.variables().eval("open('CAN YOU HEAR ME.txt', mode='a').write('!')");
        eq(s.variables().eval("open(config.basedir + '/CAN YOU HEAR ME.txt', 'r').read()"), "Can you hear me? Again!",
                "builtins.open supports append mode, keyword mode and text-mode reads");
        s.variables().eval("open('characters/monika-note.txt', 'w').write('private character note')");
        eq(Files.readString(data.resolve("characters/monika-note.txt")), "private character note",
                "characters/relative writes stay inside the character workspace");
        s.variables().eval("os.remove(config.basedir + '/characters/monika-note.txt')");
        check(!Files.exists(data.resolve("characters/monika-note.txt")),
                "os.remove deletes files from DokiCraft's private character workspace");
        Files.writeString(data.resolve("characters/remove-probe.chr"), "sandbox-remove-probe\n", StandardCharsets.UTF_8);
        check(Files.isRegularFile(data.resolve("characters/remove-probe.chr"))
                        && Files.isRegularFile(originalCharacters.resolve("remove-probe.chr")),
                "os.remove probe starts with separate sandbox and original files");
        s.variables().eval("os.remove(config.basedir + '/characters/remove-probe.chr')");
        check(!Files.exists(data.resolve("characters/remove-probe.chr"))
                        && Files.isRegularFile(originalCharacters.resolve("remove-probe.chr")),
                "os.remove redirects config.basedir paths and leaves original .chr untouched");
        s.variables().eval("open('characters/unlink-probe.txt', 'w').write('temporary')");
        s.variables().eval("os.unlink('characters/unlink-probe.txt')");
        check(!Files.exists(data.resolve("characters/unlink-probe.txt")),
                "os.unlink is an alias for sandboxed file removal");
        throwsRenPy(() -> s.variables().eval("os.remove(config.basedir + '/../outside-dokicraft.txt')"),
                "os.remove rejects paths outside the DokiCraft sandbox", "PermissionError");
        throwsRenPy(() -> s.variables().eval("open('../outside-dokicraft.txt', 'w')"),
                "builtins.open rejects parent-directory traversal", "PermissionError");
        String idx = Files.readString(data.resolve("resource-index.txt"));
        check(idx.contains("rpa:test-bytes.rpa — 3 files") && idx.contains("images/test sprite.png") && idx.contains("menu_x.png") && idx.contains("gui/foo.ttf"), "index file written for folders and archives");
        check(Files.exists(pack.resolve("menu-theme.example.json")), "example theme written next to the user's pack");
        check(logs.stream().anyMatch(l -> l.contains("Menu theme loaded")), "theme from the pack is used");
        Cap cap = new Cap(1280, 720); cap.res = s.resources(); s.render(cap, 0.05);
        check(cap.draws.size() == 2 && cap.draws.get(0).startsWith("images/bg classroom.png@0,0 1280x720") && cap.draws.get(1).startsWith("images/hana happy.png@"), "menu draws background + layer from resources: " + cap.draws);
        check(cap.texts.contains("New Game") && cap.texts.contains("Quit") && !cap.texts.contains("DokiCraft"), "themed menu keeps the buttons and drops built-in title art");
        check(logs.stream().noneMatch(l -> l.contains("not found") || l.contains("error") || l.contains("Unknown")), "no errors in the log: " + logs);
        s.close();
        VnSession sAgain = new VnSession(localCopyConfig, data, pack, new NullAudioBackend(), () -> {}, x -> {});
        eq(Files.readString(sandboxMonika), "sandbox-only-change\n",
                "character workspace changes survive restart and are not overwritten from originals");
        sAgain.close();
    }

    static void testTtfGlyphAtlas() {
        java.awt.Font face = new java.awt.Font("Dialog", java.awt.Font.PLAIN, 32);
        TtfGlyphAtlas plain = new TtfGlyphAtlas(face, false, false, 0xFFFFFFFF);
        TtfGlyphAtlas outlined = new TtfGlyphAtlas(face, false, false,
                0xFFFFFFFF, 0xFF1A1A1A, 8f);
        List<TtfGlyphAtlas.Placement> plainRun = plain.layout("Aller 0123, Test!");
        List<TtfGlyphAtlas.Placement> outlinedRun = outlined.layout("Aller 0123, Test!");
        check(plain.pageCount() > 0 && !plain.pages().isEmpty(),
                "TTF glyph atlas preloads glyphs into reusable texture pages");
        check(plainRun.size() == outlinedRun.size() && plainRun.size() > 10,
                "TTF glyph atlas lays out complete strings as individual glyph placements");
        check(plain.measure("Aller 0123, Test!") > 0f,
                "TTF glyph atlas retains fractional run advances for text measurement");
        TtfGlyphAtlas.Glyph plainA = plain.layout("A").get(0).glyph();
        TtfGlyphAtlas.Glyph outlinedA = outlined.layout("A").get(0).glyph();
        check(outlinedA.width() > plainA.width() && outlinedA.height() > plainA.height(),
                "TTF glyph atlas bakes the dark outline into glyph bounds instead of multi-pass draw calls");
        long outlinePixels = outlined.pages().stream().mapToLong(page -> {
            long count = 0;
            var image = page.image();
            for (int py = 0; py < image.getHeight(); py++) for (int px = 0; px < image.getWidth(); px++) {
                int pixel = image.getRGB(px, py);
                if ((pixel >>> 24) > 0 && (pixel & 0x00FFFFFF) == 0x001A1A1A) count++;
            }
            return count;
        }).sum();
        check(outlinePixels > 0, "TTF glyph atlas contains the requested #1A1A1A outline pixels");
        check(plain.pages().stream().allMatch(page -> page.image().getWidth() == TtfGlyphAtlas.PAGE_SIZE),
                "TTF glyph atlas pages have a stable GPU-uploadable extent");
        plain.close(); outlined.close();
        check(plain.pageCount() == 0 && plain.layout("A").isEmpty(),
                "TTF glyph atlas releases CPU pages on close");
    }

    static void testFontSpacing() {
        check(FontSpacing.compactAllerSpaces("gui/font/aller_rg.ttf")
                        && FontSpacing.compactAllerSpaces("D:/DDLC/game/gui/font/aller_rg.ttf")
                        && !FontSpacing.compactAllerSpaces("gui/font/s1.ttf"),
                "only the bundled Aller Regular font activates compact space metrics");
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(2, 2,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        try {
            graphics.setFont(new java.awt.Font("Dialog", java.awt.Font.PLAIN, 32));
            String sample = "one two three";
            float normal = FontSpacing.measure(graphics, sample, false);
            float aller = FontSpacing.measure(graphics, sample, true);
            float oneSpace = FontSpacing.measure(graphics, " ", true);
            java.awt.font.GlyphVector spaceGlyph = graphics.getFont().createGlyphVector(
                    graphics.getFontRenderContext(), " ");
            float exactSpaceAdvance = spaceGlyph.getGlyphMetrics(0).getAdvanceX();
            float twoSpaceAdvance = FontSpacing.measure(graphics, "  ", true);
            check(Math.abs(normal - aller) < 0.02f && oneSpace > 0f
                            && Math.abs(oneSpace - exactSpaceAdvance) < 0.001f
                            && Math.abs(twoSpaceAdvance - exactSpaceAdvance * 2f) < 0.001f,
                    "Aller whitespace uses the glyph's exact advanceWidth once per space, without doubling or rounding");
            FontSpacing.draw(graphics, sample, 0f, 1f, true);
            check(Math.abs(normal - aller) < 0.02f,
                    "Aller draw and measure retain the same full space advance");
        } finally { graphics.dispose(); image.flush(); }
    }

    static void testDialogue() {
        VnSettings set = new VnSettings(); set.cps = 10;
        DDLCDialogue dlg = new DDLCDialogue(set);
        dlg.say("A", 0xFFFFFFFF, "Hello{w} world{p}Next", false);
        dlg.update(0.5); check(!dlg.isComplete(), "typewriter in progress");
        dlg.update(5); check(!dlg.isComplete(), "{w} blocks until click");
        check(!dlg.click(), "click releases {w}");
        for (int i = 0; i < 6 && !dlg.isComplete(); i++) { dlg.update(5); dlg.click(); }
        check(dlg.isComplete(), "text completes after clicks");
        check(dlg.click(), "click on finished line advances");
        MemoryProvider textures = new MemoryProvider("test-dialogue-textures")
                .put("gui/textbox.png", PngWriter.encode(8, 2, new int[16]))
                .put("gui/namebox.png", PngWriter.encode(8, 2, new int[16]))
                .put("gui/font/rifficfree-bold.ttf", new byte[]{1});
        DDLCDialogue textured = new DDLCDialogue(new VnSettings());
        textured.say("Monika", 0xFFFFFFFF, "Local textbox test", false);
        textured.update(10);
        Recording textureRecording = new Recording();
        textured.render(textureRecording, Stage.fit(1280, 720, 1280, 720), textures);
        check(textureRecording.draws.contains("gui/textbox.png@232,564 816x146")
                        && textureRecording.draws.contains("gui/namebox.png@252,525 168x39"),
                "DDLC dialogue uses the authentic local textbox/namebox textures at their 1280x720 coordinates");
        check(textureRecording.fillColors.isEmpty(),
                "local textbox and namebox resources suppress the generic fallback rectangles");
        check(textureRecording.textColors.contains(0xFFBB5599)
                        && textureRecording.textColors.contains(0xFFFFFFFF),
                "speaker name is rendered white with the pink #BB5599 outline");
        DDLCDialogue allerDialogue = new DDLCDialogue(new VnSettings());
        allerDialogue.say("Monika", 0xFFFFFFFF, "Hello,  world.  Welcome!", false);
        allerDialogue.update(5.0);
        Cap allerCapture = new Cap(1280, 720);
        allerDialogue.render(allerCapture, Stage.fit(1280, 720, 1280, 720), textures);
        String renderedAllerBody = allerCapture.fontTexts.stream()
                .filter(t -> t.startsWith("gui/font/aller_rg.ttf|"))
                .map(t -> t.substring("gui/font/aller_rg.ttf|".length()))
                .collect(java.util.stream.Collectors.joining());
        check(renderedAllerBody.contains("Hello, ") && renderedAllerBody.contains("world. ")
                        && renderedAllerBody.contains("Welcome!")
                        && allerCapture.texts.stream().noneMatch(t -> t.equals("Hello,  world.  Welcome!")),
                "textbox dialogue uses outlined Aller Regular glyph runs and collapses duplicate post-punctuation spaces");
        check(allerCapture.outlinedCalls.stream().anyMatch(call ->
                        call.fontKey().equals("gui/font/aller_rg.ttf")
                                && Math.abs(call.sizePx() - 24f) < 0.01f
                                && call.outlineArgb() == 0xFF1A1A1A
                                && Math.abs(call.outlineWidthPx() - 2.25f) < 0.01f),
                "dialogue body uses 24px Aller Regular with a 2.25px #1A1A1A outline");
        check(allerCapture.outlinedCalls.stream().anyMatch(call ->
                        call.fontKey().equals("gui/font/rifficfree-bold.ttf")
                                && Math.abs(call.sizePx() - 24f) < 0.01f
                                && call.fillArgb() == 0xFFFFFFFF
                                && call.outlineArgb() == 0xFFBB5599
                                && Math.abs(call.outlineWidthPx() - 3.25f) < 0.01f),
                "every speaker namebox uses 24px Riffic Free Bold with a 3.25px pink outline");
        dlg.say("A", 0xFFFFFFFF, "auto{nw}", false); dlg.update(5); check(dlg.autoAdvance(), "{nw} auto-advances");
        RichText.Parsed p = RichText.parse("a{b}b{/b}{color=#f00}c{/color}{{d");
        eq(p.total(), 5, "tags do not count as characters"); check(p.runs().get(1).bold() && p.runs().get(2).color() != 0, "bold/color runs");
        Recording captionRecording = new Recording();
        DDLCDialogue menuDialogue = new DDLCDialogue(new VnSettings());
        MemoryProvider menuTextures = new MemoryProvider("menu-dialogue-textures")
                .put("gui/textbox.png", PngWriter.encode(8, 2, new int[16]))
                .put("gui/namebox.png", PngWriter.encode(8, 2, new int[16]));
        String longCaption = "A previous save file has been found and will be automatically loaded. "
                + "Would you like to continue from that save, or start a new game?\nPlease choose one.";
        menuDialogue.menu(longCaption, "Monika", List.of("Continue", "Start New Game"));
        menuDialogue.render(captionRecording, Stage.fit(1280, 720, 1280, 720), menuTextures);
        check(captionRecording.draws.contains("gui/textbox.png@232,564 816x146")
                        && captionRecording.draws.contains("gui/namebox.png@252,525 168x39"),
                "choice question and speaker name use the standard bottom textbox/namebox");
        check(captionRecording.textDraws.stream().anyMatch(line -> line.startsWith("Monika@")),
                "menu prompt speaker name is preserved in the namebox");
        List<String> promptLines = captionRecording.textDraws.stream()
                .filter(line -> !line.startsWith("Monika@") && !line.startsWith("Continue@")
                        && !line.startsWith("Start New Game@"))
                .toList();
        check(promptLines.size() >= 3 && promptLines.stream().allMatch(line -> {
                    String pos = line.substring(line.lastIndexOf('@') + 1);
                    float y = Float.parseFloat(pos.substring(pos.indexOf(',') + 1));
                    return y >= DDLCDialogue.BOX_Y && y <= DDLCDialogue.BOX_Y + DDLCDialogue.BOX_H;
                }),
                "long menu question wraps inside the lower dialogue textbox rather than above the choices");
        for (String option : List.of("Continue", "Start New Game")) {
            String draw = captionRecording.textDraws.stream().filter(line -> line.startsWith(option + "@"))
                    .findFirst().orElse("");
            check(!draw.isEmpty(), "choice button label is rendered: " + option);
            float y = Float.parseFloat(draw.substring(draw.lastIndexOf('@') + 1).split(",")[1]);
            check(y >= 100f && y <= 330f, "choice buttons stay in the upper-center area: " + draw);
        }
    }


    static void testDisplayMenuApi() throws Exception {
        Path install = Files.createTempDirectory("doki-display-menu-install");
        Path game = Files.createDirectories(install.resolve("game"));
        Files.createDirectories(game.resolve("images"));
        Files.writeString(game.resolve("display-menu.rpy"), """
label start:
    $ selected_value = renpy.display_menu([("First option", 101), ("Second option", 202)], interact=True, screen="choice")
    "Returned value: [selected_value]"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-display-menu-data");
        VnSession session = new VnSession(new DokiConfig(game.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, x -> {});
        try {
            check(session.variables().eval("renpy.display_menu") instanceof PyCallable
                            && session.variables().eval("renpy.exports.display_menu") instanceof PyCallable,
                    "renpy.display_menu and renpy.exports.display_menu are registered before script execution");
            session.newGame();
            check(session.currentInteraction() instanceof Interaction.Menu menu
                            && menu.choices().equals(List.of("First option", "Second option")),
                    "script-driven display_menu opens the standard interactive choice layer");
            session.key(VnKey.DOWN); // Start highlighting the first option.
            session.key(VnKey.DOWN); // Move to the second option.
            session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.Say say
                            && say.text().equals("Returned value: 202"),
                    "the dynamic choice resumes Python and returns the original option value");
        } finally { session.close(); deleteTree(install); deleteTree(data); }
    }

    static void testCallScreenApi() throws Exception {
        Path install = Files.createTempDirectory("doki-call-screen-install");
        Path game = Files.createDirectories(install.resolve("game"));
        Path special = Files.createDirectories(game.resolve("images/poem_special"));
        Files.write(special.resolve("poem_special5a.png"), PngWriter.encode(40, 60, new int[2400]));
        Path overlay = Files.createDirectories(game.resolve("gui/overlay"));
        Files.write(overlay.resolve("confirm.png"), PngWriter.encode(80, 40, new int[3200]));
        Files.writeString(game.resolve("call-screen.rpy"), """
label start:
    $ custom_value = renpy.call_screen("custom", buttons=[("Take value", Return(42)), ("Return none", Return(None))])
    "Custom result: [custom_value]"
    $ confirm_value = renpy.call_screen("confirm", "Do you want to continue?")
    "Confirm result: [confirm_value]"
    $ dialog_value = renpy.exports.call_screen("dialog", "A message from DDLC.")
    "Dialog result: [dialog_value]"
    $ poem_value = renpy.call_screen("poem_special", "5a")
    "Poem result: [poem_value]"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-call-screen-data");
        List<String> callScreenLogs = new ArrayList<>();
        VnSession session = new VnSession(new DokiConfig(game.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, callScreenLogs::add);
        try {
            check(session.variables().eval("renpy.call_screen") instanceof PyCallable
                            && session.variables().eval("renpy.exports.call_screen") instanceof PyCallable,
                    "renpy.call_screen and renpy.exports.call_screen are registered in the live runtime");
            session.newGame();
            check(session.currentInteraction() instanceof Interaction.CallScreen request
                            && request.screenName().equals("custom"),
                    "call_screen suspends the Python block and exposes the requested custom screen to the host: " + callScreenLogs);
            session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.Say say
                            && say.text().equals("Custom result: 42"),
                    "custom Return(value) action resumes Python with the exact returned value");

            session.key(VnKey.ADVANCE); session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.CallScreen request
                            && request.screenName().equals("confirm"),
                    "confirm call_screen displays its modal confirmation screen");
            Recording confirmCanvas = new Recording();
            session.render(confirmCanvas, 0.01);
            check(!confirmCanvas.fillColors.contains(0xD9000000)
                            && confirmCanvas.textDraws.stream().anyMatch(x -> x.startsWith("Yes@"))
                            && confirmCanvas.textDraws.stream().anyMatch(x -> x.startsWith("No@"))
                            && !confirmCanvas.fillColors.isEmpty(),
                    "confirm screen draws its overlay, frame and Yes/No buttons");
            session.key(VnKey.DOWN); session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.Say say
                            && say.text().equals("Confirm result: False"),
                    "confirm No button returns False to the suspended script");

            session.key(VnKey.ADVANCE); session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.CallScreen request
                            && request.screenName().equals("dialog"),
                    "dialog call_screen is available through renpy.exports namespace");
            session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.Say say
                            && say.text().equals("Dialog result: None"),
                    "dialog OK button closes the screen and returns None");

            session.key(VnKey.ADVANCE); session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.CallScreen request
                            && request.screenName().equals("poem_special"),
                    "poem_special screen pauses the script until explicit user input");
            Recording poemCanvas = new Recording();
            poemCanvas.sizes.put("images/poem_special/poem_special5a.png", new int[]{40, 60});
            session.render(poemCanvas, 0.01);
            check(poemCanvas.draws.stream().anyMatch(x -> x.startsWith("images/poem_special/poem_special5a.png@")),
                    "poem_special resolves and centers the requested indexed poem image");
            session.key(VnKey.ADVANCE);
            check(session.currentInteraction() instanceof Interaction.Say say
                            && say.text().equals("Poem result: None"),
                    "click/Enter closes poem_special and resumes Python with None");
        } finally { session.close(); deleteTree(install); deleteTree(data); }
    }

    static void testPoemSessionIntegration() throws Exception {
        Path install = Files.createTempDirectory("doki-poem-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Files.write(game.resolve("bg notebook.png"), PngWriter.encode(8, 8, new int[64]));
        Path glitchBackground = Files.createDirectories(game.resolve("bg"));
        Files.write(glitchBackground.resolve("notebook-glitch.png"), PngWriter.encode(8, 8, new int[64]));
        Path stickers = Files.createDirectories(install.resolve("game/gui/poemgame"));
        Files.write(stickers.resolve("m_sticker_1.png"), PngWriter.encode(8, 8, new int[64]));
        for (String character : List.of("s", "n", "y")) {
            for (int frame = 1; frame <= 2; frame++)
                Files.write(stickers.resolve(character + "_sticker_" + frame + ".png"),
                        PngWriter.encode(8, 8, new int[64]));
        }
        Path audio = Files.createDirectories(install.resolve("game/bgm"));
        Files.write(audio.resolve("4.ogg"), new byte[]{0, 1, 2, 3});

        StringBuilder poemWords = new StringBuilder();
        for (int i = 0; i < 200; i++) poemWords.append("term-").append(i).append(",3,1,1\n");
        Files.writeString(install.resolve("game/poemwords.txt"), poemWords, StandardCharsets.UTF_8);
        Files.writeString(install.resolve("game/poem-integration.rpy"), """
init python:
    class PoemWord:
        def __init__(self, word, sPoint, nPoint, yPoint, glitch=False):
            self.word = word
            self.sPoint = sPoint
            self.nPoint = nPoint
            self.yPoint = yPoint
            self.glitch = glitch
    full_wordlist = []
    with renpy.file("poemwords.txt") as wordfile:
        for line in wordfile:
            line = line.strip()
            if line == "":
                continue
            fields = line.split(",")
            full_wordlist.append(PoemWord(fields[0], float(fields[1]), float(fields[2]), float(fields[3])))

define audio.t4 = "<loop 4.499>bgm/4.ogg"
define mc = Character("MC")
default chapter = 0
default ch1_choice = "sayori"
label start:
    call poem
    $ chapter = 1
    mc "Poem completed."
    call poem
    $ chapter = 2
    mc "Second poem completed."
    $ second_day_appeal_probe = s_poemappeal[0]
    mc "Second-day response can still read poem index zero."
    return
label poem:
    mc "This fallback label body must not execute."
    return
""", StandardCharsets.UTF_8);

        Path data = Files.createTempDirectory("doki-poem-data");
        List<String> logs = new ArrayList<>();
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, logs::add);
        eq(session.variables().eval("len(full_wordlist)"), 200L,
                "local poemwords.txt is parsed into the init-store word list");
        Map<String, Object> legacyStore = new LinkedHashMap<>(session.variables().snapshotVars());
        legacyStore.remove("_return");
        session.variables().restoreVars(legacyStore);
        check(session.variables().vars.containsKey("_return") && session.variables().vars.get("_return") == null,
                "restoring a legacy store without _return retains the process-level None default");
        session.newGame();
        check(session.currentInteraction() instanceof Interaction.PoemGame,
                "the call poem label starts the native word minigame");
        check(session.variables().vars.containsKey("_return") && session.variables().vars.get("_return") == null,
                "New Game defines store._return before the first native poem call completes");
        eq(session.variables().eval("chapter"), 0L,
                "New Game keeps chapter at zero while the first poem minigame is active");
        check(session.variables().vars.get("poemwinner") instanceof List<?> initialWinners
                        && initialWinners.size() == 3 && initialWinners.stream().allMatch(Objects::isNull),
                "New Game initializes poemwinner as a three-element zero-based list");
        for (String key : List.of("s_poemappeal", "n_poemappeal", "y_poemappeal")) {
            Object initialAppeal = session.variables().vars.get(key);
            check(initialAppeal instanceof List<?> appealList && appealList.size() == 3
                            && appealList.stream().allMatch(value -> Objects.equals(value, 0L)),
                    "New Game initializes " + key + " as a zero-filled three-element list");
        }
        Cap cap = new Cap(1280, 720); cap.res = session.resources();
        session.render(cap, 0.05);
        check(cap.texts.contains("It's time to write a poem!"),
                "first poem intro is visible in the native renderer");
        check(cap.draws.stream().anyMatch(draw -> draw.startsWith("images/bg notebook.png@")),
                "poem uses the local notebook background");
        check(cap.draws.stream().filter(draw -> draw.contains("gui/poemgame/")).count() == 3,
                "all three local character stickers render during the poem intro");
        check(List.of("History", "Skip", "Auto", "Save", "Load", "Settings").stream()
                        .allMatch(label -> cap.fontTexts.stream().anyMatch(text -> text.endsWith("|" + label))),
                "quick-menu History/Skip/Auto/Save/Load/Settings is visible during poem writing");

        session.mousePressed(640, 550, 0);
        cap.clear(); session.render(cap, 0.05);
        check(cap.texts.contains("1/20"), "word-selection screen displays the first round counter");
        check(cap.texts.stream().filter(text -> text.startsWith("term-")).count() == 10,
                "word-selection screen displays ten choices");
        eq(cap.fills, 2, "poem word choices render as plain text with no button backgrounds");
        check(session.resources().exists("bgm/4.ogg"), "poem music alias resolves to a local audio file");

        for (int i = 0; i < 20; i++) session.mousePressed(500, 175, 0);
        check(session.currentInteraction() instanceof Interaction.Say say
                        && say.text().equals("Poem completed."),
                "twenty word selections return from the native poem label to the caller");
        eq(session.variables().eval("sPointTotal"), 65.0,
                "first poem applies the five-point route bonus after using chapter index zero");
        eq(session.variables().eval("nPointTotal"), 20.0,
                "session applies the selected words' Natsuki score");
        eq(session.variables().eval("yPointTotal"), 20.0,
                "session applies the selected words' Yuri score");
        Object winners = session.variables().vars.get("poemwinner");
        check(winners instanceof List<?> list && list.size() == 3 && "sayori".equals(list.get(0)),
                "first-poem result is stored at poemwinner[0] using the three-character winner branch");
        eq(session.variables().vars.get("_return"), "sayori",
                "the native poem call writes its selected winner into store._return");
        eq(session.variables().eval("chapter"), 1L,
                "the story's explicit chapter=1 assignment runs only after the first poem completes");

        for (int attempt = 0; attempt < 3 && !(session.currentInteraction() instanceof Interaction.PoemGame); attempt++)
            session.key(VnKey.ADVANCE);
        check(session.currentInteraction() instanceof Interaction.PoemGame,
                "the second poem starts after advancing past the first response line");
        check(logs.stream().anyMatch(x -> x.contains("chapter=1") && x.contains("intro skipped")),
                "the second poem runs at chapter index one without replaying the first-poem intro");
        for (int i = 0; i < 20; i++) session.mousePressed(500, 175, 0);
        check(session.currentInteraction() instanceof Interaction.Say say
                        && say.text().equals("Second poem completed."),
                "the second poem returns to the story after twenty selections");
        Object secondWinners = session.variables().vars.get("poemwinner");
        check(secondWinners instanceof List<?> list && list.size() == 3
                        && "sayori".equals(list.get(0)) && "yuri".equals(list.get(1)),
                "poemwinner retains zero-based first and second poem results in list slots zero and one");
        eq(session.variables().vars.get("_return"), "yuri",
                "the second native poem call also writes the selected winner into store._return");
        eq(session.variables().eval("sPointTotal"), 60.0,
                "second poem does not accidentally receive the first-poem route bonus again");
        eq(session.variables().eval("chapter"), 2L,
                "the second post-poem chapter assignment advances the store to chapter two");
        for (int attempt = 0; attempt < 3 && !session.variables().vars.containsKey("second_day_appeal_probe"); attempt++)
            session.key(VnKey.ADVANCE);
        eq(session.variables().vars.get("second_day_appeal_probe"), 1L,
                "second-day poem response executes the real store[0] appeal lookup without KeyError");
        for (String key : List.of("s_poemappeal", "n_poemappeal", "y_poemappeal")) {
            Object raw = session.variables().vars.get(key);
            check(raw instanceof List<?> list && list.size() == 3,
                    key + " is a 3-element appeal list after two poems");
        }
        check(((List<?>) session.variables().vars.get("s_poemappeal")).get(0).equals(1L)
                        && ((List<?>) session.variables().vars.get("s_poemappeal")).get(1).equals(1L),
                "Sayori's appeal list stores the first and second poem score categories at zero-based day indexes");
        check(((List<?>) session.variables().vars.get("n_poemappeal")).get(0).equals(-1L)
                        && ((List<?>) session.variables().vars.get("y_poemappeal")).get(1).equals(-1L),
                "Natsuki and Yuri appeal lists retain their low-score entries without missing-index failures");

        // Simulate older saves that serialized the appeal arrays as maps with string keys.
        for (String key : List.of("s_poemappeal", "n_poemappeal", "y_poemappeal")) {
            Map<String, Object> oldMap = new LinkedHashMap<>();
            oldMap.put("0", -1L); oldMap.put("1", 1L);
            session.variables().vars.put(key, oldMap);
        }
        session.save(6);
        for (String key : List.of("s_poemappeal", "n_poemappeal", "y_poemappeal"))
            session.variables().vars.put(key, new ArrayList<>());
        session.load(6);
        for (String key : List.of("s_poemappeal", "n_poemappeal", "y_poemappeal")) {
            Object migrated = session.variables().vars.get(key);
            check(migrated instanceof List<?> list && list.size() == 3
                            && list.get(0).equals(-1L) && list.get(1).equals(1L) && list.get(2).equals(0L),
                    "old saved map for " + key + " is migrated to a padded 3-element list before script resume");
        }
        session.close();

        // The third playthrough is a separate Monika-only glitch poem, not Act 2.
        Path actThreeData = Files.createTempDirectory("doki-poem-act3-data");
        VnSession actThreeSession = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                actThreeData, null, new NullAudioBackend(), () -> {}, logs::add);
        actThreeSession.variables().persistent.map.put("playthrough", 3L);
        actThreeSession.newGame();
        check(actThreeSession.currentInteraction() instanceof Interaction.PoemGame,
                "Act 3's call poem enters the native Monika-only minigame");
        Cap actThreeCap = new Cap(1280, 720); actThreeCap.res = actThreeSession.resources();
        actThreeSession.render(actThreeCap, 0.05);
        check(actThreeCap.draws.stream().anyMatch(draw -> draw.startsWith("images/bg/notebook-glitch.png@")),
                "Act 3 poem uses the notebook-glitch background");
        check(actThreeCap.draws.stream().anyMatch(draw -> draw.startsWith("gui/poemgame/m_sticker_1.png@"))
                        && actThreeCap.draws.stream().noneMatch(draw -> draw.contains("s_sticker")
                        || draw.contains("n_sticker") || draw.contains("y_sticker")),
                "Act 3 poem shows only Monika's chibi on the left page");
        Set<String> renderedMonikaWords = new HashSet<>(actThreeCap.texts.stream()
                .filter(text -> text.length() == 6 && !text.isBlank()).toList());
        check(renderedMonikaWords.size() >= 5,
                "both Act 3 poem columns render the generated per-character Monika glitch variants");
        check(List.of("History", "Skip", "Auto", "Save", "Load", "Settings").stream()
                        .allMatch(label -> actThreeCap.fontTexts.stream().anyMatch(text -> text.endsWith("|" + label))),
                "quick-menu remains visible over the Act 3 poem-writing screen");
        for (int i = 0; i < 20; i++) actThreeSession.mousePressed(500, 175, 0);
        eq(actThreeSession.variables().vars.get("_return"), "monika",
                "the Act 3 poem returns Monika as its winner and does not award club-member points");
        actThreeSession.close();
    }

    static void testRenPyHideUnlinkSaveAndPauseApi() throws Exception {
        Path install = Files.createTempDirectory("doki-renpy-extra-api-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Files.writeString(game.getParent().resolve("script.rpy"), """
label start:
    $ renpy.pause(0.1, True, False, True)
    "Timed hard pause completed"
    $ renpy.pause(delay=None, hard=True, predict=False, modal=True)
    "This line must remain blocked"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-renpy-extra-api-data");
        Path saves = Files.createDirectories(data.resolve("saves"));
        Path slot4 = saves.resolve("slot-4.json");
        Path slot5 = saves.resolve("slot-5.json");
        Files.writeString(slot4, "not-needed-for-unlink-test", StandardCharsets.UTF_8);
        Files.writeString(slot5, "also-not-needed", StandardCharsets.UTF_8);
        Path persistent = saves.resolve("persistent.json");
        Files.writeString(persistent, "{}", StandardCharsets.UTF_8);
        Files.write(game.resolve("show-api.png"), PngWriter.encode(8, 8, new int[64]));

        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, x -> {});

        session.sceneManager().defineImage(List.of("poem"), "#000000");
        session.sceneManager().show(List.of("poem"), null, List.of(), null);
        check(session.sceneManager().scene.find("poem") != null,
                "scene contains the poem displayable before renpy.hide()");
        eq(session.variables().eval("renpy.hide('poem', layer='master')"), null,
                "renpy.hide accepts a named layer argument");
        check(session.sceneManager().scene.find("poem") == null,
                "renpy.hide removes the matching displayable tag from the scene");
        session.sceneManager().show(List.of("poem"), null, List.of(), null);
        session.variables().eval("renpy.hide_screen('poem')");
        check(session.sceneManager().scene.find("poem") == null,
                "renpy.hide_screen is accepted as a compatibility alias");

        session.variables().eval("renpy.show('images/show-api.png', at_list=[Transform(zoom=0.5, xpos=0.2, ypos=0.3)], layer='master', what=None, zorder=7, tag='show_api_transform', behind=[])");
        Sprite dynamicTransformSprite = session.sceneManager().scene.find("show_api_transform");
        check(dynamicTransformSprite != null && near(dynamicTransformSprite.transform.props.get("zoom"), 0.5, 1e-9)
                        && near(dynamicTransformSprite.transform.props.get("xpos"), 0.2, 1e-9)
                        && near(dynamicTransformSprite.transform.props.get("ypos"), 0.3, 1e-9),
                "Python Transform(zoom, xpos, ypos) is registered and applied through renpy.show at_list");
        eq(session.variables().eval("renpy.scene()"), null,
                "renpy.scene() clears the current layer and restores a black scene");
        Sprite blackScene = session.sceneManager().scene.find("bg");
        check(blackScene != null && blackScene.background && blackScene.source.solid()
                        && blackScene.source.argb() == 0xFF000000,
                "scene black is represented by a full opaque #000000 background");
        session.variables().eval("renpy.show('images/show-api.png', at_list=[i11], layer='master', what=None, zorder=7, tag='show_api', behind=[])");
        Sprite proceduralImage = session.sceneManager().scene.find("show_api");
        check(proceduralImage != null && proceduralImage.source.path().equals("images/show-api.png"),
                "renpy.show loads a direct PNG path without requiring an image-name declaration");
        check(proceduralImage.zorder == 7 && proceduralImage.atNames.contains("i11"),
                "renpy.show applies zorder and Python-visible positional transforms");
        session.variables().eval("renpy.show('images/show-api.png', [i11], 'master', None, 4, 'show_api_pos', [])");
        Sprite positionalImage = session.sceneManager().scene.find("show_api_pos");
        check(positionalImage != null && positionalImage.zorder == 4 && positionalImage.atNames.contains("i11"),
                "renpy.show accepts the full positional argument signature");
        session.variables().eval("renpy.show('poem_text', at_list=[], layer='master', what=Text('Poem page text', style='sayori_text'), zorder=2, tag='poem_text', behind=[])");
        Sprite proceduralText = session.sceneManager().scene.find("poem_text");
        check(proceduralText != null && proceduralText.source.isText()
                        && proceduralText.source.text().equals("Poem page text"),
                "renpy.show accepts a Text(...) displayable through its what argument");

        eq(session.variables().eval("renpy.unlink_save('slot-4')"), null,
                "renpy.unlink_save accepts Ren'Py slot names");
        check(!Files.exists(slot4) && Files.exists(slot5) && Files.exists(persistent),
                "renpy.unlink_save removes only the requested slot file");
        eq(session.variables().eval("renpy.unlink_save(name='slot-5.json')"), null,
                "renpy.unlink_save accepts a named physical filename argument");
        check(!Files.exists(slot5) && Files.exists(persistent),
                "renpy.unlink_save does not remove persistent.json");
        throwsRenPy(() -> session.variables().eval("renpy.unlink_save('../persistent.json')"),
                "renpy.unlink_save rejects arbitrary paths", "invalid DokiCraft save name");

        session.newGame();
        check(session.currentInteraction() instanceof Interaction.Pause timed
                        && Math.abs(timed.seconds() - 0.1) < 0.000001 && timed.hard(),
                "renpy.pause positional arguments produce a timed hard pause");
        Cap cap = new Cap(1280, 720); cap.res = session.resources();
        Interaction timedHardPause = session.currentInteraction();
        session.key(VnKey.ADVANCE);
        session.key(VnKey.MENU);
        session.setSkipping(true);
        session.mousePressed(640f, 360f, 0);
        check(session.currentInteraction() == timedHardPause && session.mode() == VnSession.Mode.GAME
                        && Boolean.FALSE.equals(session.variables().eval("renpy.is_skipping()")),
                "timed hard=True pause ignores clicks, advance/menu keys and Skip/Ctrl state");
        session.render(cap, 0.05);
        check(session.currentInteraction() == timedHardPause,
                "timed hard pause does not finish before its own timer reaches zero");
        session.render(cap, 0.05);
        check(session.currentInteraction() instanceof Interaction.Say say
                        && say.text().equals("Timed hard pause completed"),
                "timed renpy.pause resumes the Python script only after the requested delay");
        session.key(VnKey.ADVANCE); // complete the typewriter animation
        session.key(VnKey.ADVANCE); // advance to the following Python pause
        check(session.currentInteraction() instanceof Interaction.Pause hard
                        && hard.seconds() < 0 && hard.hard(),
                "renpy.pause(delay=None, hard=True) creates an indefinite hard pause");
        session.key(VnKey.ADVANCE);
        session.key(VnKey.MENU);
        session.setSkipping(true);
        session.render(cap, 0.1);
        check(session.mode() == VnSession.Mode.GAME
                        && session.currentInteraction() instanceof Interaction.Pause hard
                        && hard.seconds() < 0 && hard.hard()
                        && Boolean.FALSE.equals(session.variables().eval("renpy.is_skipping()")),
                "hard indefinite pause cannot be dismissed by click, menu, skip, or timer tick and reports not-skipping");
        session.close();
    }

    static void testFourthPlaythroughTerminalScene() throws Exception {
        Path install = Files.createTempDirectory("doki-act4-terminal-install");
        Path game = Files.createDirectories(install.resolve("game/images/menu"));
        Files.write(game.resolve("credits_temp.png"), PngWriter.encode(8, 8, new int[64]));
        Files.writeString(game.getParent().getParent().resolve("script.rpy"), """
label start:
    $ persistent.playthrough = 3
    scene black
    show final_message
    return
""", StandardCharsets.UTF_8);
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("doki-act4-terminal-data"), null, new NullAudioBackend(), () -> {}, x -> {});
        session.newGame();
        check(session.mode() == VnSession.Mode.GAME
                        && session.currentInteraction() instanceof Interaction.Pause pause && pause.hard()
                        && session.sceneManager().scene.find("final_message") != null,
                "Act 4 script end retains the final message scene instead of switching to DDLCMenu/blank");
        session.mousePressed(640f, 360f, 0);
        session.key(VnKey.ADVANCE);
        check(session.currentInteraction() instanceof Interaction.Pause pause && pause.hard()
                        && session.sceneManager().scene.find("final_message") != null,
                "terminal letter/end scene stays visible and is not accidentally dismissed");
        session.close();
    }

    static void testPoemReadingInteraction() throws Exception {
        Path install = Files.createTempDirectory("doki-poem-reading-install");
        Path game = Files.createDirectories(install.resolve("game/bg"));
        Path yuriImages = Files.createDirectories(install.resolve("game/images/yuri"));
        Files.write(yuriImages.resolve("1l.png"), PngWriter.encode(8, 8, new int[64]));
        Files.write(game.resolve("poem.jpg"), PngWriter.encode(35, 36, new int[35 * 36]));
        Path sayoriFont = Files.createDirectories(install.resolve("game/gui/font"));
        Files.write(sayoriFont.resolve("s1.ttf"), new byte[]{1, 2, 3});
        Files.write(install.resolve("game/gui/poem_dismiss.png"), PngWriter.encode(100, 20, new int[2000]));
        Files.writeString(install.resolve("game/poem-reading.rpy"), """
init python:
    def showpoem(poem):
        renpy.ui.pausebehavior()
        renpy.ui.saybehavior()
        renpy.ui.interact()
label start:
    show expression "images/yuri/1l.png" as yuri at t22
    $ showpoem(test_poem())
    $ showpoem(test_poem())
    "After poem reading"
    return
""", StandardCharsets.UTF_8);

        Path data = Files.createTempDirectory("doki-poem-reading-data");
        List<String> logs = new ArrayList<>();
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, logs::add);
        PyObject samplePoem = new PyObject() {
            @Override public Object getAttr(String name) {
                return switch (name) {
                    case "title" -> "A Test Poem";
                    case "text" -> "First line of the poem\nSecond line with more words\nThird line.";
                    case "author" -> "Sayori";
                    default -> throw new RenPyException("AttributeError: no attribute '" + name + "'");
                };
            }
            @Override public void setAttr(String name, Object value) {
                throw new RenPyException("AttributeError: poem test data is read-only");
            }
        };
        session.variables().registerFunction("test_poem", (args, kwargs) -> samplePoem);
        check(session.variables().eval("renpy.ui.interact") instanceof PyCallable,
                "renpy.ui.interact is registered as a callable in the renpy.ui namespace");
        check(session.variables().eval("renpy.ui.pausebehavior") instanceof PyCallable
                        && session.variables().eval("renpy.ui.saybehavior") instanceof PyCallable,
                "renpy.ui pausebehavior and saybehavior are registered");

        session.newGame();
        check(session.currentInteraction() instanceof Interaction.Pause pause && pause.seconds() < 0,
                "renpy.ui.interact yields an indefinite click wait instead of advancing the script");
        Sprite poemSpeaker = session.sceneManager().scene.find("yuri");
        check(poemSpeaker != null && near(poemSpeaker.centerX, 880f, 0.001f),
                "the character's t22 X position remains applied while the poem sheet is open");
        Cap cap = new Cap(1280, 720); cap.res = session.resources();
        session.render(cap, 0.05);
        check(cap.fontTexts.stream().noneMatch(text -> text.endsWith("|Settings")),
                "quick-menu is hidden while a poem sheet is open (Step 12.92)");
        check(cap.draws.contains("bg/poem.jpg@290,0 700x720"),
                "legacy poem reader uses the native 700x720 paper centered at x=290");
        check(cap.draws.contains("gui/poem_dismiss.png@875,685 100x20")
                        && Boolean.TRUE.equals(session.variables().persistent.map.get("dokicraft_poem_dismiss_seen")),
                "the dismiss hint is shown once inside the first Act 1 poem paper and is marked persistent");
        check(cap.fontPositions.contains("gui/font/s1.ttf|A Test Poem@350,60")
                        && cap.fontPositions.stream().anyMatch(x -> x.startsWith("gui/font/s1.ttf|First line of the poem@350,")),
                "Sayori's poem title and body use s1.ttf and are left-aligned inside the paper at x=350");
        check(cap.fontTexts.contains("gui/font/s1.ttf|A Test Poem")
                        && cap.fontTexts.contains("gui/font/s1.ttf|First line of the poem")
                        && cap.fontTexts.contains("gui/font/s1.ttf|Second line with more words")
                        && cap.fontTexts.contains("gui/font/s1.ttf|Third line."),
                "poem.title and poem.text from the active Python function scope render over the background with Sayori's font");
        check(cap.fontSizes.contains(30f),
                "poem body uses the enlarged 30px font while remaining wheel-scrollable");
        check(!cap.texts.contains("Click to continue"),
                "poem reading page has no extra Click to continue prompt");

        session.key(VnKey.ADVANCE);
        check(session.currentInteraction() instanceof Interaction.Pause pause && pause.seconds() < 0,
                "closing the first poem advances into the next poem display");
        cap.clear();
        session.render(cap, 0.05);
        check(!cap.draws.contains("gui/poem_dismiss.png@875,685 100x20"),
                "the dismiss hint is absent from every poem after the first Act 1 poem");
        session.key(VnKey.ADVANCE);
        check(session.currentInteraction() instanceof Interaction.Say say
                        && say.text().equals("After poem reading"),
                "click/advance dismisses the later poem sheet and resumes at the next script node");
        Sprite poemSpeakerAfter = session.sceneManager().scene.find("yuri");
        check(poemSpeakerAfter != null && near(poemSpeakerAfter.centerX, 880f, 0.001f),
                "the same character remains at t22 after call showpoem returns");
        DDLCPoemReadingRenderer scrollReader = new DDLCPoemReadingRenderer();
        Recording scrollRecording = new Recording();
        String longPoem = java.util.stream.IntStream.rangeClosed(1, 40)
                .mapToObj(i -> "Poem line " + i + " with several words")
                .collect(java.util.stream.Collectors.joining("\n"));
        scrollReader.render(scrollRecording, Stage.fit(1280, 720, 1280, 720), null,
                "Long poem", longPoem, null);
        check(scrollRecording.textDraws.stream().anyMatch(x -> x.startsWith("Poem line 1 with several words@")),
                "long poem initially shows the first body line");
        scrollReader.scroll(-1.0);
        scrollRecording.textDraws.clear();
        scrollReader.render(scrollRecording, Stage.fit(1280, 720, 1280, 720), null,
                "Long poem", longPoem, null);
        check(scrollReader.scrollOffset() > 0f
                        && scrollRecording.textDraws.stream().noneMatch(x -> x.startsWith("Poem line 1 with several words@"))
                        && scrollRecording.textDraws.stream().anyMatch(x -> x.startsWith("Poem line 3 with several words@")),
                "mouse-wheel scrolling moves the poem body within the 700x720 paper viewport");
        check(scrollReader.mousePressed(Stage.fit(1280, 720, 1280, 720), 990f, 200f),
                "poem scrollbar can be dragged at x=990, flush with the right edge of the paper");
        scrollReader.mouseReleased();
        DDLCPoemReadingRenderer shortReader = new DDLCPoemReadingRenderer();
        shortReader.render(scrollRecording, Stage.fit(1280, 720, 1280, 720), null,
                "Short poem", "Only one line.", null);
        check(shortReader.maxScroll() <= 1f
                        && !shortReader.mousePressed(Stage.fit(1280, 720, 1280, 720), 990f, 200f),
                "poem scrollbar remains hidden and cannot be dragged when the text fits the page");
        session.close();
    }

    static void testChapterTrackingAndTenMinutePause() {
        for (int chapter = 1; chapter <= 5; chapter++) {
            Script script = new Script();
            String label = "ch" + chapter + "_start";
            new RenPyParser(script).parse("game/script-ch" + chapter + ".rpyc", "label " + label + ":\n    \"chapter " + chapter + "\"\n    return\n");
            script.finish();
            RenPyVariables variables = new RenPyVariables();
            variables.vars.put("chapter", 0L);
            RenPyInterpreter interpreter = new RenPyInterpreter(script, variables, new Rec());
            interpreter.runInit();
            interpreter.start(label);
            Interaction first = interpreter.step();
            check(first instanceof Interaction.Say say && say.text().equals("chapter " + chapter),
                    "chapter entry label " + label + " begins normally");
            eq(variables.vars.get("chapter"), chapter == 1 ? 0L : (long) chapter,
                    chapter == 1
                            ? "entering script-ch1 does not advance chapter before the first poem"
                            : "later chapter source names retain their chapter fallback");
        }

        Script firstChapter = new Script();
        new RenPyParser(firstChapter).parse("game/script-ch1.rpyc", "label ch1_start:\n    \"first poem\"\n    $ chapter = 1\n    \"response phase\"\n    return\n");
        firstChapter.finish();
        RenPyVariables firstChapterVars = new RenPyVariables();
        firstChapterVars.vars.put("chapter", 0L);
        RenPyInterpreter firstChapterInterpreter = new RenPyInterpreter(firstChapter, firstChapterVars, new Rec());
        firstChapterInterpreter.runInit();
        firstChapterInterpreter.start("ch1_start");
        check(firstChapterInterpreter.step() instanceof Interaction.Say firstPoemLine
                        && firstPoemLine.text().equals("first poem"),
                "first chapter reaches the first-poem stage before advancing the chapter index");
        eq(firstChapterVars.vars.get("chapter"), 0L,
                "chapter remains zero before the script's post-poem assignment");
        check(firstChapterInterpreter.step() instanceof Interaction.Say responseLine
                        && responseLine.text().equals("response phase"),
                "post-poem script continues into the response phase");
        eq(firstChapterVars.vars.get("chapter"), 1L,
                "the explicit post-poem chapter assignment advances store.chapter to one");

        Script fallback = new Script();
        new RenPyParser(fallback).parse("shared-source.rpy", "label ch5_entry:\n    \"fallback chapter source\"\n    return\n");
        fallback.finish();
        RenPyVariables fallbackVars = new RenPyVariables();
        RenPyInterpreter fallbackInterpreter = new RenPyInterpreter(fallback, fallbackVars, new Rec());
        fallbackInterpreter.runInit(); fallbackInterpreter.start("ch5_entry"); fallbackInterpreter.step();
        eq(fallbackVars.vars.get("chapter"), 5L,
                "chapter label prefix provides a fallback when a compiled source filename is shared");

        RenPyVariables pauseVars = new RenPyVariables();
        RenPyInterpreter pause = make("label start:\n    pause 600.0\n    \"Sayori ending line may now appear\"\n    return\n", new Rec(), pauseVars);
        pause.start("start");
        Interaction longPause = pause.step();
        check(longPause instanceof Interaction.Pause p && Math.abs(p.seconds() - 600.0) < 0.0001,
                "the authored pause 600.0 keeps the Sayori ending line delayed for ten real minutes");
    }

    static void testPoemMinigame() {
        List<DDLCWordGame.Word> source = new ArrayList<>();
        for (int i = 0; i < 200; i++)
            source.add(new DDLCWordGame.Word("term" + i, 3, 1, 1, false));

        DDLCWordGame firstPoem = new DDLCWordGame(source, new Random(7), true);
        eq(firstPoem.phase(), DDLCWordGame.Phase.INTRO, "first poem shows its introductory prompt");
        check(firstPoem.choices().isEmpty(), "first poem waits for the intro confirmation");
        firstPoem.begin();
        eq(firstPoem.phase(), DDLCWordGame.Phase.WORDS, "intro confirmation begins word selection");

        Set<String> offered = new HashSet<>();
        Set<String> selected = new HashSet<>();
        for (int round = 0; round < 20; round++) {
            eq(firstPoem.choices().size(), 10, "poem round presents ten choices " + (round + 1));
            for (DDLCWordGame.Word word : firstPoem.choices())
                check(offered.add(word.text()), "poem word choices are drawn without replacement: " + word.text());
            DDLCWordGame.Word chosen = firstPoem.choices().get(0);
            check(selected.add(chosen.text()), "selected poem word is not repeated: " + chosen.text());
            firstPoem.choose(0);
        }
        check(firstPoem.isComplete(), "poem completes after twenty selections");
        eq(selected.size(), 20, "twenty distinct words were selected");
        eq(offered.size(), 200, "ten choices are removed from the pool on each of twenty turns");
        eq(firstPoem.sayoriPoints(), 60.0, "selected word points accumulate for Sayori");
        eq(firstPoem.natsukiPoints(), 20.0, "selected word points accumulate for Natsuki");
        eq(firstPoem.yuriPoints(), 20.0, "selected word points accumulate for Yuri");
        check(firstPoem.sayoriHappy(), "word preference reaction is shown for the matching character");
        firstPoem.update(0.7);
        check(!firstPoem.sayoriHappy(), "static character reaction returns to the neutral sticker");

        DDLCWordGame laterPoem = new DDLCWordGame(source, new Random(8), false);
        eq(laterPoem.phase(), DDLCWordGame.Phase.WORDS, "later poems skip the first-time intro");
        eq(laterPoem.choices().size(), 10, "later poem starts with ten choices immediately");

        List<DDLCWordGame.Word> actTwoSource = new ArrayList<>();
        for (int i = 0; i < 20; i++)
            actTwoSource.add(new DDLCWordGame.Word("sayori-only-" + i, 3, 0, 0, false));
        for (int i = 0; i < 90; i++)
            actTwoSource.add(new DDLCWordGame.Word("natsuki-word-" + i, 0, 3, 0, false));
        for (int i = 0; i < 90; i++)
            actTwoSource.add(new DDLCWordGame.Word("yuri-word-" + i, 0, 0, 3, false));
        Random forceMonikaSticker = new Random(11) {
            @Override public int nextInt(int bound) { return 0; }
        };
        DDLCWordGame actTwoPoem = new DDLCWordGame(actTwoSource, forceMonikaSticker, false, true);
        check(actTwoPoem.actTwo() && actTwoPoem.monikaGlitchSticker(),
                "Act 2 poem has an independent 1-in-11 Monika sticker event");
        int actTwoOffered = 0;
        for (int round = 0; round < 20; round++) {
            eq(actTwoPoem.choices().size(), 10, "Act 2 poem retains ten choices in round " + (round + 1));
            for (DDLCWordGame.Word word : actTwoPoem.choices()) {
                check(!(word.sayori() > 0 && word.natsuki() <= 0 && word.yuri() <= 0 && !word.glitch()),
                        "Act 2 excludes Sayori-only poem word: " + word.text());
                actTwoOffered++;
            }
            actTwoPoem.choose(0);
        }
        check(actTwoPoem.isComplete() && actTwoOffered == 200,
                "Act 2 poem completes all twenty rounds after filtering Sayori-only words");
        DDLCPoemScoring.Outcome actTwoWinner = DDLCPoemScoring.calculate(999, 40, 41, 1, 1, "sayori");
        check(List.of("natsuki", "yuri").contains(actTwoWinner.winner()),
                "Act 2 scoring cannot choose Sayori even when her score is highest");

        DDLCWordGame actThreePoem = new DDLCWordGame(source, new Random(12), false, false, true);
        check(actThreePoem.actThree() && !actThreePoem.actTwo()
                        && actThreePoem.phase() == DDLCWordGame.Phase.WORDS,
                "Act 3 poem starts directly in its dedicated mode rather than inheriting Act 2");
        eq(actThreePoem.choices().size(), 10, "Act 3 poem always presents ten Monika glitch variants");
        Set<String> actThreeWords = new HashSet<>();
        for (DDLCWordGame.Word word : actThreePoem.choices()) {
            check(word.glitch() && word.sayori() == 0 && word.natsuki() == 0 && word.yuri() == 0,
                    "Act 3 poem choices are glitch words with no club-member score: " + word.text());
            check(actThreeWords.add(word.text()), "Act 3 Monika glitch words are unique: " + word.text());
        }
        eq(actThreeWords.size(), 10, "Act 3 word columns contain ten different Monika variants");
        {
            Random probe = new Random(5);
            for (int i = 0; i < 400; i++) {
                String w = DDLCWordGame.glitchMonikaName(probe, "Monika");
                check(w.length() == 6, "glitched name keeps one symbol per letter");
                if (i > 3) break;
            }
        }

        Cap poemCanvas = new Cap(1280, 720);
        poemCanvas.sizes.put("gui/poemgame/s_sticker_1.png", new int[]{100, 100});
        poemCanvas.sizes.put("gui/poemgame/s_sticker_2.png", new int[]{100, 100});
        poemCanvas.sizes.put("gui/poemgame/n_sticker_1.png", new int[]{100, 100});
        poemCanvas.sizes.put("gui/poemgame/n_sticker_2.png", new int[]{100, 100});
        poemCanvas.sizes.put("gui/poemgame/n_sticker_2.png", new int[]{100, 100});
        poemCanvas.sizes.put("gui/poemgame/y_sticker_1.png", new int[]{100, 100});
        poemCanvas.sizes.put("gui/poemgame/y_sticker_2.png", new int[]{100, 100});
        poemCanvas.sizes.put("gui/poemgame/m_sticker_2.png", new int[]{100, 100});
        DDLCWordGame actOneStickerGame = new DDLCWordGame(source, new Random(8), false);
        new DDLCWordGameRenderer().render(poemCanvas, Stage.fit(1280, 720, 1280, 720), actOneStickerGame);
        check(poemCanvas.draws.stream().anyMatch(path -> path.startsWith("gui/poemgame/s_sticker_1.png@85,490 140x140"))
                        && poemCanvas.draws.stream().anyMatch(path -> path.startsWith("gui/poemgame/n_sticker_1.png@195,490 140x140"))
                        && poemCanvas.draws.stream().anyMatch(path -> path.startsWith("gui/poemgame/y_sticker_1.png@305,490 140x140")),
                "Act 1 poem stickers share 140px height and occupy x=85/195/305 on the left page");
        poemCanvas.draws.clear();
        DDLCWordGame actTwoStickerGame = new DDLCWordGame(actTwoSource, new Random(11) {
            @Override public int nextInt(int bound) { return 0; }
        }, false, true);
        new DDLCWordGameRenderer().render(poemCanvas, Stage.fit(1280, 720, 1280, 720), actTwoStickerGame);
        check(poemCanvas.draws.stream().noneMatch(path -> path.contains("s_sticker"))
                        && poemCanvas.draws.stream().anyMatch(path -> path.startsWith("gui/poemgame/n_sticker_1.png@120,490 140x140"))
                        && poemCanvas.draws.stream().anyMatch(path -> path.startsWith("gui/poemgame/y_sticker_1.png@245,490 140x140"))
                        && poemCanvas.draws.stream().anyMatch(path -> path.startsWith("gui/poemgame/m_sticker_2.png@110,735 140x140")),
                "Act 2 poem shows 140px Natsuki/Yuri, no Sayori, and keeps Monika below the screen initially");
        actTwoStickerGame.update(0.12);
        poemCanvas.draws.clear();
        new DDLCWordGameRenderer().render(poemCanvas, Stage.fit(1280, 720, 1280, 720), actTwoStickerGame);
        check(poemCanvas.draws.stream().anyMatch(path -> path.startsWith("gui/poemgame/m_sticker_2.png@110,640 140x140")),
                "rare Act 2 Monika sticker pops up only slightly above the bottom edge at the same 140px scale");
        actTwoStickerGame.update(0.4);
        check(actTwoStickerGame.monikaStickerY() == 735f,
                "rare Act 2 Monika sticker is hidden below the screen after 0.5 seconds");

        DDLCPoemScoring.Outcome firstOutcome = DDLCPoemScoring.calculate(100, 8, 9, 0, 1, null);
        eq(firstOutcome.winner(), "sayori", "first poem uses chapter 1's three-character winner rule");
        DDLCPoemScoring.Outcome routeBonusOutcome = DDLCPoemScoring.calculate(42, 44, 43, 0, 1, "sayori");
        eq(routeBonusOutcome.sayori(), 47.0, "chapter 1 poem applies five-point previous-route bonus");
        eq(routeBonusOutcome.winner(), "sayori", "chapter 1 uses the boosted three-character score table");
        check(routeBonusOutcome.routeBonusApplied(), "chapter 1 reports that the route bonus was applied");
        DDLCPoemScoring.Outcome stableTie = DDLCPoemScoring.calculate(30, 30, 30, 0, 1, null);
        eq(stableTie.winner(), "yuri", "chapter 1 score ties preserve DDLC's stable dictionary order");
        DDLCPoemScoring.Outcome chapterTwo = DDLCPoemScoring.calculate(100, 40, 41, 0, 2, "sayori");
        eq(chapterTwo.winner(), "yuri", "chapter 2 uses the Natsuki-vs-Yuri comparison branch");
        check(!chapterTwo.routeBonusApplied(), "chapter 2 does not reapply the chapter 1 route bonus");
        DDLCPoemScoring.Outcome laterPlaythrough = DDLCPoemScoring.calculate(100, 40, 41, 1, 1, "sayori");
        eq(laterPlaythrough.winner(), "yuri", "later playthrough preserves its Natsuki-vs-Yuri branch");

        Script nativePoemScript = new Script();
        new RenPyParser(nativePoemScript).parse("native-poem.rpy", """
label start:
    call poem
    "continued after the poem"
    return
label poem:
    "native poem label body must be replaced"
    return
""");
        nativePoemScript.finish();
        RenPyVariables nativePoemVars = new RenPyVariables();
        nativePoemVars.vars.put("full_wordlist", List.of("initialized"));
        RenPyInterpreter nativePoem = new RenPyInterpreter(nativePoemScript, nativePoemVars, new Rec());
        nativePoem.runInit();
        nativePoem.start("start");
        check(nativePoem.step() instanceof Interaction.PoemGame,
                "call to DDLC poem label yields the native poem interaction");
        nativePoem.returnFromNativeCall();
        Interaction continuation = nativePoem.step();
        check(continuation instanceof Interaction.Say say && say.text().equals("continued after the poem"),
                "native poem completion returns to the node after call poem");
        check(nativePoem.step() instanceof Interaction.End, "script ends normally after native poem continuation");
    }


    static void testAct34RollbackAndExternalCharacterProbe() throws Exception {
        Path install = Files.createTempDirectory("doki-act34-install");
        Path game = Files.createDirectories(install.resolve("game/images"));
        Path originalCharacters = Files.createDirectories(install.resolve("characters"));
        byte[] monikaBytes = new byte[]{0x4f, 0x67, 0x67, 0x53, 0x01, 0x02};
        Files.write(originalCharacters.resolve("monika.chr"), monikaBytes);
        Files.writeString(game.getParent().resolve("script.rpy"), """
label start:
    "Act 3 compatibility probe."
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-act34-data");
        boolean[] quit = {false};
        double[] mouse = {-1.0, -1.0};
        VnSession.Host host = new VnSession.Host() {
            @Override public void quit() { quit[0] = true; }
            @Override public void setMousePosition(double x, double y) { mouse[0] = x; mouse[1] = y; }
        };
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), host, x -> {});
        session.newGame();
        check(session.currentInteraction() instanceof Interaction.Say,
                "Act 3 compatibility probe starts a normal script interaction");
        Object renpyContext = session.variables().eval("renpy.context()");
        check(renpyContext instanceof RenPyContext
                        && session.variables().eval("renpy.exports.context()") == renpyContext
                        && session.variables().eval("renpy.game.context()") == renpyContext
                        && session.variables().eval("context()") == renpyContext,
                "renpy.context(), renpy.exports.context(), renpy.game.context() and store context share one live object");
        check(Boolean.TRUE.equals(session.variables().eval("renpy.context().rollback"))
                        && "start".equals(session.variables().eval("renpy.context().current"))
                        && session.variables().eval("renpy.context().return_stack") instanceof List<?>
                        && session.variables().eval("renpy.context().scene_lists['master']") instanceof List<?>,
                "Ren'Py context exposes rollback, current label, return stack and live master scene list");
        session.variables().exec(PyParser.parseBlock(LineReader.read("""
renpy.context().rollback = False
renpy.game.context().force_checkpoint = True
renpy.context().custom_act_flag = 'monika-room'
""", "context-attributes.py"), "context-attributes.py"));
        check(Boolean.FALSE.equals(session.variables().eval("renpy.exports.context().rollback"))
                        && Boolean.TRUE.equals(session.variables().eval("renpy.context().force_checkpoint"))
                        && "monika-room".equals(session.variables().eval("renpy.context().custom_act_flag"))
                        && Boolean.FALSE.equals(session.variables().eval("renpy.can_rollback()")),
                "context attribute writes update rollback state, force_checkpoint and arbitrary custom fields");
        session.variables().exec(PyParser.parseBlock(LineReader.read("renpy.context().rollback = True\n", "context-enable-rollback.py"), "context-enable-rollback.py"));
        check(Boolean.TRUE.equals(session.variables().eval("renpy.can_rollback()")),
                "setting the context rollback field back to True re-enables rollback checks");
        check(Boolean.TRUE.equals(session.variables().eval("renpy.can_rollback()"))
                        && Boolean.TRUE.equals(session.variables().eval("renpy.exports.can_rollback()")),
                "rollback query is available through renpy and renpy.exports before it is blocked");
        session.variables().eval("block_rollback()");
        check(Boolean.FALSE.equals(session.variables().eval("renpy.can_rollback()"))
                        && Boolean.FALSE.equals(session.variables().eval("renpy.exports.can_rollback()")),
                "block_rollback disables rollback queries through both public namespaces");
        session.variables().eval("renpy.exports.fix_rollback()");
        check(Boolean.FALSE.equals(session.variables().eval("renpy.can_rollback()")),
                "fix_rollback records a fixed decision point without undoing an existing block_rollback");
        session.newGame();
        session.variables().eval("fix_rollback()");
        check(Boolean.TRUE.equals(session.variables().eval("renpy.can_rollback()")),
                "fix_rollback is distinct from block_rollback and does not globally disable rollback");
        session.variables().eval("renpy.store.checkpoint('monika-room', keep_rollback=True)");
        session.variables().eval("renpy.exports.checkpoint(data='export-checkpoint', keep_rollback=False)");
        session.variables().eval("renpy.retain_after_load()");
        session.variables().eval("renpy.set_mouse_pos(321, 123)");
        Object mousePos = session.variables().eval("get_mouse_pos()");
        check(mousePos instanceof List<?> p && p.size() == 2
                        && Math.abs(((Number) p.get(0)).doubleValue() - 321.0) < .001
                        && Math.abs(((Number) p.get(1)).doubleValue() - 123.0) < .001
                        && Math.abs(mouse[0] - 321.0) < .001 && Math.abs(mouse[1] - 123.0) < .001,
                "Act 3 cursor aliases share virtual coordinates and delegate to the host window");

        session.variables().vars.put("retained_probe", "saved-value");
        session.save(1);
        session.variables().eval("renpy.retain_after_load()");
        session.variables().vars.put("retained_probe", "changed-after-retain");
        session.load(1);
        eq(session.variables().eval("retained_probe"), "changed-after-retain",
                "retain_after_load keeps store values modified after its call when a save is loaded");
        session.variables().eval("renpy.force_autosave()");
        check(Files.isRegularFile(data.resolve("saves/autosave.json")),
                "force_autosave writes a private autosave file instead of a manual slot");
        session.variables().eval("renpy.exports.force_autosave(take_screenshot=True)");
        session.variables().eval("renpy.exports.quit(0)");
        check(quit[0], "renpy.exports.quit accepts Ren'Py status arguments and invokes the host quit callback");

        String absoluteCharacterPath = originalCharacters.resolve("monika.chr").toString().replace("\\", "/");
        check(Boolean.TRUE.equals(session.variables().eval("renpy.loadable('../characters/monika.chr')"))
                        && Boolean.TRUE.equals(session.variables().eval("renpy.loadable('characters/monika.chr')"))
                        && Boolean.TRUE.equals(session.variables().eval("os.path.exists('../characters/monika.chr')"))
                        && Boolean.TRUE.equals(session.variables().eval("renpy.loadable('" + absoluteCharacterPath + "')"))
                        && Boolean.TRUE.equals(session.variables().eval("os.path.exists('" + absoluteCharacterPath + "')")),
                "the loose Monika character file is visible through both Ren'Py path forms and os.path.exists");
        Object characterBytes = session.variables().eval("open('../characters/monika.chr', 'rb').read()");
        Object absoluteCharacterBytes = session.variables().eval("open('" + absoluteCharacterPath + "', 'rb').read()");
        check(characterBytes instanceof byte[] bytes && Arrays.equals(bytes, monikaBytes)
                        && absoluteCharacterBytes instanceof byte[] absoluteBytes && Arrays.equals(absoluteBytes, monikaBytes),
                "relative and absolute game character reads use the private byte copy while validating the real install file");
        Path sandboxCopy = data.resolve("characters/monika.chr");
        check(Files.isRegularFile(sandboxCopy), "external character-file probe leaves a separate private sandbox copy");
        Files.delete(originalCharacters.resolve("monika.chr"));
        check(Boolean.FALSE.equals(session.variables().eval("renpy.loadable('../characters/monika.chr')"))
                        && Boolean.FALSE.equals(session.variables().eval("renpy.loadable('characters/monika.chr')"))
                        && Boolean.FALSE.equals(session.variables().eval("os.path.exists('../characters/monika.chr')"))
                        && Boolean.FALSE.equals(session.variables().eval("renpy.loadable('" + absoluteCharacterPath + "')"))
                        && Boolean.FALSE.equals(session.variables().eval("os.path.exists('" + absoluteCharacterPath + "')"))
                        && Files.isRegularFile(sandboxCopy),
                "deleting monika.chr in the actual DDLC install is detected immediately without deleting the sandbox copy");
        throwsRenPy(() -> session.variables().eval("renpy.file('../characters/monika.chr').read()"),
                "renpy.file rejects a character whose original loose file was removed", "FileNotFoundError");
        throwsRenPy(() -> session.variables().eval("open('../characters/monika.chr', 'rb')"),
                "builtins.open rejects a character whose original loose file was removed", "FileNotFoundError");
        session.close();
    }

    static void testReturnStackCompatibilityApi() throws Exception {
        Path install = Files.createTempDirectory("doki-return-stack-install");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), """
label start:
    call subroutine
    "after return"
    return

label subroutine:
    "inside subroutine"
    return
""", StandardCharsets.UTF_8);
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("doki-return-stack-data"), null,
                new NullAudioBackend(), () -> {}, x -> {});
        session.newGame();
        check(session.currentInteraction() instanceof Interaction.Say say
                        && say.text().contains("inside subroutine"),
                "return-stack compatibility probe is suspended inside a called label");
        Object rawStack = session.variables().eval("renpy.get_return_stack()");
        check(rawStack instanceof List<?> stack && !stack.isEmpty(),
                "renpy.get_return_stack returns the active call stack");
        session.variables().vars.put("return_stack_probe", rawStack);
        session.variables().eval("renpy.set_return_stack(return_stack_probe)");
        check(session.variables().eval("renpy.exports.get_return_stack()") instanceof List<?> exportStack
                        && exportStack.equals(rawStack),
                "get_return_stack and set_return_stack are registered in renpy and renpy.exports");
        session.variables().eval("renpy.context().set_return_stack(return_stack_probe)");
        check(session.variables().eval("renpy.game.context().get_return_stack()") instanceof List<?> contextStack
                        && contextStack.equals(rawStack),
                "context get/set_return_stack methods share the interpreter's live stack");
        session.variables().eval("renpy.exports.set_return_stack(return_stack_probe)");
        session.variables().eval("renpy.clear_retain()");
        session.variables().eval("renpy.exports.clear_retain(layer='screens', prefix='_retain')");
        session.variables().eval("renpy.game.context().clear_retain()");
        session.variables().eval("renpy.pop_call()");
        check(((List<?>) session.variables().eval("renpy.get_return_stack()")).isEmpty(),
                "renpy.pop_call removes the top call without transferring control");
        session.newGame();
        session.variables().eval("renpy.context().pop_call()");
        check(((List<?>) session.variables().eval("renpy.context().return_stack")).isEmpty(),
                "context.pop_call is available as a method on the context object");
        session.close();
    }

    static void testAct3AutoloadRedirectToMonikaRoom() throws Exception {
        Path install = Files.createTempDirectory("doki-act3-autoload-install");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Path characters = Files.createDirectories(install.resolve("characters"));
        Files.writeString(characters.resolve("monika.chr"), "monika-character-data", StandardCharsets.UTF_8);
        Files.writeString(game.resolve("script.rpy"), """
label start:
    "ordinary start should not be used"
    return

label before_main_menu:
    return

label splashscreen:
    python:
        autoload = "yuri_kill_3"
        renpy.jump(autoload)

label yuri_kill_3:
    "wrong route: Yuri ending replay"
    return

""", StandardCharsets.UTF_8);
        Files.writeString(game.resolve("script-ch30.rpy"), """
label ch30_main:
    if renpy.loadable("../characters/monika.chr"):
        "Act 3 Monika room entry"
        return
    jump ch40_main
""", StandardCharsets.UTF_8);
        Files.writeString(game.resolve("script-ch40.rpy"), """
label ch40_main:
    $ act4_entered = True
    jump credits
""", StandardCharsets.UTF_8);
        Files.writeString(game.resolve("credits.rpy"), """
label credits:
    $ credits_entered = True
    "Final credits entry"
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("doki-act3-autoload-data");
        Path saves = Files.createDirectories(data.resolve("saves"));
        Files.writeString(saves.resolve("persistent.json"), "{\"playthrough\":2}", StandardCharsets.UTF_8);
        List<String> log = new ArrayList<>();
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, log::add);
        check(session.mode() == VnSession.Mode.GAME
                        && session.currentInteraction() instanceof Interaction.Say say
                        && say.text().contains("Act 3 Monika room entry"),
                "playthrough 2 autoload yuri_kill_3 enters script-ch30 ch30_main immediately");
        check("ch30_main".equals(session.variables().eval("renpy.context().current"))
                        && session.startupOverride()
                        && log.stream().anyMatch(line -> line.contains("Act 3 autoload yuri_kill_3 redirected to ch30_main")),
                "Act 3 startup records ch30_main as the active non-menu route");
        check(session.variables().persistent.map.get("playthrough") instanceof Number n && n.longValue() == 2L,
                "autoload redirect preserves persistent.playthrough == 2");
        Files.delete(characters.resolve("monika.chr"));
        session.close();
        // Recreate the game session against the same persistent state, as a real
        // relaunch after Monika's character file has been removed would do.
        session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                data, null, new NullAudioBackend(), () -> {}, log::add);
        check(Boolean.TRUE.equals(session.variables().eval("act4_entered"))
                        && Boolean.TRUE.equals(session.variables().eval("credits_entered"))
                        && session.currentInteraction() instanceof Interaction.Say credits
                        && credits.text().contains("Final credits entry"),
                "removing characters/monika.chr redirects Act 3 Monika room to Act 4 and the credits label");
        session.close();
    }

    static void testAct34RestartSignals() throws Exception {
        for (String api : List.of("full_restart", "utter_restart")) {
            Path install = Files.createTempDirectory("doki-restart-" + api);
            Path game = Files.createDirectories(install.resolve("game/images"));
            String restartCall = api.equals("full_restart")
                    ? "renpy.exports.full_restart('fade', save=True, extension_option='accepted')"
                    : "utter_restart('accepted', extension_option=True)";
            String script = "label start:\n    python:\n        try:\n            " + restartCall + "\n        except:\n            restart_was_caught = True\n    \"unreachable after " + api + "\"\n    return\n";
            Files.writeString(game.getParent().resolve("script.rpy"), script, StandardCharsets.UTF_8);
            List<String> log = new ArrayList<>();
            VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                    Files.createTempDirectory("doki-restart-data"), null, new NullAudioBackend(), () -> {}, log::add);
            session.newGame();
            check(session.mode() == VnSession.Mode.MENU && session.currentInteraction() == null
                            && log.stream().anyMatch(line -> line.contains("[restart]") && line.contains(api)),
                    api + " performs a controlled return to the main menu and cannot be swallowed by Python except:");
            check(!session.variables().snapshotVars().containsKey("restart_was_caught"),
                    api + " is treated as script control flow rather than a catchable ordinary exception");
            session.close();
        }

        for (String[] targetCase : List.of(
                new String[]{"renpy.full_restart(transition='fade', label='restart_by_label', target='ignored', save=True, extension=True)", "restart_by_label", "full_restart"},
                new String[]{"store.full_restart('fade', None, 'restart_by_target', True, extension=True)", "restart_by_target", "full_restart"},
                new String[]{"renpy.exports.full_restart('fade', 'restart_by_label', None, True, vendor_flag=True)", "restart_by_label", "full_restart"},
                new String[]{"renpy.utter_restart('fade', 'restart_by_label', None, True, extension=True)", "restart_by_label", "utter_restart"},
                new String[]{"store.utter_restart(transition='dissolve', target='restart_by_target', save=True, vendor=True)", "restart_by_target", "utter_restart"},
                new String[]{"renpy.store.utter_restart('fade', None, 'restart_by_target', True, custom=True)", "restart_by_target", "utter_restart"})) {
            Path install = Files.createTempDirectory("doki-restart-target");
            Path game = Files.createDirectories(install.resolve("game/images"));
            Files.writeString(game.getParent().resolve("script.rpy"), """
label start:
    python:
        %s
    "unreachable after targeted full_restart"
    return
label restart_by_label:
    $ targeted_restart_label = 'label'
    "Entered target label"
    return
label restart_by_target:
    $ targeted_restart_label = 'target'
    "Entered target parameter"
    return
""".formatted(targetCase[0]), StandardCharsets.UTF_8);
            List<String> log = new ArrayList<>();
            VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                    Files.createTempDirectory("doki-restart-target-data"), null, new NullAudioBackend(), () -> {}, log::add);
            session.newGame();
            boolean targetPassed = session.mode() == VnSession.Mode.GAME
                    && session.currentInteraction() instanceof Interaction.Say say
                    && say.text().contains("Entered target")
                    && session.variables().vars.get("targeted_restart_label") instanceof String
                    && log.stream().anyMatch(line -> line.contains("requested label '") && line.contains(targetCase[1])
                    && line.contains(targetCase[2]));
            check(targetPassed, targetCase[2] + " accepts arbitrary args/kwargs and enters requested " + targetCase[1] + " label");
            session.close();
        }

        Path skipInstall = Files.createTempDirectory("doki-is-skipping");
        Path skipGame = Files.createDirectories(skipInstall.resolve("game"));
        // DDLCResourceLoader recognises a local loose game folder by its standard
        // images/ tree. Without it this fixture silently loaded the sample provider,
        // leaving the session in MENU and making all three skip-state assertions false.
        Files.createDirectories(skipGame.resolve("images"));
        Files.writeString(skipGame.resolve("script.rpy"),
                "label start:\n    \"Skip state probe\"\n    return\n", StandardCharsets.UTF_8);
        VnSession skipSession = new VnSession(new DokiConfig(skipInstall.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("doki-is-skipping-data"), null, new NullAudioBackend(), () -> {}, x -> {});
        skipSession.newGame();
        check(Boolean.FALSE.equals(skipSession.variables().eval("renpy.is_skipping()")),
                "renpy.is_skipping starts false during an ordinary interaction");
        skipSession.setSkipping(true);
        check(Boolean.TRUE.equals(skipSession.variables().eval("renpy.is_skipping()"))
                        && Boolean.TRUE.equals(skipSession.variables().eval("renpy.exports.is_skipping()"))
                        && Boolean.TRUE.equals(skipSession.variables().eval("is_skipping()")),
                "renpy.is_skipping is available through renpy, renpy.exports and the store alias");
        skipSession.setSkipping(false);
        skipSession.mousePressed(555f, 690f, 0);
        check(Boolean.TRUE.equals(skipSession.variables().eval("renpy.is_skipping()")),
                "quick-menu Skip click enables the state read by Monika's interception");
        skipSession.mousePressed(555f, 690f, 0);
        check(Boolean.FALSE.equals(skipSession.variables().eval("renpy.is_skipping()")),
                "second quick-menu Skip click disables the state");
        skipSession.setSkipping(true);
        skipSession.setSkipping(false);
        check(Boolean.FALSE.equals(skipSession.variables().eval("renpy.is_skipping()")),
                "Ctrl press/release adapter can expose and then clear the same skip state");
        Interaction skipLockLine = skipSession.currentInteraction();
        skipSession.variables().config.setAttr("allow_skipping", Boolean.FALSE);
        skipSession.setSkipping(true);
        skipSession.render(new Cap(1280, 720), 0.20);
        check(Boolean.FALSE.equals(skipSession.variables().eval("renpy.is_skipping()"))
                        && skipSession.currentInteraction() == skipLockLine,
                "config.allow_skipping=False blocks Ctrl/Skip and prevents held-skip advancement at engine level");
        Cap lockedQuickMenu = new Cap(1280, 720); skipSession.render(lockedQuickMenu, 0.01);
        skipSession.mousePressed(555f, 690f, 0);
        check(skipSession.currentInteraction() == skipLockLine
                        && Boolean.FALSE.equals(skipSession.variables().eval("renpy.is_skipping()")),
                "quick-menu Skip is disabled and its click is consumed while config.allow_skipping=False");
        skipSession.variables().config.setAttr("allow_skipping", Boolean.TRUE);
        skipSession.setSkipping(true);
        check(Boolean.TRUE.equals(skipSession.variables().eval("renpy.is_skipping()")),
                "Skip becomes available again as soon as config.allow_skipping returns to True");
        skipSession.setSkipping(false);
        skipSession.close();
    }

    static void testActThreeMonikaSkipInterception() throws Exception {
        Path install = Files.createTempDirectory("doki-act3-monika-skip-install");
        Path game = Files.createDirectories(install.resolve("game/images")).getParent();
        Files.writeString(game.resolve("script.rpy"), """
label start:
    $ m = Character("Monika", image="monika")
    jump monika_line
label monika_line:
    m "Monika is saying a very long sentence that should reveal at the fixed thirty characters per second speed."
    if renpy.is_skipping() and not persistent.tried_skip:
        $ persistent.tried_skip = True
        m "Hey! Don't skip me!"
        jump monika_line
    m "The next ordinary line."
    return
""", StandardCharsets.UTF_8);
        List<String> skipLogs = new ArrayList<>();
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("doki-act3-monika-skip-data"), null,
                new NullAudioBackend(), () -> {}, skipLogs::add);
        session.variables().persistent.map.put("playthrough", 3L);
        session.newGame();
        check(session.currentInteraction() instanceof Interaction.Say first
                        && "monika".equalsIgnoreCase(first.speaker().imageTag),
                "Act 3 Monika test starts on her monologue line");
        eq(session.currentDialogueCps(), 30,
                "Act 3 Monika's typewriter speed is fixed at 30 CPS regardless of Settings");
        session.render(new Cap(1280, 720), 0.05);
        // This is the same API the quick-menu Skip button and Ctrl adapter call.
        session.setSkipping(true);
        check(session.currentInteraction() instanceof Interaction.Say reprimand
                        && reprimand.text().equals("Hey! Don't skip me!"),
                "Skip immediately interrupts the current Monika line and yields her script-authored reprimand");
        check(Boolean.TRUE.equals(session.variables().persistent.map.get("tried_skip"))
                        && Boolean.FALSE.equals(session.variables().eval("renpy.is_skipping()")),
                "Monika's reaction records tried_skip and the runtime disables Skip immediately afterwards");
        session.key(VnKey.ADVANCE);
        session.key(VnKey.ADVANCE);
        check(session.currentInteraction() instanceof Interaction.Say repeated
                        && repeated.text().contains("Monika is saying a very long sentence"),
                "after her reprimand, the Act 3 script restarts the interrupted Monika phrase");
        session.setSkipping(true);
        check(Boolean.FALSE.equals(session.variables().eval("renpy.is_skipping()")),
                "Ctrl/Skip attempts remain blocked after persistent.tried_skip becomes true");
        Cap quickMenu = new Cap(1280, 720); session.render(quickMenu, 0.01);
        check(List.of("History", "Skip", "Auto", "Save", "Load", "Settings").stream()
                        .allMatch(label -> quickMenu.fontTexts.stream().anyMatch(text -> text.endsWith("|" + label))),
                "quick-menu remains present after Monika has locked its Skip entry");
        Interaction lockedLine = session.currentInteraction();
        session.mousePressed(555f, 690f, 0);
        check(Boolean.FALSE.equals(session.variables().eval("renpy.is_skipping()")),
                "the quick-menu Skip entry cannot reactivate skipping after Monika's reaction");
        check(session.currentInteraction() == lockedLine,
                "clicking the disabled Skip entry is consumed without advancing Monika's dialogue");
        session.close();
    }

    static void testMonikaRoomResourceAliases() throws Exception {
        Path install = Files.createTempDirectory("doki-monika-room-install");
        Path game = Files.createDirectories(install.resolve("game/images/cg/monika"));
        Files.createDirectories(install.resolve("game/images"));
        for (String name : List.of("monika_bg.png", "monika_bg_highlight.png", "monika_room.png",
                "monika_room_highlight.png", "mask.png", "mask_2.png", "mask_3.png", "maskb.png",
                "room.png", "child.png", "monika_scare.png", "monika_glitch1.png", "monika_glitch2.png")) {
            Files.write(game.resolve(name), PngWriter.encode(8, 8, new int[64]));
        }
        Path bgFiles = Files.createDirectories(install.resolve("game/images/bg"));
        for (String name : List.of("glitch-red.png", "glitch-blue.png"))
            Files.write(bgFiles.resolve(name), PngWriter.encode(8, 8, new int[64]));
        Files.write(bgFiles.resolve("end-glitch1.jpg"), new byte[]{1, 2, 3});
        for (String name : List.of("noise1.jpg", "noise2.jpg", "noise3.jpg"))
            Files.write(bgFiles.resolve(name), new byte[]{1, 2, 3});
        Path creditsFiles = Files.createDirectories(install.resolve("game/images/cg/credits"));
        for (int i = 1; i <= 10; i++) {
            Files.write(creditsFiles.resolve(i + ".png"), PngWriter.encode(8, 8, new int[64]));
            Files.write(creditsFiles.resolve(i + "b.png"), PngWriter.encode(8, 8, new int[64]));
        }
        Path menuFiles = Files.createDirectories(install.resolve("game/images/menu"));
        Files.write(menuFiles.resolve("credits_temp.png"), PngWriter.encode(8, 8, new int[64]));
        Files.write(menuFiles.resolve("credits_temp1.png"), PngWriter.encode(8, 8, new int[64]));
        Path guiFiles = Files.createDirectories(install.resolve("game/gui/poemgame"));
        Files.createDirectories(install.resolve("game/gui"));
        Files.write(install.resolve("game/gui/logo.png"), PngWriter.encode(8, 8, new int[64]));
        for (String sticker : List.of("s_sticker_1.png", "n_sticker_1.png", "y_sticker_1.png", "m_sticker_1.png"))
            Files.write(guiFiles.resolve(sticker), PngWriter.encode(8, 8, new int[64]));
        Files.writeString(install.resolve("game/script.rpy"), "label start:\n    \"room alias probe\"\n    return\n", StandardCharsets.UTF_8);
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("doki-monika-room-data"), null, new NullAudioBackend(), () -> {}, x -> {});
        Map<String, String> creditsAliases = new LinkedHashMap<>();
        creditsAliases.put("end_glitch1", "images/bg/end-glitch1.jpg");
        creditsAliases.put("credits_logo", "gui/logo.png");
        creditsAliases.put("credits_cg1", "images/cg/credits/1.png");
        creditsAliases.put("credits_cg1_locked", "images/cg/credits/1b.png");
        creditsAliases.put("credits_cg10", "images/cg/credits/10.png");
        creditsAliases.put("credits_cg10_locked", "images/cg/credits/10b.png");
        creditsAliases.put("credits_ts", "images/menu/credits_temp1.png");
        creditsAliases.put("final_message", "images/menu/credits_temp.png");
        for (Map.Entry<String, String> entry : creditsAliases.entrySet()) {
            session.sceneManager().show(List.of(entry.getKey()), entry.getKey(), null, 0);
            Sprite sprite = session.sceneManager().scene.find(entry.getKey());
            check(sprite != null && entry.getValue().equals(sprite.source.path()),
                    "Act 4 credits alias resolves through the local resource index: " + entry.getKey());
        }
        session.sceneManager().show(List.of("mcredits_1a"), "mcredits_1a", null, 0);
        check(session.sceneManager().scene.find("mcredits_1a").source.isText(),
                "mcredits_1a is credits.rpy's lyric text, not a CG stand-in (Step 12.91)");
        session.sceneManager().show(List.of("credits_header", "Concept & Game Design"), "credits_header", null, 0);
        Sprite creditHeader = session.sceneManager().scene.find("credits_header");
        check(creditHeader != null && creditHeader.source.isText()
                        && creditHeader.source.text().equals("Concept & Game Design"),
                "credits_header accepts run-time text as a ParameterizedText displayable");
        session.sceneManager().show(List.of("credits_text", "Dan Salvato"), "credits_text", null, 0);
        Sprite creditText = session.sceneManager().scene.find("credits_text");
        check(creditText != null && creditText.source.isText() && creditText.source.text().equals("Dan Salvato"),
                "credits_text accepts run-time text as a ParameterizedText displayable");
        check(session.variables().eval("renpy.display.behavior.clear_keymap_cache") instanceof PyCallable,
                "credits.rpy clear_keymap_cache is callable through renpy.display.behavior");
        Map<String, String> expected = Map.ofEntries(
                Map.entry("monika_bg", "images/cg/monika/monika_bg.png"),
                Map.entry("monika_bg_highlight", "images/cg/monika/monika_bg_highlight.png"),
                Map.entry("space_bg", "images/cg/monika/monika_bg.png"),
                Map.entry("mask_test", "images/cg/monika/mask.png"),
                Map.entry("mask_test2", "images/cg/monika/mask_2.png"),
                Map.entry("mask_test3", "images/cg/monika/mask_3.png"),
                Map.entry("mask_test4", "images/cg/monika/maskb.png"),
                Map.entry("room_mask2", "images/cg/monika/mask_2.png"),
                Map.entry("monika_room_highlight", "images/cg/monika/monika_room_highlight.png"),
                Map.entry("m_cg_room_base", "images/cg/monika/room.png"),
                Map.entry("m_cg_child", "images/cg/monika/child.png"),
                Map.entry("m_cg_scare", "images/cg/monika/monika_scare.png"),
                Map.entry("m_cg_glitch2", "images/cg/monika/monika_glitch2.png"),
                Map.entry("monika_body_glitch1", "images/cg/monika/monika_glitch1.png"),
                Map.entry("monika_body_glitch2", "images/cg/monika/monika_glitch2.png"),
                Map.entry("m_rectstatic", "images/bg/noise1.jpg"),
                Map.entry("m_rectstatic2", "images/bg/noise2.jpg"),
                Map.entry("m_rectstatic3", "images/bg/noise3.jpg"),
                Map.entry("glitch_color", "images/bg/glitch-red.png"),
                Map.entry("glitch_color2", "images/bg/glitch-blue.png"));
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            session.sceneManager().show(List.of(entry.getKey()), entry.getKey(), null, 0);
            Sprite sprite = session.sceneManager().scene.find(entry.getKey());
            check(sprite != null && sprite.source.path().equals(entry.getValue()),
                    "Act 3 Monika room / ending alias resolves to its indexed resource: " + entry.getKey());
        }
        Object registeredMaskAlias = session.variables().eval("mask_test");
        check(registeredMaskAlias instanceof ImageValue.File file
                        && file.path().equals("images/cg/monika/mask.png"),
                "mask_test is published in the global store before LiveComposite init/baking");

        // The compiled room can be a LiveComposite with a 960x540 source canvas. It
        // must be a scene/background composite rather than the 960px character pass.
        DDLCSceneManager manager = session.sceneManager();
        manager.scene.clearAll();
        List<ImageValue.Layer> roomLayers = List.of(
                new ImageValue.Layer(0, 0, "images/cg/monika/monika_bg.png"),
                new ImageValue.Layer(0, 0, "images/cg/monika/monika_room.png"),
                new ImageValue.Layer(0, 0, "images/cg/monika/monika_bg_highlight.png"),
                new ImageValue.Layer(0, 0, "images/cg/monika/mask.png"),
                new ImageValue.Layer(0, 0, "images/cg/monika/mask_2.png"));
        manager.defineImage(List.of("m_cg_room"), new ImageValue.Composite(960, 540, roomLayers));
        manager.show(List.of("m_cg_room"), "m_cg_room", null, 0);
        Sprite room = manager.scene.find("m_cg_room");
        check(room != null && room.source.composite() && room.background,
                "Act 3 Monika LiveComposite is classified as a full-screen scene background");
        Recording roomRender = new Recording();
        for (ImageValue.Layer layer : roomLayers) roomRender.sizes.put(layer.path(), new int[]{960, 540});
        new DDLCBackgroundRenderer().render(roomRender, Stage.fit(1280, 720, 1280, 720), manager.scene);
        check(roomRender.draws.size() == roomLayers.size()
                        && roomRender.draws.stream().allMatch(draw -> draw.endsWith("@0,0 1280x720")),
                "Monika background, seated-room layer, highlights and masks scale together to 1280x720");
        manager.scene.clearAll();
        manager.defineImage(List.of("monika"), new ImageValue.Composite(960, 540, List.of(
                new ImageValue.Layer(0, 0, "monika_bg"),
                new ImageValue.Layer(0, 0, "monika_room"),
                new ImageValue.Layer(0, 0, "mask_test"),
                new ImageValue.Layer(0, 0, "mask_test2"))));
        manager.show(List.of("monika"), "monika", null, 0);
        Sprite characterComposite = manager.scene.find("monika");
        check(characterComposite != null && characterComposite.background
                        && !characterComposite.transform.props.containsKey("zoom"),
                "Monika-tagged room LiveComposite bypasses the 960px character portrait transform");
        Set<String> bakedRoomPaths = new LinkedHashSet<>();
        for (ImageSource.Layer layer : characterComposite.source.layers()) bakedRoomPaths.add(layer.path());
        check(bakedRoomPaths.containsAll(Set.of("images/cg/monika/monika_bg.png",
                        "images/cg/monika/monika_room.png", "images/cg/monika/mask.png",
                        "images/cg/monika/mask_2.png")),
                "Monika room composite aliases bake to actual indexed resource paths before rendering");
        Recording characterRoomRender = new Recording();
        for (ImageSource.Layer layer : characterComposite.source.layers())
            characterRoomRender.sizes.put(layer.path(), new int[]{960, 540});
        new DDLCBackgroundRenderer().render(characterRoomRender,
                Stage.fit(1280, 720, 1280, 720), manager.scene);
        check(characterRoomRender.draws.size() == 4
                        && characterRoomRender.draws.stream().allMatch(draw -> draw.endsWith("@0,0 1280x720")),
                "a seated Monika composite named 'monika' is rendered across the full 1280x720 canvas");

        // ATL transforms are evaluated from the scene clock on each render frame.
        manager.scene.clearAll();
        Map<String, AtlProgram> motion = compileAtl("""
transform space_bg_motion:
    linear 2.0 xoffset 120
    linear 2.0 xoffset -120
    repeat
""", new ArrayList<>());
        manager.defineAnimatedTransform("space_bg_motion", motion.get("space_bg_motion"));
        manager.show(List.of("space_bg"), "space_bg", List.of("space_bg_motion"), 0);
        Recording movingRender = new Recording();
        movingRender.sizes.put("images/cg/monika/monika_bg.png", new int[]{960, 540});
        DDLCBackgroundRenderer backgroundRenderer = new DDLCBackgroundRenderer();
        backgroundRenderer.render(movingRender, Stage.fit(1280, 720, 1280, 720), manager.scene);
        String firstFrame = movingRender.draws.get(0);
        manager.scene.tick(1.0);
        backgroundRenderer.render(movingRender, Stage.fit(1280, 720, 1280, 720), manager.scene);
        String secondFrame = movingRender.draws.get(1);
        check(!firstFrame.equals(secondFrame) && secondFrame.startsWith("images/cg/monika/monika_bg.png@60,0"),
                "space_bg ATL xoffset changes in real time as the scene clock advances");
        session.close();
    }

    static void testAct4CreditsAuditReferences() throws Exception {
        Path install = Files.createTempDirectory("doki-act4-credits-audit");
        Path game = Files.createDirectories(install.resolve("game"));
        Files.createDirectories(game.resolve("images/cg/credits"));
        for (int i = 1; i <= 10; i++) {
            Files.write(game.resolve("images/cg/credits/" + i + ".png"), PngWriter.encode(4, 4, new int[16]));
            Files.write(game.resolve("images/cg/credits/" + i + "b.png"), PngWriter.encode(4, 4, new int[16]));
        }
        Path bg = Files.createDirectories(game.resolve("images/bg"));
        Files.write(bg.resolve("end-glitch1.jpg"), new byte[]{1, 2, 3});
        Path menu = Files.createDirectories(game.resolve("images/menu"));
        Files.write(menu.resolve("credits_temp.png"), PngWriter.encode(4, 4, new int[16]));
        Files.write(menu.resolve("credits_temp1.png"), PngWriter.encode(4, 4, new int[16]));
        Path gui = Files.createDirectories(game.resolve("gui/poemgame"));
        Files.createDirectories(game.resolve("gui"));
        Files.write(game.resolve("gui/logo.png"), PngWriter.encode(4, 4, new int[16]));
        for (String sticker : List.of("s_sticker_1.png", "n_sticker_1.png", "y_sticker_1.png", "m_sticker_1.png"))
            Files.write(gui.resolve(sticker), PngWriter.encode(4, 4, new int[16]));
        Path images = Files.createDirectories(game.resolve("images"));
        for (String character : List.of("sayori", "natsuki", "yuri")) {
            Path folder = Files.createDirectories(images.resolve(character));
            Files.write(folder.resolve("a.png"), PngWriter.encode(4, 4, new int[16]));
        }
        Files.write(images.resolve("sayori/end-glitch1.png"), PngWriter.encode(4, 4, new int[16]));
        Files.writeString(game.resolve("script.rpy"), """
label start:
    show end_glitch1
    show mcredits_1a
    show credits_logo
    show credits_cg1
    show credits_header "Concept & Game Design"
    show credits_text "Dan Salvato"
    show s_sticker
    show n_sticker
    show y_sticker
    show m_sticker
    show expression ("credits_cg1" + "_locked")
    show sayori
    show natsuki
    show yuri
    $ renpy.display.behavior.clear_keymap_cache()
    return
""", StandardCharsets.UTF_8);
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                Files.createTempDirectory("doki-act4-credits-audit-data"), null,
                new NullAudioBackend(), () -> {}, message -> {});
        Script auditedScript = new Script();
        new RenPyParser(auditedScript).parse("game/script.rpy", Files.readString(game.resolve("script.rpy"), StandardCharsets.UTF_8));
        auditedScript.finish();
        check(session.sceneManager().hasRegisteredImage(List.of("sayori", "end-glitch")),
                "script-ch40 Sayori end-glitch compound image name is registered from the indexed resource");
        List<ScriptReferenceAuditor.Finding> findings = ScriptReferenceAuditor.audit(
                auditedScript, session.variables(), session.sceneManager());
        check(findings.isEmpty(), "Act 4 credits and script-ch40 image names plus behavior API are registered");
        session.variables().persistent.map.put("playthrough", 3L);
        session.render(new Cap(1280, 720), 0.0);
        check(!session.menu().isActTwo() && !session.menu().isMonikaVisible(),
                "VnSession applies the Act 4 main-menu cast when persistent.playthrough is 3");
        session.close();
    }

    static void testUnregisteredAstAudit() throws Exception {
        Path install = Files.createTempDirectory("doki-unregistered-audit-install");
        Path game = Files.createDirectories(install.resolve("game/images" )).getParent();
        Files.writeString(game.resolve("script.rpy"), """
label start:
    "audit startup"
    return
label unused_audit_route:
    show absent_act3_image
    $ renpy.missing_act3_api()
    jump missing_act3_label
""", StandardCharsets.UTF_8);
        Files.writeString(game.resolve("script-ch40.rpy"), """
label act4_audit_route:
    show absent_act4_image
    $ store.missing_act4_api()
    call missing_act4_call
""", StandardCharsets.UTF_8);
        Files.writeString(game.resolve("credits.rpy"), """
label credits_audit_route:
    show absent_credits_image
    $ renpy.missing_credits_api()
    jump missing_credits_label
""", StandardCharsets.UTF_8);
        List<String> auditLog = new ArrayList<>();
        Path dataDir = Files.createTempDirectory("doki-unregistered-audit-data");
        VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                dataDir, null, new NullAudioBackend(), () -> {}, auditLog::add);
        session.newGame();
        check(auditLog.stream().anyMatch(line -> line.contains("[audit_unregistered]")
                        && line.contains("absent_act4_image") && line.contains("script-ch40.rpy")),
                "one-shot AST auditor reports unresolved Act 4 image references");
        check(auditLog.stream().anyMatch(line -> line.contains("[audit_unregistered]")
                        && line.contains("renpy.missing_credits_api") && line.contains("credits.rpy")),
                "one-shot AST auditor reports unresolved renpy.* calls in credits");
        check(auditLog.stream().anyMatch(line -> line.contains("[audit_unregistered]")
                        && line.contains("store.missing_act4_api") && line.contains("script-ch40.rpy")),
                "one-shot AST auditor reports unresolved store.* calls in Act 4");
        check(auditLog.stream().anyMatch(line -> line.contains("[audit_unregistered]")
                        && line.contains("missing_credits_label") && line.contains("credits.rpy")),
                "one-shot AST auditor reports unresolved jump destinations in credits");
        check(auditLog.stream().anyMatch(line -> line.contains("[audit_unregistered]")
                        && line.contains("missing_act4_call") && line.contains("script-ch40.rpy")),
                "one-shot AST auditor reports unresolved call destinations in Act 4");
        check(Files.isRegularFile(dataDir.resolve("dokicraft-audit-unregistered.txt")),
                "unregistered static reference audit is saved beside latest-log diagnostics");
        long reportsBefore = auditLog.stream().filter(line -> line.contains("Report written:")
                && line.contains("audit-unregistered")).count();
        session.close();
        check(reportsBefore == 1, "unregistered-reference audit is emitted exactly once at startup");
    }

    static void testRestartRunsInitFromFreshBaseline() throws Exception {
        for (String restartApi : List.of("full_restart", "utter_restart")) {
            Path install = Files.createTempDirectory("doki-fresh-restart-init-" + restartApi);
            Path game = Files.createDirectories(install.resolve("game/images")).getParent();
            String restartCall = "renpy." + restartApi + "(label='act4_probe')";
            Files.writeString(game.resolve("script.rpy"), """
init python:
    if config.layers is None:
        config.layers = ['screens']
    config.layers.remove('screens')
label start:
    $ persistent.restart_probe = True
    $ %s
label act4_probe:
    "Act 4 init restarted from a clean config namespace."
    return
""".formatted(restartCall), StandardCharsets.UTF_8);
            List<String> restartLog = new ArrayList<>();
            VnSession session = new VnSession(new DokiConfig(install.toString(), "", "start", 1280, 720),
                    Files.createTempDirectory("doki-fresh-restart-init-data"), null,
                    new NullAudioBackend(), () -> {}, restartLog::add);
            session.newGame();
            check(session.mode() == VnSession.Mode.GAME
                            && session.currentInteraction() instanceof Interaction.Say say
                            && say.text().contains("Act 4 init restarted"),
                    restartApi + " re-runs init python after restoring config lists and enters the Act 4 target label");
            check(Boolean.TRUE.equals(session.variables().persistent.map.get("restart_probe")),
                    restartApi + " retains persistent progression while rebuilding init state");
            session.close();
        }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        testPreInitRestartBaseline(); testLanguage(); testDdLcCompatibilityStubs(); testPython(); testDateTime(); testResources(); testScene(); testDdlcPositionTransformPresets(); testCgLayerRendering(); testAudio(); testJsonAndStorage(); testDialogue(); testComposite(); testAtl(); testMenuTheme(); testMenuRender(); testAnimatedMenuPresentation(); testResourceIndex(); testMenuInput(); testFontSpacing(); testTtfGlyphAtlas(); testSessionLocalCopy(); testWindowShowHide(); testAct1CharacterGuardAndPythonJump(); testFirstRunMarkerAndCharacterReset(); testStartupSystemLabels(); testUnlinkPersistentDuringSplashStartup(); testDdlcPositionPresetRuntimeBindings(); testInitPythonGlobalsSurviveGameReset(); testRenPyTracebackArtifact(); testRenPyMusicAndSoundApi(); testRenPyListSavedGamesApi(); testSavePersistentPythonApi(); testRenPyHideUnlinkSaveAndPauseApi(); testChapterTrackingAndTenMinutePause(); testFourthPlaythroughTerminalScene(); testPoemMinigame(); testPoemSessionIntegration(); testPoemReadingInteraction(); testDisplayMenuApi(); testCallScreenApi(); testAct34RollbackAndExternalCharacterProbe(); testReturnStackCompatibilityApi(); testAct3AutoloadRedirectToMonikaRoom(); testAct34RestartSignals(); testActThreeMonikaSkipInterception(); testMonikaRoomResourceAliases(); testAct4CreditsAuditReferences(); testRestartRunsInitFromFreshBaseline(); testUnregisteredAstAudit(); testRenderUsesFullFrameDelta(); testSession();
        System.out.println("Passed: " + passed + ", failed: " + failed);
        if (failed > 0) System.exit(1);
    }
}
