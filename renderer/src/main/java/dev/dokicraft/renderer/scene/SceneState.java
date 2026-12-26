package dev.dokicraft.renderer.scene;

import dev.dokicraft.renpy.TransitionSpec;

import java.util.*;

/**
 * Модель сцены. Изменения (scene/show/hide) применяются сразу, но записываются в список изменений;
 * когда приходит «with», по этим записям строятся анимации (dissolve/fade/move). Поэтому переход
 * действует именно на то, что изменилось с прошлого with — как в Ren'Py.
 */
public final class SceneState {
    private enum Kind { ADD, REMOVE, REPLACE }
    private record Change(Kind kind, Sprite added, Sprite removed) {}
    public record Overlay(int argb, double out, double hold, double in, double start) {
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
    /** Transition-owned outgoing displayables (dissolve/fade/lhide/rhide). */
    private final List<Sprite> ghosts = new ArrayList<>();
    /** Bare hide() exits continue independently of the next interaction commit. */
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

    /** scene: удалить всё и поставить фон. */
    public void scene(Sprite bg) {
        // A new Ren'Py scene replaces the entire previous composition. Cancel any
        // stale transition ghosts/overlay from an interrupted prior transition so
        // they cannot tint or cover the new solid background (notably #ffffff after #000000).
        ghosts.clear();
        exitingSprites.clear();
        overlay = null;
        for (Sprite s : sprites) changes.add(new Change(Kind.REMOVE, null, s));
        sprites.clear();
        if (bg != null) { bg.atlStart = clock; bg.cueStart = clock; bg.order = seq++; sprites.add(bg); changes.add(new Change(Kind.ADD, bg, null)); }
    }

    public void show(Sprite sp) {
        // Re-showing a tag while its previous pose is fading in the exit layer
        // cancels that stale exit; only the newest live displayable may remain.
        ghosts.removeIf(sprite -> sprite.tag.equalsIgnoreCase(sp.tag));
        exitingSprites.removeIf(sprite -> sprite.tag.equalsIgnoreCase(sp.tag));
        changes.removeIf(change -> {
            Sprite added = change.added(), removed = change.removed();
            return (added != null && added.tag.equalsIgnoreCase(sp.tag))
                    || (removed != null && removed.tag.equalsIgnoreCase(sp.tag));
        });
        sp.order = seq++;
        Sprite old = find(sp.tag);
        sp.atlStart = (old != null && old.transform == sp.transform) ? old.atlStart : clock;   // тот же transform — анимация не перезапускается
        // Image.atl keeps its own clock: the identical timeline continues when the script re-shows the tag.
        sp.cueStart = (old != null && sp.source.hasCues() && old.source.hasCues()
                && old.source.cueLoop() == sp.source.cueLoop() && old.source.cues().equals(sp.source.cues()))
                ? old.cueStart : clock;
        if (old != null) {
            // A replacement keeps draw order, not stale explicit zorder. DDLCSceneManager
            // assigns ordinary characters zorder=1 when a Show omits the option, so a
            // one-off zorder>=3 (for example Act 2 ghost Monika) cannot leak into the
            // next pose/frame and cover textbox/namebox after a menu closes.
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
        // A displayable may still exist as a transition ghost after a previous
        // hide/replace. A fresh Ren'Py hide addresses the tag, not only the live
        // list, so discard stale ghosts and pending operations for that identity.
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
        // A plain hide has a short default dissolve. If a following `with` is
        // present, transition() replaces this timing with its authored duration
        // and direction. Keep it outside transition ghosts so an interaction
        // commit cannot make a bare hide disappear on the next dialogue line.
        if (!old.background) {
            old.anim = new Sprite.Anim(1f, 0f, 0f, 0f, 0.0, DEFAULT_HIDE_FADE_SECONDS, clock);
            exitingSprites.add(old);
        }
    }

    /** Отбросить накопленные изменения, не обрывая уже начатые bare-hide fades. */
    public void commit() { changes.clear(); ghosts.clear(); overlay = null; for (Sprite s : sprites) s.anim = null; }

    /** Строит анимации перехода по накопленным изменениям. Возвращает длительность. */
    public double transition(TransitionSpec t) {
        if (t == null || t.kind().equals("cut") || t.total() <= 0) {
            // Explicit cut cancels default exits created by the pending hide nodes.
            for (Change change : changes) if (change.removed() != null)
                exitingSprites.remove(change.removed());
            commit();
            return 0;
        }
        double T = t.time(), total = t.total();
        // Pause(delay) is a real timed transition even when no sprites changed.
        if (t.kind().equals("pause")) { commit(); return total; }
        // MultipleTransition can represent a black hold without a pending scene change.
        if (t.kind().equals("fade") && changes.isEmpty()) {
            ghosts.clear(); overlay = new Overlay(t.argb(), T, t.hold(), t.timeIn(), clock);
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
                    if (o != null) { o.anim = new Sprite.Anim(1, 0, 0, 0, T, 0.0001, clock); ghosts.add(o); }
                }
                case "moveinleft", "moveinright" -> {
                    float dir = t.kind().endsWith("left") ? -1f : 1f;
                    if (n != null && !n.background) n.anim = new Sprite.Anim(1, 1, dir, 0, 0, T, clock);
                }
                case "moveoutleft", "moveoutright", "lhide", "rhide" -> {
                    boolean left = t.kind().equals("moveoutleft") || t.kind().equals("lhide");
                    float dir = left ? -1f : 1f;
                    // DDLC's lhide/rhide should not make a character vanish at full
                    // opacity. Combine the authored lateral exit with a 1 -> 0 alpha
                    // fade; the ghost remains in the scene graph until both finish.
                    if (o != null && !o.background && n == null) {
                        o.anim = new Sprite.Anim(1, 0, 0, dir, 0, T, clock);
                        ghosts.add(o);
                    }
                }
                default -> { // dissolve
                    if (n != null) n.anim = new Sprite.Anim(0, 1, 0, 0, 0, T, clock);
                    if (o != null) {
                        // старый фон и заменяемые спрайты держим непрозрачными под новыми (честный кроссфейд)
                        boolean hold = o.background || c.kind() == Kind.REPLACE;
                        o.anim = new Sprite.Anim(1, hold ? 1 : 0, 0, 0, 0, T, clock);
                        ghosts.add(o);
                    }
                }
            }
        }
        if (t.kind().equals("fade")) overlay = new Overlay(t.argb(), T, t.hold(), t.timeIn(), clock);
        changes.clear();
        return total;
    }

    public boolean transitioning() { return !ghosts.isEmpty() || !exitingSprites.isEmpty() || overlay != null
            || sprites.stream().anyMatch(s -> s.anim != null && !s.anim.done(clock)); }

    /** Пропустить анимацию перехода (клик), включая активные bare-hide fades. */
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

    /** Dynamic displayables (ConditionSwitch such as y_kill) re-select their frame every tick, on the fly. */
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

    /** Спрайты в порядке рисования: сначала фоны, затем персонажи по zorder/порядку. */
    public static final Comparator<Sprite> DRAW_ORDER = Comparator
            .comparing((Sprite s) -> !s.background)
            .thenComparingInt(s -> s.zorder).thenComparingLong(s -> s.order);
}
