package dev.dokicraft.renpy;

import java.util.List;

/** Курсор по токенам одной строки. */
public final class TokStream {
    public final List<Tok> toks;
    public final String file;
    public final int line;
    public int pos;
    public TokStream(List<Tok> toks, String file, int line) { this.toks = toks; this.file = file; this.line = line; }
    public Tok peek() { return toks.get(Math.min(pos, toks.size() - 1)); }
    public Tok peek(int k) { return toks.get(Math.min(pos + k, toks.size() - 1)); }
    public Tok next() { Tok t = peek(); if (pos < toks.size() - 1) pos++; return t; }
    public boolean atEnd() { return peek().t == Tok.T.END; }
    public boolean acceptOp(String o) { if (peek().isOp(o)) { pos++; return true; } return false; }
    public boolean acceptName(String n) { if (peek().isName(n)) { pos++; return true; } return false; }
    public void expectOp(String o) { if (!acceptOp(o)) throw err("Expected '" + o + "' but found '" + peek().s + "'"); }
    public String expectName() {
        Tok t = next();
        if (t.t != Tok.T.NAME) throw err("Expected a name but found '" + t.s + "'");
        return t.s;
    }
    public RenPyException err(String m) { return new RenPyException(file, line, m); }
}
