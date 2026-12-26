package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;

/** AST Python-подмножества. */
public sealed interface Expr {
    record Lit(Object value) implements Expr {}
    record Name(String id) implements Expr {}
    record Attr(Expr obj, String name) implements Expr {}
    record Call(Expr fn, List<Expr> args, Map<String, Expr> kwargs) implements Expr {}
    /** Starred argument in a call: *items or **options. */
    record Spread(Expr value, boolean keywords) implements Expr {}
    record Index(Expr obj, Expr index) implements Expr {}
    /** Python slice subscript: value[start:stop:step]. */
    record Slice(Expr start, Expr stop, Expr step) implements Expr {}
    /** Eagerly evaluated one-clause comprehension / generator expression. */
    record Comprehension(Expr element, Expr target, Expr iterable, Expr condition, boolean generator) implements Expr {}
    record Unary(String op, Expr e) implements Expr {}
    record Bin(String op, Expr l, Expr r) implements Expr {}
    record Bool(boolean and, Expr l, Expr r) implements Expr {}
    record Cmp(Expr first, List<String> ops, List<Expr> rest) implements Expr {}
    record Ternary(Expr cond, Expr a, Expr b) implements Expr {}
    record ListLit(List<Expr> items, boolean tuple) implements Expr {}
    record DictLit(List<Expr> keys, List<Expr> values) implements Expr {}
}
