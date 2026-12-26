package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;

public sealed interface AtlStmt {
    record Set(Map<String, Expr> props) implements AtlStmt {}
    record Interp(String warper, Expr duration, Map<String, Expr> props) implements AtlStmt {}
    record Pause(Expr duration) implements AtlStmt {}
    record Loop(List<AtlStmt> body, Expr count) implements AtlStmt {}
    record Call(String name) implements AtlStmt {}
    record Ref(String name) implements AtlStmt {}
    record Parallel(List<List<AtlStmt>> blocks) implements AtlStmt {}
}
