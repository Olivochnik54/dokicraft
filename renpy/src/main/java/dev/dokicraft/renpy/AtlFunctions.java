package dev.dokicraft.renpy;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Native stand-ins for the Python functions that compiled ATL calls (`function yuripupils_function`, ...).
 * ATL here is a pure function of time, so these receive the elapsed time and the property map being built.
 */
public final class AtlFunctions {
    private AtlFunctions() {}

    @FunctionalInterface public interface Fn { void apply(double t, Map<String, Object> props); }

    private static final Map<String, Fn> REGISTRY = new ConcurrentHashMap<>();
    private static volatile double mouseX = 640.0, mouseY = 360.0;

    static {
        // yuripupils_move / yuripupils_function: the pupils tremble on their own (stab_6_eyes jitter, not toward the pointer), and
        // ONLY the pupil layer moves (see pupilDrift + Composite). The sprite-level transform stays untouched.
        Fn none = (t, props) -> { };
        REGISTRY.put("yuripupils_function", none);
        REGISTRY.put("yuripupils_move", none);
    }

    /** effects.rpy monika_alpha; applied by the background renderer because image ATL drops the function. */
    public static double monikaAlpha(double st) {
        return Math.min(1.0, Math.pow(Math.sin(st / 8.0), 64) * 1.4);
    }

    /** Start of the eye roll. definitions.rpy says 2.05 s; Step 12.89 starts it 180 ms earlier on request. */
    public static final double STAB6_EYE_ROLL_START = 2.05 - 0.18;

    /**
     * definitions.rpy `image yuri stab_6_eyes`, vertical part: a +-0.5 tremble, then
     * `easeout 1.0 yoffset -15` and `linear 10 yoffset -15` (the eyes roll up under the lids).
     */
    public static double stab6EyesYOffset(double st) {
        if (st >= STAB6_EYE_ROLL_START && st < STAB6_EYE_ROLL_START + 11.0) {
            double u = Math.min(1.0, st - STAB6_EYE_ROLL_START);
            return -15.0 * (1.0 - Math.cos(u * Math.PI / 2.0));
        }
        return pupilDrift(st + 37.0)[0];
    }

    /** Layers that carry Yuri's pupils: yuri/eyes2.png and yuri/stab/6-eyes.png. */
    public static boolean isPupilLayer(String path) {
        if (path == null) return false;
        String n = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        return n.endsWith("yuri/eyes2.png") || n.endsWith("yuri/stab/6-eyes.png");
    }

    /**
     * The pupils' tremble, exactly as definitions.rpy `image yuri stab_6_eyes` has it: every 0.2 s a `choice` picks
     * xoffset 0.5, 0 or -0.5 (subpixel, x only). The pick for a given 0.2 s slot is stable within the slot.
     */
    public static double[] pupilDrift(double t) {
        long slot = (long) Math.floor(Math.max(0.0, t) / 0.2);
        long h = slot * 0x9E3779B97F4A7C15L;
        h ^= (h >>> 29); h *= 0xBF58476D1CE4E5B9L; h ^= (h >>> 32);
        int pick = (int) Math.floorMod(h, 3L);
        return new double[]{pick == 0 ? 0.5 : pick == 1 ? 0.0 : -0.5, 0.0};
    }

    /** definitions.rpy yuripupils_function: a random offset held for 0.3..1.5 s (stable within each hold). */
    public static double[] yuripupilsJitter(double t) {
        java.util.SplittableRandom random = new java.util.SplittableRandom(0x59555249L);
        double end = 0, x = 0, y = 0;
        double wrapped = Math.max(0.0, t) % 600.0;
        do {
            x = -1 + random.nextDouble() * 9 - 4;
            y = 3 + random.nextDouble() * 6 - 3;
            end += random.nextDouble() * 1.2 + 0.3;
        } while (end <= wrapped);
        return new double[]{x, y};
    }

    public static void register(String name, Fn fn) { if (name != null && fn != null) REGISTRY.put(name, fn); }
    public static boolean isKnown(String name) { return name != null && REGISTRY.containsKey(name); }
    /** Virtual (1280x720) pointer position, updated by the session every time the mouse moves. */
    public static void setMouse(double x, double y) { mouseX = x; mouseY = y; }
    public static void apply(String name, double t, Map<String, Object> props) {
        Fn fn = REGISTRY.get(name);
        if (fn != null) fn.apply(t, props);
    }
}
