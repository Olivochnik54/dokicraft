package dev.dokicraft.renpy;

import java.util.List;

/** Простые операторы Python для $-строк и python:-блоков. */
public sealed interface PyStmt {
    record Assign(Expr target, Expr value) implements PyStmt {}
    record AugAssign(Expr target, String op, Expr value) implements PyStmt {}
    record ExprStmt(Expr e) implements PyStmt {}
    record If(List<Expr> conds, List<List<PyStmt>> blocks, List<PyStmt> orelse) implements PyStmt {}
    record For(Expr target, Expr iter, List<PyStmt> body) implements PyStmt {}
    record While(Expr cond, List<PyStmt> body) implements PyStmt {}
    record FunctionDef(String name, List<String> params, List<Expr> defaults,
                       String varArgs, String kwArgs, List<PyStmt> body) implements PyStmt {}
    record ClassDef(String name, List<Expr> bases, List<PyStmt> body) implements PyStmt {}
    record Global(List<String> names) implements PyStmt {}
    record Try(List<PyStmt> body, List<PyStmt> handler) implements PyStmt {}
    record With(Expr context, Expr target, List<PyStmt> body) implements PyStmt {}
    record Delete(Expr target) implements PyStmt {}
    record Return(Expr value) implements PyStmt {}
    record Continue() implements PyStmt {}
    record Break() implements PyStmt {}
    record Pass() implements PyStmt {}
}
