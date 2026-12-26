package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;

/** Оператор ATL после разбора (значения — ещё выражения, вычисляются при инициализации). */
public sealed interface AtlStmt {
    record Set(Map<String, Expr> props) implements AtlStmt {}
    record Interp(String warper, Expr duration, Map<String, Expr> props) implements AtlStmt {}
    record Pause(Expr duration) implements AtlStmt {}
    /** Блок, завершённый «repeat [N]». count == null — бесконечно. */
    record Loop(List<AtlStmt> body, Expr count) implements AtlStmt {}
    /** `function name`: a script/native function evaluated every frame (no duration). */
    record Call(String name) implements AtlStmt {}
    /** A bare transform name inside ATL (`credits_scroll`): the named transform's statements run here. */
    record Ref(String name) implements AtlStmt {}
    record Parallel(List<List<AtlStmt>> blocks) implements AtlStmt {}
}
