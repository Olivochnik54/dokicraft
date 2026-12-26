package dev.dokicraft.renpy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Узел исполняемого графа. Как и в самом Ren'Py, каждый оператор знает «следующий» узел,
 * поэтому состояние выполнения — это просто (id узла + стек возвратов), что идеально для сохранений.
 */
public abstract class Node {
    public int id;
    public int line;
    public String file;
    public Node next;

    /** Связать узел с продолжением; составные узлы связывают и вложенные блоки. */
    public void link(Node follow) { this.next = follow; }

    static Node linkBlock(List<Node> block, Node follow) {
        for (int i = block.size() - 1; i >= 0; i--) {
            Node n = block.get(i);
            n.link(follow);
            follow = n;
        }
        return follow;
    }

    public static final class Label extends Node {
        public String name; public List<String> params = new ArrayList<>(); public List<Expr> defaults = new ArrayList<>();
    }
    public static final class Say extends Node {
        /** Compiled menu caption (`interact=False`): the following Menu shows this line, so it is not a wait. */
        public boolean captionOnly;
        public String speakerVar, speakerLiteral; public List<String> attrs = new ArrayList<>();
        public String text; public boolean extend;
    }
    public static final class Define extends Node {
        public String target; public Expr value; public boolean isDefault;
    }
    public static final class Python extends Node { public List<PyStmt> body; }
    public static final class Image extends Node { public List<String> name; public Expr value; }
    public static final class Transform extends Node {
        public String name;
        /** Parameter names and default expressions from Ren'Py ParameterInfo. */
        public List<String> params = new ArrayList<>();
        public List<Expr> defaults = new ArrayList<>();
        public List<AtlStmt> atl = new ArrayList<>();
        /** Inline `show X:` ATL body: compiled when the show statement runs (Ren'Py evaluates its expressions then), not at init. */
        public boolean lazy;
        public boolean parameterized() { return !params.isEmpty(); }
    }
    public static final class Scene extends Node { public List<String> name; public List<String> at = new ArrayList<>(); }
    public static final class Show extends Node {
        public List<String> name; public Expr expression; public String asTag;
        public List<String> at = new ArrayList<>(); public Integer zorder;
        /** `onlayer` of the statement ("master" when written without one). */
        public String layer = "master";
    }
    /** `show layer master|screens at ...`: a transform applied to a whole layer. */
    public static final class ShowLayer extends Node { public String layer; public List<String> at = new ArrayList<>(); }
    public static final class Hide extends Node { public String tag; }
    public static final class With extends Node { public Expr trans; }
    public static final class Play extends Node {
        public String channel; public Expr file; public Expr fadein; public boolean loop = true, queue;
        public boolean isVoice;
    }
    public static final class Stop extends Node { public String channel; public Expr fadeout; }
    public static final class Pause extends Node { public Expr seconds; }
    public static final class Jump extends Node { public String label; public Expr dynamic; }
    public static final class Call extends Node {
        public String label; public Expr dynamic;
        public List<Expr> args = new ArrayList<>();
        public Map<String, Expr> kwargs = new java.util.LinkedHashMap<>();
    }
    public static final class Return extends Node { }
    public static final class Pass extends Node { }
    public static final class Window extends Node { public boolean show; }

    public static final class If extends Node {
        public List<Expr> conds = new ArrayList<>();            // null = else
        public List<List<Node>> blocks = new ArrayList<>();
        public List<Node> entries = new ArrayList<>();
        @Override public void link(Node follow) {
            this.next = follow; entries.clear();
            for (List<Node> b : blocks) entries.add(linkBlock(b, follow));
        }
    }
    public static final class While extends Node {
        public Expr cond; public List<Node> body = new ArrayList<>(); public Node entry;
        @Override public void link(Node follow) { this.next = follow; entry = linkBlock(body, this); }
    }
    public static final class Menu extends Node {
        public static final class Choice {
            public String text; public Expr cond; public List<Node> body = new ArrayList<>(); public Node entry;
        }
        public String captionText, captionVar, captionLiteral;
        public List<Choice> choices = new ArrayList<>();
        @Override public void link(Node follow) {
            this.next = follow;
            for (Choice c : choices) c.entry = linkBlock(c.body, follow);
        }
    }
}
