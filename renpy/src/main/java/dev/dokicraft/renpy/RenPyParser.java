package dev.dokicraft.renpy;

import java.util.*;

/**
 * Синтаксический анализатор подмножества языка сценариев Ren'Py.
 * Использование: parser.parse("script.rpy", text) для каждого файла, затем script.finish().
 */
public final class RenPyParser {
    private final Script script;

    public RenPyParser(Script script) { this.script = script; }

    private static final Set<String> KEYWORDS = Set.of("label", "init", "define", "default", "image", "transform", "python",
            "if", "elif", "else", "while", "menu", "jump", "call", "return", "pass", "scene", "show", "hide", "with",
            "play", "stop", "queue", "pause", "extend", "voice", "window", "nvl", "screen", "style", "translate", "config",
            "layeredimage", "camera", "rpy", "for", "from", "import", "at", "as");
    private static final java.util.regex.Pattern PREFIXED_INIT = java.util.regex.Pattern.compile(
            "init(?:\\s+-?\\s*\\d+)?\\s+((?:style|screen|transform|image|define|default|translate)\\b.*)");
    private static final Set<String> IGNORED_BLOCKS = Set.of("screen", "style", "translate", "layeredimage", "camera", "rpy");

    public void parse(String file, String source) {
        List<LineReader.Line> lines = LineReader.read(source, file);
        script.top.addAll(parseBlock(lines, file, true));
        // Ren'Py ends every file with an implicit `return`: console.rpy's `label hideconsole` relies on it.
        int last = lines.isEmpty() ? 1 : lines.get(lines.size() - 1).no;
        script.top.add(script.add(new Node.Return(), file, last));
    }

    /** Parses one compiled UserStatement line through the same restricted source grammar. */
    public List<Node> parseStatement(String file, String source, int originalLine) {
        String prefix = "\n".repeat(Math.max(0, originalLine - 1));
        return parseBlock(LineReader.read(prefix + (source == null ? "" : source), file), file, false);
    }

    /** `style NAME:` + `font EXPR` is kept as `_stylefont_NAME` so the UI can honour a mod's override. */
    private void captureStyleFont(LineReader.Line style, String file) {
        var name = java.util.regex.Pattern.compile("style\\s+(\\w+).*:").matcher(style.text.strip());
        if (!name.matches()) return;
        for (LineReader.Line property : style.children) {
            String text = property.text.strip();
            if (!text.startsWith("font ")) continue;
            Node.Define define = script.add(new Node.Define(), file, property.no);
            define.target = "_stylefont_" + name.group(1);
            define.value = PyParser.parseExprString(text.substring(5).trim(), file, property.no);
            script.init.add(new Script.InitEntry(999, define));
        }
    }

    private static void skipPriority(TokStream ts) {
        ts.acceptOp("-");
        if (ts.peek().t == Tok.T.NUM) ts.next();
    }

    // ------------------------------------------------------------------
    private List<Node> parseBlock(List<LineReader.Line> lines, String file, boolean top) {
        List<Node> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            LineReader.Line l = lines.get(i);
            String text = l.text;
            if (text.startsWith("$")) {
                Node.Python p = script.add(new Node.Python(), file, l.no);
                p.body = new ArrayList<>();
                for (String part : PyParser.splitSemicolons(text.substring(1).trim()))
                    // credits.rpy:494 - `$ if persistent.clearall: lockedtext = "_clearall"` is a one-line compound statement.
                    if (part.matches("(?s)(if|for|while)\\b.*:.*"))
                        p.body.addAll(PyParser.parseBlock(LineReader.read(part, file), file));
                    else p.body.add(PyParser.parseSimple(part, file, l.no));
                out.add(p); continue;
            }
            List<Tok> toks = Tok.tokenize(text, file, l.no);
            TokStream ts = new TokStream(toks, file, l.no);
            Tok first = ts.peek();
            String kw = first.t == Tok.T.NAME ? first.s : "";
            boolean block = text.endsWith(":");

            // Say-строка, если первое слово не ключевое (или ключевое «extend»)
            if (kw.equals("style") && l.children != null) captureStyleFont(l, file);
            if (!KEYWORDS.contains(kw) || kw.equals("extend")) {
                if (first.t == Tok.T.STR || first.t == Tok.T.NAME) {
                    Node say = tryParseSay(ts, file, l.no, out);
                    if (say != null) { out.add(say); attachWith(ts, out, file, l.no); continue; }
                }
                throw new RenPyException(file, l.no, "Unknown statement: " + text);
            }

            switch (kw) {
                case "label" -> {
                    ts.next();
                    Node.Label lab = script.add(new Node.Label(), file, l.no);
                    lab.name = ts.expectName();
                    while (ts.acceptOp(".")) lab.name += "." + ts.expectName();
                    if (ts.acceptOp("(")) {
                        while (!ts.peek().isOp(")")) {
                            lab.params.add(ts.expectName());
                            lab.defaults.add(ts.acceptOp("=") ? PyParser.parseExpr(ts) : null);
                            if (!ts.acceptOp(",")) break;
                        }
                        ts.expectOp(")");
                    }
                    if (script.labels.containsKey(lab.name)) throw new RenPyException(file, l.no, "Duplicate label " + lab.name);
                    script.labels.put(lab.name, lab);
                    out.add(lab);
                    if (block) out.addAll(parseBlock(l.children, file, false)); // тело метки «вливается» в поток
                }
                case "init" -> {
                    // `init -1 style default:` / `init -501 screen say():` prefix one ordinary statement.
                    java.util.regex.Matcher prefixed = PREFIXED_INIT.matcher(text);
                    if (prefixed.matches()) {
                        LineReader.Line inner = new LineReader.Line(l.indent, l.no, prefixed.group(1));
                        inner.children.addAll(l.children);
                        out.addAll(parseBlock(List.of(inner), file, false));
                        continue;
                    }
                    ts.next(); int prio = 0; boolean py = false;
                    if (ts.peek().t == Tok.T.NUM) prio = ((Long) ts.next().v).intValue();
                    else if (ts.acceptOp("-")) prio = -((Long) ts.next().v).intValue();
                    if (ts.acceptName("python")) py = true;
                    while (!ts.peek().isOp(":") && !ts.atEnd()) ts.next(); // "in store" и т.п.
                    if (py) {
                        Node.Python p = script.add(new Node.Python(), file, l.no);
                        p.body = PyParser.parseBlock(l.children, file);
                        script.init.add(new Script.InitEntry(prio, p));
                    } else {
                        for (Node n : parseBlock(l.children, file, false)) addInit(n, prio);
                    }
                }
                case "python" -> {
                    ts.next(); int prio = Integer.MIN_VALUE;
                    boolean early = ts.acceptName("early");
                    Node.Python p = script.add(new Node.Python(), file, l.no);
                    p.body = PyParser.parseBlock(l.children, file);
                    if (early) script.init.add(new Script.InitEntry(-1000, p)); else out.add(p);
                }
                case "define", "default" -> {
                    ts.next();
                    int priority = 0;                  // `define -2 gui.x = ...`
                    boolean negative = ts.acceptOp("-");
                    if (ts.peek().t == Tok.T.NUM) priority = ((Long) ts.next().v).intValue();
                    if (negative) priority = -priority;
                    Node.Define d = script.add(new Node.Define(), file, l.no);
                    d.isDefault = kw.equals("default");
                    d.target = ts.expectName();
                    while (ts.acceptOp(".")) d.target += "." + ts.expectName();
                    ts.expectOp("=");
                    d.value = PyParser.parseExpr(ts);
                    expectEnd(ts);
                    script.init.add(new Script.InitEntry(priority, d));
                }
                case "image" -> {
                    ts.next();
                    skipPriority(ts);                  // `transform -1 delayed_blink(...)`
                    List<String> name = new ArrayList<>();
                    while (ts.peek().t == Tok.T.NAME) name.add(ts.next().s);
                    if (ts.peek().isOp("=")) {
                        ts.next();
                        Node.Image im = script.add(new Node.Image(), file, l.no);
                        im.name = name; im.value = PyParser.parseExpr(ts);
                        script.init.add(new Script.InitEntry(0, im));
                    } else {
                        script.warnings.add(file + ":" + l.no + ": ATL image blocks are not supported (image " + String.join(" ", name) + ")");
                    }
                }
                case "transform" -> {
                    ts.next();
                    skipPriority(ts);                  // `transform -1 delayed_blink(...)`
                    Node.Transform t = script.add(new Node.Transform(), file, l.no);
                    t.name = ts.expectName();
                    if (ts.acceptOp("(")) {
                        // transform dip(x, z=1.0):  -> parameters instantiated by `at dip(0.5, 2)`
                        while (!ts.peek().isOp(")")) {
                            t.params.add(ts.expectName());
                            t.defaults.add(ts.acceptOp("=") ? PyParser.parseExpr(ts) : null);
                            if (!ts.acceptOp(",")) break;
                        }
                        ts.expectOp(")");
                    } else if (!ts.atEnd() && !ts.peek().isOp(":")) script.warnings.add(file + ":" + l.no + ": unexpected tokens after transform name");
                    t.atl = AtlParser.parse(l.children, file, script.warnings);
                    script.init.add(new Script.InitEntry(0, t));
                }
                case "if" -> {
                    Node.If n = script.add(new Node.If(), file, l.no);
                    ts.next(); n.conds.add(condition(ts)); n.blocks.add(parseBlock(l.children, file, false));
                    while (i + 1 < lines.size()) {
                        LineReader.Line nx = lines.get(i + 1);
                        if (!(nx.text.startsWith("elif ") || nx.text.startsWith("else"))) break;
                        TokStream t2 = new TokStream(Tok.tokenize(nx.text, file, nx.no), file, nx.no);
                        if (t2.acceptName("elif")) { n.conds.add(condition(t2)); n.blocks.add(parseBlock(nx.children, file, false)); i++; }
                        else if (t2.acceptName("else")) { n.conds.add(null); n.blocks.add(parseBlock(nx.children, file, false)); i++; break; }
                        else break;
                    }
                    out.add(n);
                }
                case "elif", "else" -> throw new RenPyException(file, l.no, "'" + kw + "' without 'if'");
                case "while" -> {
                    Node.While w = script.add(new Node.While(), file, l.no);
                    ts.next(); w.cond = condition(ts); w.body = parseBlock(l.children, file, false);
                    out.add(w);
                }
                case "menu" -> out.add(parseMenu(l, file));
                case "jump" -> {
                    ts.next(); Node.Jump j = script.add(new Node.Jump(), file, l.no);
                    if (ts.acceptName("expression")) j.dynamic = PyParser.parseExpr(ts);
                    else { j.label = ts.expectName(); while (ts.acceptOp(".")) j.label += "." + ts.expectName(); }
                    out.add(j);
                }
                case "call" -> {
                    ts.next();
                    if (ts.acceptName("screen")) {
                        String screenName = ts.atEnd() ? "<dynamic>" : ts.expectName();
                        while (!ts.atEnd()) ts.next();
                        // The modal screens DDLC calls run as `_return = renpy.call_screen(name, ...)`.
                        if (screenName.equals("confirm") || screenName.equals("dialog")
                                || screenName.startsWith("poem_special")) {
                            String inner = callArguments(l.text);
                            Node.Python call = script.add(new Node.Python(), file, l.no);
                            call.body = PyParser.parseBlock(LineReader.read("_return = renpy.call_screen(\"" + screenName
                                    + "\"" + (inner.isBlank() ? "" : ", " + inner) + ")", file), file);
                            out.add(call);
                        } else {
                            script.warnings.add(file + ":" + l.no + ": call screen '" + screenName
                                    + "' skipped (this screen is not implemented)");
                            out.add(script.add(new Node.Pass(), file, l.no));
                        }
                    } else {
                        Node.Call c = script.add(new Node.Call(), file, l.no);
                        if (ts.acceptName("expression")) c.dynamic = PyParser.parseExpr(ts);
                        else { c.label = ts.expectName(); while (ts.acceptOp(".")) c.label += "." + ts.expectName(); }
                        if (ts.acceptName("pass")) { /* без аргументов */ }
                        if (ts.acceptOp("(")) {
                            while (!ts.peek().isOp(")")) {
                                if (ts.peek(1).isOp("=")) {   // console.rpy: call drawconsole (drawtext=currenttext)
                                    String key = ts.expectName(); ts.expectOp("=");
                                    c.kwargs.put(key, PyParser.parseExpr(ts));
                                } else c.args.add(PyParser.parseExpr(ts));
                                if (!ts.acceptOp(",")) break;
                            }
                            ts.expectOp(")");
                        }
                        if (ts.acceptName("from")) ts.expectName();
                        out.add(c);
                    }
                }
                case "return" -> out.add(script.add(new Node.Return(), file, l.no));
                case "pass" -> out.add(script.add(new Node.Pass(), file, l.no));
                case "pause" -> {
                    ts.next(); Node.Pause p = script.add(new Node.Pause(), file, l.no);
                    if (!ts.atEnd()) p.seconds = PyParser.parseExpr(ts);
                    out.add(p);
                }
                case "scene" -> {
                    ts.next(); Node.Scene s = script.add(new Node.Scene(), file, l.no);
                    s.name = new ArrayList<>();
                    while (isImagePart(ts.peek())) s.name.add(imagePart(ts));
                    parseAt(ts, s.at, file, l.no);
                    out.add(s);
                    attachWith(ts, out, file, l.no);
                }
                case "show" -> {
                    ts.next();
                    if (ts.acceptName("screen")) {
                        // Ren'Py screens are a separate UI subsystem. Preserve script flow
                        // without treating `show screen name(...)` as a broken image show.
                        script.warnings.add(file + ":" + l.no + ": show screen is deferred (Ren'Py screen renderer is not implemented)");
                        while (!ts.atEnd()) ts.next();
                        out.add(script.add(new Node.Pass(), file, l.no));
                        break;
                    }
                    if (ts.acceptName("layer")) {
                        Node.ShowLayer layer = script.add(new Node.ShowLayer(), file, l.no);
                        layer.layer = ts.expectName();
                        if (ts.acceptName("at")) parseAtNames(ts, layer.at, file, l.no);
                        ts.acceptOp(":");
                        if (l.children != null && !l.children.isEmpty()) {
                            Node.Transform inline = script.add(new Node.Transform(), file, l.no);
                            inline.name = "__show_atl_" + (inlineShowCounter++);
                            inline.lazy = true;
                            inline.atl = AtlParser.parse(l.children, file, script.warnings);
                            script.init.add(new Script.InitEntry(0, inline));
                            layer.at.add(inline.name);
                        }
                        out.add(layer);
                        break;
                    }
                    Node.Show s = script.add(new Node.Show(), file, l.no);
                    s.name = new ArrayList<>();
                    if (ts.acceptName("expression")) s.expression = PyParser.parseExpr(ts);
                    else {
                        while (isImagePart(ts.peek())) s.name.add(imagePart(ts));
                        if (s.name.isEmpty()) throw ts.err("show needs an image name or expression");
                        // ParameterizedText receives its content at the show site:
                        // `show console_text "..."`. Keep the decoded literal as a
                        // distinct name component so the scene adapter can bind it.
                        if (ts.peek().t == Tok.T.STR) {
                            StringBuilder showText = new StringBuilder();
                            while (ts.peek().t == Tok.T.STR) showText.append((String) ts.next().v);
                            s.name.add(showText.toString());
                        }
                    }
                    while (!ts.atEnd() && !ts.peek().isName("with") && !ts.peek().isOp(":")) {
                        if (ts.acceptName("at")) parseAtNames(ts, s.at, file, l.no);
                        else if (ts.acceptName("as")) s.asTag = ts.expectName();
                        else if (ts.acceptName("zorder")) {
                            Expr z = PyParser.parseExpr(ts);
                            if (!(z instanceof Expr.Lit literal) || !(literal.value() instanceof Number number))
                                throw ts.err("show zorder must be a constant number");
                            s.zorder = number.intValue();
                        }
                        else if (ts.acceptName("behind")) { do ts.expectName(); while (ts.acceptOp(",")); }   // behind yuri, natsuki
                        else if (ts.acceptName("onlayer")) { s.layer = ts.expectName(); }
                        else throw ts.err("Unexpected '" + ts.peek().s + "' in show");
                    }
                    if (l.children != null && !l.children.isEmpty()) {
                        // `show yuri stab_6:` + ATL body: run it as a synthetic transform of this show.
                        Node.Transform inline = script.add(new Node.Transform(), file, l.no);
                        inline.name = "__show_atl_" + (inlineShowCounter++);
                        inline.lazy = true;
                        inline.atl = AtlParser.parse(l.children, file, script.warnings);
                        script.init.add(new Script.InitEntry(0, inline));
                        s.at.add(inline.name);
                    }
                    out.add(s);
                    attachWith(ts, out, file, l.no);
                }
                case "hide" -> {
                    ts.next();
                    if (ts.acceptName("screen")) {
                        script.warnings.add(file + ":" + l.no + ": hide screen is deferred (Ren'Py screen renderer is not implemented)");
                        while (!ts.atEnd()) ts.next();
                        out.add(script.add(new Node.Pass(), file, l.no));
                        break;
                    }
                    Node.Hide h = script.add(new Node.Hide(), file, l.no);
                    h.tag = ts.peek().t == Tok.T.NAME ? imagePart(ts) : ts.expectName();
                    while (ts.peek().t == Tok.T.NAME && !ts.peek().isName("with")) ts.next(); // атрибуты/onlayer игнорируем
                    out.add(h);
                    attachWith(ts, out, file, l.no);
                }
                case "with" -> { ts.next(); Node.With w = script.add(new Node.With(), file, l.no); w.trans = PyParser.parseExpr(ts); out.add(w); }
                case "play", "queue", "voice" -> {
                    ts.next(); Node.Play p = script.add(new Node.Play(), file, l.no);
                    if (kw.equals("voice")) { p.channel = "voice"; p.isVoice = true; p.loop = false; }
                    else { p.channel = ts.expectName(); }
                    p.queue = kw.equals("queue");
                    p.file = PyParser.parseExpr(ts);
                    boolean loopSet = false;
                    while (!ts.atEnd()) {
                        if (ts.acceptName("fadein")) p.fadein = PyParser.parseExpr(ts);
                        else if (ts.acceptName("fadeout")) PyParser.parseExpr(ts);
                        else if (ts.acceptName("loop")) { p.loop = true; loopSet = true; }
                        else if (ts.acceptName("noloop")) { p.loop = false; loopSet = true; }
                        else if (ts.acceptName("volume")) PyParser.parseExpr(ts);
                        else if (ts.acceptName("if_changed")) { }
                        else throw ts.err("Unexpected '" + ts.peek().s + "' in play");
                    }
                    if (!loopSet && !kw.equals("voice")) p.loop = p.channel.equals("music");
                    out.add(p);
                }
                case "stop" -> {
                    ts.next(); Node.Stop s = script.add(new Node.Stop(), file, l.no);
                    s.channel = ts.expectName();
                    if (ts.acceptName("fadeout")) s.fadeout = PyParser.parseExpr(ts);
                    out.add(s);
                }
                case "window" -> {
                    ts.next();
                    // Forms: window show|hide [transition], window auto [show|hide [transition]].
                    // Bare `window auto` only switches the automatic-window mode: the narrator Say
                    // already restores the textbox, so it is a no-op node.
                    boolean auto = ts.acceptName("auto");
                    boolean hasMode = true, showMode = true;
                    if (ts.acceptName("hide")) showMode = false;
                    else if (ts.acceptName("show")) showMode = true;
                    else if (auto) hasMode = false;
                    else throw ts.err("Expected 'hide', 'show' or 'auto' after window");
                    if (hasMode) {
                        Node.Window window = script.add(new Node.Window(), file, l.no);
                        window.show = showMode;
                        // Optional transition expression (e.g. Dissolve(0.5)); parsed and discarded.
                        if (!ts.atEnd() && !ts.peek().s.equals(":")) PyParser.parseExpr(ts);
                        out.add(window);
                    } else {
                        out.add(script.add(new Node.Pass(), file, l.no));
                    }
                }
                case "nvl" -> out.add(script.add(new Node.Pass(), file, l.no));
                default -> {
                    if (IGNORED_BLOCKS.contains(kw) || kw.equals("config")) {
                        script.warnings.add(file + ":" + l.no + ": '" + kw + "' is not supported and was ignored");
                    } else throw new RenPyException(file, l.no, "Unsupported statement: " + text);
                }
            }
        }
        return out;
    }

    private int inlineShowCounter;

    private void addInit(Node n, int prio) { script.init.add(new Script.InitEntry(prio, n)); }

    private static boolean isStop(String s) {
        return s.equals("at") || s.equals("as") || s.equals("with") || s.equals("behind") || s.equals("zorder") || s.equals("onlayer");
    }
    /** One word of an image name; `show monika 1` uses a bare number as an attribute. */
    private static boolean isImagePart(Tok t) {
        return t.t == Tok.T.NAME ? !isStop(t.s) : t.t == Tok.T.NUM && t.v instanceof Long;
    }
    /** Image names may be hyphenated (`show splash-glitch2`). */
    private static String imagePart(TokStream ts) {
        String part = ts.next().s;
        while (ts.peek().isOp("-") && ts.peek(1).t == Tok.T.NAME) { ts.next(); part += "-" + ts.next().s; }
        return part;
    }
    private static void expectEnd(TokStream ts) { if (!ts.atEnd()) throw ts.err("Unexpected '" + ts.peek().s + "'"); }

    private Expr condition(TokStream ts) {
        Expr e = PyParser.parseExpr(ts);
        ts.expectOp(":");
        return e;
    }

    private void parseAt(TokStream ts, List<String> at, String file, int line) {
        while (!ts.atEnd() && !ts.peek().isName("with") && !ts.peek().isOp(":")) {
            if (ts.acceptName("at")) parseAtNames(ts, at, file, line);
            else if (ts.acceptName("onlayer") || ts.acceptName("behind")) ts.expectName();
            else throw ts.err("Unexpected '" + ts.peek().s + "'");
        }
    }
    private void parseAtNames(TokStream ts, List<String> at, String file, int line) {
        do {
            String transform = ts.expectName();
            at.add(transform);
            if (ts.acceptOp("(")) {
                int depth = 1;
                while (depth > 0) {
                    Tok token = ts.next();
                    if (token.t == Tok.T.END) throw ts.err("Unclosed arguments for transform '" + transform + "'");
                    if (token.isOp("(")) depth++;
                    else if (token.isOp(")")) depth--;
                }
                // Keep the show/scene node. Parameterized ATL evaluation is a separate runtime feature;
                // previously this syntax caused the entire compiled UserStatement to be skipped.
                script.warnings.add(file + ":" + line + ": arguments for transform '" + transform
                        + "' were parsed but are not applied yet");
            }
        } while (ts.acceptOp(","));
    }

    private void attachWith(TokStream ts, List<Node> out, String file, int line) {
        if (ts.acceptName("with")) {
            Node.With w = script.add(new Node.With(), file, line);
            w.trans = PyParser.parseExpr(ts);
            out.add(w);
        }
        if (!ts.atEnd() && !ts.peek().isOp(":")) throw ts.err("Unexpected '" + ts.peek().s + "'");
    }

    /** NAME* STR [with ...] | STR [STR] | extend STR */
    private Node tryParseSay(TokStream ts, String file, int line, List<Node> out) {
        int save = ts.pos;
        Node.Say s = new Node.Say();
        if (ts.peek().isName("extend")) { ts.next(); s.extend = true; }
        else if (ts.peek().t == Tok.T.NAME) {
            s.speakerVar = ts.next().s;
            while (isImagePart(ts.peek()) && !ts.peek().isName("with")) s.attrs.add(ts.next().s);   // `m 5 "..."`
            if (ts.peek().isOp("@")) { ts.next(); while (ts.peek().t == Tok.T.NAME) s.attrs.add(ts.next().s); }
        } else if (ts.peek().t == Tok.T.STR && ts.peek(1).t == Tok.T.STR) {
            s.speakerLiteral = (String) ts.next().v;
        }
        if (ts.peek().t != Tok.T.STR) { ts.pos = save; return null; }
        s.text = (String) ts.next().v;
        while (ts.peek().t == Tok.T.STR) s.text += (String) ts.next().v;
        return script.add(s, file, line);
    }

    private Node parseMenu(LineReader.Line l, String file) {
        Node.Menu m = script.add(new Node.Menu(), file, l.no);
        for (LineReader.Line c : l.children) {
            List<Tok> toks = Tok.tokenize(c.text, file, c.no);
            TokStream ts = new TokStream(toks, file, c.no);
            boolean blk = c.text.endsWith(":");
            if (ts.peek().t == Tok.T.STR && !blk && ts.peek(1).t == Tok.T.END) { m.captionLiteral = null; m.captionText = (String) ts.next().v; continue; }
            if (ts.peek().t == Tok.T.NAME && !blk && !ts.peek().isName("set") && ts.peek(1).t == Tok.T.STR) {
                m.captionVar = ts.next().s; m.captionText = (String) ts.next().v; continue;
            }
            if (ts.peek().t == Tok.T.STR && blk) {
                Node.Menu.Choice ch = new Node.Menu.Choice();
                ch.text = (String) ts.next().v;
                if (ts.acceptName("if")) ch.cond = PyParser.parseExpr(ts);
                ts.expectOp(":");
                ch.body = parseBlock(c.children, file, false);
                m.choices.add(ch);
                continue;
            }
            throw new RenPyException(file, c.no, "Bad menu entry: " + c.text);
        }
        if (m.choices.isEmpty()) throw new RenPyException(file, l.no, "menu without choices");
        return m;
    }

    /** Text between the parentheses of `call screen name(...)`, ignoring parentheses inside string literals. */
    private static String callArguments(String line) {
        int open = line.indexOf('('), depth = 0;
        if (open < 0) return "";
        char quote = 0;
        for (int i = open; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return line.substring(open + 1, i).strip();
        }
        return "";
    }
}
