package dev.dokicraft.renpy;

/** Internal non-local control-flow signal for Ren'Py full/utter restart calls. */
public final class RenPyRestartSignal extends RuntimeException {
    private final boolean utter;
    private final Object transition;
    private final String targetLabel;
    private final boolean save;

    /** Backwards-compatible constructor used by older call sites. */
    public RenPyRestartSignal(boolean utter) {
        this(utter, null, null, false);
    }

    public RenPyRestartSignal(boolean utter, Object transition, String targetLabel, boolean save) {
        super(null, null, false, false);
        this.utter = utter;
        this.transition = transition;
        this.targetLabel = targetLabel;
        this.save = save;
    }

    public boolean utter() { return utter; }
    public Object transition() { return transition; }
    public String targetLabel() { return targetLabel; }
    public boolean save() { return save; }
}
