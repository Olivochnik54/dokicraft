package dev.dokicraft.renpy;

import java.util.ArrayList;
import java.util.List;

/** Описание перехода (with). Чистые данные — интерпретатор не знает, как их рисовать. */
public record TransitionSpec(String kind, double time, double hold, double timeIn, int argb) {
    public static final TransitionSpec DISSOLVE = new TransitionSpec("dissolve", 0.5, 0, 0, 0xFF000000);
    public static final TransitionSpec FADE = new TransitionSpec("fade", 0.5, 0, 0.5, 0xFF000000);

    public static TransitionSpec dissolve(double t) { return new TransitionSpec("dissolve", checkedDuration(t), 0, 0, 0xFF000000); }
    public static TransitionSpec fade(double out, double hold, double in, int argb) {
        return new TransitionSpec("fade", checkedDuration(out), checkedDuration(hold), checkedDuration(in), argb);
    }
    public static TransitionSpec slide(String kind, double t) { return new TransitionSpec(kind, t, 0, 0, 0xFF000000); }

    /** Ren'Py Pause(delay): a timed hold with no visual interpolation. */
    public static TransitionSpec pause(double delay) {
        return new TransitionSpec("pause", checkedDuration(delay), 0, 0, 0xFF000000);
    }

    /**
     * Reduces the common DDLC MultipleTransition sequences to the renderer's native
     * dissolve/fade/pause primitives. The source sequence alternates scene, transition,
     * scene, ...; supported intermediate scenes are booleans and Solid displayables.
     * File-backed intermediate scenes are retained as a duration-preserving dissolve
     * fallback rather than silently dropping the transition.
     */
    public static TransitionSpec multiple(List<?> sequence) {
        if (sequence == null || sequence.size() < 3 || (sequence.size() & 1) == 0)
            throw new RenPyException("MultipleTransition expects an odd list of scene/transition items");

        int transitionCount = (sequence.size() - 1) / 2;
        List<TransitionSpec> transitions = new ArrayList<>(transitionCount);
        double total = 0;
        for (int i = 0; i < transitionCount; i++) {
            Object item = sequence.get(i * 2 + 1);
            if (!(item instanceof TransitionSpec transition))
                throw new RenPyException("MultipleTransition item " + (i * 2 + 1) + " must be a transition");
            transitions.add(transition);
            total += transition.total();
        }
        if (!Double.isFinite(total)) throw new RenPyException("MultipleTransition duration must be finite");
        if (total <= 0) return new TransitionSpec("cut", 0, 0, 0, 0xFF000000);

        int firstSolid = -1;
        int lastSolid = -1;
        Integer solidColor = null;
        boolean simpleScenes = true;
        for (int i = 0; i < transitionCount + 1; i++) {
            Object scene = sequence.get(i * 2);
            if (scene instanceof ImageValue.Solid solid) {
                if (solidColor == null) solidColor = solid.argb();
                firstSolid = firstSolid < 0 ? i : firstSolid;
                lastSolid = i;
                if (solidColor != solid.argb()) simpleScenes = false;
            } else if (!(scene instanceof Boolean)) {
                simpleScenes = false;
            }
        }

        // The common DDLC form is old scene -> solid black -> hold -> new scene.
        if (simpleScenes && solidColor != null) {
            double out = 0, hold = 0, in = 0;
            if (Boolean.FALSE.equals(sequence.get(0))) {
                for (int i = 0; i < firstSolid; i++) {
                    TransitionSpec transition = transitions.get(i);
                    if (transition.kind().equals("pause")) hold += transition.total();
                    else out += transition.total();
                }
                for (int i = firstSolid; i < lastSolid; i++) hold += transitions.get(i).total();
                for (int i = lastSolid; i < transitionCount; i++) {
                    TransitionSpec transition = transitions.get(i);
                    if (transition.kind().equals("pause")) hold += transition.total();
                    else in += transition.total();
                }
                return fade(out, hold, in, solidColor);
            }
            if (firstSolid == 0 && Boolean.TRUE.equals(sequence.get(sequence.size() - 1))) {
                for (int i = 0; i < lastSolid; i++) hold += transitions.get(i).total();
                for (int i = lastSolid; i < transitionCount; i++) {
                    TransitionSpec transition = transitions.get(i);
                    if (transition.kind().equals("pause")) hold += transition.total();
                    else in += transition.total();
                }
                return fade(0, hold, in, solidColor);
            }
            // A sequence made only of the same Solid scene plus pauses is a timed solid hold.
            if (firstSolid == 0 && lastSolid == transitionCount) return fade(0, total, 0, solidColor);
        }

        // A single old->new transition needs no composition.
        if (transitionCount == 1 && Boolean.FALSE.equals(sequence.get(0))
                && Boolean.TRUE.equals(sequence.get(sequence.size() - 1)))
            return transitions.get(0);

        // Unknown intermediate displayables cannot be reproduced by the current scene model.
        // Keep their full duration instead of aborting initialization or losing the timing.
        return dissolve(total);
    }

    private static double checkedDuration(double value) {
        if (!Double.isFinite(value) || value < 0)
            throw new RenPyException("Transition duration must be a finite non-negative number");
        return value;
    }

    /** Полная длительность в секундах. */
    public double total() { return "fade".equals(kind) ? time + hold + timeIn : time; }
}
