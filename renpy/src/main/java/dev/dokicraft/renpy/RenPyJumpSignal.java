package dev.dokicraft.renpy;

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

    public static RenPyJumpSignal callInNewContext(String label) { return new RenPyJumpSignal(label, true, false); }
    public static RenPyJumpSignal outOfContext(String label) { return new RenPyJumpSignal(label, false, true); }

    public String label() { return label; }
    public boolean isCall() { return call; }
    public boolean leavesContext() { return leaveContext; }
}
