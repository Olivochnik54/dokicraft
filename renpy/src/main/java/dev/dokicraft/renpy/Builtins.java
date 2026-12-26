package dev.dokicraft.renpy;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Встроенные функции и значения: len, str, int, Character, Dissolve, Fade, Solid, Image, переходы, renpy.random. */
final class Builtins {
    private static final AtomicLong DYNAMIC_TRANSFORM_IDS = new AtomicLong();
    static void install(RenPyVariables v) {
        // Standard-library datetime compatibility for DDLC's splash/startup scripts.
        PythonDateTimeModule.install(v);
        // Ren'Py's _() marks a string for translation. DokiCraft does not yet load
        // Ren'Py translation catalogs, so preserve the source text as the fallback.
        // Returning the original object (rather than coercing it) also matches the
        // identity behavior needed by init expressions that wrap translated strings.
        v.registerFunction("_", (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("TypeError: _() requires a text argument");
            return a.get(0);
        });
        v.registerFunction("len", (a, k) -> {
            Object o = a.get(0);
            if (o instanceof String s) return (long) s.length();
            if (o instanceof Collection<?> c) return (long) c.size();
            if (o instanceof Map<?, ?> m) return (long) m.size();
            if (o instanceof byte[] bytes) return (long) bytes.length;
            throw new RenPyException("len() of unsized object");
        });
        v.registerFunction("str", (a, k) -> a.isEmpty() ? "" : Py.str(a.get(0)));
        v.registerFunction("repr", (a, k) -> Py.repr(a.get(0)));
        // splash.rpy and later Python blocks use the standard namespace introspection
        // helpers when entering Act 3. Return snapshots of the live Ren'Py store/local scope.
        v.registerFunction("globals", (a, k) -> {
            if (!a.isEmpty() || !k.isEmpty()) throw new RenPyException("TypeError: globals() takes no arguments");
            return v.globalSnapshot();
        });
        v.registerFunction("locals", (a, k) -> {
            if (!a.isEmpty() || !k.isEmpty()) throw new RenPyException("TypeError: locals() takes no arguments");
            return v.localSnapshot();
        });
        // Python eval() is used by DDLC scripts to evaluate a dynamically-built
        // expression (for example, a variable/route lookup). Evaluate only through
        // DokiCraft's restricted Ren'Py expression parser; never delegate to Java,
        // a scripting engine, or the host JVM.
        v.registerFunction("eval", (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("TypeError: eval() missing required argument 'expression'");
            if (a.size() > 1 || !k.isEmpty())
                throw new RenPyException("TypeError: this compatibility eval() accepts one expression string");
            Object expression = a.get(0);
            if (!(expression instanceof String source))
                throw new RenPyException("TypeError: eval() arg 1 must be a string");
            return v.eval(source);
        });
        v.registerFunction("int", (a, k) -> {
            Object o = a.get(0);
            if (o instanceof String s) { try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { throw new RenPyException("ValueError: invalid literal for int(): " + s); } }
            if (o instanceof Boolean b) return b ? 1L : 0L;
            return (long) Py.dbl(o);
        });
        v.registerFunction("float", (a, k) -> {
            Object o = a.get(0);
            if (o instanceof String s) { try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { throw new RenPyException("ValueError: invalid literal for float(): " + s); } }
            return Py.dbl(o);
        });
        v.registerFunction("bool", (a, k) -> !a.isEmpty() && Py.truthy(a.get(0)));
        v.registerFunction("abs", (a, k) -> a.get(0) instanceof Long l ? (Object) Math.abs(l) : (Object) Math.abs(Py.dbl(a.get(0))));
        v.registerFunction("min", (a, k) -> extreme(a, -1));
        v.registerFunction("max", (a, k) -> extreme(a, 1));
        v.registerFunction("sum", (a, k) -> {
            Object acc = a.size() > 1 ? a.get(1) : 0L;
            for (Object o : (Iterable<?>) a.get(0)) acc = RenPyVariables.binary("+", acc, o);
            return acc;
        });
        v.registerFunction("all", (a, k) -> {
            requireBuiltinArgs("all", a, k, 1, 1);
            for (Object value : iterableValues(a.get(0), "all")) if (!Py.truthy(value)) return Boolean.FALSE;
            return Boolean.TRUE;
        });
        v.registerFunction("any", (a, k) -> {
            requireBuiltinArgs("any", a, k, 1, 1);
            for (Object value : iterableValues(a.get(0), "any")) if (Py.truthy(value)) return Boolean.TRUE;
            return Boolean.FALSE;
        });
        // Python 2's map/filter/zip/enumerate return eager lists. DokiCraft stores
        // tuples as ordinary lists internally, matching the rest of its Python AST.
        v.registerFunction("map", (a, k) -> pythonMap(a, k));
        v.registerFunction("filter", (a, k) -> pythonFilter(a, k));
        v.registerFunction("zip", (a, k) -> pythonZip(a, k));
        v.registerFunction("enumerate", (a, k) -> pythonEnumerate(a, k));
        v.registerFunction("round", (a, k) -> {
            double x = Py.dbl(a.get(0));
            if (a.size() > 1) { double m = Math.pow(10, Py.dbl(a.get(1))); return Math.rint(x * m) / m; }
            return (long) Math.rint(x);
        });
        v.registerFunction("range", (a, k) -> {
            long s = 0, e, st = 1;
            if (a.size() == 1) e = (Long) a.get(0); else { s = (Long) a.get(0); e = (Long) a.get(1); if (a.size() > 2) st = (Long) a.get(2); }
            if (st == 0) throw new RenPyException("range() step must not be zero");
            List<Object> out = new ArrayList<>();
            for (long i = s; st > 0 ? i < e : i > e; i += st) { out.add(i); if (out.size() > 1_000_000) throw new RenPyException("range too large"); }
            return out;
        });
        v.registerFunction("list", (a, k) -> {
            List<Object> out = new ArrayList<>();
            if (!a.isEmpty()) for (Object o : (Iterable<?>) a.get(0)) out.add(o);
            return out;
        });
        v.registerFunction("set", (a, k) -> pythonSetConstructor("set", false, a, k));
        v.registerFunction("frozenset", (a, k) -> pythonSetConstructor("frozenset", true, a, k));
        v.registerFunction("sorted", (a, k) -> pythonSorted(a, k));
        v.registerFunction("reversed", (a, k) -> {
            requireBuiltinArgs("reversed", a, k, 1, 1);
            List<Object> out = iterableValues(a.get(0), "reversed");
            Collections.reverse(out);
            return out;
        });
        v.registerFunction("chr", (a, k) -> {
            requireBuiltinArgs("chr", a, k, 1, 1);
            long code = integerValue(a.get(0), "chr");
            // DDLC's Ren'Py runtime is Python 2: chr() returns a one-byte string;
            // Unicode code points are handled by the separate unichr API.
            if (code < 0 || code > 255) throw new RenPyException("ValueError: chr() arg not in range(256)");
            return String.valueOf((char) code);
        });
        v.registerFunction("ord", (a, k) -> {
            requireBuiltinArgs("ord", a, k, 1, 1);
            Object value = a.get(0);
            if (value instanceof String text && text.codePointCount(0, text.length()) == 1)
                return (long) text.codePointAt(0);
            if (value instanceof byte[] bytes && bytes.length == 1) return (long) (bytes[0] & 0xFF);
            throw new RenPyException("TypeError: ord() expected a character, but string of length "
                    + (value instanceof String text ? text.codePointCount(0, text.length()) : 0) + " found");
        });
        v.registerFunction("hex", (a, k) -> {
            requireBuiltinArgs("hex", a, k, 1, 1);
            long number = integerValue(a.get(0), "hex");
            return number < 0 ? "-0x" + Long.toHexString(-number) : "0x" + Long.toHexString(number);
        });
        v.registerFunction("bin", (a, k) -> {
            requireBuiltinArgs("bin", a, k, 1, 1);
            long number = integerValue(a.get(0), "bin");
            return number < 0 ? "-0b" + Long.toBinaryString(-number) : "0b" + Long.toBinaryString(number);
        });

        // --- Ren'Py / DDLC compatibility ---
        // DDLC imports the optional "singleton" helper to create an OS-level process lock.
        // A DokiCraft session already has one engine instance, so the lock is unnecessary;
        // keep the API shape without creating files, loading Python modules, or executing code.
        v.registerFunction("singleton.SingleInstance", (a, k) -> {
            NamespaceObj instance = new NamespaceObj(true);
            instance.map.put("initialized", Boolean.TRUE);
            instance.map.put("lockfile", "");
            return instance;
        });
        v.registerFunction("singleton.f", (a, k) -> null);

        // Ren'Py's build module is used by options.rpy to describe distributable archives
        // and file classifications. These calls are build-time metadata only; they must
        // be callable during a game session, but have no runtime effect in DokiCraft.
        PyCallable buildMetadataNoOp = (a, k) -> null;
        v.registerFunction("build.archive", buildMetadataNoOp);
        v.registerFunction("build.classify", buildMetadataNoOp);
        v.registerFunction("build.documentation", buildMetadataNoOp);

        // Ren'Py's global style object is a large styling subsystem. DokiCraft does not
        // render Ren'Py styles yet, but scripts may inspect or configure style properties
        // during init. A permissive inert namespace prevents those optional declarations
        // from aborting script loading; actual style rendering remains unsupported.
        v.registerValue("style", new StyleNamespace());

        // Ren'Py's GUI configuration module is initialized by gui.rpy before the
        // story starts. The visual presentation is owned by DokiCraft, so gui.init
        // records no external state; the namespace still accepts the standard
        // gui.* assignments used by the compiled game scripts.
        v.registerFunction("gui.init", (a, k) -> null);
        v.registerFunction("gui.preference", (a, k) -> a.size() > 1 ? a.get(1) : null);
        v.registerFunction("gui.variant", (a, k) -> Boolean.FALSE);
        v.registerFunction("gui.rebuild", (a, k) -> null);
        v.registerValue("gui.text_size", 30L);
        v.registerValue("gui.name_text_size", 30L);
        v.registerValue("gui.interface_text_size", 22L);
        v.registerValue("gui.label_text_size", 26L);
        v.registerValue("gui.notify_text_size", 16L);
        v.registerValue("gui.text_font", "DejaVuSans.ttf");
        v.registerValue("gui.name_text_font", "DejaVuSans.ttf");
        v.registerValue("gui.interface_text_font", "DejaVuSans.ttf");
        v.registerValue("gui.text_color", "#ffffff");
        v.registerValue("gui.interface_text_color", "#ffffff");
        v.registerValue("gui.accent_color", "#c8ffc8");
        v.registerValue("gui.idle_color", "#888888");
        v.registerValue("gui.hover_color", "#ffffff");
        v.registerValue("gui.selected_color", "#ffffff");
        v.registerValue("gui.insensitive_color", "#888888");
        v.registerValue("gui.muted_color", "#888888");
        v.registerValue("gui.hover_muted_color", "#c0c0c0");
        v.registerValue("gui.textbox_height", 120L);
        v.registerValue("gui.dialogue_width", 1000L);
        v.registerValue("gui.dialogue_xpos", 140L);
        v.registerValue("gui.dialogue_ypos", 570L);
        v.registerValue("gui.name_xpos", 140L);
        v.registerValue("gui.name_ypos", 540L);

        // --- Ren'Py ---
        // A few compiled DDLC image/init expressions reach this compatibility layer
        // with `subpixel` represented as a bare name instead of an ATL property.
        // Ren'Py's default is false; expose that default so script initialization
        // does not abort. This is a compatibility fallback, not subpixel rendering.
        v.registerValue("subpixel", Boolean.FALSE);

        // Ren'Py's default keymap is a dictionary of action names to key bindings.
        // DDLC mutates a few lists during init (notably game_menu.remove and
        // hide_windows.append), so provide only the entries it expects and keep
        // the data isolated from Minecraft's own key bindings.
        Map<String, Object> keymap = new LinkedHashMap<>();
        keymap.put("game_menu", new ArrayList<>(List.of("K_ESCAPE", "K_MENU", "mouseup_3")));
        // Ren'Py 6.99 (the generation used by DDLC 1.1.1) provides these
        // default dismiss bindings. DDLC's compiled init code mutates this list.
        keymap.put("dismiss", new ArrayList<>(List.of("mouseup_1", "K_RETURN", "K_SPACE", "K_KP_ENTER")));
        keymap.put("hide_windows", new ArrayList<>(List.of("mouseup_2")));
        keymap.put("self_voicing", new ArrayList<>(List.of("v")));
        keymap.put("clipboard_voicing", new ArrayList<>(List.of("shift+v")));
        keymap.put("toggle_skip", new ArrayList<>(List.of("K_TAB")));
        v.registerValue("config.keymap", keymap);

        PyCallable characterFactory = (a, k) -> {
            Object nm = a.isEmpty() ? k.get("name") : a.get(0);
            int color = 0xFFFFFFFF;
            if (k.get("color") instanceof String c) color = Py.parseColor(c);
            else if (k.get("who_color") instanceof String c) color = Py.parseColor(c);
            String img = k.get("image") instanceof String s ? s : null;
            boolean dynamic = Py.truthy(k.get("dynamic"));

            // Ren'Py stores the default interaction/display options on every
            // Character instance in `display_args`. Preserve the options supplied
            // to Character(...), so script helpers such as DDLC's Act 3 setup can
            // inspect or mutate them instead of failing attribute lookup.
            Map<String, Object> displayArgs = CharacterDef.defaultDisplayArgs();
            for (String option : List.of("interact", "slow", "afm", "ctc", "ctc_pause",
                    "ctc_timedpause", "ctc_position", "all_at_once", "with_none", "callback", "type")) {
                if (k.containsKey(option)) displayArgs.put(option, k.get(option));
            }

            // ADVCharacter exposes these dictionaries as part of its public API.
            // In Ren'Py, properties prefixed with who_/what_/window_/show_/cb_ are
            // stripped of their prefix and routed to the corresponding argument map.
            Map<String, Object> whoArgs = CharacterDef.defaultTextArgs();
            Map<String, Object> whatArgs = CharacterDef.defaultTextArgs();
            Map<String, Object> windowArgs = new LinkedHashMap<>();
            Map<String, Object> showArgs = new LinkedHashMap<>();
            Map<String, Object> cbArgs = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : k.entrySet()) {
                String property = entry.getKey();
                Object value = entry.getValue();
                if (property.equals("slow_abortable")) {
                    whatArgs.put("slow_abortable", value);
                } else if (property.startsWith("who_") && !property.equals("who_prefix")
                        && !property.equals("who_suffix")) {
                    whoArgs.put(property.substring(4), value);
                } else if (property.startsWith("what_") && !property.equals("what_prefix")
                        && !property.equals("what_suffix")) {
                    whatArgs.put(property.substring(5), value);
                } else if (property.startsWith("window_")) {
                    windowArgs.put(property.substring(7), value);
                } else if (property.startsWith("show_")) {
                    showArgs.put(property.substring(5), value);
                } else if (property.startsWith("cb_")) {
                    cbArgs.put(property.substring(3), value);
                }
            }
            // Legacy Ren'Py configurations use who_color as a Character property.
            if (k.get("who_color") instanceof String whoColor) whoArgs.put("color", whoColor);

            return new CharacterDef(nm, color, img,
                    stringOrNull(k.get("what_prefix")), stringOrNull(k.get("what_suffix")), dynamic,
                    stringOrNull(k.get("who_prefix")), stringOrNull(k.get("who_suffix")), v, displayArgs,
                    whoArgs, whatArgs, windowArgs, showArgs, cbArgs);
        };
        v.registerFunction("Character", characterFactory);
        // Ren'Py's DynamicCharacter is Character(name_expr, dynamic=True): the
        // expression string is evaluated for every dialogue line, not at define time.
        v.registerFunction("DynamicCharacter", (a, k) -> {
            Map<String, Object> options = new LinkedHashMap<>(k);
            options.put("dynamic", Boolean.TRUE);
            return characterFactory.call(a, options);
        });
        v.registerFunction("Solid", (a, k) -> new ImageValue.Solid(Py.parseColor((String) a.get(0))));
        v.registerFunction("Image", (a, k) -> new ImageValue.File((String) a.get(0)));
        // Python-level Transform(...) is also used as an object in `at_list`.
        // Store its native transform properties in a RenPyTransformValue; the host
        // registers it with the scene manager when the value is consumed by show().
        v.registerFunction("Transform", (a, k) -> {
            if (a.size() > 1)
                throw new RenPyException("TypeError: Transform() accepts at most one child displayable");
            Map<String, Object> properties = new LinkedHashMap<>(k);
            properties.remove("child"); // child wrapping is handled by displayable constructors, not at_list.
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                Object value = entry.getValue();
                if (!(value instanceof Number) && !(value instanceof Boolean))
                    throw new RenPyException("TypeError: Transform property '" + entry.getKey() + "' must be numeric");
            }
            String name = "__dynamic_transform_" + DYNAMIC_TRANSFORM_IDS.incrementAndGet();
            return new RenPyTransformValue(name, properties);
        });
        // LiveTile is Ren'Py's historical name for Tile (the alias remains supported
        // for old games). Keep the child displayable intact so image declarations can
        // load; the current scene backend does not yet repeat the texture to fill its
        // allocated rectangle, so this is deliberately a compatibility passthrough.
        PyCallable tilePassthrough = (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("TypeError: Tile() missing required argument 'child'");
            if (a.size() > 2) throw new RenPyException("TypeError: Tile() accepts child and optional style");
            return a.get(0);
        };
        v.registerFunction("Tile", tilePassthrough);
        v.registerFunction("LiveTile", tilePassthrough);
        // ParameterizedText is a displayable template: Ren'Py supplies the actual
        // string at the show site. Keep style and display properties as structured
        // data. Fixed-content Text is handled separately below and can be drawn by
        // the scene renderer without requiring the screen subsystem.
        v.registerFunction("ParameterizedText", (a, k) -> {
            if (a.size() > 1)
                throw new RenPyException("TypeError: ParameterizedText accepts at most one positional style argument");
            if (!a.isEmpty() && k.containsKey("style"))
                throw new RenPyException("TypeError: ParameterizedText got multiple values for argument 'style'");
            Object styleValue = !a.isEmpty() ? a.get(0) : k.getOrDefault("style", "default");
            if (!(styleValue instanceof String style))
                throw new RenPyException("TypeError: ParameterizedText style must be a string");
            Map<String, Object> properties = new LinkedHashMap<>(k);
            properties.remove("style");
            return new ImageValue.ParameterizedText(style, properties);
        });
        // Text is the fixed-content sibling of ParameterizedText. Unlike the
        // latter, it already has its text when the displayable is constructed.
        // Preserve the style and display properties so the scene layer can draw
        // it as text rather than accidentally treating it as an image filename.
        v.registerFunction("Text", (a, k) -> {
            if (a.isEmpty())
                throw new RenPyException("TypeError: Text() missing required argument 'text'");
            if (a.size() > 5)
                throw new RenPyException("TypeError: Text() accepts at most five positional arguments");
            Map<String, Object> properties = new LinkedHashMap<>(k);
            String[] optional = {"slow", "scope", "substitute", "slow_done"};
            for (int i = 1; i < a.size(); i++) {
                String parameter = optional[i - 1];
                if (properties.containsKey(parameter))
                    throw new RenPyException("TypeError: Text() got multiple values for argument '" + parameter + "'");
                properties.put(parameter, a.get(i));
            }
            Object styleValue = properties.remove("style");
            if (styleValue != null && !(styleValue instanceof String))
                throw new RenPyException("TypeError: Text style must be a string");
            String style = styleValue instanceof String s ? s : "default";
            return new ImageValue.Text(Py.str(a.get(0)), style, properties);
        });
        // ConditionSwitch takes (Python-condition-string, displayable) pairs. Keep the
        // condition strings unevaluated until the image is shown so persistent/game
        // variables can change which displayable is selected later in the session.
        v.registerFunction("ConditionSwitch", (a, k) -> {
            if (a.isEmpty() || (a.size() & 1) != 0)
                throw new RenPyException("ConditionSwitch expects condition/displayable pairs (an even number of arguments)");
            List<ImageValue.ConditionBranch> branches = new ArrayList<>();
            for (int i = 0; i < a.size(); i += 2) {
                Object condition = a.get(i);
                if (condition != null && !(condition instanceof String))
                    throw new RenPyException("ConditionSwitch condition must be a string, got " + Py.repr(condition));
                branches.add(new ImageValue.ConditionBranch((String) condition, a.get(i + 1)));
            }
            return new ImageValue.ConditionSwitch(branches, expression -> Py.truthy(v.eval(expression)));
        });
        v.registerFunction("Dissolve", (a, k) -> TransitionSpec.dissolve(Py.dbl(a.get(0))));
        // DDLC transforms.rpy builds scene changes from these two Ren'Py transition helpers.
        // Pause is a transition class (not the ATL pause statement); MultipleTransition
        // consumes one alternating list of scene displayables and transition objects.
        v.registerFunction("Pause", (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("Pause expects a duration");
            return TransitionSpec.pause(Py.dbl(a.get(0)));
        });
        v.registerFunction("MultipleTransition", (a, k) -> {
            if (a.isEmpty() || !(a.get(0) instanceof List<?> sequence))
                throw new RenPyException("MultipleTransition expects one list argument");
            return TransitionSpec.multiple(sequence);
        });
        // ImageDissolve(control, delay, ...) uses a mask in Ren'Py. DokiCraft's
        // first transition backend does not yet implement mask sampling, but it can
        // preserve the timeline and render the same duration as a regular dissolve.
        v.registerFunction("ImageDissolve", (a, k) -> {
            if (a.size() < 2) throw new RenPyException("ImageDissolve expects a control image and duration");
            return TransitionSpec.dissolve(Py.dbl(a.get(1)));
        });
        // A missing compiled definition must not prevent the opening scene from running.
        // If transforms.rpy successfully defines this name, RenPyVariables.defined takes
        // precedence over this conservative one-second dissolve fallback.
        v.registerValue("dissolve_scene_full", TransitionSpec.dissolve(1.0));

        // GUI scripts use Ren'Py's Borders(left, top, right, bottom) value while building
        // style configuration. DokiCraft does not render Ren'Py styles yet, so preserve the
        // values as inert data instead of failing script initialization with NameError.
        v.registerFunction("Borders", (a, k) -> {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("values", new ArrayList<>(a));
            value.put("named", new LinkedHashMap<>(k));
            return value;
        });
        v.registerFunction("Fade", (a, k) -> {
            int col = 0xFF000000;
            if (k.get("color") instanceof String c) col = Py.parseColor(c);
            return TransitionSpec.fade(Py.dbl(a.get(0)), Py.dbl(a.get(1)), Py.dbl(a.get(2)), col);
        });
        PyCallable composite = (a, k) -> composite(a);
        v.registerFunction("LiveComposite", composite);
        v.registerFunction("Composite", composite);
        v.registerFunction("im.Composite", composite);
        v.registerFunction("im.Image", (a, k) -> new ImageValue.File((String) a.get(0)));
        registerColorMatrixApis(v);
        v.registerValue("dissolve", TransitionSpec.DISSOLVE);
        v.registerValue("fade", TransitionSpec.FADE);
        v.registerValue("cut", null);
        for (String d : new String[]{"inleft", "inright", "outleft", "outright"}) {
            v.registerValue("move" + d, TransitionSpec.slide("move" + d, 0.5));
            v.registerValue("ease" + d, TransitionSpec.slide("move" + d, 0.5));
        }
        // Ren'Py's character exit aliases are fades plus a short lateral movement
        // in DokiCraft's scene renderer (SceneState handles both channels together).
        v.registerValue("lhide", TransitionSpec.slide("lhide", 0.5));
        v.registerValue("rhide", TransitionSpec.slide("rhide", 0.5));
        v.registerValue("hide", TransitionSpec.dissolve(0.5));
        // renpy.random.*  (используется общий Random, можно подменить seed)
        v.registerFunction("renpy.random.randint", (a, k) -> {
            long lo = (Long) a.get(0), hi = (Long) a.get(1);
            return lo + (long) (v.random().nextDouble() * (hi - lo + 1));
        });
        v.registerFunction("renpy.random.random", (a, k) -> v.random().nextDouble());
        v.registerFunction("renpy.random.choice", (a, k) -> {
            if (a.size() != 1 || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.random.choice() takes one sequence argument");
            return PythonStandardModules.safeChoice(v.random(), a.get(0), v, "renpy.random.choice");
        });
        // DDLC registers an additional music channel during init (music_poem).
        // Channel registration is configuration metadata. The live VnSession replaces
        // the harmless API defaults below with callbacks backed by AudioMixer.
        // Preserve the registered channel options so later compatibility code can
        // inspect them, but do not start playback or mutate the host audio backend.
        Map<String, Map<String, Object>> musicChannels = new LinkedHashMap<>();
        NamespaceObj music = new NamespaceObj(false);
        music.map.put("register_channel", (PyCallable) (a, k) -> {
            if (a.isEmpty())
                throw new RenPyException("TypeError: register_channel() missing required argument 'name'");
            if (a.size() != 1)
                throw new RenPyException("TypeError: register_channel() accepts one positional argument (name)");
            String name = Py.str(a.get(0));
            if (name.isBlank()) throw new RenPyException("ValueError: channel name must not be empty");
            musicChannels.put(name, new LinkedHashMap<>(k));
            return null;
        });
        music.map.put("channels", musicChannels);
        // Standalone parser/init contexts have no live audio mixer. VnSession replaces
        // this harmless default with a callback backed by its actual AudioMixer.
        music.map.put("get_playing", (PyCallable) (a, k) -> {
            if (a.size() > 1 || (k.size() > 1) || (!k.isEmpty() && !k.containsKey("channel")))
                throw new RenPyException("TypeError: get_playing() accepts an optional channel argument");
            return null;
        });
        music.map.put("get_pos", (PyCallable) (a, k) -> {
            if (a.size() > 1 || (k.size() > 1) || (!k.isEmpty() && !k.containsKey("channel")))
                throw new RenPyException("TypeError: get_pos() accepts an optional channel argument");
            return null;
        });
        // Runtime VnSession replaces these harmless init/parser defaults with callbacks
        // backed by AudioMixer. Keep the methods present in isolated importer contexts too.
        for (String method : new String[]{"play", "stop", "queue", "set_volume"})
            music.map.put(method, (PyCallable) (a, k) -> null);
        v.registerValue("renpy.music", music);
        v.registerFunction("renpy.list_saved_games", (a, k) -> List.of());
        // Keep the API present in every RenPyVariables environment, including the
        // actual game runtime before VnSession binds its storage-backed implementation.
        // VnSession replaces this harmless parser/init fallback with a real callback.
        v.registerFunction("renpy.unlink_persistent", (a, k) -> {
            if (!a.isEmpty() || !k.isEmpty())
                throw new RenPyException("TypeError: renpy.unlink_persistent() takes no arguments");
            return null;
        });

        NamespaceObj sound = new NamespaceObj(false);
        sound.map.put("play", (PyCallable) (a, k) -> null);
        sound.map.put("stop", (PyCallable) (a, k) -> null);
        v.registerValue("renpy.sound", sound);
        // DDLC's options.rpy trims one legacy save location during init and consults
        // renpy.game preferences on some platform branches. Keep these structures
        // writable and harmless; DokiCraft's authoritative saves live in its own
        // storage layer rather than Ren'Py's original save-location manager.
        v.registerValue("renpy.loadsave.location.locations",
                new ArrayList<>(List.of("dokicraft", "legacy-renpy-location")));
        v.registerValue("renpy.game", new StyleNamespace());
        // renpy.displayable() resolves the common string/color forms used by
        // DDLC's custom displayable constructors (notably AnimatedMask). Existing
        // displayable values pass through unchanged; this is conversion only and
        // does not claim to implement Ren'Py's render/compositing API.
        v.registerFunction("renpy.displayable", (a, k) -> {
            if (a.isEmpty())
                throw new RenPyException("TypeError: displayable() missing required argument 'd'");
            if (a.size() != 1)
                throw new RenPyException("TypeError: displayable() accepts one positional argument");
            Object value = a.get(0);
            if (value instanceof String path) {
                if (path.startsWith("#")) return new ImageValue.Solid(Py.parseColor(path));
                return new ImageValue.File(path);
            }
            return value;
        });
        v.registerFunction("renpy.version", (a, k) -> "DokiCraft Ren'Py-compatible interpreter");
    }

    private static void requireBuiltinArgs(String name, List<Object> args, Map<String, Object> kwargs,
                                           int min, int max) {
        if (!kwargs.isEmpty()) throw new RenPyException("TypeError: " + name + "() got unexpected keyword argument '"
                + kwargs.keySet().iterator().next() + "'");
        if (args.size() < min) throw new RenPyException("TypeError: " + name + "() takes at least " + min + " argument(s)");
        if (args.size() > max) throw new RenPyException("TypeError: " + name + "() takes at most " + max + " argument(s)");
    }

    /** Converts the sequence types used by DDLC into Python iteration order. */
    private static List<Object> iterableValues(Object value, String function) {
        List<Object> result = new ArrayList<>();
        if (value instanceof String text) {
            text.codePoints().forEach(cp -> result.add(new String(Character.toChars(cp))));
        } else if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) result.add(item);
        } else if (value instanceof Map<?, ?> mapping) {
            result.addAll(mapping.keySet());
        } else if (value instanceof byte[] bytes) {
            for (byte item : bytes) result.add((long) (item & 0xFF));
        } else {
            throw new RenPyException("TypeError: " + function + "() argument is not iterable");
        }
        if (result.size() > 1_000_000) throw new RenPyException("ValueError: " + function + "() iterable is too large");
        return result;
    }

    private static Object pythonSetConstructor(String name, boolean frozen, List<Object> args,
                                               Map<String, Object> kwargs) {
        if (args.size() > 1 || kwargs.keySet().stream().anyMatch(key -> !key.equals("iterable")))
            throw new RenPyException("TypeError: " + name + "() accepts at most one iterable argument");
        if (!args.isEmpty() && kwargs.containsKey("iterable"))
            throw new RenPyException("TypeError: " + name + "() got multiple values for argument 'iterable'");
        Object source = !args.isEmpty() ? args.get(0) : kwargs.get("iterable");
        List<Object> values = source == null && args.isEmpty() && !kwargs.containsKey("iterable")
                ? List.of() : iterableValues(source, name);
        return frozen ? PythonSet.immutable(values) : PythonSet.mutable(values);
    }

    private static long integerValue(Object value, String function) {
        if (value instanceof Boolean flag) return flag ? 1L : 0L;
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            return ((Number) value).longValue();
        if (value instanceof java.math.BigInteger integer) {
            try { return integer.longValueExact(); }
            catch (ArithmeticException ignored) { /* report the normal integer-argument error below */ }
        }
        throw new RenPyException("TypeError: " + function + "() integer argument expected");
    }

    private static Object invokePythonCallable(Object function, List<Object> arguments, String name) {
        if (function == null) return null;
        if (function instanceof PyCallable callable) return callable.call(arguments, Map.of());
        throw new RenPyException("TypeError: " + name + "() first argument must be callable or None");
    }

    /** Python 2 map semantics, including map(None, ...) and longest-input padding. */
    private static Object pythonMap(List<Object> args, Map<String, Object> kwargs) {
        if (!kwargs.isEmpty()) throw new RenPyException("TypeError: map() takes no keyword arguments");
        if (args.size() < 2) throw new RenPyException("TypeError: map() must have at least two arguments");
        Object function = args.get(0);
        List<List<Object>> inputs = new ArrayList<>();
        int longest = 0;
        for (int i = 1; i < args.size(); i++) {
            List<Object> values = iterableValues(args.get(i), "map");
            inputs.add(values);
            longest = Math.max(longest, values.size());
        }
        List<Object> result = new ArrayList<>(longest);
        // With one iterable, map(None, sequence) copies its elements. With multiple
        // iterables, Python 2 pads shorter inputs with None until the longest ends.
        for (int row = 0; row < longest; row++) {
            List<Object> values = new ArrayList<>(inputs.size());
            for (List<Object> input : inputs) values.add(row < input.size() ? input.get(row) : null);
            result.add(function == null ? (values.size() == 1 ? values.get(0) : new ArrayList<>(values))
                    : invokePythonCallable(function, values, "map"));
        }
        return result;
    }

    private static Object pythonFilter(List<Object> args, Map<String, Object> kwargs) {
        if (!kwargs.isEmpty()) throw new RenPyException("TypeError: filter() takes no keyword arguments");
        requireBuiltinArgs("filter", args, kwargs, 2, 2);
        Object function = args.get(0);
        Object source = args.get(1);
        List<Object> values = iterableValues(source, "filter");
        List<Object> result = new ArrayList<>();
        for (Object value : values) {
            Object accepted = function == null ? value : invokePythonCallable(function, Collections.singletonList(value), "filter");
            if (Py.truthy(accepted)) result.add(value);
        }
        if (source instanceof String) {
            StringBuilder text = new StringBuilder();
            for (Object item : result) text.append(Py.str(item));
            return text.toString();
        }
        return result;
    }

    private static Object pythonZip(List<Object> args, Map<String, Object> kwargs) {
        if (!kwargs.isEmpty()) throw new RenPyException("TypeError: zip() takes no keyword arguments");
        if (args.isEmpty()) return new ArrayList<>();
        List<List<Object>> inputs = new ArrayList<>();
        int shortest = Integer.MAX_VALUE;
        for (Object arg : args) {
            List<Object> values = iterableValues(arg, "zip");
            inputs.add(values);
            shortest = Math.min(shortest, values.size());
        }
        List<Object> result = new ArrayList<>(shortest == Integer.MAX_VALUE ? 0 : shortest);
        for (int row = 0; row < shortest; row++) {
            List<Object> tuple = new ArrayList<>(inputs.size());
            for (List<Object> input : inputs) tuple.add(input.get(row));
            result.add(tuple);
        }
        return result;
    }

    private static Object pythonEnumerate(List<Object> args, Map<String, Object> kwargs) {
        if (args.isEmpty() || args.size() > 2 || kwargs.keySet().stream().anyMatch(key -> !key.equals("start")))
            throw new RenPyException("TypeError: enumerate() expects iterable and optional start");
        if (args.size() == 2 && kwargs.containsKey("start"))
            throw new RenPyException("TypeError: enumerate() got multiple values for start");
        long start = integerValue(args.size() == 2 ? args.get(1) : kwargs.getOrDefault("start", 0L), "enumerate");
        List<Object> result = new ArrayList<>();
        for (Object value : iterableValues(args.get(0), "enumerate"))
            result.add(new ArrayList<>(Arrays.asList(start++, value)));
        return result;
    }

    private static Object pythonSorted(List<Object> args, Map<String, Object> kwargs) {
        if (args.isEmpty() || args.size() > 4 || kwargs.keySet().stream()
                .anyMatch(key -> !Set.of("cmp", "key", "reverse").contains(key)))
            throw new RenPyException("TypeError: sorted() expects an iterable and optional cmp/key/reverse");
        if (args.size() > 1 && kwargs.containsKey("cmp")
                || args.size() > 2 && kwargs.containsKey("key")
                || args.size() > 3 && kwargs.containsKey("reverse"))
            throw new RenPyException("TypeError: sorted() got multiple values for an argument");
        Object cmp = args.size() > 1 ? args.get(1) : kwargs.get("cmp");
        Object key = args.size() > 2 ? args.get(2) : kwargs.get("key");
        boolean reverse = Py.truthy(args.size() > 3 ? args.get(3) : kwargs.getOrDefault("reverse", Boolean.FALSE));
        List<Object> result = iterableValues(args.get(0), "sorted");
        Comparator<Object> comparator = (left, right) -> {
            if (cmp != null) {
                Object compared = invokePythonCallable(cmp, Arrays.asList(left, right), "sorted");
                long n = integerValue(compared, "sorted cmp");
                return Long.compare(n, 0L);
            }
            Object l = key == null ? left : invokePythonCallable(key, Collections.singletonList(left), "sorted key");
            Object r = key == null ? right : invokePythonCallable(key, Collections.singletonList(right), "sorted key");
            return Py.compare(l, r);
        };
        result.sort(reverse ? comparator.reversed() : comparator);
        return result;
    }

    /** LiveComposite(size, (x, y), img, (x, y), img, ...): size может быть None. */
    private static final class StyleNamespace extends NamespaceObj {
        private static final Set<String> MUTATORS = Set.of(
                "set", "clear", "take", "add", "update", "set_parent", "replace_properties", "add_properties");

        StyleNamespace() { super(false); }

        @Override public Object getAttr(String name) {
            if (map.containsKey(name)) return map.get(name);
            if (MUTATORS.contains(name)) return (PyCallable) (args, kwargs) -> null;
            StyleNamespace child = new StyleNamespace();
            map.put(name, child);
            return child;
        }
    }

    /** im.MatrixColor, im.Recolor and the 6.99 im.matrix.* / 7.x *Matrix constructors. */
    private static void registerColorMatrixApis(RenPyVariables v) {
        final double[] LUMA = {0.2126, 0.7152, 0.0722};
        PyCallable matrixColor = (a, k) -> {
            if (a.size() < 2 || !(a.get(1) instanceof ColorMatrix m))
                throw new RenPyException("TypeError: im.MatrixColor(image, matrix) expects a colour matrix");
            return new ImageValue.ColorMatrixImage(imageChild(a.get(0)), m);
        };
        v.registerFunction("im.MatrixColor", matrixColor);
        v.registerFunction("im.Recolor", (a, k) -> {
            if (a.isEmpty()) throw new RenPyException("TypeError: im.Recolor(image, r, g, b, a)");
            double r = a.size() > 1 ? Py.dbl(a.get(1)) / 255.0 : 1, g = a.size() > 2 ? Py.dbl(a.get(2)) / 255.0 : 1,
                    b = a.size() > 3 ? Py.dbl(a.get(3)) / 255.0 : 1, al = a.size() > 4 ? Py.dbl(a.get(4)) / 255.0 : 1;
            double[] m = ColorMatrix.identity().values(); m[0] = r; m[6] = g; m[12] = b; m[18] = al;
            return new ImageValue.ColorMatrixImage(imageChild(a.get(0)), new ColorMatrix(m));
        });
        v.registerFunction("im.Alpha", (a, k) -> new ImageValue.ColorMatrixImage(imageChild(a.get(0)),
                ColorMatrix.opacity(a.size() > 1 ? Py.dbl(a.get(1)) : 1.0)));
        PyCallable matrix = (a, k) -> ColorMatrix.fromValues(a);
        v.registerFunction("im.matrix", matrix);
        v.registerFunction("im.matrix.identity", (a, k) -> ColorMatrix.identity());
        v.registerFunction("im.matrix.tint", (a, k) -> ColorMatrix.tint(Py.dbl(a.get(0)), Py.dbl(a.get(1)), Py.dbl(a.get(2))));
        v.registerFunction("im.matrix.saturation", (a, k) -> {
            double[] d = LUMA;
            if (a.size() > 1 && a.get(1) instanceof List<?> l && l.size() == 3)
                d = new double[]{Py.dbl(l.get(0)), Py.dbl(l.get(1)), Py.dbl(l.get(2))};
            return ColorMatrix.saturation(Py.dbl(a.get(0)), d[0], d[1], d[2]);
        });
        v.registerFunction("im.matrix.desaturate", (a, k) -> ColorMatrix.saturation(0, LUMA[0], LUMA[1], LUMA[2]));
        v.registerFunction("im.matrix.brightness", (a, k) -> ColorMatrix.brightness(Py.dbl(a.get(0))));
        v.registerFunction("im.matrix.contrast", (a, k) -> ColorMatrix.contrast(Py.dbl(a.get(0))));
        v.registerFunction("im.matrix.invert", (a, k) -> ColorMatrix.invert());
        v.registerFunction("im.matrix.opacity", (a, k) -> ColorMatrix.opacity(Py.dbl(a.get(0))));
        v.registerFunction("im.matrix.colorize", (a, k) -> ColorMatrix.colorize(colorChannels(a.get(0)), colorChannels(a.get(1))));
        // Ren'Py 7+/8 names used by newer scripts.
        v.registerFunction("IdentityMatrix", (a, k) -> ColorMatrix.identity());
        v.registerFunction("TintMatrix", (a, k) -> {
            double[] c = colorChannels(a.get(0)); return ColorMatrix.tint(c[0], c[1], c[2]);
        });
        v.registerFunction("SaturationMatrix", (a, k) -> ColorMatrix.saturation(Py.dbl(a.get(0)), LUMA[0], LUMA[1], LUMA[2]));
        v.registerFunction("BrightnessMatrix", (a, k) -> ColorMatrix.brightness(Py.dbl(a.get(0))));
        v.registerFunction("ContrastMatrix", (a, k) -> ColorMatrix.contrast(Py.dbl(a.get(0))));
        v.registerFunction("InvertMatrix", (a, k) -> ColorMatrix.invert());
        v.registerFunction("OpacityMatrix", (a, k) -> ColorMatrix.opacity(Py.dbl(a.get(0))));
        v.registerFunction("ColorizeMatrix", (a, k) -> ColorMatrix.colorize(colorChannels(a.get(0)), colorChannels(a.get(1))));
    }

    private static Object imageChild(Object o) {
        if (o instanceof String || o instanceof ImageValue) return o;
        throw new RenPyException("TypeError: unsupported image child " + Py.repr(o));
    }

    private static double[] colorChannels(Object c) {
        if (c instanceof String s) {
            int argb = Py.parseColor(s);
            return new double[]{((argb >> 16) & 255) / 255.0, ((argb >> 8) & 255) / 255.0, (argb & 255) / 255.0};
        }
        if (c instanceof List<?> l && l.size() >= 3)
            return new double[]{Py.dbl(l.get(0)) / 255.0, Py.dbl(l.get(1)) / 255.0, Py.dbl(l.get(2)) / 255.0};
        throw new RenPyException("TypeError: expected a colour, got " + Py.repr(c));
    }

    private static Object composite(List<Object> a) {
        int w = 0, h = 0, i = 0;
        if (!a.isEmpty() && (a.get(0) == null || a.get(0) instanceof List<?>)) {
            if (a.get(0) instanceof List<?> sz) {
                if (sz.size() != 2) throw new RenPyException("Composite size must be (width, height)");
                w = (int) Py.dbl(sz.get(0)); h = (int) Py.dbl(sz.get(1));
            }
            i = 1;
        }
        if ((a.size() - i) % 2 != 0) throw new RenPyException("Composite expects (x, y), image pairs");
        List<ImageValue.Layer> layers = new ArrayList<>();
        for (; i < a.size(); i += 2) {
            if (!(a.get(i) instanceof List<?> pos) || pos.size() != 2) throw new RenPyException("Composite layer position must be (x, y)");
            Object img = a.get(i + 1);
            String path = img instanceof String s ? s : img instanceof ImageValue.File f ? f.path()
                    : (img instanceof ImageValue.ColorMatrixImage || img instanceof ImageValue.Composite)
                    ? ColorMatrix.registerDerived(img) : null;
            if (path == null) throw new RenPyException("Composite layers must be image files, got " + Py.repr(img));
            layers.add(new ImageValue.Layer((int) Py.dbl(pos.get(0)), (int) Py.dbl(pos.get(1)), path));
        }
        if (layers.isEmpty()) throw new RenPyException("Composite needs at least one layer");
        return new ImageValue.Composite(w, h, layers);
    }

    private static Object extreme(List<Object> a, int sign) {
        Iterable<?> it = a.size() == 1 && a.get(0) instanceof Iterable<?> i ? i : a;
        Object best = null; boolean first = true;
        for (Object o : it) { if (first || Py.compare(o, best) * sign > 0) best = o; first = false; }
        if (first) throw new RenPyException("min/max of empty sequence");
        return best;
    }
    private static String stringOrNull(Object value) {
        return value == null ? null : Py.str(value);
    }

    private Builtins() {}
}
