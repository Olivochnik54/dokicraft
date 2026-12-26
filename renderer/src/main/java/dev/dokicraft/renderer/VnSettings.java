package dev.dokicraft.renderer;

/** User preferences mirrored from Ren'Py's preference screen and persisted by DDLCStorage. */
public final class VnSettings {
    public float musicVolume = 0.7f;
    public float soundVolume = 0.8f;
    public int cps = 50;                 // characters per second; 0 = instant (standard Text Speed)
    public float autoForwardTime = 1.5f; // seconds after a fully revealed line
    public boolean skipUnseen = true;
    public boolean skipAfterChoices;
    public boolean muteAll;
    public static final int CPS_MIN = 10, CPS_MAX = 120;
    public static final float AUTO_FORWARD_MIN = 0.0f, AUTO_FORWARD_MAX = 10.0f;
}
