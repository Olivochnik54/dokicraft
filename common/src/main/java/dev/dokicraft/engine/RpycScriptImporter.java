package dev.dokicraft.engine;

import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.RpycCompiledScriptReader;
import dev.dokicraft.resources.RpycPickleReader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Imports the supported, data-only subset of Ren'Py's compiled AST into DokiCraft's Node graph.
 * It never evaluates pickle globals or Python source. Python snippets are parsed only by DokiCraft's
 * deliberately limited PyParser; unsupported statements become warnings instead of being executed.
 */
public final class RpycScriptImporter {
    /** Ren'Py ATL shorthand properties that expand to independent numeric axes. */
    private static final Map<String, List<String>> ATL_PAIR_PROPERTIES = Map.of(
            "anchor", List.of("xanchor", "yanchor"),
            "pos", List.of("xpos", "ypos"),
            "align", List.of("xalign", "yalign"),
            "offset", List.of("xoffset", "yoffset"),
            "center", List.of("xcenter", "ycenter"),
            "size", List.of("xsize", "ysize"),
            "xysize", List.of("xsize", "ysize"));

    public record ImportResult(int importedNodes, int ignoredNodes, Map<String, Integer> ignoredClasses) {
        public ImportResult { ignoredClasses = Map.copyOf(ignoredClasses); }
    }

    private Script script;
    private String fallbackFile;
    private int currentSlot;
    private int imported;
    private int ignored;
    /** Emit only the first ten character Show AST shapes across the whole import pass. */
    private int characterShowDiagnosticCount;
    private final Map<String, Integer> ignoredClasses = new TreeMap<>();
    /** Technical GUI-structure report collected while importing (screens, styles, menu_* ATL, splashscreen). */
    private final ScreenAuditCollector screenAudit = new ScreenAuditCollector();
    public ScreenAuditCollector screenAudit() { return screenAudit; }

    public ImportResult importContainer(Script target, String sourceName, byte[] rpc2, int slotNumber) throws IOException {
        RpycCompiledScriptReader.CompiledSlot selected = RpycCompiledScriptReader.readSlot(rpc2, slotNumber);
        return importSlot(target, sourceName, selected);
    }

    public ImportResult importSlot(Script target, String sourceName, RpycCompiledScriptReader.CompiledSlot slot) {
        this.script = target;
        this.fallbackFile = sourceName == null ? "<compiled-script>" : sourceName;
        this.currentSlot = slot.number();
        this.imported = 0;
        this.ignored = 0;
        this.ignoredClasses.clear();
        convertList(slot.statements(), script.top, false, 0);
        importUnregisteredNestedLabels(slot.statements());
        if (ignored > 0)
            script.warnings.add("rpyc " + fallbackFile + " slot " + slot.number() + ": imported " + imported
                    + " nodes; ignored " + ignored + " nodes (" + ignoredClasses + ")");
        return new ImportResult(imported, ignored, ignoredClasses);
    }

    /**
     * Supplements the global label table from a non-selected RPC2 slot without importing
     * its ordinary statement flow or init blocks. Some Ren'Py builds distribute global
     * labels between both pickle streams, while the configured slot contains only a subset.
     * The selected slot remains authoritative for executable top-level code and duplicates.
     */
    public List<String> importSupplementalLabels(Script target, String sourceName,
                                                  RpycCompiledScriptReader.CompiledSlot slot) {
        this.script = target;
        this.fallbackFile = sourceName == null ? "<compiled-script>" : sourceName;
        this.currentSlot = slot.number();
        this.imported = 0;
        this.ignored = 0;
        this.ignoredClasses.clear();
        List<String> recovered = new ArrayList<>();
        Map<String, RpycPickleReader.PyObject> discovered = discoverLabels(slot.statements());
        for (Map.Entry<String, RpycPickleReader.PyObject> entry : discovered.entrySet()) {
            if (importLabelCandidate(entry.getKey(), entry.getValue(), true)) recovered.add(entry.getKey());
        }
        if (!recovered.isEmpty()) {
            script.warnings.add("rpyc " + fallbackFile + " slot " + slot.number()
                    + ": supplemental/replacement global labels imported from alternate RPC2 slot: " + recovered.size());
        }
        return List.copyOf(recovered);
    }

    private static void keepOrphanPrompts(List<Node> out) {
        for (int i = 0; i < out.size(); i++)
            if (out.get(i) instanceof Node.Say say && say.captionOnly
                    && !(i + 1 < out.size() && out.get(i + 1) instanceof Node.Menu)) say.captionOnly = false;
    }

    private void convertList(List<?> raw, List<Node> out, boolean initContext, int priority) {
        for (Object value : raw) {
            if (!(value instanceof RpycPickleReader.PyObject object)) {
                ignore("<non-object>");
                continue;
            }
            convert(object, out, initContext, priority);
        }
        keepOrphanPrompts(out);
    }

    private void convert(RpycPickleReader.PyObject object, List<Node> out, boolean initContext, int priority) {
        String type = object.className();
        String file = text(object.field("filename"), fallbackFile);
        int line = (int) RpycPickleReader.fieldLong(object, "linenumber", 0);
        try { screenAudit.offer(object, file, line); } catch (RuntimeException ignoredAuditFailure) { /* diagnostics only */ }
        try {
            switch (type) {
                case "renpy.ast.Init" -> {
                    int initPriority = (int) RpycPickleReader.fieldLong(object, "priority", 0);
                    convertList(RpycPickleReader.list(object.field("block")), new ArrayList<>(), true, initPriority);
                }
                case "renpy.ast.Label" -> {
                    String name = RpycPickleReader.fieldText(object, "name");
                    if (name == null || name.isBlank()) { ignore(type); return; }
                    Node.Label label = add(new Node.Label(), file, line);
                    label.name = name;
                    readParameters(label.params, label.defaults, object.field("parameters"), file, line);
                    int bodyScore = labelBodyScore(object);
                    if (!script.registerLabel(name, label, fallbackFile + "#slot" + currentSlot, currentSlot, bodyScore)) {
                        script.warnings.add(file + ":" + line + ": duplicate compiled label ignored: " + name);
                        script.nodes.remove(label);
                        return;
                    }
                    out.add(label); imported++;
                    convertList(RpycPickleReader.list(object.field("block")), out, false, 0);
                }
                case "renpy.ast.Translate" -> {
                    // Ren'Py restructures ordinary source dialogue into implicit Translate blocks.
                    // language == None is the game's default/original text and MUST execute inline;
                    // only language-specific alternatives can be skipped until language selection exists.
                    if (object.field("language") == null) {
                        convertList(RpycPickleReader.list(object.field("block")), out, initContext, priority);
                    } else {
                        ignore(type);
                    }
                }
                case "renpy.ast.EndTranslate" -> { /* translation boundary is not a runtime statement */ }
                case "renpy.ast.Say" -> {
                    String what = RpycPickleReader.fieldText(object, "what");
                    if (what == null) { ignore(type); return; }
                    Node.Say say = add(new Node.Say(), file, line);
                    say.speakerVar = RpycPickleReader.fieldText(object, "who");
                    for (Object attr : RpycPickleReader.tuple(object.field("attributes"))) {
                        String value = RpycPickleReader.text(attr);
                        if (value != null) say.attrs.add(value);
                    }
                    say.text = what;
                    say.extend = false;
                    say.captionOnly = Boolean.FALSE.equals(object.field("interact"));
                    out.add(say); imported++;
                }
                case "renpy.ast.Jump" -> {
                    Node.Jump jump = add(new Node.Jump(), file, line);
                    Object target = object.field("target");
                    if (Boolean.TRUE.equals(object.field("expression"))) jump.dynamic = expression(target, file, line, false);
                    else jump.label = text(target, null);
                    if (jump.label == null && jump.dynamic == null) { script.nodes.remove(jump); ignore(type); return; }
                    out.add(jump); imported++;
                }
                case "renpy.ast.Call" -> {
                    Node.Call call = add(new Node.Call(), file, line);
                    Object label = object.field("label");
                    if (Boolean.TRUE.equals(object.field("expression"))) call.dynamic = expression(label, file, line, false);
                    else call.label = text(label, null);
                    readArguments(call, object.field("arguments"), file, line);
                    if (call.label == null && call.dynamic == null) { script.nodes.remove(call); ignore(type); return; }
                    out.add(call); imported++;
                }
                case "renpy.ast.Return" -> { out.add(add(new Node.Return(), file, line)); imported++; }
                case "renpy.ast.Pass" -> { out.add(add(new Node.Pass(), file, line)); imported++; }
                case "renpy.ast.While" -> {
                    Node.While loop = add(new Node.While(), file, line);
                    Object rawCondition = firstNonNull(object.field("condition"), object.field("cond"), object.field("expr"));
                    if (rawCondition == null) throw new UnsupportedOperationException("While has no condition expression");
                    loop.cond = expression(rawCondition, file, line, false);
                    convertList(RpycPickleReader.list(object.field("block")), loop.body, false, 0);
                    out.add(loop); imported++;
                }
                case "renpy.ast.Block" -> {
                    // Ren'Py wraps nested statement sequences in Block objects in some
                    // compiled script versions. Flatten only the block container; all
                    // nested If/While/Label nodes still go through their normal importer.
                    List<?> block = RpycPickleReader.list(object.field("block"));
                    if (block.isEmpty()) block = RpycPickleReader.list(object.field("statements"));
                    if (block.isEmpty()) { ignore(type); return; }
                    convertList(block, out, initContext, priority);
                }
                case "renpy.ast.If" -> {
                    Node.If conditional = add(new Node.If(), file, line);
                    for (Object entryValue : RpycPickleReader.list(object.field("entries"))) {
                        List<?> entry = RpycPickleReader.tuple(entryValue);
                        if (entry.size() < 2) throw new UnsupportedOperationException("bad If entry layout");
                        conditional.conds.add(expression(entry.get(0), file, line, true));
                        List<Node> branch = new ArrayList<>();
                        convertList(RpycPickleReader.list(entry.get(1)), branch, false, 0);
                        conditional.blocks.add(branch);
                    }
                    if (conditional.blocks.isEmpty()) { script.nodes.remove(conditional); ignore(type); return; }
                    out.add(conditional); imported++;
                }
                case "renpy.ast.Menu" -> {
                    Node.Menu menu = add(new Node.Menu(), file, line);
                    for (Object itemValue : RpycPickleReader.list(object.field("items"))) {
                        List<?> item = RpycPickleReader.tuple(itemValue);
                        if (item.size() < 3) throw new UnsupportedOperationException("bad Menu item layout");
                        String itemText = text(item.get(0), "");
                        Object rawBlock = item.get(2);
                        // In Ren'Py's compiled Menu AST, block == None is a prompt/header,
                        // not a selectable answer. Keeping it as the menu caption prevents
                        // Enter/click from selecting a line that has no body at all.
                        if (rawBlock == null) {
                            if (!itemText.isBlank()) {
                                menu.captionText = menu.captionText == null || menu.captionText.isBlank()
                                        ? itemText : menu.captionText + "\n" + itemText;
                            }
                            continue;
                        }
                        Node.Menu.Choice choice = new Node.Menu.Choice();
                        choice.text = itemText;
                        choice.cond = expression(item.get(1), file, line, true);
                        convertList(RpycPickleReader.list(rawBlock), choice.body, false, 0);
                        menu.choices.add(choice);
                    }
                    if (menu.choices.isEmpty()) { script.nodes.remove(menu); ignore(type); return; }
                    // `menu: mc "Sayori..."` compiles to Say(interact=False) + Menu: the line is the menu's prompt.
                    if (!out.isEmpty() && out.get(out.size() - 1) instanceof Node.Say prompt && prompt.captionOnly) {
                        menu.captionVar = prompt.speakerVar;
                        menu.captionText = prompt.text;
                    }
                    out.add(menu); imported++;
                }
                case "renpy.ast.Scene" -> {
                    List<?> spec = RpycPickleReader.tuple(object.field("imspec"));
                    Node.Scene scene = add(new Node.Scene(), file, line);
                    scene.name = names(at(spec, 0));
                    if (scene.name.isEmpty()) { script.nodes.remove(scene); ignore(type); return; }
                    scene.at.addAll(imSpecSceneTransformNames(spec, file, line));
                    out.add(scene); imported++;
                }
                case "renpy.ast.Style" -> {
                    String styleName = RpycPickleReader.fieldText(object, "style_name");
                    Object font = object.field("properties") instanceof Map<?, ?> properties ? properties.get("font") : null;
                    if (styleName == null || font == null || pySource(font) == null) { ignore(type); return; }
                    Node.Define define = add(new Node.Define(), file, line);
                    define.target = "_stylefont_" + styleName;
                    define.value = PyParser.parseExprString(pySource(font), file, line);
                    script.init.add(new Script.InitEntry(999, define));
                    imported++;
                }
                case "renpy.ast.ShowLayer" -> {
                    Node.ShowLayer layer = add(new Node.ShowLayer(), file, line);
                    String layerName = noneText(object.field("layer"));
                    layer.layer = layerName == null ? "master" : layerName;
                    Object atList = object.field("at_list");
                    if (atList != null) layer.at.addAll(transformNames(atList, file, line));
                    if (object.field("atl") instanceof RpycPickleReader.PyObject atlObject
                            && atlObject.className().equals("renpy.atl.RawBlock")) {
                        List<AtlStmt> inline = atlBlock(atlObject, file, line);
                        if (!inline.isEmpty()) {
                            Node.Transform inlineTransform = add(new Node.Transform(), file, line);
                            inlineTransform.name = "__show_atl_" + (inlineShowAtlCounter++);
                            inlineTransform.lazy = true;
                            inlineTransform.atl.addAll(inline);
                            script.init.add(new Script.InitEntry(priority, inlineTransform));
                            layer.at.add(inlineTransform.name);
                        }
                    }
                    layer.at = new ArrayList<>(layer.at.stream().filter(v -> v != null && !v.isBlank()).distinct().toList());
                    out.add(layer); imported++;
                }
                case "renpy.ast.Show" -> {
                    Object rawImspec = object.field("imspec");
                    List<?> spec = RpycPickleReader.tuple(rawImspec);
                    Node.Show show = add(new Node.Show(), file, line);
                    // Ren'Py 6.99 serializes ImSpec as
                    // (name_or_expression, expression_flag, tag, at_list, layer, zorder, behind).
                    // Some synthetic/alternate RPC2 fixtures use the older index-4 layout;
                    // imSpecTransformNames accepts both without mistaking `master` for ATL.
                    // Preserve expression displayables such as Text(...) instead of flattening
                    // the PyExpr into a bogus image-name string.
                    // Real 6.99 bytecode puts the expression SOURCE in slot 1 (`show expression ("credits_cg1" + x)`),
                    // with that same text repeated as the "image name"; a boolean flag only occurs in fixtures.
                    Object expressionSlot = at(spec, 1);
                    if (Boolean.TRUE.equals(expressionSlot)) show.expression = expression(at(spec, 0), file, line, false);
                    else {
                        String source = expressionSlot == null || expressionSlot instanceof Boolean
                                ? null : pySource(expressionSlot);
                        if (source != null && !source.isBlank() && !source.equals("None"))
                            show.expression = PyParser.parseExprString(source, file, line);
                        else show.name = names(at(spec, 0));
                    }
                    show.asTag = noneText(at(spec, 2));
                    // Any named transform is legal here (`at credits_scroll_right`), not only the t11/f21 presets.
                    show.at.addAll(imSpecSceneTransformNames(spec, file, line));
                    // Ren'Py 6.99 has used several layouts for the at-transform list:
                    // ImSpec[3] (primary), ImSpec[4] (legacy fallback), the AST's at_list/at/transforms fields, or a call
                    // expression held by ATL/PyExpr wrappers. Merge all candidates and
                    // de-duplicate rather than trusting one version-specific offset.
                    for (String field : List.of("at_list", "at", "transforms")) {
                        Object fallbackAt = object.field(field);
                        if (fallbackAt != null) show.at.addAll(transformNames(fallbackAt, file, line));
                    }
                    Object rawAtl = object.field("atl");
                    if (rawAtl instanceof RpycPickleReader.PyObject atlObject
                            && atlObject.className().equals("renpy.atl.RawBlock")) {
                        // `show yuri stab_6:` + an indented ATL body (hold 2.55 s, then easeout_cubic 0.5 yoffset 300):
                        // the body becomes a synthetic transform that this show statement runs, instead of
                        // being flattened into bogus transform names.
                        List<AtlStmt> inline = atlBlock(atlObject, file, line);
                        if (!inline.isEmpty()) {
                            Node.Transform inlineTransform = add(new Node.Transform(), file, line);
                            inlineTransform.name = "__show_atl_" + (inlineShowAtlCounter++);
                            inlineTransform.lazy = true;
                            inlineTransform.atl.addAll(inline);
                            script.init.add(new Script.InitEntry(priority, inlineTransform));
                            show.at.add(inlineTransform.name);
                        }
                    } else if (rawAtl != null) show.at.addAll(transformNames(rawAtl, file, line));
                    show.at = show.at.stream().filter(value -> value != null && !value.isBlank()).distinct().toList();
                    if (isCharacterShow(show.name) && characterShowDiagnosticCount < 10) {
                        script.warnings.add(describeShowNode(object, rawImspec, spec, file, line,
                                show.name, show.at, ++characterShowDiagnosticCount));
                    }
                    show.zorder = integerExpression(at(spec, 5), file, line);
                    if (at(spec, 4) instanceof String || at(spec, 4) instanceof byte[]) {
                        String layer = noneText(at(spec, 4));
                        if (layer != null) show.layer = layer;
                    }
                    if (show.expression == null && (show.name == null || show.name.isEmpty())) { script.nodes.remove(show); ignore(type); return; }
                    out.add(show); imported++;
                }
                case "renpy.ast.WindowShow" -> {
                    Node.Window window = add(new Node.Window(), file, line);
                    window.show = true; out.add(window); imported++;
                }
                case "renpy.ast.WindowHide" -> {
                    Node.Window window = add(new Node.Window(), file, line);
                    window.show = false; out.add(window); imported++;
                }
                case "renpy.ast.Hide" -> {
                    List<?> spec = RpycPickleReader.tuple(object.field("imspec"));
                    List<String> imageName = names(at(spec, 0));
                    if (imageName.isEmpty()) { ignore(type); return; }
                    Node.Hide hide = add(new Node.Hide(), file, line);
                    hide.tag = imageName.get(0);
                    out.add(hide); imported++;
                }
                case "renpy.ast.With" -> {
                    Node.With with = add(new Node.With(), file, line);
                    Expr transition = expression(object.field("expr"), file, line, true);
                    with.trans = transition == null ? new Expr.Lit(null) : transition;
                    out.add(with); imported++;
                }
                case "renpy.ast.Define", "renpy.ast.Default" -> {
                    Expr value = codeExpression(object.field("code"), file, line);
                    String variable = RpycPickleReader.fieldText(object, "varname");
                    if (variable == null || value == null)
                        throw new UnsupportedOperationException("Define has no supported varname or PyCode expression source");
                    String store = RpycPickleReader.fieldText(object, "store");
                    if (store != null && !store.equals("store")) {
                        if (store.startsWith("store.")) store = store.substring("store.".length());
                        variable = store + "." + variable;
                    }
                    Node.Define define = add(new Node.Define(), file, line);
                    define.target = variable;
                    define.value = value;
                    define.isDefault = type.equals("renpy.ast.Default");
                    script.init.add(new Script.InitEntry(priority, define)); imported++;
                }
                case "renpy.ast.Image" -> {
                    Expr value = codeExpression(object.field("code"), file, line);
                    List<String> name = names(object.field("imgname"));
                    if (name.isEmpty()) { ignore(type); return; }
                    atlImagePriority = priority;
                    ImageValue.Cues timeline = object.field("atl") == null ? null : imageAtlTimeline(object.field("atl"), file, line);
                    if (timeline != null) {
                        // Executed Image.atl: frames, pauses and dissolves become a timeline.
                        value = new Expr.Lit(timeline);
                    } else if (object.field("atl") != null && isCgLayerName(name)) {
                        // DDLC's Image.atl contains the animation, but the canonical still
                        // image is stored in images.rpa. Always use that static frame (even
                        // when compiled PyCode contains a placeholder/None expression), so
                        // s_kill_early and the other END/CG layers remain visible without ATL.
                        String imageName = String.join("_", name).toLowerCase(Locale.ROOT);
                        // s_kill*_zoom are ATL views of s_kill*.png, not separate files.
                        if (imageName.startsWith("s_kill") && imageName.endsWith("_zoom"))
                            imageName = imageName.substring(0, imageName.length() - "_zoom".length());
                        value = new Expr.Lit("cg/" + imageName + ".png");
                        script.warnings.add(file + ":" + line + ": CG Image.atl imported as a static images/cg fallback; ATL animation deferred");
                    } else if (value == null) {
                        if (object.field("atl") != null)
                            script.warnings.add(file + ":" + line + ": animated image declaration deferred (Image.atl)");
                        ignore(type); return;
                    }
                    Node.Image image = add(new Node.Image(), file, line);
                    image.name = name; image.value = value;
                    script.init.add(new Script.InitEntry(priority, image)); imported++;
                }
                case "renpy.ast.Transform" -> {
                    String name = RpycPickleReader.fieldText(object, "varname");
                    if (name == null || name.isBlank()) { ignore(type); return; }
                    Node.Transform transform = add(new Node.Transform(), file, line);
                    transform.name = name;
                    Object rawParameterInfo = object.field("parameters");
                    String parameterInfoType = rawParameterInfo == null ? "null"
                            : rawParameterInfo instanceof RpycPickleReader.PyObject po
                                ? "PyObject(" + po.className() + ")"
                                : rawParameterInfo.getClass().getSimpleName();
                    String parameterFieldKeys = rawParameterInfo instanceof RpycPickleReader.PyObject po
                            ? po.fields().keySet().stream().map(RpycPickleReader::text).filter(java.util.Objects::nonNull).toList().toString()
                            : "[]";
                    Object rawPositional = rawParameterInfo instanceof RpycPickleReader.PyObject po
                            ? po.field("positional") : null;
                    int rawPositionalCount = RpycPickleReader.list(rawPositional).size();
                    readParameters(transform.params, transform.defaults, rawParameterInfo, file, line);
                    transform.atl.addAll(atlBlock(object.field("atl"), file, line));
                    String defaultKinds = transform.defaults.stream()
                            .map(value -> value == null ? "required" : value.getClass().getSimpleName())
                            .toList().toString();
                    script.warnings.add(file + ":" + line + ": [rpyc-transform-diagnostic] name=" + name
                            + ", parameterInfo=" + parameterInfoType + ", parameterFields=" + parameterFieldKeys
                            + ", positionalCount=" + rawPositionalCount + ", params=" + transform.params
                            + ", defaults=" + defaultKinds + ", atlStatements=" + transform.atl.size());
                    script.init.add(new Script.InitEntry(priority, transform)); imported++;
                }
                case "renpy.ast.Python", "renpy.ast.EarlyPython" -> {
                    List<PyStmt> body = pythonBody(object.field("code"), file, line);
                    if (body == null) { ignore(type); return; }
                    Node.Python python = add(new Node.Python(), file, line);
                    python.body = body;
                    if (initContext || type.equals("renpy.ast.EarlyPython"))
                        script.init.add(new Script.InitEntry(type.equals("renpy.ast.EarlyPython") ? -1000 : priority, python));
                    else out.add(python);
                    imported++;
                }
                case "renpy.ast.UserStatement" -> {
                    String rawLine = RpycPickleReader.fieldText(object, "line");
                    if (rawLine == null || rawLine.isBlank()) { ignore(type); return; }
                    // Compiled Ren'Py 6.99 UserStatement may serialize window commands
                    // as `window hide(None)` / `window show(None)`. Their optional
                    // argument is parser metadata, not part of the window action.
                    java.util.regex.Matcher window = java.util.regex.Pattern
                            .compile("^\\s*window\\s+(hide|show)\\s*(?:\\([^)]*\\))?\\s*;?\\s*$",
                                    java.util.regex.Pattern.CASE_INSENSITIVE)
                            .matcher(rawLine);
                    if (window.matches()) {
                        Node.Window action = add(new Node.Window(), file, line);
                        action.show = window.group(1).equalsIgnoreCase("show");
                        out.add(action); imported++;
                        return;
                    }
                    List<Node> parsed = new RenPyParser(script).parseStatement(file, rawLine, line);
                    if (parsed.isEmpty()) { ignore(type); return; }
                    out.addAll(parsed);
                    imported += parsed.size();
                }
                default -> ignore(type);
            }
        } catch (RuntimeException ex) {
            String detail = ex.getMessage();
            if (detail == null || detail.isBlank()) detail = "no diagnostic message";
            detail = detail.replace('\n', ' ').replace('\r', ' ').trim();
            if (detail.length() > 180) detail = detail.substring(0, 180) + "…";
            String subject = "";
            if (type.equals("renpy.ast.Define") || type.equals("renpy.ast.Default")) {
                String variable = RpycPickleReader.fieldText(object, "varname");
                if (variable != null) subject = " '" + variable + "'";
            }
            script.warnings.add(file + ":" + line + ": skipped compiled " + shortName(type) + subject
                    + " (" + ex.getClass().getSimpleName() + ": " + detail + ")");
            ignore(type);
        }
    }

    /**
     * A few RPC2 files place Label objects inside wrapper AST nodes that are not
     * part of the executable subset. Their labels still belong to Ren'Py's global
     * namespace. Walk the inert pickle graph and import any label the normal
     * structural conversion did not discover as a detached entry point.
     */
    private void importUnregisteredNestedLabels(List<?> roots) {
        Map<String, RpycPickleReader.PyObject> discovered = discoverLabels(roots);
        for (Map.Entry<String, RpycPickleReader.PyObject> entry : discovered.entrySet()) {
            if (importLabelCandidate(entry.getKey(), entry.getValue(), false)) {
                script.warnings.add(fallbackFile + ": recovered nested/complete compiled label '" + entry.getKey()
                        + "' as a detached entry point");
            }
        }
    }

    /** Converts a discovered label only when it is missing or richer than the current slot copy. */
    private boolean importLabelCandidate(String name, RpycPickleReader.PyObject raw, boolean alternateSlot) {
        Node.Label previous = script.labels.get(name);
        Integer previousScore = script.labelBodyScores.get(name);
        int candidateScore = labelBodyScore(raw);
        if (previous != null && (previousScore == null || candidateScore <= previousScore)) return false;

        List<Node> detached = new ArrayList<>();
        convert(raw, detached, false, 0);
        Node.Label selected = script.labels.get(name);
        if (selected == null || selected == previous || detached.isEmpty()) return false;
        script.addDetachedLabelBlock(detached);
        if (alternateSlot && previous != null)
            script.warnings.add(fallbackFile + ": replaced incomplete label '" + name + "' with richer body from RPC2 slot " + currentSlot);
        return true;
    }

    /** Counts executable AST nodes in a label body, ignoring nested labels and non-default translations. */
    private int labelBodyScore(RpycPickleReader.PyObject label) {
        return countExecutableAst(label.field("block"), new IdentityHashMap<>());
    }

    private int countExecutableAst(Object root, IdentityHashMap<Object, Boolean> visited) {
        if (root == null || visited.put(root, Boolean.TRUE) != null) return 0;
        int score = 0;
        if (root instanceof RpycPickleReader.PyObject object) {
            String type = object.className();
            if (type.equals("renpy.ast.Label")) return 0;
            if (type.equals("renpy.ast.Translate")) {
                if (object.field("language") != null) return 0;
            } else if (type.startsWith("renpy.ast.") && !type.equals("renpy.ast.EndTranslate")) {
                score++;
            }
            for (Object child : object.fields().values()) score += countExecutableAst(child, visited);
            for (Object child : object.constructorArgs()) score += countExecutableAst(child, visited);
            score += countExecutableAst(object.state(), visited);
        } else if (root instanceof List<?> list) {
            for (Object child : list) score += countExecutableAst(child, visited);
        } else if (root instanceof RpycPickleReader.Tuple tuple) {
            for (Object child : tuple.values()) score += countExecutableAst(child, visited);
        } else if (root instanceof Map<?, ?> map) {
            for (Object child : map.values()) score += countExecutableAst(child, visited);
        }
        return score;
    }

    private Map<String, RpycPickleReader.PyObject> discoverLabels(Object root) {
        Map<String, RpycPickleReader.PyObject> labels = new LinkedHashMap<>();
        Deque<Object> pending = new ArrayDeque<>();
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
        if (root != null) pending.push(root);
        while (!pending.isEmpty()) {
            Object value = pending.pop();
            if (value == null || visited.put(value, Boolean.TRUE) != null) continue;
            if (value instanceof RpycPickleReader.PyObject object) {
                if (object.className().equals("renpy.ast.Label")) {
                    String name = RpycPickleReader.fieldText(object, "name");
                    if (name != null && !name.isBlank()) {
                        RpycPickleReader.PyObject previous = labels.get(name);
                        if (previous == null || labelBodyScore(object) > labelBodyScore(previous)) labels.put(name, object);
                    }
                }
                for (Object child : object.fields().values()) if (child != null) pending.push(child);
                for (Object child : object.constructorArgs()) if (child != null) pending.push(child);
                if (object.state() != null) pending.push(object.state());
            } else if (value instanceof List<?> list) {
                for (int i = list.size() - 1; i >= 0; i--) if (list.get(i) != null) pending.push(list.get(i));
            } else if (value instanceof RpycPickleReader.Tuple tuple) {
                List<Object> list = tuple.values();
                for (int i = list.size() - 1; i >= 0; i--) if (list.get(i) != null) pending.push(list.get(i));
            } else if (value instanceof Map<?, ?> map) {
                for (Object child : map.values()) if (child != null) pending.push(child);
            }
        }
        return labels;
    }

    private static Object firstNonNull(Object... values) {
        for (Object value : values) if (value != null) return value;
        return null;
    }

    private void readParameters(List<String> names, List<Expr> defaults, Object value, String file, int line) {
        if (!(value instanceof RpycPickleReader.PyObject params)) return;
        for (Object item : RpycPickleReader.list(params.field("positional"))) {
            String name = RpycPickleReader.text(item);
            if (name != null && !names.contains(name)) { names.add(name); defaults.add(null); }
        }
        for (Object item : RpycPickleReader.list(params.field("parameters"))) {
            List<?> pair = RpycPickleReader.tuple(item);
            if (pair.size() < 2) continue;
            String name = RpycPickleReader.text(pair.get(0));
            if (name == null) continue;
            int index = names.indexOf(name);
            if (index < 0) { names.add(name); defaults.add(null); index = names.size() - 1; }
            if (pair.get(1) != null) defaults.set(index, expression(pair.get(1), file, line, false));
        }
    }

    private void readArguments(Node.Call call, Object value, String file, int line) {
        if (!(value instanceof RpycPickleReader.PyObject info)) return;
        for (Object item : RpycPickleReader.list(info.field("arguments"))) {
            List<?> pair = RpycPickleReader.tuple(item);
            if (pair.size() < 2) continue;
            Expr argument = expression(pair.get(1), file, line, false);
            String keyword = text(pair.get(0), null);
            if (keyword == null || keyword.isBlank()) call.args.add(argument);
            else call.kwargs.put(keyword, argument);
        }
    }

    private Expr codeExpression(Object codeValue, String file, int line) {
        Object payload = codePayload(codeValue);
        return expression(payload, file, line, false);
    }

    private Object codePayload(Object value) {
        if (!(value instanceof RpycPickleReader.PyObject code) || !code.className().equals("renpy.ast.PyCode")) return value;

        // In the DDLC RPC2 files PyCode.__getstate__ is a four-part tuple:
        // (version, PyExpr-or-source, compilation metadata, mode). The source is
        // state[1], not state[0]. Earlier code read the integer version (1), so
        // almost every Define/Default/Python/Image node silently failed to import.
        List<?> state = RpycPickleReader.tuple(code.state());
        if (state.size() > 1) {
            Object source = state.get(1);
            if (isCodeSource(source)) return source;
        }

        // Compatibility with older/synthetic two-part layouts and minor Ren'Py variants.
        if (!state.isEmpty() && isCodeSource(state.get(0))) return state.get(0);
        for (int i = 0; i < state.size(); i++) {
            Object candidate = state.get(i);
            if (isCodeSource(candidate)) return candidate;
        }

        // Some Ren'Py versions expose a named source field instead.
        Object field = code.field("code");
        if (isCodeSource(field)) return field;
        return null;
    }

    private boolean isCodeSource(Object value) {
        String source = pySource(value);
        if (source == null || source.isBlank()) return false;
        // The last PyCode state slot is the execution mode ("eval" / "exec"), not source.
        return !source.equals("eval") && !source.equals("exec");
    }

    private static boolean isCgLayerName(List<String> name) {
        if (name == null || name.isEmpty()) return false;
        String joined = String.join("_", name).toLowerCase(Locale.ROOT);
        return joined.startsWith("n_cg") || joined.startsWith("s_cg") || joined.startsWith("y_cg")
                || joined.startsWith("s_kill") || joined.startsWith("y_kill") || joined.startsWith("yuri_kill");
    }

    /**
     * Executes DDLC's CG Image.atl: a sequence of displayables with `pause N`, `with dissolve` and
     * `repeat`. Returns null when the block holds no displayable sequence (or something unsupported).
     */
    private int atlImagePriority;
    private int inlineShowAtlCounter;
    private int atlTextCounter;
    private final Map<String, Expr> atlPlacement = new LinkedHashMap<>();

    private ImageValue.Cues imageAtlTimeline(Object rawBlock, String file, int line) {
        atlPlacement.clear();
        List<ImageValue.Cue> cues = new ArrayList<>();
        boolean[] loop = {false};
        boolean[] unsupported = {false};
        collectImageAtl(rawBlock, cues, loop, unsupported, file, line, 0);
        boolean positioned = atlPlacement.containsKey("xalign");
        if (unsupported[0] || cues.size() < (positioned ? 1 : 2)) return null;
        return new ImageValue.Cues(cues, loop[0], new LinkedHashMap<>(atlPlacement));
    }

    private void collectImageAtl(Object rawBlock, List<ImageValue.Cue> cues, boolean[] loop, boolean[] unsupported,
                                 String file, int line, int depth) {
        if (depth > 6 || !(rawBlock instanceof RpycPickleReader.PyObject block)) return;
        for (Object raw : RpycPickleReader.list(block.field("statements"))) {
            if (!(raw instanceof RpycPickleReader.PyObject op)) continue;
            switch (op.className()) {
                case "renpy.atl.RawBlock" -> collectImageAtl(op, cues, loop, unsupported, file, line, depth + 1);
                case "renpy.atl.RawChild" -> {
                    for (Object child : RpycPickleReader.list(op.field("children")))
                        collectImageAtl(child, cues, loop, unsupported, file, line, depth + 1);
                }
                case "renpy.atl.RawRepeat" -> loop[0] = true;
                case "renpy.atl.RawTime" -> {
                    Expr time = expression(op.field("time"), file, line, false);
                    addHold(cues, numberOf(time, 0.0));
                }
                case "renpy.atl.RawMultipurpose" -> {
                    List<?> expressions = RpycPickleReader.list(op.field("expressions"));
                    if (!expressions.isEmpty()) {
                        for (Object entry : expressions) {
                            List<?> pair = RpycPickleReader.tuple(entry);
                            if (pair.isEmpty()) continue;
                            Expr shown = expression(pair.get(0), file, line, false);
                            if (shown instanceof Expr.Lit lit && lit.value() instanceof Number hold) {   // `10.33` == pause 10.33
                                addHold(cues, hold.doubleValue());
                                continue;
                            }
                            String image = imageNameOf(shown);
                            if (image == null && shown instanceof Expr.Call call && call.fn() instanceof Expr.Name fn
                                    && (fn.id().equals("Text") || fn.id().equals("ParameterizedText"))) {
                                // `Text("Every day,", style=...)`: defined as a synthetic image so the cue can show it.
                                image = "__atltext_" + (atlTextCounter++);
                                Node.Image synthetic = add(new Node.Image(), file, line);
                                synthetic.name = List.of(image); synthetic.value = shown;
                                script.init.add(new Script.InitEntry(atlImagePriority, synthetic));
                            }
                            // `yuripupils_move` is a transform (function-driven ATL), never an image to look up.
                            if (image != null && (AtlFunctions.isKnown(image) || image.endsWith("_move"))) continue;
                            double[] position = image == null ? null : AtlProgram.BUILTIN_POSITIONS.get(image);
                            if (position != null) {   // bare `truecenter` / `topleft`: placement, never a file
                                atlPlacement.put("xalign", new Expr.Lit(position[0]));
                                atlPlacement.put("yalign", new Expr.Lit(position[1]));
                                continue;
                            }
                            if (image == null) { unsupported[0] = true; continue; }
                            Expr with = pair.size() > 1 ? expression(pair.get(1), file, line, true) : null;
                            cues.add(new ImageValue.Cue(image, 0.0, with == null ? 0.0 : transitionSeconds(with)));
                        }
                    } else {
                        // `pause 2.0` is a duration-only interpolation with the "pause" warper.
                        for (Object pairValue : RpycPickleReader.list(op.field("properties"))) {
                            // `ypos credits_ypos`, `xoffset -205`: placement of the whole image (kept for show-time).
                            List<?> pair = RpycPickleReader.tuple(pairValue);
                            if (pair.size() < 2) continue;
                            String key = text(pair.get(0), null);
                            if (key != null) try { atlPlacement.put(key, expression(pair.get(1), file, line, false)); }
                            catch (RuntimeException ignoredPlacement) { }
                        }
                        Object rawDuration = op.field("duration");
                        String duration = rawDuration == null ? null : text(rawDuration, null);
                        if (rawDuration != null && duration != null && !"None".equals(duration)
                                && RpycPickleReader.list(op.field("properties")).isEmpty())
                            addHold(cues, numberOf(expression(rawDuration, file, line, false), 0.0));
                    }
                }
                default -> unsupported[0] = true;
            }
        }
    }

    private static void addHold(List<ImageValue.Cue> cues, double seconds) {
        if (cues.isEmpty() || seconds <= 0) return;
        ImageValue.Cue last = cues.remove(cues.size() - 1);
        cues.add(new ImageValue.Cue(last.image(), last.hold() + seconds, last.fade()));
    }

    private static double numberOf(Expr e, double fallback) {
        if (e instanceof Expr.Lit lit && lit.value() instanceof Number n) return n.doubleValue();
        if (e instanceof Expr.Unary u && u.op().equals("-") && u.e() instanceof Expr.Lit l && l.value() instanceof Number n)
            return -n.doubleValue();
        return fallback;
    }

    /** `dissolve` = 0.5 s, Dissolve(x) / Fade(x, ...) read their duration literal, anything else 0.5 s. */
    private static double transitionSeconds(Expr with) {
        if (with instanceof Expr.Lit lit && lit.value() == null) return 0.0;
        if (with instanceof Expr.Call call && call.fn() instanceof Expr.Name fn && fn.id().equals("ImageDissolve")
                && call.args().size() > 1) return Math.max(0.0, numberOf(call.args().get(1), 0.5));   // ImageDissolve(img, 13.0)
        if (with instanceof Expr.Call call && !call.args().isEmpty()) return Math.max(0.0, numberOf(call.args().get(0), 0.5));
        if (with instanceof Expr.Name name && name.id().equalsIgnoreCase("None")) return 0.0;
        return 0.5;
    }

    private static String imageNameOf(Expr e) {
        if (e instanceof Expr.Lit lit && lit.value() instanceof String s && !s.isBlank()) return s;
        if (e instanceof Expr.Name n) return n.id();
        return null;
    }

    /** Converts the inert RawBlock representation used by compiled ATL into DokiCraft's safe ATL subset. */
    private List<AtlStmt> atlBlock(Object rawBlock, String file, int line) {
        if (!(rawBlock instanceof RpycPickleReader.PyObject block)
                || !block.className().equals("renpy.atl.RawBlock")) return List.of();
        List<AtlStmt> result = new ArrayList<>();
        Object repeatCount = null;
        boolean repeat = false;
        for (Object raw : RpycPickleReader.list(block.field("statements"))) {
            if (!(raw instanceof RpycPickleReader.PyObject op)) continue;
            switch (op.className()) {
                case "renpy.atl.RawBlock" -> result.addAll(atlBlock(op, file, line));
                case "renpy.atl.RawMultipurpose" -> {
                    AtlStmt stmt = atlMultipurpose(op, file, line);
                    if (stmt != null) result.add(stmt);
                }
                case "renpy.atl.RawTime" -> {
                    Expr time = expression(op.field("time"), file, line, false);
                    if (time != null) result.add(new AtlStmt.Pause(time));
                }
                case "renpy.atl.RawParallel" -> {
                    List<List<AtlStmt>> branches = new ArrayList<>();
                    for (Object branch : RpycPickleReader.list(op.field("blocks")))
                        branches.add(atlBlock(branch, file, line));
                    if (!branches.isEmpty()) result.add(new AtlStmt.Parallel(branches));
                }
                case "renpy.atl.RawFunction" -> {
                    String fn = pySource(op.field("expr"));
                    if (fn != null && !fn.isBlank()) result.add(new AtlStmt.Call(fn.strip()));
                }
                case "renpy.atl.RawRepeat" -> {
                    repeat = true;
                    Object count = op.field("repeats");
                    repeatCount = count == null ? null : expression(count, file, line, false);
                }
                case "renpy.atl.RawChild" -> {
                    for (Object child : RpycPickleReader.list(op.field("children")))
                        result.addAll(atlBlock(child, file, line));
                }
                default -> script.warnings.add(file + ":" + line + ": compiled ATL operator "
                        + shortName(op.className()) + " deferred");
            }
        }
        if (repeat) return List.of(new AtlStmt.Loop(result, (Expr) repeatCount));
        return result;
    }

    private AtlStmt atlMultipurpose(RpycPickleReader.PyObject op, String file, int line) {
        Map<String, Expr> props = new LinkedHashMap<>();
        for (Object pairValue : RpycPickleReader.list(op.field("properties"))) {
            List<?> pair = RpycPickleReader.tuple(pairValue);
            if (pair.size() < 2) continue;
            String key = text(pair.get(0), null);
            if (key == null) continue;
            Expr value = expression(pair.get(1), file, line, false);
            List<String> pairKeys = ATL_PAIR_PROPERTIES.get(key);
            if (pairKeys != null) {
                if (!(value instanceof Expr.ListLit tuple) || tuple.items().size() != 2) {
                    script.warnings.add(file + ":" + line + ": compiled ATL pair property '" + key
                            + "' did not contain exactly two values; statement skipped");
                    return null;
                }
                props.put(pairKeys.get(0), tuple.items().get(0));
                props.put(pairKeys.get(1), tuple.items().get(1));
            } else {
                props.put(key, value);
            }
        }
        if (props.isEmpty()) {
            // Bare expressions of a compiled transform: `7.8` is a pause, `credits_scroll` another transform.
            List<?> exprs = RpycPickleReader.list(op.field("expressions"));
            if (!exprs.isEmpty()) {
                List<?> first = RpycPickleReader.tuple(exprs.get(0));
                String src = first.isEmpty() ? null : pySource(first.get(0));
                if (src != null) {
                    src = src.strip();
                    if (src.matches("[0-9]+(\\.[0-9]+)?")) return new AtlStmt.Pause(PyParser.parseExprString(src, file, line));
                    if (src.matches("[A-Za-z_][A-Za-z_0-9]*")) return new AtlStmt.Ref(src);
                    if (src.matches("dizzy\\(\\s*[0-9.]+\\s*,\\s*[0-9.]+\\s*\\)")) {
                        List<AtlStmt> dizzy = AtlParser.parse(LineReader.read(src + "\n", file), file, script.warnings);
                        if (!dizzy.isEmpty()) return dizzy.get(0);
                    }
                }
                return null;
            }
            // `pause 0.5` compiles to a duration-only interpolation: keep the wait.
            Object pauseDuration = op.field("duration");
            String pauseText = pauseDuration == null ? null : text(pauseDuration, null);
            if (pauseDuration != null && pauseText != null && !"None".equals(pauseText)
                    && RpycPickleReader.list(op.field("expressions")).isEmpty()) {
                Expr seconds = expression(pauseDuration, file, line, false);
                if (seconds != null) return new AtlStmt.Pause(seconds);
            }
            return null;
        }
        String warper = noneText(op.field("warper"));
        Object rawDuration = op.field("duration");
        if (warper == null || rawDuration == null || "None".equals(text(rawDuration, null)))
            return new AtlStmt.Set(props);
        Expr duration = expression(rawDuration, file, line, false);
        if (duration == null) return new AtlStmt.Set(props);
        if (!AtlProgram.supportsWarper(warper)) {
            script.warnings.add(file + ":" + line + ": ATL warper '" + warper + "' deferred; using linear");
            warper = "linear";
        }
        return new AtlStmt.Interp(warper, duration, props);
    }

    private List<PyStmt> pythonBody(Object codeValue, String file, int line) {
        Object payload = codePayload(codeValue);
        String source = pySource(payload);
        if (source == null) return null;
        return PyParser.parseBlock(LineReader.read(source, file), file);
    }

    private Expr expression(Object value, String file, int line, boolean allowNone) {
        if (value == null || (allowNone && "None".equals(text(value, null)))) return null;
        String source = pySource(value);
        if (source == null) throw new UnsupportedOperationException("expression source is not available");
        return PyParser.parseExprString(source, file, line);
    }

    private String pySource(Object value) {
        if (value instanceof RpycPickleReader.PyObject object) {
            if (object.className().equals("renpy.ast.PyExpr")) {
                List<Object> args = object.constructorArgs();
                if (!args.isEmpty()) return RpycPickleReader.text(args.get(0));
                Object source = object.field("source");
                if (source == null) source = object.field("code");
                return RpycPickleReader.text(source);
            }
            if (object.className().equals("renpy.ast.PyCode")) {
                Object payload = codePayload(value);
                return payload == value ? null : pySource(payload);
            }
        }
        return RpycPickleReader.text(value);
    }

    private List<String> names(Object value) {
        List<String> result = new ArrayList<>();
        List<?> parts = value instanceof RpycPickleReader.Tuple ? RpycPickleReader.tuple(value) : RpycPickleReader.list(value);
        for (Object part : parts) {
            String name = RpycPickleReader.text(part);
            if (name != null && !name.isBlank()) result.add(name);
        }
        return result;
    }

    /**
     * Extracts the transform tuple from the compiled ImSpec. Live DDLC Ren'Py 6.99
     * stores it in slot 3; old hand-built test fixtures and some RPC2 variants use
     * slot 4. Only known character transform identifiers are accepted here so the
     * display layer string "master" (slot 3 in older layouts) cannot become a transform.
     */
    /** Scene transforms may be arbitrary named ATL transforms; omit only the layer field. */
    private List<String> imSpecSceneTransformNames(List<?> spec, String file, int line) {
        List<String> result = new ArrayList<>();
        for (int index : new int[]{3, 4}) {
            Object candidate = at(spec, index);
            if (candidate == null) continue;
            String direct = RpycPickleReader.text(candidate);
            if (direct != null && (direct.equalsIgnoreCase("master")
                    || direct.equalsIgnoreCase("screens") || direct.equalsIgnoreCase("overlay"))) continue;
            for (String name : transformNames(candidate, file, line)) {
                if (!name.equalsIgnoreCase("master") && !name.equalsIgnoreCase("screens")
                        && !name.equalsIgnoreCase("overlay")) result.add(name);
            }
        }
        return result.stream().distinct().toList();
    }

    private List<String> imSpecTransformNames(List<?> spec, String file, int line) {
        List<String> result = new ArrayList<>();
        for (int index : new int[]{3, 4}) {
            Object candidate = at(spec, index);
            if (candidate == null) continue;
            List<String> extracted = transformNames(candidate, file, line);
            for (String name : extracted) {
                if (isKnownCharacterTransform(name) || name.matches("[a-z_][A-Za-z0-9_]*\\(.*\\)")) result.add(name);
            }
        }
        return result.stream().distinct().toList();
    }

    private static boolean isKnownCharacterTransform(String name) {
        return name != null && name.matches("(?i)(?:hf|t|i|f|s|h|d|l)[1-4][1-4]|face|front");
    }

    private List<String> transformNames(Object value, String file, int line) {
        List<String> result = new ArrayList<>();
        collectTransformNames(value, result, file, line, 0);
        return result.stream().distinct().toList();
    }

    private void collectTransformNames(Object value, List<String> result, String file, int line, int depth) {
        if (value == null || depth > 5) return;
        if (value instanceof RpycPickleReader.Tuple tuple) {
            for (Object item : tuple.values()) collectTransformNames(item, result, file, line, depth + 1);
            return;
        }
        if (value instanceof List<?> list) {
            for (Object item : list) collectTransformNames(item, result, file, line, depth + 1);
            return;
        }
        if (value instanceof RpycPickleReader.PyObject object) {
            if (object.className().equals("renpy.ast.PyCode")) {
                Object payload = codePayload(object);
                if (payload != null && payload != value) collectTransformNames(payload, result, file, line, depth + 1);
                return;
            }
            if (object.className().equals("renpy.ast.PyExpr")) {
                String source = pySource(value);
                collectTransformNames(source, result, file, line, depth + 1);
                return;
            }
            for (Object child : object.fields().values())
                collectTransformNames(child, result, file, line, depth + 1);
            for (Object child : object.constructorArgs())
                collectTransformNames(child, result, file, line, depth + 1);
            collectTransformNames(object.state(), result, file, line, depth + 1);
            return;
        }
        String name = RpycPickleReader.text(value);
        if (name == null || name.isBlank()) return;
        name = name.trim();
        if (name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            result.add(name);
            return;
        }
        // A PyExpr can encode a tuple/list expression such as `(t21,)` or
        // `([face],)` rather than preserving the inner strings as a pickle tuple.
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?<![A-Za-z0-9_])(?:hf[1-4][1-4]|(?:t|i|f|s|h|d|l)[1-4][1-4]|face|front)(?![A-Za-z0-9_])", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(name.replace(" ", ""));
        while (matcher.find()) result.add(matcher.group());
        // Parameterized transform calls such as dip(0.5, 2.0) / hop(x, z) keep their argument text so the
        // scene manager can instantiate the ATL with those values.
        java.util.regex.Matcher calls = java.util.regex.Pattern
                .compile("(?<![A-Za-z0-9_.])([a-z_][A-Za-z0-9_]*)\\s*\\(([^()]*)\\)").matcher(name);
        while (calls.find()) result.add(calls.group(1) + "(" + calls.group(2).trim() + ")");
        if (result.isEmpty()) script.warnings.add(file + ":" + line + ": dynamic transform expression deferred: " + name);
    }

    private static boolean isCharacterShow(List<String> name) {
        if (name == null || name.isEmpty()) return false;
        String first = name.get(0).toLowerCase(java.util.Locale.ROOT);
        return first.equals("sayori") || first.startsWith("sayori_")
                || first.equals("natsuki") || first.startsWith("natsuki_")
                || first.equals("yuri") || first.startsWith("yuri_")
                || first.equals("monika") || first.startsWith("monika_");
    }

    private String describeShowNode(RpycPickleReader.PyObject object, Object rawImspec,
                                    List<?> spec, String file, int line, List<String> name,
                                    List<String> extractedAt, int index) {
        StringBuilder out = new StringBuilder("[rpyc-show ").append(index).append("] ")
                .append(file).append(':').append(line).append(" class=").append(object.className())
                .append(" name=").append(name).append(" extractedAt=").append(extractedAt);
        List<String> keys = new ArrayList<>();
        for (Object key : object.fields().keySet()) {
            String text = RpycPickleReader.text(key);
            if (text != null) keys.add(text);
        }
        out.append(" fields=").append(keys);
        out.append(" imspec=").append(describeRpycValue(rawImspec));
        out.append(" at[3]=").append(describeRpycValue(at(spec, 3)));
        out.append(" at[4]=").append(describeRpycValue(at(spec, 4)));
        out.append(" atl=").append(describeRpycValue(object.field("atl")));
        out.append(" node.at_list=").append(describeRpycValue(object.field("at_list")));
        return out.toString();
    }

    private String describeRpycValue(Object value) {
        if (value == null) return "null";
        if (value instanceof RpycPickleReader.PyObject object) {
            StringBuilder desc = new StringBuilder("PyObject(").append(object.className()).append(')');
            List<Object> args = object.constructorArgs();
            if (!args.isEmpty()) desc.append(" args=").append(args.stream().limit(3).map(this::describeRpycValue).toList());
            Object state = object.state();
            if (state instanceof RpycPickleReader.Tuple tuple)
                desc.append(" stateTuple[").append(tuple.values().size()).append(']');
            if (!object.fields().isEmpty()) desc.append(" keys=").append(object.fields().keySet().stream()
                    .map(RpycPickleReader::text).filter(java.util.Objects::nonNull).limit(8).toList());
            return desc.toString();
        }
        if (value instanceof RpycPickleReader.Tuple tuple)
            return "Tuple[" + tuple.values().size() + "]" + tuple.values().stream().limit(8)
                    .map(this::describeRpycValue).toList();
        if (value instanceof List<?> list)
            return "List[" + list.size() + "]" + list.stream().limit(8).map(this::describeRpycValue).toList();
        String text = RpycPickleReader.text(value);
        return text != null ? '"' + text.replace("\n", " ") + '"' : value.getClass().getSimpleName();
    }

    private Integer integerExpression(Object value, String file, int line) {
        if (value == null) return null;
        Expr expression = expression(value, file, line, true);
        if (expression instanceof Expr.Lit literal && literal.value() instanceof Number number) return number.intValue();
        return null;
    }

    private static Object at(List<?> list, int index) { return index >= 0 && index < list.size() ? list.get(index) : null; }
    private static String text(Object value, String fallback) { String result = RpycPickleReader.text(value); return result == null ? fallback : result; }
    private static String noneText(Object value) { String s = RpycPickleReader.text(value); return s == null || s.equals("None") ? null : s; }
    private static String shortName(String type) { int dot = type.lastIndexOf('.'); return dot < 0 ? type : type.substring(dot + 1); }

    private <N extends Node> N add(N node, String file, int line) {
        node.id = script.nodes.size();
        node.file = file == null ? fallbackFile : file;
        node.line = Math.max(0, line);
        script.nodes.add(node);
        return node;
    }

    private void ignore(String className) {
        ignored++;
        ignoredClasses.merge(className, 1, Integer::sum);
    }
}
