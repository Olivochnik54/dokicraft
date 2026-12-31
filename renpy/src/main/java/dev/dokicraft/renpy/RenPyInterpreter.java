package dev.dokicraft.renpy;

import java.util.*;
import java.util.function.UnaryOperator;

public final class RenPyInterpreter {
    private static final int MAX_STEPS = 2_000_000;

    private final Script script;
    private final RenPyVariables vars;
    private final ScriptHost host;
    private UnaryOperator<String> jumpRedirect = UnaryOperator.identity();

    private Node current;
    private final ArrayDeque<Integer> returnStack = new ArrayDeque<>();
    private final ArrayDeque<String> labelReturnStack = new ArrayDeque<>();
    private String currentLabelName;
    private String lastJumpTarget;
    private Node.Menu pendingMenu;
    private List<Node.Menu.Choice> visibleChoices;
    private record DisplayMenuOption(String caption, Object value) {}
    private record PendingDisplayMenu(List<DisplayMenuOption> options, String caption) {}
    private PendingDisplayMenu pendingDisplayMenu;
    private boolean pyPausePending, pyPauseResultReady, pyPauseHard;
    private double pyPauseSeconds;
    private Object displayMenuResult;
    private boolean displayMenuResultReady;
    private String displayMenuScreen;

    public String displayMenuScreen() { return pendingDisplayMenu == null ? null : displayMenuScreen; }
    public void setDisplayMenuScreen(String screen) { if (pendingDisplayMenu == null) displayMenuScreen = screen; }
    private Interaction.CallScreen pendingCallScreen;
    private Object callScreenResult;
    private boolean callScreenResultReady;
    private int lastInteractionId = -1;
    private CharacterDef lastSpeaker;
    private String lastName;
    private final CharacterDef narrator = new CharacterDef(null, 0xFFFFFFFF, null, null, null);

    public RenPyInterpreter(Script script, RenPyVariables vars, ScriptHost host) {
        this.script = script; this.vars = vars; this.host = host;
        PyCallable pause = (args, kwargs) -> {
            Object delay = args.isEmpty() ? kwargs.getOrDefault("delay", 0) : args.get(0);
            return pythonPause(delay instanceof Number n ? n.doubleValue() : 0.0, Py.truthy(kwargs.getOrDefault("hard", Boolean.FALSE)));
        };
        vars.registerRuntimeFunction("renpy.pause", pause);
        vars.registerRuntimeFunction("renpy.exports.pause", pause);
    }

    public RenPyVariables variables() { return vars; }
    public Script script() { return script; }
    public String currentLabelName() { return currentLabelName; }

    public boolean runningInLabelPrefix(String... prefixes) {
        List<String> chain = new ArrayList<>(labelReturnStack);
        chain.add(currentLabelName);
        for (String label : chain) {
            if (label == null) continue;
            for (String prefix : prefixes) if (label.startsWith(prefix)) return true;
        }
        return false;
    }
    public List<Integer> returnStackSnapshot() { return List.copyOf(returnStack); }

    public void setJumpRedirect(UnaryOperator<String> redirect) {
        jumpRedirect = redirect == null ? UnaryOperator.identity() : redirect;
    }

    public void setReturnStack(Object value) {
        if (!(value instanceof List<?> entries))
            throw new RenPyException("TypeError: renpy.set_return_stack() expects a list");
        List<Integer> normalized = new ArrayList<>(entries.size());
        for (Object entry : entries) normalized.add(resolveReturnStackEntry(entry));
        returnStack.clear();
        labelReturnStack.clear();
        for (Integer id : normalized) {
            returnStack.addLast(id);
            labelReturnStack.addLast("");
        }
    }

    public Object popCall() {
        if (returnStack.isEmpty()) return null;
        int popped = returnStack.pop();
        if (!labelReturnStack.isEmpty()) labelReturnStack.pop();
        return popped;
    }

    private int resolveReturnStackEntry(Object entry) {
        if (entry instanceof Number number) return number.intValue();
        if (entry instanceof String labelName) {
            Node.Label label = script.labels.get(labelName);
            if (label != null) return label.id;
        }
        if (entry instanceof List<?> tuple) {
            for (Object part : tuple) if (part instanceof Number number) return number.intValue();
            if (!tuple.isEmpty() && tuple.get(0) instanceof String labelName) {
                Node.Label label = script.labels.get(labelName);
                if (label != null) return label.id;
            }
        }
        throw new RenPyException("ValueError: return stack entry is not a known statement reference: " + Py.repr(entry));
    }

    private String redirectJumpName(String requested) {
        String redirected = jumpRedirect.apply(requested);
        return redirected == null || redirected.isBlank() ? requested : redirected;
    }

    public List<RenPyVariables.UnresolvedReference> diagnoseInit() {
        RenPyVariables audit = vars.forkForDiagnostics();
        List<Script.InitEntry> list = new ArrayList<>(script.init);
        list.sort(Comparator.comparingInt(Script.InitEntry::priority));
        for (Script.InitEntry entry : list) {
            Node node = entry.node();
            String context;
            if (node instanceof Node.Define define) context = (define.isDefault ? "default " : "define ") + define.target;
            else if (node instanceof Node.Image image) context = "image " + String.join(" ", image.name);
            else if (node instanceof Node.Transform transform) context = "transform " + transform.name;
            else if (node instanceof Node.Python) context = "init python";
            else context = node.getClass().getSimpleName();
            audit.setDiagnosticContext(node.file, node.line, context);
            try {
                if (node instanceof Node.Define define) {
                    Object value = audit.eval(define.value);
                    if (define.isDefault) audit.setDefault(define.target, value);
                    else audit.define(define.target, value);
                } else if (node instanceof Node.Python python) {
                    audit.exec(python.body);
                } else if (node instanceof Node.Image image) {
                    audit.eval(image.value);
                } else if (node instanceof Node.Transform transform) {
                    if (!transform.parameterized() && !transform.lazy) AtlProgram.compile(transform.atl, audit::eval);
                }
            } catch (RenPyException ignored) {
            }
        }
        return audit.unresolvedReferences();
    }

    private final Map<String, Node.Transform> lazyTransforms = new HashMap<>();

    private void materializeInlineAtl(Node owner, List<String> atNames) {
        if (lazyTransforms.isEmpty() || atNames == null) return;
        for (String name : atNames) {
            Node.Transform t = lazyTransforms.get(name);
            if (t == null) continue;
            try {
                AtlProgram prog = AtlProgram.compile(t.atl, vars::eval);
                if (prog.isStatic()) host.defineTransform(t.name, prog.evaluate(0));
                else host.defineAnimatedTransform(t.name, prog);
            } catch (RenPyException ex) { throw wrap(owner, ex); }
        }
    }

    public void runInit() {
        List<Script.InitEntry> list = new ArrayList<>(script.init);
        list.sort(Comparator.comparingInt(Script.InitEntry::priority));
        for (Script.InitEntry e : list)
            if (e.node() instanceof Node.Transform t && t.lazy) lazyTransforms.put(t.name, t);
            else if (e.node() instanceof Node.Transform t && !t.parameterized()) AtlProgram.registerNamed(t.name, t.atl);
        for (Script.InitEntry e : list) {
            Node n = e.node();
            try {
                if (n instanceof Node.Define d) {
                    Object val = vars.eval(d.value);
                    if (d.isDefault) vars.setDefault(d.target, val); else vars.define(d.target, val);
                } else if (n instanceof Node.Python p) vars.exec(p.body);
                else if (n instanceof Node.Image im) host.defineImage(im.name, vars.eval(im.value));
                else if (n instanceof Node.Transform t && !t.lazy) {
                    if (t.parameterized()) {
                        host.defineTransform(t.name, Map.of());
                        host.defineParameterizedTransform(t.name, t.params, t.defaults, t.atl, vars::eval);
                        host.log(n.file + ":" + n.line + ": parameterized ATL transform '" + t.name
                                + "' registered (parameters: " + String.join(", ", t.params) + ")");
                    } else {
                        AtlProgram prog = AtlProgram.compile(t.atl, vars::eval);
                        if (prog.isStatic()) host.defineTransform(t.name, prog.evaluate(0));
                        else host.defineAnimatedTransform(t.name, prog);
                    }
                }
            } catch (RenPyException ex) { throw wrap(n, ex); }
        }
        vars.clearUserInteractionRequest();
    }

    public void start(String label) {
        Node.Label l = script.labels.get(label);
        if (l == null) throw new RenPyException("Label not found: " + label);
        vars.clearPythonContinuation();
        current = l; currentLabelName = label; returnStack.clear(); labelReturnStack.clear(); pendingMenu = null; pendingDisplayMenu = null;
        displayMenuResult = null; displayMenuResultReady = false;
        pendingCallScreen = null; callScreenResult = null; callScreenResultReady = false;
        lastSpeaker = null;
        lastJumpTarget = null;
        interrupt = null;
    }

    public boolean hasLabel(String label) { return script.labels.containsKey(label); }

    public void jumpTo(String label) {
        Node.Label destination = script.labels.get(redirectJumpName(label));
        if (destination == null) throw new RenPyException("renpy.jump target not found: '" + label + "'");
        vars.clearPythonContinuation();
        lastJumpTarget = destination.name;
        currentLabelName = destination.name;
        current = destination;
        vars.clearUserInteractionRequest();
    }

    private record Interrupt(Node node, List<Integer> returns, List<String> labels, String label,
                             String resumeJump, Runnable onResume) {}
    private Interrupt interrupt;

    public void interrupt(String label, String resumeJump, Runnable onResume) {
        Interrupt saved = lastInteractionId < 0 ? null : new Interrupt(script.node(lastInteractionId),
                new ArrayList<>(returnStack), new ArrayList<>(labelReturnStack), currentLabelName, resumeJump, onResume);
        jumpTo(label);
        interrupt = saved;
    }

    private boolean resumeInterrupted(String target) {
        if (interrupt == null || !interrupt.resumeJump().equals(target)) return false;
        current = interrupt.node();
        currentLabelName = interrupt.label();
        returnStack.clear(); returnStack.addAll(interrupt.returns());
        labelReturnStack.clear(); labelReturnStack.addAll(interrupt.labels());
        interrupt.onResume().run();
        interrupt = null;
        return true;
    }

    public String lastJumpTarget() { return lastJumpTarget; }

    public record ExecState(int nodeId, List<Integer> returnStack) {}

    public void callAfterRestore(String label) {
        returnStack.push(current == null ? -1 : current.id);
        labelReturnStack.push(currentLabelName == null ? "" : currentLabelName);
        jumpTo(label);
    }

    public ExecState state() {
        if (lastInteractionId < 0) throw new IllegalStateException("No interaction yet");
        return new ExecState(lastInteractionId, new ArrayList<>(returnStack));
    }

    public void restore(ExecState st) {
        current = script.node(st.nodeId());
        returnStack.clear(); returnStack.addAll(st.returnStack());
        labelReturnStack.clear();
        pendingMenu = null; pendingDisplayMenu = null;
        displayMenuResult = null; displayMenuResultReady = false;
        pendingCallScreen = null; callScreenResult = null; callScreenResultReady = false;
        vars.clearPythonContinuation();
        lastSpeaker = null;
        interrupt = null;
    }

    public void returnFromNativeCall() { returnFromNativeCall(null); }

    public void returnFromNativeCall(Object result) {
        vars.vars.put("_return", result);
        if (returnStack.isEmpty()) {
            current = null; currentLabelName = null; labelReturnStack.clear();
        } else {
            int id = returnStack.pop();
            current = id < 0 ? null : script.node(id);
            if (!labelReturnStack.isEmpty()) { String previous = labelReturnStack.pop(); currentLabelName = previous.isEmpty() ? null : previous; }
        }
        pendingMenu = null; pendingDisplayMenu = null;
        displayMenuResult = null; displayMenuResultReady = false;
        pendingCallScreen = null; callScreenResult = null; callScreenResultReady = false;
        vars.clearPythonContinuation();
    }

    public Object pythonPause(double seconds, boolean hard) {
        if (pyPauseResultReady) { pyPauseResultReady = false; return Boolean.TRUE; }
        pyPauseSeconds = Math.max(0.0, seconds); pyPauseHard = hard; pyPausePending = true;
        throw new RenPyVariables.PyInteractionSignal();
    }

    public Object displayMenu(Object rawItems, String caption) {
        if (displayMenuResultReady) {
            Object result = displayMenuResult;
            displayMenuResult = null;
            displayMenuResultReady = false;
            return result;
        }
        if (pendingDisplayMenu != null) throw new RenPyVariables.PyInteractionSignal();
        List<?> source = rawItems instanceof List<?> list ? list
                : rawItems instanceof Collection<?> collection ? new ArrayList<>(collection) : List.of();
        List<DisplayMenuOption> options = new ArrayList<>();
        for (Object item : source) {
            String text;
            Object value;
            if (item instanceof List<?> pair) {
                if (pair.isEmpty()) continue;
                text = Py.str(pair.get(0));
                value = pair.size() >= 2 ? pair.get(1) : pair.get(0);
            } else if (item instanceof Map<?, ?> map) {
                Object rawCaption = map.containsKey("caption") ? map.get("caption") : map.get("text");
                if (rawCaption == null) continue;
                text = Py.str(rawCaption);
                value = map.containsKey("value") ? map.get("value") : rawCaption;
            } else {
                text = Py.str(item);
                value = item;
            }
            options.add(new DisplayMenuOption(text, value));
        }
        if (options.isEmpty()) throw new RenPyException("renpy.display_menu() received no selectable items");
        pendingDisplayMenu = new PendingDisplayMenu(List.copyOf(options), caption);
        throw new RenPyVariables.PyInteractionSignal();
    }

    public Object callScreen(String screenName, List<Object> args, Map<String, Object> kwargs) {
        if (callScreenResultReady) {
            Object result = callScreenResult;
            callScreenResult = null;
            callScreenResultReady = false;
            return result;
        }
        if (pendingCallScreen != null) throw new RenPyVariables.PyInteractionSignal();
        if (screenName == null || screenName.isBlank())
            throw new RenPyException("TypeError: renpy.call_screen() screen name must be a non-empty string");
        pendingCallScreen = new Interaction.CallScreen(screenName, args, kwargs, -1);
        throw new RenPyVariables.PyInteractionSignal();
    }

    public void chooseCallScreen(Object result) {
        if (pendingCallScreen == null) throw new IllegalStateException("No call_screen is pending");
        callScreenResult = result;
        callScreenResultReady = true;
        pendingCallScreen = null;
    }

    public Interaction.CallScreen pendingCallScreen() { return pendingCallScreen; }

    public void choose(int index) {
        if (pendingDisplayMenu != null) {
            if (index < 0 || index >= pendingDisplayMenu.options().size())
                throw new IllegalArgumentException("Bad dynamic menu choice " + index);
            displayMenuResult = pendingDisplayMenu.options().get(index).value();
            displayMenuResultReady = true;
            pendingDisplayMenu = null;
            return;
        }
        if (pendingMenu == null) throw new IllegalStateException("No menu is pending");
        if (index < 0 || index >= visibleChoices.size()) throw new IllegalArgumentException("Bad choice " + index);
        Node.Menu.Choice c = visibleChoices.get(index);
        current = c.entry;
        pendingMenu = null;
    }

    public Interaction step() {
        if (pendingMenu != null || pendingDisplayMenu != null || pendingCallScreen != null)
            throw new IllegalStateException("A menu or call_screen answer is required before step()");
        int guard = 0;
        while (true) {
            if (current == null) return new Interaction.End();
            if (++guard > MAX_STEPS) throw new RenPyException(current.file, current.line, "Script seems to loop forever without interaction");
            Node n = current;
            try {
                Interaction r = exec(n);
                if (r != null) return r;
            } catch (RenPyException e) {
                if (e.file != null) throw e;
                throw wrap(n, e);
            }
        }
    }

    private record AudioPlaybackSpec(String file, boolean loop, double startAtSeconds, double loopStartSeconds) {}

    private static AudioPlaybackSpec resolveAudioPlayback(Object value, boolean defaultLoop) {
        if (value == null) return new AudioPlaybackSpec(null, defaultLoop, 0.0, 0.0);
        String text = Py.str(value).trim();
        boolean loop = defaultLoop;
        double startAt = 0.0;
        double loopStart = 0.0;
        while (text.startsWith("<")) {
            int end = text.indexOf('>');
            if (end < 0) break;
            String directive = text.substring(1, end).trim().toLowerCase(Locale.ROOT);
            if (directive.isEmpty()) break;
            String[] tokens = directive.split("\\s+");
            for (int i = 0; i < tokens.length; i++) {
                String token = tokens[i];
                if (token.equals("loop")) {
                    loop = true;
                    if (i + 1 < tokens.length) {
                        try { double parsed = Double.parseDouble(tokens[i + 1]); if (Double.isFinite(parsed)) loopStart = Math.max(0.0, parsed); i++; }
                        catch (NumberFormatException ignored) { }
                    }
                } else if (token.equals("noloop")) loop = false;
                else if (token.equals("from") && i + 1 < tokens.length) {
                    try { double parsed = Double.parseDouble(tokens[++i]); if (Double.isFinite(parsed)) startAt = Math.max(0.0, parsed); }
                    catch (NumberFormatException ignored) { }
                }
            }
            text = text.substring(end + 1).trim();
        }
        return new AudioPlaybackSpec(text.isEmpty() ? null : text, loop, startAt, loopStart);
    }


    private void updateChapterForLabel(Node.Label label) {
        if (label == null) return;
        String chapterText = null;
        if (label.file != null) {
            java.util.regex.Matcher byFile = java.util.regex.Pattern
                    .compile("(?:^|/)script-ch([1-5])\\.rpyc?$", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(label.file.replace((char) 92, '/'));
            if (byFile.find()) chapterText = byFile.group(1);
        }
        if (chapterText == null && label.name != null) {
            java.util.regex.Matcher byLabel = java.util.regex.Pattern
                    .compile("^ch([1-5])(?:_|$)", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(label.name);
            if (byLabel.find()) chapterText = byLabel.group(1);
        }
        if (chapterText != null) {
            try {
                long nextChapter = Long.parseLong(chapterText);
                long currentChapter = vars.vars.get("chapter") instanceof Number number
                        ? number.longValue() : 0L;
                if (nextChapter == 1L && currentChapter == 0L) return;
                Object previous = vars.vars.put("chapter", nextChapter);
                if (!Objects.equals(previous, nextChapter))
                    host.log("[chapter] entered " + label.name + " from "
                            + (label.file == null ? "<unknown source>" : label.file)
                            + "; chapter=" + nextChapter);
            } catch (NumberFormatException ignored) { }
        }
    }

    private Interaction exec(Node n) {
        switch (n) {
            case Node.Label l -> {
                currentLabelName = l.name;
                updateChapterForLabel(l);
                current = l.next;
                if (l.name.equals("poem") && vars.vars.get("full_wordlist") instanceof List<?>) {
                    lastInteractionId = l.id;
                    return new Interaction.PoemGame(l.id);
                }
            }
            case Node.Pass p -> { current = p.next; }
            case Node.Window window -> { host.window(window.show); current = window.next; }
            case Node.Python p -> {
                boolean jumped = false;
                try {
                    vars.exec(p.body);
                    vars.clearPythonContinuation();
                    current = p.next;
                } catch (RenPyVariables.PyInteractionSignal requestedInteraction) {
                    lastInteractionId = p.id;
                    current = p;
                    if (pyPausePending) {
                        pyPausePending = false; pyPauseResultReady = true;
                        return new Interaction.Pause(pyPauseSeconds, false, pyPauseHard, p.id);
                    }
                    if (pendingDisplayMenu != null) {
                        List<String> captions = pendingDisplayMenu.options().stream()
                                .map(DisplayMenuOption::caption).toList();
                        return new Interaction.Menu(pendingDisplayMenu.caption(), null, captions, p.id);
                    }
                    if (pendingCallScreen != null) {
                        Interaction.CallScreen pending = pendingCallScreen;
                        return new Interaction.CallScreen(pending.screenName(), pending.args(), pending.kwargs(), p.id);
                    }
                    throw new RenPyException(n.file, n.line,
                            "Python interaction requested without display_menu() or call_screen() request");
                } catch (RenPyJumpSignal jump) {
                    String redirectedTarget = redirectJumpName(jump.label());
                    Node.Label destination = script.labels.get(redirectedTarget);
                    if (destination == null)
                        throw new RenPyException(n.file, n.line,
                                "renpy.jump target not found: '" + redirectedTarget + "'");
                    lastJumpTarget = destination.name;
                    if (jump.isCall()) {
                        returnStack.push(p.next != null ? p.next.id : -1);
                        labelReturnStack.push(currentLabelName == null ? "" : currentLabelName);
                    } else if (jump.leavesContext()) {
                        returnStack.clear();
                        labelReturnStack.clear();
                    }
                    currentLabelName = destination.name;
                    current = destination;
                    jumped = true;
                    vars.clearUserInteractionRequest();
                }
                RenPyVariables.PendingPause requestedPause = jumped ? null : vars.consumePauseRequest();
                if (requestedPause != null) {
                    lastInteractionId = p.id;
                    return new Interaction.Pause(requestedPause.seconds(), false, requestedPause.hard(), p.id);
                }
            }
            case Node.Say s -> {
                if (s.captionOnly) { current = s.next; break; }
                host.window(true);
                lastInteractionId = s.id;
                current = s.next;
                return say(s);
            }
            case Node.Scene s -> { host.scene(s.name, s.at); current = s.next; }
            case Node.Show s -> {
                materializeInlineAtl(s, s.at);
                host.showOnLayer(s.layer);
                if (s.expression != null) host.showExpression(vars.eval(s.expression), s.asTag, s.at, s.zorder);
                else host.show(s.name, s.asTag, s.at, s.zorder);
                current = s.next;
            }
            case Node.ShowLayer s -> {
                materializeInlineAtl(s, s.at);
                host.showLayer(s.layer, s.at);
                current = s.next;
            }
            case Node.Hide h -> { host.hide(h.tag); current = h.next; }
            case Node.With w -> {
                Object t = vars.eval(w.trans);
                current = w.next;
                if (t != null && !(t instanceof TransitionSpec)) throw new RenPyException("with expects a transition, got " + Py.repr(t));
                double d = host.with((TransitionSpec) t);
                if (d > 0) { lastInteractionId = w.id; return new Interaction.Pause(d, true, w.id); }
            }
            case Node.Play p -> {
                Object f = vars.eval(p.file);
                if (f instanceof List<?> l && !l.isEmpty()) f = l.get(0);
                double fi = p.fadein == null ? 0 : Py.dbl(vars.eval(p.fadein));
                AudioPlaybackSpec audio = resolveAudioPlayback(f, p.loop);
                host.play(p.channel, audio.file(), fi, audio.loop(), p.queue,
                        audio.startAtSeconds(), audio.loopStartSeconds());
                current = p.next;
            }
            case Node.Stop s -> {
                host.stop(s.channel, s.fadeout == null ? 0 : Py.dbl(vars.eval(s.fadeout)));
                current = s.next;
            }
            case Node.Pause p -> {
                lastInteractionId = p.id; current = p.next;
                double secs = p.seconds == null ? -1 : Py.dbl(vars.eval(p.seconds));
                return new Interaction.Pause(secs, false, p.id);
            }
            case Node.Jump j -> {
                String requested = j.label != null ? j.label : Py.str(vars.eval(j.dynamic));
                if (resumeInterrupted(requested)) break;
                Node.Label destination = (Node.Label) target(redirectJumpName(requested), null, j);
                lastJumpTarget = destination.name;
                currentLabelName = destination.name;
                current = destination;
            }
            case Node.Call c -> {
                Node.Label target = (Node.Label) target(c.label, c.dynamic, c);
                if (c.next != null) returnStack.push(c.next.id); else returnStack.push(-1);
                labelReturnStack.push(currentLabelName == null ? "" : currentLabelName);
                bindParams(target, c);
                current = target;
            }
            case Node.Return r -> {
                vars.vars.put("_return", null);
                if (returnStack.isEmpty()) { current = null; currentLabelName = null; labelReturnStack.clear(); }
                else {
                    int id = returnStack.pop();
                    current = id < 0 ? null : script.node(id);
                    if (!labelReturnStack.isEmpty()) { String previous = labelReturnStack.pop(); currentLabelName = previous.isEmpty() ? null : previous; }
                }
            }
            case Node.If i -> {
                Node dest = i.next;
                for (int k = 0; k < i.conds.size(); k++) {
                    Expr c = i.conds.get(k);
                    if (c == null || Py.truthy(vars.eval(c))) { dest = i.entries.get(k); break; }
                }
                current = dest;
            }
            case Node.While w -> current = Py.truthy(vars.eval(w.cond)) ? w.entry : w.next;
            case Node.Menu m -> {
                lastInteractionId = m.id;
                visibleChoices = new ArrayList<>(); List<String> labels = new ArrayList<>();
                for (Node.Menu.Choice c : m.choices) {
                    if (c.cond == null || Py.truthy(vars.eval(c.cond))) {
                        visibleChoices.add(c);
                        labels.add(Interpolation.apply(c.text, vars, m.file, m.line));
                    }
                }
                if (visibleChoices.isEmpty()) { current = m.next; return null; }
                pendingMenu = m;
                String cap = m.captionText == null ? null : Interpolation.apply(m.captionText, vars, m.file, m.line);
                String capName = null;
                if (m.captionVar != null) capName = displayName(resolveSpeaker(m.captionVar, null, m), m);
                return new Interaction.Menu(cap, capName, labels, m.id);
            }
            case Node.Define d -> current = d.next;
            case Node.Image i -> current = i.next;
            case Node.Transform t -> current = t.next;
            default -> throw new RenPyException(n.file, n.line, "Cannot execute " + n.getClass().getSimpleName());
        }
        return null;
    }

    private void bindParams(Node.Label target, Node.Call c) {
        if (target.params.isEmpty() && c.args.isEmpty() && c.kwargs.isEmpty()) return;
        if (c.args.size() > target.params.size())
            throw new RenPyException("Too many positional arguments for label '" + target.name + "'");
        for (String name : c.kwargs.keySet()) {
            if (!target.params.contains(name))
                throw new RenPyException("Unknown keyword argument '" + name + "' for label '" + target.name + "'");
        }
        for (int i = 0; i < target.params.size(); i++) {
            String name = target.params.get(i);
            boolean positional = i < c.args.size();
            boolean keyword = c.kwargs.containsKey(name);
            if (positional && keyword)
                throw new RenPyException("Multiple values for argument '" + name + "'");
            Object v;
            if (positional) v = vars.eval(c.args.get(i));
            else if (keyword) v = vars.eval(c.kwargs.get(name));
            else v = i < target.defaults.size() && target.defaults.get(i) != null ? vars.eval(target.defaults.get(i)) : null;
            vars.vars.put(name, v);
        }
    }

    private Node target(String label, Expr dyn, Node at) {
        String name = label != null ? label : Py.str(vars.eval(dyn));
        Node.Label l = script.labels.get(name);
        if (l == null) throw new RenPyException(at.file, at.line, "Label not found: " + name);
        return l;
    }

    private CharacterDef resolveSpeaker(String var, String literal, Node n) {
        if (var == null && literal == null) return narrator;
        if (literal != null) return new CharacterDef(literal, 0xFFFFFFFF, null, null, null);
        Object o = vars.eval(new Expr.Name(var));
        if (o instanceof CharacterDef c) return c;
        if (o instanceof String s) return new CharacterDef(s, 0xFFFFFFFF, null, null, null);
        throw new RenPyException(n.file, n.line, "'" + var + "' is not a Character");
    }

    private String displayName(CharacterDef c, Node n) {
        if (c.name == null) return null;
        Object value = c.name;
        if (c.dynamicName) {
            try {
                if (value instanceof String expression) {
                    value = vars.eval(PyParser.parseExprString(expression, n.file, n.line));
                }
                if (value instanceof PyCallable callable) {
                    value = callable.call(List.of(), Map.of());
                }
            } catch (RenPyException e) {
                throw new RenPyException(n.file, n.line, "DynamicCharacter name expression '" + c.name + "': " + e.getMessage());
            }
        }
        if (value == null) return null;
        String fullName = c.whoPrefix + Py.str(value) + c.whoSuffix;
        return Interpolation.apply(fullName, vars, n.file, n.line);
    }

    private Interaction say(Node.Say s) {
        CharacterDef spk;
        String name;
        if (s.extend) {
            if (lastSpeaker == null) throw new RenPyException(s.file, s.line, "extend without previous dialogue");
            spk = lastSpeaker; name = lastName;
        } else {
            spk = resolveSpeaker(s.speakerVar, s.speakerLiteral, s);
            name = displayName(spk, s);
        }
        if (!s.attrs.isEmpty()) {
            String tag = spk.imageTag != null ? spk.imageTag : s.speakerVar;
            List<String> nm = new ArrayList<>(); nm.add(tag); nm.addAll(s.attrs);
            host.show(nm, null, null, null);
        }
        String text = Interpolation.apply(s.text, vars, s.file, s.line);
        text = spk.whatPrefix + text + spk.whatSuffix;
        lastSpeaker = spk; lastName = name;
        vars.addHistoryEntry("say", name, text, spk.color);
        return new Interaction.Say(spk, name, text, s.extend, s.id);
    }

    private static RenPyException wrap(Node n, RenPyException e) {
        return new RenPyException(n.file, n.line, e.getMessage());
    }
}
