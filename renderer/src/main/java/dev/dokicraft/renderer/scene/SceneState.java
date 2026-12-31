package dev.dokicraft.renderer.scene;

import dev.dokicraft.renpy.TransitionSpec;

import java.util.*;

public final class SceneState {
    private enum Kind { ADD, REMOVE, REPLACE }
    private record Change(Kind kind, Sprite added, Sprite removed) {}
    public record Overlay(int argb, double out, double hold, double in, double start, boolean wipe) {
        public float alpha(double clock) {
            double t = clock - start;
            if (t < out) return out <= 0 ? 1f : (float) (t / out);
            if (t < out + hold) return 1f;
            double u = t - out - hold;
            return in <= 0 ? 0f : (float) Math.max(0, 1 - u / in);
        }
        public boolean done(double clock) { return clock >= start + out + hold + in; }
    }

    public double clock;
    private static final double DEFAULT_HIDE_FADE_SECONDS = 0.35;
    private final List<Sprite> sprites = new ArrayList<>();
    private final List<Sprite> ghosts = new ArrayList<>();
    private final List<Sprite> exitingSprites = new ArrayList<>();
    private final List<Change> changes = new ArrayList<>();
    private Overlay overlay;
    private long seq;

    public List<Sprite> sprites() { return Collections.unmodifiableList(sprites); }
    public List<Sprite> ghosts() { return Collections.unmodifiableList(ghosts); }
    public List<Sprite> exitingSprites() { return Collections.unmodifiableList(exitingSprites); }
    public Overlay overlay() { return overlay; }
    public Sprite find(String tag) { for (Sprite s : sprites) if (s.tag.equals(tag)) return s; return null; }

    public void clearAll() { sprites.clear(); ghosts.clear(); exitingSprites.clear(); changes.clear(); overlay = null; }

    public void scene(Sprite bg) {
        ghosts.clear();
        exitingSprites.clear();
        overlay = null;
        for (Sprite s : sprites) changes.add(new Change(Kind.REMOVE, null, s));
        sprites.clear();
        if (bg != null) { bg.atlStart = clock; bg.cueStart = clock; bg.order = seq++; sprites.add(bg); changes.add(new Change(Kind.ADD, bg, null)); }
    }

    public void show(Sprite sp) {
        ghosts.removeIf(sprite -> sprite.tag.equalsIgnoreCase(sp.tag));
        exitingSprites.removeIf(sprite -> sprite.tag.equalsIgnoreCase(sp.tag));
        changes.removeIf(change -> {
            Sprite added = change.added(), removed = change.removed();
            return (added != null && added.tag.equalsIgnoreCase(sp.tag))
                    || (removed != null && removed.tag.equalsIgnoreCase(sp.tag));
        });
        sp.order = seq++;
        Sprite old = find(sp.tag);
        sp.atlStart = (old != null && old.transform == sp.transform) ? old.atlStart : clock;
        sp.cueStart = (old != null && sp.source.hasCues() && old.source.hasCues()
                && old.source.cueLoop() == sp.source.cueLoop() && old.source.cues().equals(sp.source.cues()))
                ? old.cueStart : clock;
        if (old != null) {
            sp.order = old.order;
            sprites.set(sprites.indexOf(old), sp);
            boolean sameImage = Objects.equals(old.source, sp.source);
            if (!sameImage) changes.add(new Change(Kind.REPLACE, sp, old));
        } else {
            sprites.add(sp);
            changes.add(new Change(Kind.ADD, sp, null));
        }
    }

    public void hide(String tag) {
        if (tag == null || tag.isBlank()) return;
        ghosts.removeIf(sprite -> sprite.tag.equalsIgnoreCase(tag));
        exitingSprites.removeIf(sprite -> sprite.tag.equalsIgnoreCase(tag));
        changes.removeIf(change -> {
            Sprite added = change.added();
            Sprite removed = change.removed();
            return (added != null && added.tag.equalsIgnoreCase(tag))
                    || (removed != null && removed.tag.equalsIgnoreCase(tag));
        });
        Sprite old = find(tag);
        if (old == null) return;
        sprites.remove(old);
        changes.add(new Change(Kind.REMOVE, null, old));
        if (!old.background) {
            old.anim = new Sprite.Anim(1f, 0f, 0f, 0f, 0.0, DEFAULT_HIDE_FADE_SECONDS, clock);
            exitingSprites.add(old);
        }
    }

    public void commit() { changes.clear(); ghosts.clear(); overlay = null; for (Sprite s : sprites) s.anim = null; }

    public double transition(TransitionSpec t) {
        if (t == null || t.kind().equals("cut") || t.total() <= 0) {
            for (Change change : changes) if (change.removed() != null)
                exitingSprites.remove(change.removed());
            commit();
            return 0;
        }
        double T = t.time(), total = t.total();
        if (t.kind().equals("pause")) { commit(); return total; }
        if (t.kind().equals("fade") && changes.isEmpty()) {
            ghosts.clear(); overlay = new Overlay(t.argb(), T, t.hold(), t.timeIn(), clock, t.wipe());
            return total;
        }
        if (changes.isEmpty()) { commit(); return 0; }
        ghosts.clear(); overlay = null;
        for (Change c : changes) {
            Sprite n = c.added(), o = c.removed();
            if (o != null) exitingSprites.remove(o);
            switch (t.kind()) {
                case "fade" -> {
                    if (n != null) n.anim = new Sprite.Anim(0, 1, 0, 0, T + t.hold(), 0.0001, clock);
                    if (o != null) {
                        o.anim = t.wipe() ? new Sprite.Anim(1, 1, 0, 0, 0, T, clock)
                                : new Sprite.Anim(1, 0, 0, 0, T, 0.0001, clock);
                        ghosts.add(o);
                    }
                }
                case "moveinleft", "moveinright" -> {
                    float dir = t.kind().endsWith("left") ? -1f : 1f;
                    if (n != null && !n.background) n.anim = new Sprite.Anim(1, 1, dir, 0, 0, T, clock);
                }
                case "moveoutleft", "moveoutright", "lhide", "rhide" -> {
                    boolean left = t.kind().equals("moveoutleft") || t.kind().equals("lhide");
                    float dir = left ? -1f : 1f;
                    if (o != null && !o.background && n == null) {
                        o.anim = new Sprite.Anim(1, 0, 0, dir, 0, T, clock);
                        ghosts.add(o);
                    }
                }
                default -> {
                    if (n != null) n.anim = new Sprite.Anim(0, 1, 0, 0, 0, T, clock);
                    if (o != null) {
                        boolean hold = o.background || c.kind() == Kind.REPLACE;
                        o.anim = new Sprite.Anim(1, hold ? 1 : 0, 0, 0, 0, T, clock);
                        ghosts.add(o);
                    }
                }
            }
        }
        if (t.kind().equals("fade")) overlay = new Overlay(t.argb(), T, t.hold(), t.timeIn(), clock, t.wipe());
        changes.clear();
        return total;
    }

    public boolean transitioning() { return !ghosts.isEmpty() || !exitingSprites.isEmpty() || overlay != null
            || sprites.stream().anyMatch(s -> s.anim != null && !s.anim.done(clock)); }

    public void finishTransition() {
        ghosts.clear(); exitingSprites.clear(); overlay = null;
        for (Sprite s : sprites) s.anim = null;
    }

    public void tick(double dt) {
        clock += Math.max(0.0, dt);
        ghosts.removeIf(g -> g.anim == null || g.alpha(clock) <= 0f || g.anim.done(clock));
        exitingSprites.removeIf(g -> g.anim == null || g.alpha(clock) <= 0f || g.anim.done(clock));
        if (overlay != null && overlay.done(clock)) overlay = null;
        for (Sprite s : sprites) if (s.anim != null && s.anim.done(clock)) s.anim = null;
        refreshDynamicSources();
    }

    public void refreshDynamicSources() {
        for (Sprite s : sprites) {
            if (s.dynamicSource == null) continue;
            ImageSource next = s.dynamicSource.get();
            if (next == null) continue;
            ImageSource cur = s.source;
            boolean same = cur == next || (cur != null && java.util.Objects.equals(cur.path(), next.path())
                    && cur.solid() == next.solid() && cur.composite() == next.composite());
            if (!same) s.source = next;
        }
    }

    public static final Comparator<Sprite> DRAW_ORDER = Comparator
            .comparing((Sprite s) -> !s.background)
            .thenComparingInt(s -> s.zorder).thenComparingLong(s -> s.order);
}
