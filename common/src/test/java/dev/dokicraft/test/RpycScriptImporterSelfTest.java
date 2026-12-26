package dev.dokicraft.test;

import dev.dokicraft.engine.DokiConfig;
import dev.dokicraft.engine.RpycScriptImporter;
import dev.dokicraft.engine.VnSession;
import dev.dokicraft.engine.audio.NullAudioBackend;
import dev.dokicraft.renpy.*;
import dev.dokicraft.resources.RpycCompiledScriptReader;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;

/** Synthetic-only import-to-interpreter test; no original DDLC content is used. */
public final class RpycScriptImporterSelfTest {
    public static void main(String[] args) throws Exception {
        byte[] file = rpc2WithStartLabel();
        testCompiledMenuHeaderIsNotSelectable();
        testNestedCompiledLabelsAreRegisteredRecursively();
        testAlternateRpycSlotsSupplementGlobalLabels();
        testAlternateSlotReplacesTranslationOnlyLabelStub();
        testConfigSlotSetting();
        testInitAuditCollectsAllMissingReferences();
        testVnSessionLoadsLocalCompiledFile(file);
        testVnSessionImportsAlternateSlotAndRunsActOne();
        Script script = new Script();
        RpycScriptImporter.ImportResult result = new RpycScriptImporter().importContainer(script, "fixture.rpyc", file, 1);
        script.finish();
        if (result.importedNodes() != 19) throw new AssertionError("expected 19 imported nodes including compiled Show and window UserStatements, got " + result.importedNodes());
        if (result.ignoredNodes() != 1) throw new AssertionError("expected only the language-specific translation alternative to be ignored, got " + result.ignoredNodes());
        if (script.top.stream().noneMatch(n -> n instanceof Node.Pass)) throw new AssertionError("compiled UserStatement was not parsed");
        if (script.top.stream().anyMatch(n -> n instanceof Node.Say say && say.text.equals("translation must not run")))
            throw new AssertionError("language-specific translation alternative was incorrectly flattened into the main script flow");
        if (script.top.stream().noneMatch(n -> n instanceof Node.Say say && say.text.equals("default source dialogue must run")))
            throw new AssertionError("default-language Translate block was discarded instead of becoming source dialogue");
        if (!script.labels.containsKey("start")) throw new AssertionError("start label missing");
        if (!(script.top.get(1) instanceof Node.Say say) || !"Hello from compiled AST".equals(say.text))
            throw new AssertionError("compiled Say not imported correctly");

        Capture host = new Capture();
        RenPyInterpreter interpreter = new RenPyInterpreter(script, new RenPyVariables(), host);
        interpreter.runInit();
        Object transition = interpreter.variables().defined.get("dissolve_scene_full");
        if (!(transition instanceof TransitionSpec spec) || Math.abs(spec.time() - 0.75) > 0.0001)
            throw new AssertionError("compiled PyCode state[1] was not imported/evaluated as the transition expression");
        if (!host.images.containsKey("test image"))
            throw new AssertionError("compiled Image node was not imported from the Init block");
        if (!"cg/n_cg1_base.png".equals(host.images.get("n_cg1_base")))
            throw new AssertionError("compiled CG Image.atl was not imported as a static local-file fallback: " + host.images);
        if (!"cg/s_kill_early.png".equals(host.images.get("s_kill_early")))
            throw new AssertionError("s_kill_early Image.atl with an empty compiled code state was not imported as a static CG fallback: " + host.images);
        Node.Show textShow = script.nodes.stream().filter(Node.Show.class::isInstance).map(Node.Show.class::cast)
                .filter(n -> n.expression != null).findFirst().orElseThrow(() -> new AssertionError("compiled Show expression Text(...) was discarded"));
        if (!(textShow.expression instanceof Expr.Call call) || !(call.fn() instanceof Expr.Name fn) || !fn.id().equals("Text"))
            throw new AssertionError("compiled Show expression did not preserve the Text() expression: " + textShow.expression);
        if (script.nodes.stream().noneMatch(n -> n instanceof Node.Show sh && sh.expression != null
                && "credits_image_1".equals(sh.asTag) && sh.at.contains("credits_scroll_right")))
            throw new AssertionError("live-layout `show expression` was imported as an image name");
        Node.Show positionedShow = script.nodes.stream().filter(Node.Show.class::isInstance).map(Node.Show.class::cast)
                .filter(n -> n.name != null && n.name.equals(List.of("natsuki", "1c"))).findFirst()
                .orElseThrow(() -> new AssertionError("compiled character Show with an at_list was discarded"));
        if (!positionedShow.at.equals(List.of("t22")))
            throw new AssertionError("compiled Show lost its ImSpec.at_list field (legacy field-4 fallback): " + positionedShow.at);
        Node.Show liveLayoutShow = script.nodes.stream().filter(Node.Show.class::isInstance).map(Node.Show.class::cast)
                .filter(n -> n.name != null && n.name.equals(List.of("yuri", "1l"))).findFirst()
                .orElseThrow(() -> new AssertionError("live Ren'Py 6.99 ImSpec Show was not imported"));
        if (!liveLayoutShow.at.equals(List.of("t21")))
            throw new AssertionError("live ImSpec field 3 at_list was not extracted: " + liveLayoutShow.at);
        if (script.warnings.stream().noneMatch(w -> w.contains("[rpyc-show 1]")
                && w.contains("name=[natsuki, 1c]") && w.contains("extractedAt=[t22]")))
            throw new AssertionError("character Show diagnostic should report the extracted t22 transform: " + script.warnings);
        if (script.nodes.stream().noneMatch(node -> node instanceof Node.Window window && !window.show)
                || script.nodes.stream().noneMatch(node -> node instanceof Node.Window window && window.show))
            throw new AssertionError("compiled UserStatement window hide/show with arguments was not imported");
        if (!host.transforms.containsKey("fixture_transform"))
            throw new AssertionError("compiled Transform node was not imported from the Init block");
        Map<String, Object> anchorTransform = host.transforms.get("anchor_transform");
        if (anchorTransform == null)
            throw new AssertionError("compiled ATL shorthand transform was not registered");
        if (!(anchorTransform.get("xanchor") instanceof Number ax) || Math.abs(ax.doubleValue() - 0.5) > 0.0001
                || !(anchorTransform.get("yanchor") instanceof Number ay) || Math.abs(ay.doubleValue() - 0.5) > 0.0001
                || anchorTransform.containsKey("anchor"))
            throw new AssertionError("compiled ATL anchor tuple was not expanded to numeric xanchor/yanchor: " + anchorTransform);
        if (!host.transforms.containsKey("parameterized_transform"))
            throw new AssertionError("parameterized compiled Transform was not registered for deferred use");
        if (!host.transforms.get("parameterized_transform").isEmpty())
            throw new AssertionError("parameterized ATL should be deferred, not evaluated with missing parameters");
        Node.Transform parameterized = script.nodes.stream().filter(Node.Transform.class::isInstance)
                .map(Node.Transform.class::cast).filter(t -> t.name.equals("parameterized_transform")).findFirst().orElseThrow();
        if (!parameterized.params.equals(List.of("m", "subpixel", "t")))
            throw new AssertionError("compiled Transform ParameterInfo names were not imported: " + parameterized.params);
        if (parameterized.defaults.size() != 3 || parameterized.defaults.get(0) != null
                || parameterized.defaults.get(1) == null || parameterized.defaults.get(2) != null)
            throw new AssertionError("compiled Transform ParameterInfo default mapping was not retained");
        if (!Long.valueOf(7L).equals(interpreter.variables().vars.get("pycode_probe")))
            throw new AssertionError("compiled PyCode exec source string was not imported/executed");
        Object xalign = host.transforms.get("fixture_transform").get("xalign");
        if (!(xalign instanceof Number n) || Math.abs(n.doubleValue() - 0.5) > 0.0001)
            throw new AssertionError("compiled RawMultipurpose ATL property was not imported/evaluated");
        interpreter.start("start");
        Interaction interaction = interpreter.step();
        if (!(interaction instanceof Interaction.Say actual) || !"Hello from compiled AST".equals(actual.text()))
            throw new AssertionError("imported dialogue did not execute");
        Interaction defaultSource = interpreter.step();
        if (host.displayables.stream().noneMatch(value -> value instanceof ImageValue.Text text
                && text.text().equals("Now everyone can be happy.") && text.style().equals("sayori_text")))
            throw new AssertionError("compiled Show expression did not evaluate and hand the Text displayable to the host: " + host.displayables);
        if (!(defaultSource instanceof Interaction.Say defaultSay) || !"default source dialogue must run".equals(defaultSay.text()))
            throw new AssertionError("default-language Translate dialogue did not execute after the original Say");
        if (!(interpreter.step() instanceof Interaction.End)) throw new AssertionError("expected end after imported default-language dialogue and with None");
        if (host.withCalls != 1) throw new AssertionError("compiled with None was not executed as a no-op transition");

        RenPyVariables gui = new RenPyVariables();
        if (gui.eval("renpy.unlink_persistent()") != null)
            throw new AssertionError("Ren'Py root module must expose unlink_persistent even outside VnSession");
        if (!Boolean.FALSE.equals(gui.eval("subpixel")))
            throw new AssertionError("Ren'Py subpixel default compatibility fallback is missing");
        gui.define("subpixel", Boolean.TRUE);
        if (!Boolean.TRUE.equals(gui.eval("subpixel")))
            throw new AssertionError("a script-defined subpixel value must override the fallback");
        gui.eval("gui.init(1280, 720)");
        gui.define("gui", "shadowed-module-name");
        if (!Boolean.FALSE.equals(gui.eval("gui.variant('small')")))
            throw new AssertionError("a script variable shadowed the built-in gui module namespace");
        gui.vars.put("gui", "runtime-local-shadow");
        if (!Boolean.FALSE.equals(gui.eval("gui.variant('touch')")))
            throw new AssertionError("a Python local/global gui assignment shadowed the stable GUI module");
        NamespaceObj guiAlias = new NamespaceObj(false);
        gui.define("gui_alias", guiAlias);
        if (!Boolean.FALSE.equals(gui.eval("gui_alias.variant('touch')")))
            throw new AssertionError("gui.variant fallback failed through an aliased generic namespace");
        gui.define("gui.text_size", 30L);
        if (!Long.valueOf(30L).equals(gui.eval("gui.text_size")))
            throw new AssertionError("gui namespace does not retain compiled gui.* assignments");
        if (!(gui.eval("ImageDissolve('mask.png', 0.5)") instanceof TransitionSpec))
            throw new AssertionError("ImageDissolve compatibility builtin is missing");
        if (!(gui.eval("dissolve_scene_full") instanceof TransitionSpec))
            throw new AssertionError("dissolve_scene_full fallback is missing");
        if (!(gui.eval("Borders(1, 2, 3, 4)") instanceof Map<?, ?>))
            throw new AssertionError("Borders GUI compatibility value is missing");
        String nbspExpression = "1\u00A0+\u20092";
        if (!Long.valueOf(3L).equals(gui.eval(nbspExpression)))
            throw new AssertionError("Unicode whitespace in compiled expressions was not ignored");
        System.out.println("RpycScriptImporterSelfTest: compiled PyCode/Define + stable Ren'Py/GUI namespaces + Unicode whitespace + transition checks passed; nested/alternate RPC2 labels passed; synthetic Act I route to script-ch5 passed; core import/interpreter checks passed; config 2/2; VnSession integration passed");
    }


    private static void testInitAuditCollectsAllMissingReferences() {
        Script script = new Script();

        Node.Define animatedMask = new Node.Define();
        animatedMask.file = "game/definitions.rpy";
        animatedMask.line = 140;
        animatedMask.target = "audit_mask";
        animatedMask.value = PyParser.parseExprString(
                "AnimatedMask('mask.png', 'start.png', 'end.png', delay=0.5)", animatedMask.file, animatedMask.line);
        script.init.add(new Script.InitEntry(0, animatedMask));

        Node.Define musicApi = new Node.Define();
        musicApi.file = "game/definitions.rpy";
        musicApi.line = 151;
        musicApi.target = "audit_music";
        musicApi.value = PyParser.parseExprString(
                "renpy.music.register_channel('music', mixer='music')", musicApi.file, musicApi.line);
        script.init.add(new Script.InitEntry(0, musicApi));

        Node.Python python = new Node.Python();
        python.file = "game/definitions.rpy";
        python.line = 160;
        python.body = List.of(
                new PyStmt.Assign(new Expr.Name("audit_one"), PyParser.parseExprString("MissingFactoryA(1)", python.file, 160)),
                new PyStmt.Assign(new Expr.Name("audit_two"), PyParser.parseExprString("MissingFactoryB(name='two')", python.file, 161)));
        script.init.add(new Script.InitEntry(0, python));
        script.finish();

        RenPyVariables variables = new RenPyVariables();
        Map<String, Object> initialStore = new LinkedHashMap<>(variables.vars);
        RenPyInterpreter interpreter = new RenPyInterpreter(script, variables, new Capture());
        List<RenPyVariables.UnresolvedReference> found = interpreter.diagnoseInit();
        check(found.stream().anyMatch(x -> x.symbol().equals("AnimatedMask") && x.arguments().contains("mask.png")),
                "init audit captures an unresolved displayable and its call arguments");
        check(found.stream().anyMatch(x -> x.symbol().equals("MissingFactoryA")),
                "init audit continues to the next Python statement after a NameError");
        check(found.stream().anyMatch(x -> x.symbol().equals("MissingFactoryB") && x.arguments().contains("name='two'")),
                "init audit captures keyword arguments from a later Python statement");
        check(found.stream().noneMatch(x -> x.symbol().equals("renpy.music.register_channel")
                        || x.symbol().equals("renpy.music")),
                "init audit recognizes the built-in Ren'Py music channel registration API");
        check(variables.defined.isEmpty() && variables.vars.equals(initialStore)
                        && !variables.vars.containsKey("audit_one") && !variables.vars.containsKey("audit_two"),
                "init audit uses an isolated environment and does not modify live variables or standard-module globals");

        boolean strict = false;
        try { interpreter.runInit(); }
        catch (RenPyException e) { strict = e.getMessage().contains("NameError"); }
        check(strict, "normal init remains strict after the diagnostic dry-run");
    }

    private static void testNestedCompiledLabelsAreRegisteredRecursively() throws Exception {
        Script script = new Script();
        RpycScriptImporter.ImportResult result = new RpycScriptImporter().importContainer(
                script, "nested-labels.rpyc", rpc2WithNestedLabels(), 1);
        script.finish();
        for (String name : List.of("start", "m_sayori_0", "m_yuri_0", "m_natsuki_0")) {
            if (!script.labels.containsKey(name))
                throw new AssertionError("nested compiled label missing from global label table: " + name
                        + "; labels=" + script.labels.keySet());
        }
        if (script.nodes.stream().noneMatch(Node.While.class::isInstance))
            throw new AssertionError("compiled While wrapper was not imported");
        RenPyInterpreter interpreter = new RenPyInterpreter(script, new RenPyVariables(), new Capture());
        interpreter.start("m_sayori_0");
        Interaction sayori = interpreter.step();
        if (!(sayori instanceof Interaction.Say sayoriLine) || !"Sayori response label".equals(sayoriLine.text()))
            throw new AssertionError("direct jump entry into nested m_sayori_0 did not execute its body: " + sayori);
        interpreter.start("m_yuri_0");
        Interaction yuri = interpreter.step();
        if (!(yuri instanceof Interaction.Say yuriLine) || !"Yuri response label".equals(yuriLine.text()))
            throw new AssertionError("label nested inside a compiled Block did not execute: " + yuri);
        interpreter.start("m_natsuki_0");
        Interaction natsuki = interpreter.step();
        if (!(natsuki instanceof Interaction.Say natsukiLine) || !"Natsuki response label".equals(natsukiLine.text()))
            throw new AssertionError("label nested inside an unsupported wrapper was not recovered: " + natsuki);
        System.out.println("RpycScriptImporterSelfTest: nested labels from While/Block/unknown wrappers are globally addressable");
    }

    private static void testAlternateRpycSlotsSupplementGlobalLabels() throws Exception {
        byte[] container = rpc2WithAlternateLabelSlots();
        var selected = dev.dokicraft.resources.RpycCompiledScriptReader.readSlot(container, 2);
        var alternate = dev.dokicraft.resources.RpycCompiledScriptReader.readSlot(container, 1);
        Script script = new Script();
        RpycScriptImporter importer = new RpycScriptImporter();
        importer.importSlot(script, "script-poemresponses.rpyc", selected);
        if (script.labels.containsKey("m_sayori_0"))
            throw new AssertionError("selected slot fixture unexpectedly contains m_sayori_0");
        List<String> recovered = importer.importSupplementalLabels(script, "script-poemresponses.rpyc", alternate);
        script.finish();
        for (String label : List.of("m_sayori_0", "m_natsuki_0", "m_yuri_0", "m_sayori_1",
                "m_natsuki_1", "m_yuri_1", "m_sayori_2", "m_natsuki_2", "m_yuri_2",
                "s_natsuki_1", "s_yuri_1", "n_sayori_1", "n_yuri_1", "y_sayori_1", "y_natsuki_1")) {
            if (!script.labels.containsKey(label))
                throw new AssertionError("global label from alternate RPC2 slot is missing: " + label
                        + "; labels=" + script.labels.keySet());
            Script.LabelOrigin origin = script.labelOrigins.get(label);
            if (origin == null || origin.slot() != 1)
                throw new AssertionError("alternate label origin was not retained for " + label + ": " + origin);
        }
        if (!recovered.contains("m_sayori_0") || recovered.size() != 15)
            throw new AssertionError("expected 15 supplemental labels from slot 1, recovered=" + recovered);
        if (script.labels.get("m_sayori_0").next == null)
            throw new AssertionError("supplemental m_sayori_0 label has no executable body/next node");
    }

    private static void testAlternateSlotReplacesTranslationOnlyLabelStub() throws Exception {
        Pickle slot1 = new Pickle();
        beginPickleScript(slot1);
        appendSayLabel(slot1, "m_sayori_0", "complete Sayori response from other slot", 10);
        endPickleScript(slot1);

        Pickle slot2 = new Pickle();
        beginPickleScript(slot2);
        appendEmptyLabel(slot2, "m_sayori_0", 1);
        appendReturnLabel(slot2, "slot2_marker", 2);
        endPickleScript(slot2);

        byte[] rpc2 = rpc2WithSlots(Map.of(1, slot1.bytes(), 2, slot2.bytes()));
        RpycScriptImporter importer = new RpycScriptImporter();
        Script script = new Script();
        importer.importSlot(script, "duplicate-poemresponses.rpyc", RpycCompiledScriptReader.readSlot(rpc2, 2));
        Node.Label incomplete = script.labels.get("m_sayori_0");
        if (incomplete == null || !Integer.valueOf(0).equals(script.labelBodyScores.get("m_sayori_0")))
            throw new AssertionError("selected slot fixture should contain an empty label stub");
        List<String> replaced = importer.importSupplementalLabels(script, "duplicate-poemresponses.rpyc",
                RpycCompiledScriptReader.readSlot(rpc2, 1));
        script.finish();
        Node.Label selected = script.labels.get("m_sayori_0");
        if (selected == null || selected == incomplete || selected.next == null)
            throw new AssertionError("richer alternate-slot label body did not replace the empty selected-slot stub");
        if (!replaced.contains("m_sayori_0") || script.labelOrigins.get("m_sayori_0").slot() != 1)
            throw new AssertionError("replacement label origin was not updated to alternate RPC2 slot");
    }

    /** Configured slot 2 intentionally omits the poem-response labels; slot 1 carries them. */
    private static byte[] rpc2WithAlternateLabelSlots() throws Exception {
        Pickle slot1 = new Pickle();
        beginPickleScript(slot1);
        appendJumpLabel(slot1, "m_sayori_0", "day2", 10);
        for (String name : List.of("m_natsuki_0", "m_yuri_0", "m_sayori_1", "m_natsuki_1", "m_yuri_1",
                "m_sayori_2", "m_natsuki_2", "m_yuri_2", "s_natsuki_1", "s_yuri_1",
                "n_sayori_1", "n_yuri_1", "y_sayori_1", "y_natsuki_1"))
            appendReturnLabel(slot1, name, 30 + slot1.bytes().length % 1000);
        endPickleScript(slot1);

        Pickle slot2 = new Pickle();
        beginPickleScript(slot2);
        appendReturnLabel(slot2, "slot2_marker", 1);
        endPickleScript(slot2);
        return rpc2WithSlots(Map.of(1, slot1.bytes(), 2, slot2.bytes()));
    }

    private static void testVnSessionImportsAlternateSlotAndRunsActOne() throws Exception {
        Path install = Files.createTempDirectory("dokicraft-act1-install-");
        Path game = install.resolve("game");
        Files.createDirectories(game.resolve("images"));
        Path originalCharacters = install.resolve("characters");
        Files.createDirectories(originalCharacters);
        Files.writeString(originalCharacters.resolve("sayori.chr"), "original-sayori", StandardCharsets.UTF_8);
        Files.write(game.resolve("script-poemresponses.rpyc"), rpc2WithAlternateLabelSlots());
        Files.writeString(game.resolve("act1-route.rpy"), """
label start:
    jump m_sayori_0
label day2:
    jump day3
label day3:
    jump day4
label day4:
    jump day5
label day5:
    jump script-ch5
label script-ch5:
    $ delete_character("sayori")
    $ trace = open(config.basedir + "/traceback.txt", "w")
    $ trace.write("Reached script-ch5")
    $ trace.close()
    $ persistent.playthrough = 1
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("dokicraft-act1-data-");
        List<String> logs = new ArrayList<>();
        DokiConfig cfg = new DokiConfig(install.toString(), "", "start", 1280, 720, 2);
        VnSession session = new VnSession(cfg, data, null, new NullAudioBackend(), () -> {}, logs::add);
        boolean[] deleted = {false};
        session.variables().registerFunction("delete_character", (args, kwargs) -> {
            if (args.size() != 1 || !kwargs.isEmpty()) throw new RenPyException("delete_character expects one argument");
            String character = Py.str(args.get(0));
            try { deleted[0] = Files.deleteIfExists(data.resolve("characters").resolve(character + ".chr")); }
            catch (java.io.IOException e) { throw new RenPyException("test delete failed: " + e.getMessage()); }
            return null;
        });
        try {
            session.newGame();
            if (!deleted[0] || Files.exists(data.resolve("characters/sayori.chr")))
                throw new AssertionError("synthetic script-ch5 delete_character('sayori') did not delete the sandbox copy");
            if (!Files.isRegularFile(originalCharacters.resolve("sayori.chr")))
                throw new AssertionError("Act I route modified the original DDLC character file");
            Path traceback = data.resolve("traceback.txt");
            if (!Files.isRegularFile(traceback)
                    || !Files.readString(traceback, StandardCharsets.UTF_8).equals("Reached script-ch5"))
                throw new AssertionError("script-ch5 did not create traceback.txt through the sandboxed open()");
            if (!Long.valueOf(1L).equals(session.variables().persistent.map.get("playthrough")))
                throw new AssertionError("script-ch5 did not set persistent.playthrough = 1");
            if (logs.stream().noneMatch(line -> line.contains("alternate slot 1") && line.contains("global labels")))
                throw new AssertionError("VnSession did not log alternate-slot global label recovery: " + logs);
            String audit = Files.readString(data.resolve("dokicraft-init-audit.txt"), StandardCharsets.UTF_8);
            if (!audit.contains("Global labels:") || !audit.contains("m_sayori_0") || !audit.contains("slot 1"))
                throw new AssertionError("init audit does not list supplemental label names and their RPC2 slot");
        } finally {
            session.close();
            deleteTree(install);
            deleteTree(data);
        }
    }

    private static void beginPickleScript(Pickle p) {
        p.op(0x80); p.op(2);
        p.op('}'); p.op('('); p.shortText("version"); p.op('K'); p.op(1); p.op('u');
        p.op(']');
    }

    private static void endPickleScript(Pickle p) { p.op(0x86); p.op('.'); }

    private static void appendEmptyLabel(Pickle p, String name, int line) {
        p.objectStart("renpy.ast.Label");
        p.fieldText("name", name); p.fieldText("filename", "script-poemresponses.rpy"); p.fieldInt("linenumber", line);
        p.shortText("block"); p.op(']');
        p.objectEnd(); p.op('a');
    }

    private static void appendReturnLabel(Pickle p, String name, int line) {
        p.objectStart("renpy.ast.Label");
        p.fieldText("name", name); p.fieldText("filename", "script-poemresponses.rpy"); p.fieldInt("linenumber", line);
        p.shortText("block"); p.op(']');
        p.objectStart("renpy.ast.Return");
        p.fieldText("filename", "script-poemresponses.rpy"); p.fieldInt("linenumber", line + 1);
        p.objectEnd(); p.op('a');
        p.objectEnd(); p.op('a');
    }

    private static byte[] rpc2WithSlots(Map<Integer, byte[]> pickleSlots) throws Exception {
        List<Map.Entry<Integer, byte[]>> sorted = pickleSlots.entrySet().stream()
                .sorted(Map.Entry.comparingByKey()).toList();
        List<byte[]> compressed = new ArrayList<>();
        for (Map.Entry<Integer, byte[]> entry : sorted) compressed.add(deflate(entry.getValue()));
        int offset = 10 + (sorted.size() + 1) * 12;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("RENPY RPC2".getBytes(StandardCharsets.US_ASCII));
        for (int i = 0; i < sorted.size(); i++) {
            le32(out, sorted.get(i).getKey()); le32(out, offset); le32(out, compressed.get(i).length);
            offset += compressed.get(i).length;
        }
        le32(out, 0); le32(out, 0); le32(out, 0);
        for (byte[] bytes : compressed) out.write(bytes);
        out.write(new byte[16]);
        return out.toByteArray();
    }

    private static byte[] rpc2WithNestedLabels() throws Exception {
        Pickle p = new Pickle();
        p.op(0x80); p.op(2);
        p.op('}'); p.op('('); p.shortText("version"); p.op('K'); p.op(1); p.op('u');
        p.op(']');
        p.objectStart("renpy.ast.Label");
        p.fieldText("name", "start"); p.fieldText("filename", "nested-labels.rpy"); p.fieldInt("linenumber", 1);
        p.shortText("block"); p.op(']');

        p.objectStart("renpy.ast.While");
        p.fieldText("condition", "False");
        p.fieldText("filename", "nested-labels.rpy"); p.fieldInt("linenumber", 2);
        p.shortText("block"); p.op(']');
        appendSayLabel(p, "m_sayori_0", "Sayori response label", 3);
        p.objectEnd(); p.op('a');

        p.objectStart("renpy.ast.Block");
        p.fieldText("filename", "nested-labels.rpy"); p.fieldInt("linenumber", 4);
        p.shortText("block"); p.op(']');
        appendSayLabel(p, "m_yuri_0", "Yuri response label", 5);
        p.objectEnd(); p.op('a');

        p.objectStart("renpy.ast.UnknownWrapper");
        p.fieldText("filename", "nested-labels.rpy"); p.fieldInt("linenumber", 6);
        p.shortText("block"); p.op(']');
        appendSayLabel(p, "m_natsuki_0", "Natsuki response label", 7);
        p.objectEnd(); p.op('a');

        p.objectEnd(); p.op('a'); // start label, then top-level list
        p.op(0x86); p.op('.');
        byte[] compressed = deflate(p.bytes());
        int offset = 34;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("RENPY RPC2".getBytes(StandardCharsets.US_ASCII));
        le32(out, 1); le32(out, offset); le32(out, compressed.length);
        le32(out, 0); le32(out, 0); le32(out, 0);
        out.write(compressed); out.write(new byte[16]);
        return out.toByteArray();
    }

    private static void appendSayLabel(Pickle p, String name, String text, int line) {
        p.objectStart("renpy.ast.Label");
        p.fieldText("name", name); p.fieldText("filename", "nested-labels.rpy"); p.fieldInt("linenumber", line);
        p.shortText("block"); p.op(']');
        p.objectStart("renpy.ast.Say");
        p.fieldNull("who"); p.fieldText("what", text);
        p.fieldText("filename", "nested-labels.rpy"); p.fieldInt("linenumber", line + 1);
        p.fieldBool("interact", true); p.fieldNull("attributes");
        p.objectEnd(); p.op('a');
        p.objectEnd(); p.op('a');
    }

    private static void appendJumpLabel(Pickle p, String name, String target, int line) {
        p.objectStart("renpy.ast.Label");
        p.fieldText("name", name); p.fieldText("filename", "script-poemresponses.rpy"); p.fieldInt("linenumber", line);
        p.shortText("block"); p.op(']');
        p.objectStart("renpy.ast.Jump");
        p.fieldText("target", target); p.fieldText("filename", "script-poemresponses.rpy"); p.fieldInt("linenumber", line + 1);
        p.objectEnd(); p.op('a');
        p.objectEnd(); p.op('a');
    }

    private static void testConfigSlotSetting() throws Exception {
        Path config = Files.createTempFile("dokicraft-config-", ".json");
        try {
            Files.writeString(config, "{\"rpycSlot\": 1}", StandardCharsets.UTF_8);
            check(DokiConfig.load(config).rpycSlot() == 1, "config reads explicit RPC2 slot 1");
            Files.writeString(config, "{\"rpycSlot\": 7}", StandardCharsets.UTF_8);
            check(DokiConfig.load(config).rpycSlot() == 2, "config clamps invalid RPC2 slot to default 2");
        } finally { Files.deleteIfExists(config); }
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    private static void testCompiledMenuHeaderIsNotSelectable() throws Exception {
        Script script = new Script();
        RpycScriptImporter.ImportResult result = new RpycScriptImporter().importContainer(
                script, "menu-header-fixture.rpyc", rpc2WithMenuHeader(), 1);
        script.finish();
        if (result.importedNodes() != 2)
            throw new AssertionError("menu header fixture should import Label + Menu, got " + result.importedNodes());
        RenPyInterpreter interpreter = new RenPyInterpreter(script, new RenPyVariables(), new Capture());
        interpreter.start("start");
        Interaction interaction = interpreter.step();
        if (!(interaction instanceof Interaction.Menu menu))
            throw new AssertionError("compiled menu should produce an Interaction.Menu, got " + interaction);
        if (!"Who should I show my poem to first?".equals(menu.caption()))
            throw new AssertionError("compiled block=None menu prompt must be surfaced as caption, got " + menu.caption());
        if (!menu.choices().equals(List.of("Sayori", "Yuri")))
            throw new AssertionError("compiled block=None prompt must not be selectable; choices=" + menu.choices());
        interpreter.choose(0);
        if (!(interpreter.step() instanceof Interaction.End))
            throw new AssertionError("selecting a real empty menu branch should continue to the end");
    }

    private static byte[] rpc2WithMenuHeader() throws Exception {
        Pickle p = new Pickle();
        p.op(0x80); p.op(2);
        p.op('}'); p.op('('); p.shortText("version"); p.op('K'); p.op(1); p.op('u');
        p.op(']');
        p.objectStart("renpy.ast.Label");
        p.fieldText("name", "start");
        p.fieldText("filename", "menu-header-fixture.rpy");
        p.fieldInt("linenumber", 1);
        p.shortText("block"); p.op(']');
        p.objectStart("renpy.ast.Menu");
        p.fieldText("filename", "menu-header-fixture.rpy");
        p.fieldInt("linenumber", 2);
        p.shortText("items"); p.op(']');
        // Ren'Py compiled menu item: (label, condition, block). A None block is a prompt.
        p.op('('); p.unicode("Who should I show my poem to first?"); p.op('N'); p.op('N'); p.op('t'); p.op('a');
        // Real answer items have a non-null block and remain selectable.
        p.op('('); p.unicode("Sayori"); p.op('N'); p.op(']'); p.op('t'); p.op('a');
        p.op('('); p.unicode("Yuri"); p.op('N'); p.op(']'); p.op('t'); p.op('a');
        p.objectEnd(); p.op('a');
        p.objectEnd(); p.op('a');
        p.op(0x86); p.op('.');
        byte[] compressed = deflate(p.bytes());
        int offset = 34;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("RENPY RPC2".getBytes(StandardCharsets.US_ASCII));
        le32(out, 1); le32(out, offset); le32(out, compressed.length);
        le32(out, 0); le32(out, 0); le32(out, 0);
        out.write(compressed); out.write(new byte[16]);
        return out.toByteArray();
    }

    private static void testVnSessionLoadsLocalCompiledFile(byte[] rpyc) throws Exception {
        Path install = Files.createTempDirectory("dokicraft-rpyc-install-");
        Path game = install.resolve("game");
        Files.createDirectories(game.resolve("images"));
        Files.write(game.resolve("script.rpyc"), rpyc);
        Files.writeString(game.resolve("runtime-probe.rpy"), """
init python:
    def call_unlink_with_shadow():
        renpy = "local shadow must not replace the runtime module"
        renpy.unlink_persistent()
""", StandardCharsets.UTF_8);
        Files.writeString(game.resolve("startup-probe.rpy"), """
label before_main_menu:
    $ renpy.unlink_persistent()
    return
""", StandardCharsets.UTF_8);
        Path data = Files.createTempDirectory("dokicraft-rpyc-data-");
        Files.createDirectories(data.resolve("saves"));
        Files.writeString(data.resolve("saves/persistent.json"), "{\"probe\":true}", StandardCharsets.UTF_8);
        List<String> logs = new ArrayList<>();
        VnSession session = new VnSession(
                new DokiConfig(install.toString(), "", "start", 1280, 720, 1),
                data, null, new NullAudioBackend(), () -> {}, logs::add);
        try {
            check(logs.stream().anyMatch(line -> line.contains("[rpyc] script.rpyc slot 1: imported")),
                    "VnSession discovers and imports a local .rpyc resource");
            check(!Files.exists(data.resolve("saves/persistent.json")),
                    "before_main_menu can call the live renpy.unlink_persistent API after init and before the menu");
            Files.writeString(data.resolve("saves/persistent.json"), "{\"probe\":true}", StandardCharsets.UTF_8);
            Path auditReport = data.resolve("dokicraft-init-audit.txt");
            check(Files.isRegularFile(auditReport)
                            && Files.readString(auditReport, StandardCharsets.UTF_8).contains("DokiCraft init audit"),
                    "VnSession writes the init audit report before strict initialization");
            session.variables().eval("call_unlink_with_shadow()");
            check(!Files.exists(data.resolve("saves/persistent.json")) && session.variables().persistent.map.isEmpty(),
                    "the main runtime renpy module retains unlink_persistent even when Python function locals bind renpy");
            session.newGame();
            check(session.currentInteraction() instanceof Interaction.Say,
                    "VnSession starts the compiled script and reaches dialogue");
            check(((Interaction.Say) session.currentInteraction()).text().equals("Hello from compiled AST"),
                    "VnSession displays the compiled dialogue text");
            session.sceneManager().scene(List.of("end"), List.of());
            List<Object> endScene = session.sceneManager().snapshot();
            check(!endScene.isEmpty() && endScene.get(0) instanceof Map<?, ?> endEntry && endEntry.containsKey("solid"),
                    "DDLC opening separator image 'end' falls back to solid black when not declared");
            session.sceneManager().scene(List.of("black"), List.of());
            List<Object> scene = session.sceneManager().snapshot();
            check(!scene.isEmpty() && scene.get(0) instanceof Map<?, ?> entry && entry.containsKey("solid"),
                    "Ren'Py built-in black image resolves to a solid black background");
        } finally {
            session.close();
            deleteTree(install);
            deleteTree(data);
        }
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    private static byte[] rpc2WithStartLabel() throws Exception {
        Pickle p = new Pickle();
        p.op(0x80); p.op(2);
        p.op('}'); p.op('('); p.shortText("version"); p.op('K'); p.op(1); p.op('u');
        p.op(']');
        p.objectStart("renpy.ast.Label");
        p.fieldText("name", "start");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 1);
        p.fieldBool("hide", false);
        p.shortText("block"); p.op(']');
        p.objectStart("renpy.ast.Say");
        p.fieldNull("who");
        p.fieldText("what", "Hello from compiled AST");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 2);
        p.fieldBool("interact", true);
        p.fieldNull("attributes");
        p.objectEnd();
        p.op('a'); // append Say object to Label.block
        p.objectStart("renpy.ast.With");
        p.fieldText("expr", "None");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 3);
        p.objectEnd();
        p.op('a'); // append With(None)
        p.objectStart("renpy.ast.UserStatement");
        p.fieldText("line", "pass");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 4);
        p.objectEnd();
        p.op('a'); // UserStatement is parsed by the restricted .rpy parser
        p.objectStart("renpy.ast.UserStatement");
        p.fieldText("line", "window hide(None)");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 4);
        p.objectEnd(); p.op('a');
        p.objectStart("renpy.ast.UserStatement");
        p.fieldText("line", "window show(None)");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 4);
        p.objectEnd(); p.op('a');
        p.objectStart("renpy.ast.Show");
        p.fieldText("filename", "splash.rpy"); p.fieldInt("linenumber", 332);
        p.shortText("imspec"); p.op('(');
        p.pyExpr("Text('Now everyone can be happy.', style='sayori_text')");
        p.op(0x88); // expression=True
        p.op('N'); // tag
        p.op('N'); // layer
        p.op(']'); // at list
        p.op('N'); // zorder
        p.op('t');
        p.objectEnd(); p.op('a'); // append expression Show to Label.block

        // Live 6.99 `show expression (...) as credits_image_1 at credits_scroll_right`: slot 1 is the source text.
        p.objectStart("renpy.ast.Show");
        p.fieldText("filename", "credits.rpy"); p.fieldInt("linenumber", 496);
        p.shortText("imspec"); p.op('(');
        p.op('('); p.unicode("(\"credits_cg1\" + \"_locked\")"); p.op('t');
        p.pyExpr("(\"credits_cg1\" + \"_locked\")");
        p.unicode("credits_image_1");
        p.op(']'); p.pyExpr("credits_scroll_right"); p.op('a');
        p.op('N'); p.op('N'); p.op(']'); p.op('t');
        p.objectEnd(); p.op('a');

        // ImSpec layout is (name_or_expression, expression_flag, tag, layer, at_list, zorder).
        // A character's transform lives in field 4; field 3 is only the display layer.
        p.objectStart("renpy.ast.Show");
        p.fieldText("filename", "script-ch20.rpy"); p.fieldInt("linenumber", 494);
        p.shortText("imspec"); p.op('(');
        p.op('('); p.unicode("natsuki"); p.unicode("1c"); p.op('t'); // image name tuple
        p.op(0x89); // expression=False
        p.op('N'); // tag=None
        p.unicode("master"); // layer
        p.op(']'); p.pyExpr("t22"); p.op('a'); // at_list = [PyExpr("t22")]
        p.op('N'); p.op('t');
        p.objectEnd(); p.op('a'); // append legacy-layout positioned Show to Label.block

        // Live Ren'Py 6.99 ImSpec: (name, expression, tag, at_list, layer, zorder, behind).
        p.objectStart("renpy.ast.Show");
        p.fieldText("filename", "script-ch0.rpy"); p.fieldInt("linenumber", 27);
        p.shortText("imspec"); p.op('(');
        p.op('('); p.unicode("yuri"); p.unicode("1l"); p.op('t'); // image name tuple
        p.op(0x89); // expression=False
        p.op('N'); // tag=None
        p.op(']'); p.pyExpr("t21"); p.op('a'); // at_list in field 3
        p.op('N'); // layer=None
        p.pyExpr("2"); // zorder in field 5
        p.op(']'); // behind=[]
        p.op('t'); // close seven-field ImSpec tuple
        p.objectEnd(); p.op('a');

        p.objectStart("renpy.ast.Translate");
        p.shortText("block"); p.op(']');
        p.objectStart("renpy.ast.Say");
        p.fieldNull("who"); p.fieldText("what", "translation must not run");
        p.fieldText("filename", "fixture.rpy"); p.fieldInt("linenumber", 5);
        p.objectEnd(); p.op('a');
        p.fieldText("identifier", "fixture-translation");
        p.fieldText("language", "French");
        p.fieldText("filename", "fixture.rpy"); p.fieldInt("linenumber", 5);
        p.objectEnd();
        p.op('a'); // a language-specific translation is an alternative and must not run in default language

        p.objectStart("renpy.ast.Translate");
        p.shortText("block"); p.op(']');
        p.objectStart("renpy.ast.Say");
        p.fieldNull("who"); p.fieldText("what", "default source dialogue must run");
        p.fieldText("filename", "fixture.rpy"); p.fieldInt("linenumber", 6);
        p.fieldBool("interact", true); p.fieldNull("attributes");
        p.objectEnd(); p.op('a');
        p.fieldText("identifier", "fixture-default-source");
        p.fieldNull("language");
        p.fieldText("filename", "fixture.rpy"); p.fieldInt("linenumber", 6);
        p.objectEnd();
        p.op('a'); // language=None is the original source block and must run inline
        p.objectEnd();
        p.op('a'); // append Label to top-level statements

        // Compiled init nodes are nested inside Init.block in real RPC2 streams.
        p.objectStart("renpy.ast.Init");
        p.fieldInt("priority", 0);
        p.shortText("block"); p.op(']');

        p.objectStart("renpy.ast.Define");
        p.fieldText("varname", "dissolve_scene_full");
        p.fieldText("store", "store");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 6);
        p.shortText("code");
        p.pyCodeState("ImageDissolve('mask.png', 0.75)");
        p.objectEnd(); p.op('a');

        p.objectStart("renpy.ast.Image");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 7);
        p.shortText("imgname"); p.op('('); p.unicode("test"); p.unicode("image"); p.op('t');
        p.shortText("code"); p.pyCodeState("Image('bg/test.png')");
        p.objectEnd(); p.op('a');

        p.objectStart("renpy.ast.Image");
        p.fieldText("filename", "cgs.rpy");
        p.fieldInt("linenumber", 12);
        p.shortText("imgname"); p.op('('); p.unicode("n_cg1_base"); p.op('t');
        p.shortText("atl");
        p.objectStart("renpy.atl.RawBlock");
        p.shortText("statements"); p.op(']');
        p.objectEnd();
        p.objectEnd(); p.op('a');

        // DDLC splash.rpyc may store the image body only as an Image.atl node,
        // with a None code payload. The importer must still provide a static END CG.
        p.objectStart("renpy.ast.Image");
        p.fieldText("filename", "splash.rpy");
        p.fieldInt("linenumber", 21);
        p.shortText("imgname"); p.op('('); p.unicode("s_kill_early"); p.op('t');
        p.shortText("code"); p.pyCodeState("None");
        p.shortText("atl");
        p.objectStart("renpy.atl.RawBlock");
        p.shortText("statements"); p.op(']');
        p.objectEnd();
        p.objectEnd(); p.op('a');

        p.objectStart("renpy.ast.Python");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 9);
        p.fieldText("store", "store");
        p.shortText("code"); p.pyCodeExecState("pycode_probe = 7");
        p.objectEnd(); p.op('a');

        p.objectStart("renpy.ast.Transform");
        p.fieldText("varname", "fixture_transform");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 8);
        p.shortText("atl");
        p.objectStart("renpy.atl.RawBlock");
        p.shortText("statements"); p.op(']');
        p.objectStart("renpy.atl.RawMultipurpose");
        p.shortText("properties"); p.op(']');
        p.op('('); p.unicode("xalign"); p.pyExpr("0.5"); p.op('t'); p.op('a');
        p.fieldNull("warper");
        p.fieldNull("duration");
        p.objectEnd(); p.op('a');
        p.objectEnd();
        p.objectEnd(); p.op('a');

        // Compiled ATL pair aliases such as anchor (x, y) must be expanded to scalar axes.
        p.objectStart("renpy.ast.Transform");
        p.fieldText("varname", "anchor_transform");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 8);
        p.shortText("atl");
        p.objectStart("renpy.atl.RawBlock");
        p.shortText("statements"); p.op(']');
        p.objectStart("renpy.atl.RawMultipurpose");
        p.shortText("properties"); p.op(']');
        p.op('('); p.unicode("anchor"); p.pyExpr("(0.5, 0.5)"); p.op('t'); p.op('a');
        p.fieldNull("warper");
        p.fieldNull("duration");
        p.objectEnd(); p.op('a');
        p.objectEnd();
        p.objectEnd(); p.op('a');

        // Parameterized ATL: required m/t parameters and a PyExpr default for subpixel.
        // Its ATL refers to t; runInit must defer it rather than evaluating an unbound name.
        p.objectStart("renpy.ast.Transform");
        p.fieldText("varname", "parameterized_transform");
        p.fieldText("filename", "fixture.rpy");
        p.fieldInt("linenumber", 10);
        p.shortText("parameters");
        p.objectStart("renpy.ast.ParameterInfo");
        p.shortText("positional"); p.op(']'); p.op('(');
        p.unicode("m"); p.unicode("subpixel"); p.unicode("t"); p.op('e');
        p.shortText("parameters"); p.op(']'); p.op('(');
        p.op('('); p.unicode("m"); p.op('N'); p.op('t');
        p.op('('); p.unicode("subpixel"); p.pyExpr("False"); p.op('t');
        p.op('('); p.unicode("t"); p.op('N'); p.op('t'); p.op('e');
        p.fieldNull("extrapos"); p.fieldNull("extrakw");
        p.objectEnd();
        p.shortText("atl");
        p.objectStart("renpy.atl.RawBlock");
        p.shortText("statements"); p.op(']');
        p.objectStart("renpy.atl.RawMultipurpose");
        p.shortText("properties"); p.op(']');
        p.op('('); p.unicode("xpos"); p.pyExpr("t"); p.op('t'); p.op('a');
        p.fieldNull("warper"); p.fieldNull("duration");
        p.objectEnd(); p.op('a');
        p.objectEnd();
        p.objectEnd(); p.op('a');

        p.objectEnd();
        p.op('a'); // append Init to top-level statements
        p.op(0x86); p.op('.');
        byte[] pickle = p.bytes();
        byte[] compressed = deflate(pickle);
        int offset = 34; // one slot entry + zero terminator
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("RENPY RPC2".getBytes(StandardCharsets.US_ASCII));
        le32(out, 1); le32(out, offset); le32(out, compressed.length);
        le32(out, 0); le32(out, 0); le32(out, 0);
        out.write(compressed); out.write(new byte[16]);
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(out)) { z.write(data); }
        return out.toByteArray();
    }
    private static void le32(ByteArrayOutputStream out, int n) { out.write(n); out.write(n >>> 8); out.write(n >>> 16); out.write(n >>> 24); }

    private static final class Pickle {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        void op(int op) { out.write(op); }
        void raw(String s) { out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1)); }
        void shortText(String s) { byte[] b=s.getBytes(StandardCharsets.ISO_8859_1); op('U'); op(b.length); out.writeBytes(b); }
        void unicode(String s) { byte[] b=s.getBytes(StandardCharsets.UTF_8); op('X'); i32(b.length); out.writeBytes(b); }
        void i32(int n) { op(n); op(n >>> 8); op(n >>> 16); op(n >>> 24); }
        void objectStart(String cls) { op('c'); raw(cls.substring(0, cls.lastIndexOf('.')) + "\n" + cls.substring(cls.lastIndexOf('.') + 1) + "\n"); op(')'); op(0x81); op('('); op('N'); op('}'); op('('); }
        void objectEnd() { op('u'); op('t'); op('b'); }
        void fieldText(String key, String value) { shortText(key); unicode(value); }
        void fieldInt(String key, int value) { shortText(key); op('J'); i32(value); }
        void fieldBool(String key, boolean value) { shortText(key); op(value ? 0x88 : 0x89); }
        void fieldNull(String key) { shortText(key); op('N'); }
        void pyCodeState(String source) {
            op('c'); raw("renpy.ast\nPyCode\n"); op(')'); op(0x81);
            op('('); op('J'); i32(1);         // PyCode version
            pyExpr(source);                   // state[1] is the actual PyExpr
            op('('); op('N'); op('N'); op('N'); op('t'); // compilation metadata
            unicode("eval");
            op('t'); op('b');                 // (version, source, metadata, mode) -> BUILD
        }
        void pyCodeExecState(String source) {
            op('c'); raw("renpy.ast\nPyCode\n"); op(')'); op(0x81);
            op('('); op('J'); i32(1); unicode(source);
            op('('); op('N'); op('N'); op('N'); op('t');
            unicode("exec"); op('t'); op('b');
        }
        void pyExpr(String source) {
            op('c'); raw("renpy.ast\nPyExpr\n");
            op('('); unicode(source); unicode("fixture.rpy"); op('J'); i32(6); op('t'); op(0x81);
        }
        byte[] bytes() { return out.toByteArray(); }
    }

    private static final class Capture implements ScriptHost {
        int withCalls;
        final Map<String, Object> images = new java.util.LinkedHashMap<>();
        final Map<String, Map<String, Object>> transforms = new java.util.LinkedHashMap<>();
        final List<Object> displayables = new ArrayList<>();
        public void scene(List<String> name, List<String> at) {}
        public void show(List<String> name, String tag, List<String> at, Integer z) {}
        @Override public void showExpression(Object value, String tag, List<String> at, Integer z) { displayables.add(value); }
        public void hide(String tag) {}
        public double with(TransitionSpec transition) { withCalls++; return 0; }
        public void play(String channel, String file, double fadeIn, boolean loop, boolean queue) {}
        public void stop(String channel, double fadeOut) {}
        public void defineImage(List<String> name, Object value) { images.put(String.join(" ", name), value); }
        public void defineTransform(String name, Map<String, Object> properties) { transforms.put(name, properties); }
    }
}
