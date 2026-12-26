package dev.dokicraft.renderer;

import java.util.Map;

public final class FontRoles {
    private static volatile Map<String, String> overrides = Map.of();
    public static void set(Map<String, String> roles) { overrides = roles == null ? Map.of() : Map.copyOf(roles); }
    public static String pick(String role, String original) { return overrides.getOrDefault(role, original); }
    private FontRoles() {}
}
