package dev.dokicraft.engine;

import dev.dokicraft.renpy.*;

import java.util.*;

/** One-pass static audit for references that the local Ren'Py runtime may not expose. */
public final class ScriptReferenceAuditor {
    private ScriptReferenceAuditor() { }

    public record Finding(String kind, String symbol, String file, int line) {
        @Override public String toString() {
            return kind + " '" + symbol + "' at " + file + ":" + line;
        }
    }

    public static List<Finding> audit(Script script, RenPyVariables variables, DDLCSceneManager scenes) {
        if (script == null) return List.of();
        LinkedHashMap<String, Finding> findings = new LinkedHashMap<>();
        for (Node node : script.nodes) {
            if (node instanceof Node.Show show) {
                checkImage(show.name, node, scenes, findings);
                scanExpr(show.expression, node, variables, findings);
            } else if (node instanceof Node.Scene scene) {
                checkImage(scene.name, node, scenes, findings);
            } else if (node instanceof Node.Jump jump) {
                checkLabel(jump.label, node, script, findings);
                scanExpr(jump.dynamic, node, variables, findings);
            } else if (node instanceof Node.Call call) {
                checkLabel(call.label, node, script, findings);
                scanExpr(call.dynamic, node, variables, findings);
                call.args.forEach(expr -> scanExpr(expr, node, variables, findings));
                call.kwargs.values().forEach(expr -> scanExpr(expr, node, variables, findings));
            } else if (node instanceof Node.Python python) {
                scanStatements(python.body, node, variables, findings);
            } else if (node instanceof Node.Define define) {
                scanExpr(define.value, node, variables, findings);
            } else if (node instanceof Node.Image image) {
                scanExpr(image.value, node, variables, findings);
            } else if (node instanceof Node.With with) {
                scanExpr(with.trans, node, variables, findings);
            } else if (node instanceof Node.Pause pause) {
                scanExpr(pause.seconds, node, variables, findings);
            } else if (node instanceof Node.Play play) {
                scanExpr(play.file, node, variables, findings);
                scanExpr(play.fadein, node, variables, findings);
            } else if (node instanceof Node.Label label) {
                label.defaults.forEach(expr -> scanExpr(expr, node, variables, findings));
            } else if (node instanceof Node.Transform transform) {
                transform.defaults.forEach(expr -> scanExpr(expr, node, variables, findings));
            } else if (node instanceof Node.If branch) {
                branch.conds.forEach(expr -> scanExpr(expr, node, variables, findings));
            } else if (node instanceof Node.While loop) {
                scanExpr(loop.cond, node, variables, findings);
            } else if (node instanceof Node.Menu menu) {
                for (Node.Menu.Choice choice : menu.choices) scanExpr(choice.cond, node, variables, findings);
            }
        }
        return findings.values().stream()
                .sorted(Comparator.comparing(Finding::file).thenComparingInt(Finding::line)
                        .thenComparing(Finding::kind).thenComparing(Finding::symbol))
                .toList();
    }

    private static void checkImage(List<String> name, Node node, DDLCSceneManager scenes,
                                   Map<String, Finding> findings) {
        if (name == null || name.isEmpty() || scenes == null) return;
        // `scene` with no named layer clears the current background; `bg` by itself
        // is a layer namespace, not a concrete image.
        if (name.size() == 1 && (name.get(0).equalsIgnoreCase("bg")
                || name.get(0).equalsIgnoreCase("expression"))) return;
        if (name.size() == 1 && looksLikeDynamicImageExpression(name.get(0))) return;
        if (DDLCSceneManager.isInlineDisplayableExpression(String.join(" ", name))) return;
        if (!scenes.hasRegisteredImage(name))
            add(findings, new Finding("image", String.join(" ", name), safeFile(node), node.line));
    }

    private static boolean looksLikeDynamicImageExpression(String value) {
        if (value == null) return false;
        String text = value.trim();
        // Compiled show nodes sometimes preserve a Python expression in the legacy
        // image-name field (for example: ("credits_cg1" + lockedtext)). Its AST is
        // separately walked by scanExpr; it is not a literal resource name.
        return text.startsWith("(") && text.endsWith(")")
                && (text.contains("+") || text.contains(" if ") || text.contains("("));
    }

    private static void checkLabel(String label, Node node, Script script, Map<String, Finding> findings) {
        if (label != null && !label.isBlank() && !script.labels.containsKey(label))
            add(findings, new Finding("label", label, safeFile(node), node.line));
    }

    private static void scanStatements(List<PyStmt> statements, Node node, RenPyVariables variables,
                                       Map<String, Finding> findings) {
        if (statements == null) return;
        for (PyStmt statement : statements) {
            if (statement instanceof PyStmt.Assign assign) {
                scanExpr(assign.target(), node, variables, findings); scanExpr(assign.value(), node, variables, findings);
            } else if (statement instanceof PyStmt.AugAssign assign) {
                scanExpr(assign.target(), node, variables, findings); scanExpr(assign.value(), node, variables, findings);
            } else if (statement instanceof PyStmt.ExprStmt expr) {
                scanExpr(expr.e(), node, variables, findings);
            } else if (statement instanceof PyStmt.If branch) {
                branch.conds().forEach(expr -> scanExpr(expr, node, variables, findings));
                branch.blocks().forEach(block -> scanStatements(block, node, variables, findings));
                scanStatements(branch.orelse(), node, variables, findings);
            } else if (statement instanceof PyStmt.For loop) {
                scanExpr(loop.target(), node, variables, findings); scanExpr(loop.iter(), node, variables, findings);
                scanStatements(loop.body(), node, variables, findings);
            } else if (statement instanceof PyStmt.While loop) {
                scanExpr(loop.cond(), node, variables, findings); scanStatements(loop.body(), node, variables, findings);
            } else if (statement instanceof PyStmt.FunctionDef function) {
                function.defaults().forEach(expr -> scanExpr(expr, node, variables, findings));
                scanStatements(function.body(), node, variables, findings);
            } else if (statement instanceof PyStmt.ClassDef type) {
                type.bases().forEach(expr -> scanExpr(expr, node, variables, findings));
                scanStatements(type.body(), node, variables, findings);
            } else if (statement instanceof PyStmt.Try attempt) {
                scanStatements(attempt.body(), node, variables, findings);
                scanStatements(attempt.handler(), node, variables, findings);
            } else if (statement instanceof PyStmt.With with) {
                scanExpr(with.context(), node, variables, findings); scanExpr(with.target(), node, variables, findings);
                scanStatements(with.body(), node, variables, findings);
            } else if (statement instanceof PyStmt.Delete delete) {
                scanExpr(delete.target(), node, variables, findings);
            } else if (statement instanceof PyStmt.Return ret) {
                scanExpr(ret.value(), node, variables, findings);
            }
        }
    }

    private static void scanExpr(Expr expr, Node node, RenPyVariables variables,
                                 Map<String, Finding> findings) {
        if (expr == null) return;
        if (expr instanceof Expr.Call call) {
            String path = dottedPath(call.fn());
            if (path != null && (path.startsWith("renpy.") || path.startsWith("store."))
                    && !variables.hasRegisteredCallablePath(path))
                add(findings, new Finding("function", path, safeFile(node), node.line));
            scanExpr(call.fn(), node, variables, findings);
            call.args().forEach(arg -> scanExpr(arg, node, variables, findings));
            call.kwargs().values().forEach(arg -> scanExpr(arg, node, variables, findings));
        } else if (expr instanceof Expr.Attr attr) {
            scanExpr(attr.obj(), node, variables, findings);
        } else if (expr instanceof Expr.Index index) {
            scanExpr(index.obj(), node, variables, findings); scanExpr(index.index(), node, variables, findings);
        } else if (expr instanceof Expr.Slice slice) {
            scanExpr(slice.start(), node, variables, findings); scanExpr(slice.stop(), node, variables, findings);
            scanExpr(slice.step(), node, variables, findings);
        } else if (expr instanceof Expr.Comprehension comprehension) {
            scanExpr(comprehension.element(), node, variables, findings); scanExpr(comprehension.target(), node, variables, findings);
            scanExpr(comprehension.iterable(), node, variables, findings); scanExpr(comprehension.condition(), node, variables, findings);
        } else if (expr instanceof Expr.Spread spread) {
            scanExpr(spread.value(), node, variables, findings);
        } else if (expr instanceof Expr.Unary unary) {
            scanExpr(unary.e(), node, variables, findings);
        } else if (expr instanceof Expr.Bin binary) {
            scanExpr(binary.l(), node, variables, findings); scanExpr(binary.r(), node, variables, findings);
        } else if (expr instanceof Expr.Bool bool) {
            scanExpr(bool.l(), node, variables, findings); scanExpr(bool.r(), node, variables, findings);
        } else if (expr instanceof Expr.Cmp comparison) {
            scanExpr(comparison.first(), node, variables, findings);
            comparison.rest().forEach(value -> scanExpr(value, node, variables, findings));
        } else if (expr instanceof Expr.Ternary ternary) {
            scanExpr(ternary.cond(), node, variables, findings); scanExpr(ternary.a(), node, variables, findings);
            scanExpr(ternary.b(), node, variables, findings);
        } else if (expr instanceof Expr.ListLit list) {
            list.items().forEach(value -> scanExpr(value, node, variables, findings));
        } else if (expr instanceof Expr.DictLit dict) {
            dict.keys().forEach(value -> scanExpr(value, node, variables, findings));
            dict.values().forEach(value -> scanExpr(value, node, variables, findings));
        }
    }

    private static String dottedPath(Expr expr) {
        if (expr instanceof Expr.Name name) return name.id();
        if (expr instanceof Expr.Attr attr) {
            String parent = dottedPath(attr.obj());
            if (parent == null) return null;
            return parent + "." + attr.name();
        }
        return null;
    }

    private static void add(Map<String, Finding> findings, Finding finding) {
        String key = finding.kind() + "|" + finding.symbol() + "|" + finding.file() + "|" + finding.line();
        findings.putIfAbsent(key, finding);
    }

    private static String safeFile(Node node) {
        return node == null || node.file == null ? "<unknown>" : node.file;
    }
}
