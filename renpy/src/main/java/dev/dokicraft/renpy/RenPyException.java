package dev.dokicraft.renpy;

public class RenPyException extends RuntimeException {
    public final String file;
    public final int line;
    public RenPyException(String file, int line, String msg) {
        super((file == null ? "<script>" : file) + ":" + line + ": " + msg);
        this.file = file; this.line = line;
    }
    public RenPyException(String msg) { this(null, 0, msg); }
}
