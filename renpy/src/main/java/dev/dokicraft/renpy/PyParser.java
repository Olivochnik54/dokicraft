package dev.dokicraft.renpy;

import java.util.*;

/** Парсер выражений и простых операторов (Pratt/recursive descent). */
public final class PyParser {
    private final TokStream ts;
    private PyParser(TokStream ts) { this.ts = ts; }

    public static Expr parseExpr(TokStream ts) { return new PyParser(ts).expr(); }

    public static Expr parseExprString(String src, String file, int line) {
        TokStream ts = new TokStream(Tok.tokenize(src, file, line), file, line);
        Expr e = parseExpr(ts);
        if (!ts.atEnd()) throw ts.err("Unexpected '" + ts.peek().s + "' in expression");
        return e;
    }

    /** Один простой оператор целиком (до конца строки). */
    public static PyStmt parseSimple(String src, String file, int line) {
        TokStream ts = new TokStream(Tok.tokenize(src, file, line), file, line);
        PyParser p = new PyParser(ts);
        PyStmt s = p.simple();
        if (!ts.atEnd()) throw ts.err("Unexpected '" + ts.peek().s + "'");
        return s;
    }

    /** Python-подмножество с отступами: классы, методы, функции, ветвления и циклы. */
    public static List<PyStmt> parseBlock(List<LineReader.Line> lines, String file) {
        List<PyStmt> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            LineReader.Line l = lines.get(i);
            String t = l.text;
            if (t.startsWith("class ") && t.endsWith(":")) {
                String header = t.substring(6, t.length() - 1).trim();
                TokStream hs = new TokStream(Tok.tokenize(header, file, l.no), file, l.no);
                String name = hs.expectName();
                List<Expr> bases = new ArrayList<>();
                if (hs.acceptOp("(")) {
                    while (!hs.peek().isOp(")")) {
                        bases.add(parseExpr(hs));
                        if (!hs.acceptOp(",")) break;
                    }
                    hs.expectOp(")");
                }
                if (!hs.atEnd()) throw hs.err("Unexpected token in class definition: '" + hs.peek().s + "'");
                out.add(new PyStmt.ClassDef(name, bases, parseBlock(l.children, file)));
            } else if (t.startsWith("def ") && t.endsWith(":")) {
                String header = t.substring(4, t.length() - 1).trim();
                TokStream hs = new TokStream(Tok.tokenize(header, file, l.no), file, l.no);
                String name = hs.expectName();
                hs.expectOp("(");
                List<String> params = new ArrayList<>();
                List<Expr> defaults = new ArrayList<>();
                String varArgs = null, kwArgs = null;
                while (!hs.peek().isOp(")")) {
                    if (hs.acceptOp("**")) {
                        if (kwArgs != null) throw hs.err("Duplicate **kwargs parameter");
                        kwArgs = hs.expectName();
                        if (params.contains(kwArgs) || kwArgs.equals(varArgs)) throw hs.err("Duplicate function parameter '" + kwArgs + "'");
                        if (!hs.peek().isOp(")") && !hs.peek().isOp(",")) throw hs.err("Expected ',' after **kwargs parameter");
                        if (hs.acceptOp(",") && !hs.peek().isOp(")")) throw hs.err("Parameters after **kwargs are not supported");
                        break;
                    }
                    if (hs.acceptOp("*")) {
                        if (hs.peek().t == Tok.T.NAME) {
                            varArgs = hs.expectName();
                            if (params.contains(varArgs)) throw hs.err("Duplicate function parameter '" + varArgs + "'");
                        }
                        if (!hs.peek().isOp(")")) hs.expectOp(",");
                        if (hs.peek().isOp(")")) break;
                        continue;
                    }
                    String param = hs.expectName();
                    if (params.contains(param) || param.equals(varArgs) || param.equals(kwArgs))
                        throw hs.err("Duplicate function parameter '" + param + "'");
                    Expr defaultValue = hs.acceptOp("=") ? parseExpr(hs) : null;
                    params.add(param); defaults.add(defaultValue);
                    if (!hs.acceptOp(",")) break;
                    if (hs.peek().isOp(")")) break;
                }
                hs.expectOp(")");
                if (!hs.atEnd()) throw hs.err("Unexpected token in function definition: '" + hs.peek().s + "'");
                out.add(new PyStmt.FunctionDef(name, params, defaults, varArgs, kwArgs, parseBlock(l.children, file)));
            } else if (t.startsWith("global ")) {
                List<String> names = new ArrayList<>();
                for (String part : t.substring(7).split(",")) {
                    String name = part.trim();
                    if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new RenPyException(file, l.no, "Bad global declaration: " + name);
                    if (!names.contains(name)) names.add(name);
                }
                out.add(new PyStmt.Global(names));
            } else if (t.equals("return") || t.startsWith("return ")) {
                String value = t.length() == 6 ? "" : t.substring(7).trim();
                out.add(new PyStmt.Return(value.isEmpty() ? null : parseExprListString(value, file, l.no)));
            } else if (t.startsWith("try:")) {
                String inlineBody = t.substring(4).trim();
                List<PyStmt> body = inlineBody.isEmpty() ? parseBlock(l.children, file)
                        : parseInlineSuite(inlineBody, file, l.no);
                List<PyStmt> handler = null;
                if (i + 1 < lines.size() && lines.get(i + 1).text.startsWith("except")) {
                    LineReader.Line ex = lines.get(++i);
                    int colon = topLevelColon(ex.text);
                    if (colon < 0) throw new RenPyException(file, ex.no, "Bad except statement");
                    String inlineHandler = ex.text.substring(colon + 1).trim();
                    handler = inlineHandler.isEmpty() ? parseBlock(ex.children, file)
                            : parseInlineSuite(inlineHandler, file, ex.no);
                }
                out.add(new PyStmt.Try(body, handler));
            } else if (t.startsWith("with ") && topLevelColon(t) >= 0) {
                int colon = topLevelColon(t);
                String header = t.substring(5, colon).trim();
                int as = topLevelAs(header);
                String contextSource = as < 0 ? header : header.substring(0, as).trim();
                Expr context = parseExprString(contextSource, file, l.no);
                Expr target = as < 0 ? null : parseExprListString(header.substring(as + 4).trim(), file, l.no);
                String inlineBody = t.substring(colon + 1).trim();
                List<PyStmt> body = inlineBody.isEmpty() ? parseBlock(l.children, file)
                        : parseInlineSuite(inlineBody, file, l.no);
                out.add(new PyStmt.With(context, target, body));
            } else if (t.startsWith("while ") && topLevelColon(t) >= 0) {
                int colon = topLevelColon(t);
                String condition = t.substring(6, colon).trim();
                String inlineBody = t.substring(colon + 1).trim();
                List<PyStmt> body = inlineBody.isEmpty() ? parseBlock(l.children, file)
                        : parseInlineSuite(inlineBody, file, l.no);
                out.add(new PyStmt.While(parseExprString(condition, file, l.no), body));
            } else if (t.startsWith("if ") && topLevelColon(t) >= 0) {
                List<Expr> conds = new ArrayList<>(); List<List<PyStmt>> blocks = new ArrayList<>(); List<PyStmt> orelse = null;
                int firstColon = topLevelColon(t);
                conds.add(parseExprString(t.substring(3, firstColon).trim(), file, l.no));
                String firstSuite = t.substring(firstColon + 1).trim();
                blocks.add(firstSuite.isEmpty() ? parseBlock(l.children, file) : parseInlineSuite(firstSuite, file, l.no));
                while (i + 1 < lines.size()) {
                    LineReader.Line nx = lines.get(i + 1);
                    int colon = topLevelColon(nx.text);
                    if (nx.text.startsWith("elif ") && colon >= 0) {
                        conds.add(parseExprString(nx.text.substring(5, colon).trim(), file, nx.no));
                        String suite = nx.text.substring(colon + 1).trim();
                        blocks.add(suite.isEmpty() ? parseBlock(nx.children, file) : parseInlineSuite(suite, file, nx.no)); i++;
                    } else if (nx.text.startsWith("else:") ) {
                        String suite = nx.text.substring(5).trim();
                        orelse = suite.isEmpty() ? parseBlock(nx.children, file) : parseInlineSuite(suite, file, nx.no);
                        i++; break;
                    } else break;
                }
                out.add(new PyStmt.If(conds, blocks, orelse));
            } else if (t.startsWith("for ") && topLevelColon(t) >= 0) {
                int colon = topLevelColon(t);
                String h = t.substring(4, colon).trim();
                int in = findTopLevelIn(h);
                if (in < 0) throw new RenPyException(file, l.no, "Bad for statement");
                Expr target = parseExprListString(h.substring(0, in).trim(), file, l.no);
                String iterable = h.substring(in + 4).trim();
                String inlineBody = t.substring(colon + 1).trim();
                List<PyStmt> body = inlineBody.isEmpty() ? parseBlock(l.children, file)
                        : parseInlineSuite(inlineBody, file, l.no);
                out.add(new PyStmt.For(target, parseExprString(iterable, file, l.no), body));
            } else {
                for (String part : splitSemicolons(t)) out.add(parseSimple(part, file, l.no));
            }
        }
        return out;
    }

    private static List<PyStmt> parseInlineSuite(String source, String file, int line) {
        List<PyStmt> result = new ArrayList<>();
        for (String part : splitSemicolons(source)) {
            String statement = part.trim();
            if (statement.equals("pass")) result.add(new PyStmt.Pass());
            else if (statement.equals("continue")) result.add(new PyStmt.Continue());
            else if (statement.equals("break")) result.add(new PyStmt.Break());
            else if (statement.equals("return") || statement.startsWith("return ")) {
                String value = statement.length() == 6 ? "" : statement.substring(7).trim();
                result.add(new PyStmt.Return(value.isEmpty() ? null : parseExprListString(value, file, line)));
            } else if (statement.startsWith("global ")) {
                List<String> names = new ArrayList<>();
                for (String name : statement.substring(7).split(",")) names.add(name.trim());
                result.add(new PyStmt.Global(names));
            } else result.add(parseSimple(statement, file, line));
        }
        return result;
    }

    /** Finds the first suite colon outside strings and brackets. */
    private static int topLevelColon(String text) {
        int depth = 0; char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) { if (c == '\\') i++; else if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') quote = c;
            else if ("([{ ".indexOf(c) >= 0 && c != ' ') depth++;
            else if (")]}".indexOf(c) >= 0) depth--;
            else if (c == ':' && depth == 0) return i;
        }
        return -1;
    }

    private static int topLevelAs(String text) {
        int depth = 0; char quote = 0;
        for (int i = 0; i <= text.length() - 4; i++) {
            char c = text.charAt(i);
            if (quote != 0) { if (c == '\\') i++; else if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') quote = c;
            else if ("([{ ".indexOf(c) >= 0 && c != ' ') depth++;
            else if (")]}".indexOf(c) >= 0) depth--;
            if (depth == 0 && text.startsWith(" as ", i)) return i;
        }
        return -1;
    }

    private static int findTopLevelIn(String text) {
        int depth = 0; char quote = 0;
        for (int i = 0; i <= text.length() - 4; i++) {
            char c = text.charAt(i);
            if (quote != 0) { if (c == '\\') i++; else if (c == quote) quote = 0; continue; }
            if (c == '\'' || c == '"') quote = c;
            else if ("([{ ".indexOf(c) >= 0 && c != ' ') depth++;
            else if (")]}".indexOf(c) >= 0) depth--;
            if (depth == 0 && text.startsWith(" in ", i)) return i;
        }
        return -1;
    }

    public static Expr parseExprListString(String src, String file, int line) {
        TokStream ts = new TokStream(Tok.tokenize(src, file, line), file, line);
        Expr value = new PyParser(ts).exprList();
        if (!ts.atEnd()) throw ts.err("Unexpected '" + ts.peek().s + "' in expression list");
        return value;
    }

    static List<String> splitSemicolons(String s) {
        List<String> parts = new ArrayList<>();
        int depth = 0; char q = 0; int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q != 0) { if (c == '\\') i++; else if (c == q) q = 0; continue; }
            if (c == '"' || c == '\'') q = c;
            else if ("([{".indexOf(c) >= 0) depth++;
            else if (")]}".indexOf(c) >= 0) depth--;
            else if (c == ';' && depth == 0) { parts.add(s.substring(start, i).trim()); start = i + 1; }
        }
        String last = s.substring(start).trim();
        if (!last.isEmpty()) parts.add(last);
        return parts;
    }

    // ---- простые операторы ----
    private PyStmt simple() {
        Tok f = ts.peek();
        if (f.isName("pass")) { ts.next(); return new PyStmt.Pass(); }
        if (f.isName("continue")) { ts.next(); return new PyStmt.Continue(); }
        if (f.isName("break")) { ts.next(); return new PyStmt.Break(); }
        if (f.isName("del")) {
            ts.next();
            boolean wrapped = ts.acceptOp("(");
            Expr target = exprList();
            if (wrapped) ts.expectOp(")");
            return new PyStmt.Delete(target);
        }
        if (f.isName("import") || f.isName("from") || f.isName("global") || f.isName("nonlocal")) {
            while (!ts.atEnd()) ts.next();
            return new PyStmt.Pass();
        }
        Expr left = exprList();
        Tok t = ts.peek();
        if (t.isOp("=")) {
            ts.next();
            Expr right = exprList();
            if (ts.peek().isOp("=")) throw ts.err("Chained assignment is not supported");
            return new PyStmt.Assign(left, right);
        }
        if (t.t == Tok.T.OP && t.s.length() >= 2 && t.s.endsWith("=") && "+-*/%".indexOf(t.s.charAt(0)) >= 0
                && !t.s.equals("==") && !t.s.equals("<=") && !t.s.equals(">=") && !t.s.equals("!=")) {
            ts.next();
            return new PyStmt.AugAssign(left, t.s.substring(0, t.s.length() - 1), expr());
        }
        return new PyStmt.ExprStmt(left);
    }

    // ---- выражения ----
    private Expr exprList() {
        Expr first = expr();
        if (!ts.acceptOp(",")) return first;
        List<Expr> items = new ArrayList<>(); items.add(first);
        while (!ts.atEnd()) {
            if (ts.peek().isOp(")") || ts.peek().isOp("]")) break;
            items.add(expr());
            if (!ts.acceptOp(",")) break;
        }
        return new Expr.ListLit(items, true);
    }

    private Expr expr() {
        Expr a = or();
        if (ts.peek().isName("if")) {
            ts.next();
            Expr c = or();
            if (!ts.acceptName("else")) throw ts.err("Expected 'else' in conditional expression");
            Expr b = expr();
            return new Expr.Ternary(c, a, b);
        }
        return a;
    }
    private Expr or() {
        Expr l = and();
        while (ts.peek().isName("or")) { ts.next(); l = new Expr.Bool(false, l, and()); }
        return l;
    }
    private Expr and() {
        Expr l = not();
        while (ts.peek().isName("and")) { ts.next(); l = new Expr.Bool(true, l, not()); }
        return l;
    }
    private Expr not() {
        if (ts.peek().isName("not")) { ts.next(); return new Expr.Unary("not", not()); }
        return cmp();
    }
    private Expr cmp() {
        Expr first = bitwiseOr();
        List<String> ops = new ArrayList<>(); List<Expr> rest = new ArrayList<>();
        while (true) {
            Tok t = ts.peek(); String op = null;
            if (t.t == Tok.T.OP && (t.s.equals("==") || t.s.equals("!=") || t.s.equals("<") || t.s.equals(">")
                    || t.s.equals("<=") || t.s.equals(">="))) { op = t.s; ts.next(); }
            else if (t.isName("in")) { op = "in"; ts.next(); }
            else if (t.isName("not") && ts.peek(1).isName("in")) { op = "not in"; ts.next(); ts.next(); }
            else if (t.isName("is")) { ts.next(); if (ts.acceptName("not")) op = "is not"; else op = "is"; }
            if (op == null) break;
            ops.add(op); rest.add(bitwiseOr());
        }
        return ops.isEmpty() ? first : new Expr.Cmp(first, ops, rest);
    }
    private Expr bitwiseOr() {
        Expr value = bitwiseXor();
        while (ts.peek().isOp("|")) { ts.next(); value = new Expr.Bin("|", value, bitwiseXor()); }
        return value;
    }
    private Expr bitwiseXor() {
        Expr value = bitwiseAnd();
        while (ts.peek().isOp("^")) { ts.next(); value = new Expr.Bin("^", value, bitwiseAnd()); }
        return value;
    }
    private Expr bitwiseAnd() {
        Expr value = sum();
        while (ts.peek().isOp("&")) { ts.next(); value = new Expr.Bin("&", value, sum()); }
        return value;
    }
    private Expr sum() {
        Expr l = term();
        while (ts.peek().isOp("+") || ts.peek().isOp("-")) { String o = ts.next().s; l = new Expr.Bin(o, l, term()); }
        return l;
    }
    private Expr term() {
        Expr l = factor();
        while (ts.peek().isOp("*") || ts.peek().isOp("/") || ts.peek().isOp("//") || ts.peek().isOp("%")) {
            String o = ts.next().s; l = new Expr.Bin(o, l, factor());
        }
        return l;
    }
    private Expr factor() {
        if (ts.peek().isOp("-") || ts.peek().isOp("+")) { String o = ts.next().s; return new Expr.Unary(o, factor()); }
        return power();
    }
    private Expr power() {
        Expr b = postfix();
        if (ts.peek().isOp("**")) { ts.next(); return new Expr.Bin("**", b, factor()); }
        return b;
    }
    private Expr postfix() {
        Expr e = atom();
        while (true) {
            if (ts.peek().isOp(".")) { ts.next(); e = new Expr.Attr(e, ts.expectName()); }
            else if (ts.peek().isOp("(")) {
                ts.next();
                List<Expr> args = new ArrayList<>(); Map<String, Expr> kw = new LinkedHashMap<>();
                while (!ts.peek().isOp(")")) {
                    if (ts.acceptOp("**")) args.add(new Expr.Spread(expr(), true));
                    else if (ts.acceptOp("*")) args.add(new Expr.Spread(expr(), false));
                    else if (ts.peek().t == Tok.T.NAME && ts.peek(1).isOp("=")) {
                        String k = ts.next().s; ts.next(); kw.put(k, expr());
                    } else {
                        Expr argument = expr();
                        // Python permits an unparenthesized generator expression
                        // as the sole positional argument to a call: sum(x for x in xs).
                        if (ts.peek().isName("for")) argument = comprehension(argument, true);
                        args.add(argument);
                    }
                    if (!ts.acceptOp(",")) break;
                }
                ts.expectOp(")");
                e = new Expr.Call(e, args, kw);
            } else if (ts.peek().isOp("[")) {
                ts.next();
                Expr start = ts.peek().isOp(":") ? null : expr();
                if (ts.acceptOp(":")) {
                    Expr stop = (ts.peek().isOp(":") || ts.peek().isOp("]")) ? null : expr();
                    Expr step = ts.acceptOp(":")
                            ? (ts.peek().isOp("]") ? null : expr()) : null;
                    ts.expectOp("]");
                    e = new Expr.Index(e, new Expr.Slice(start, stop, step));
                } else {
                    if (start == null) throw ts.err("Expected index or slice expression");
                    ts.expectOp("]"); e = new Expr.Index(e, start);
                }
            } else break;
        }
        return e;
    }
    /** Parses the common one-clause Python comprehension form: expr for name in iterable [if condition]. */
    private Expr comprehension(Expr element, boolean generator) {
        if (!ts.acceptName("for")) throw ts.err("Expected 'for' in comprehension");
        // DDLC's remaining comprehensions use a simple name as their target.
        // Keep this deliberately narrow rather than mis-reading `in` as a comparison.
        Tok targetToken = ts.next();
        if (targetToken.t != Tok.T.NAME) throw ts.err("Expected a comprehension target name");
        Expr target = new Expr.Name(targetToken.s);
        if (!ts.acceptName("in")) throw ts.err("Expected 'in' in comprehension");
        // Use the boolean-expression level so a trailing `if` belongs to the
        // comprehension filter rather than being parsed as a conditional expression.
        Expr iterable = or();
        Expr condition = ts.acceptName("if") ? expr() : null;
        return new Expr.Comprehension(element, target, iterable, condition, generator);
    }

    private Expr atom() {
        Tok t = ts.next();
        switch (t.t) {
            case NUM: return new Expr.Lit(t.v);
            case STR: {
                String s = (String) t.v;
                while (ts.peek().t == Tok.T.STR) s += (String) ts.next().v; // "a" "b" склеиваются
                return new Expr.Lit(s);
            }
            case NAME:
                return switch (t.s) {
                    case "True" -> new Expr.Lit(Boolean.TRUE);
                    case "False" -> new Expr.Lit(Boolean.FALSE);
                    case "None" -> new Expr.Lit(null);
                    default -> new Expr.Name(t.s);
                };
            case OP:
                if (t.s.equals("(")) {
                    if (ts.acceptOp(")")) return new Expr.ListLit(List.of(), true);
                    Expr first = expr();
                    if (ts.peek().isName("for")) {
                        Expr comprehension = comprehension(first, true);
                        ts.expectOp(")");
                        return comprehension;
                    }
                    if (ts.peek().isOp(",")) {
                        List<Expr> items = new ArrayList<>(); items.add(first);
                        while (ts.acceptOp(",")) { if (ts.peek().isOp(")")) break; items.add(expr()); }
                        ts.expectOp(")");
                        return new Expr.ListLit(items, true);
                    }
                    ts.expectOp(")");
                    return first;
                }
                if (t.s.equals("[")) {
                    if (ts.peek().isOp("]")) { ts.next(); return new Expr.ListLit(List.of(), false); }
                    Expr first = expr();
                    if (ts.peek().isName("for")) {
                        Expr comprehension = comprehension(first, false);
                        ts.expectOp("]");
                        return comprehension;
                    }
                    List<Expr> items = new ArrayList<>(); items.add(first);
                    while (ts.acceptOp(",")) { if (ts.peek().isOp("]")) break; items.add(expr()); }
                    ts.expectOp("]");
                    return new Expr.ListLit(items, false);
                }
                if (t.s.equals("{")) {
                    List<Expr> ks = new ArrayList<>(), vs = new ArrayList<>();
                    while (!ts.peek().isOp("}")) { ks.add(expr()); ts.expectOp(":"); vs.add(expr()); if (!ts.acceptOp(",")) break; }
                    ts.expectOp("}");
                    return new Expr.DictLit(ks, vs);
                }
            default:
                throw ts.err("Unexpected '" + (t.t == Tok.T.END ? "end of line" : t.s) + "'");
        }
    }
}
