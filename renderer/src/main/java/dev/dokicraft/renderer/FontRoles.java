package dev.dokicraft.renderer;

import java.util.Map;

/** Fonts a mod overrides in gui.rpy / screens.rpy, by UI role ("name", "quick", "menu"). */
public final class FontRoles {
    private static volatile Map<String, String> overrides = Map.of();
    public static void set(Map<String, String> roles) { overrides = roles == null ? Map.of() : Map.copyOf(roles); }
    public static String pick(String role, String original) { return overrides.getOrDefault(role, original); }
    private FontRoles() {}
}
