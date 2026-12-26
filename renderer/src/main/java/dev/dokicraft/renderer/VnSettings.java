package dev.dokicraft.renderer;

public final class VnSettings {
    public float musicVolume = 0.7f;
    public float soundVolume = 0.8f;
    public int cps = 50;
    public float autoForwardTime = 1.5f;
    public boolean skipUnseen = true;
    public boolean skipAfterChoices;
    public boolean muteAll;
    public static final int CPS_MIN = 10, CPS_MAX = 120;
    public static final float AUTO_FORWARD_MIN = 0.0f, AUTO_FORWARD_MAX = 10.0f;
}
