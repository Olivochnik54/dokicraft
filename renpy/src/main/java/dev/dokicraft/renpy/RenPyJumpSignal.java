package dev.dokicraft.renpy;

/**
 * Internal non-local control-flow signal raised by Python's renpy.jump(label),
 * renpy.call_in_new_context(label) and renpy.jump_out_of_context(label).
 */
public final class RenPyJumpSignal extends RuntimeException {
    private final String label;
    private final boolean call;
    private final boolean leaveContext;

    public RenPyJumpSignal(String label) { this(label, false, false); }

    private RenPyJumpSignal(String label, boolean call, boolean leaveContext) {
        super(null, null, false, false);
        this.label = label;
        this.call = call;
        this.leaveContext = leaveContext;
    }

    /** renpy.call_in_new_context(): run the label as a subroutine and resume after the Python node. */
    public static RenPyJumpSignal callInNewContext(String label) { return new RenPyJumpSignal(label, true, false); }
    /** renpy.jump_out_of_context(): drop every pending return address, then jump. */
    public static RenPyJumpSignal outOfContext(String label) { return new RenPyJumpSignal(label, false, true); }

    public String label() { return label; }
    public boolean isCall() { return call; }
    public boolean leavesContext() { return leaveContext; }
}
