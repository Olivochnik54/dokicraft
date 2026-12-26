package dev.dokicraft.resources;

import java.util.Locale;

public final class ResourcePaths {
    public static String normalize(String p) {
        if (p == null) return "";
        String s = p.replace('\\', '/').trim();
        while (s.startsWith("./")) s = s.substring(2);
        while (s.startsWith("/")) s = s.substring(1);
        s = s.replaceAll("/{2,}", "/");
        return s.toLowerCase(Locale.ROOT);
    }
    public static String extension(String p) {
        int i = p.lastIndexOf('.');
        return i < 0 ? "" : p.substring(i + 1).toLowerCase(Locale.ROOT);
    }
    public static boolean isImage(String p) { String e = extension(p); return e.equals("png") || e.equals("jpg") || e.equals("jpeg") || e.equals("webp"); }
    public static boolean isAudio(String p) { String e = extension(p); return e.equals("ogg") || e.equals("wav") || e.equals("mp3") || e.equals("opus"); }
    private ResourcePaths() {}
}
