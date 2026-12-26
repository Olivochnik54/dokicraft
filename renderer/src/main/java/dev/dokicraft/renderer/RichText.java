package dev.dokicraft.renderer;

import java.util.ArrayList;
import java.util.List;

/** Разбор текстовых тегов Ren'Py: bold/italic/color/font/edited и ожиданий. */
public final class RichText {
    /** style edited: font="gui/font/PTM55F.ttf", kerning=8, outlines=[(10, "#000", 0, 0)]. */
    public static final String EDITED_FONT = "gui/font/PTM55F.ttf";
    public record Run(String text, boolean bold, boolean italic, int color, int start,
                      String font, boolean edited) {
        public Run(String text, boolean bold, boolean italic, int color, int start) {
            this(text, bold, italic, color, start, null, false);
        }
    }
    public record Wait(int atChar, double seconds) {}     // seconds < 0 — ждать клик
    public record Parsed(List<Run> runs, List<Wait> waits, boolean noWait, int total) {}

    public static Parsed parse(String raw) {
        List<Run> runs = new ArrayList<>();
        List<Wait> waits = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean bold = false, italic = false, noWait = false, edited = false;
        int color = 0, count = 0, runStart = 0;
        String font = null;
        boolean previousBold = false, previousItalic = false, previousEdited = false;
        int previousColor = 0;
        String previousFont = null;

        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '{') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '{') {
                    current.append('{'); count++; i++; continue;
                }
                int end = raw.indexOf('}', i);
                if (end < 0) { current.append(c); count++; continue; }
                String tag = raw.substring(i + 1, end).trim();
                i = end;
                String name = tag, value = null;
                // Ren'Py's custom text style syntax is `{=edited}...{/=}`. It is
                // distinct from ordinary `{name=value}` tags and must be parsed
                // before splitting on '='.
                if (tag.startsWith("/=")) {
                    name = "/=";
                    value = tag.length() > 2 ? tag.substring(2).trim() : null;
                } else if (tag.startsWith("=")) {
                    name = "=";
                    value = tag.substring(1).trim();
                } else {
                    int equals = tag.indexOf('=');
                    if (equals >= 0) { name = tag.substring(0, equals).trim(); value = tag.substring(equals + 1).trim(); }
                }

                boolean styleTag = name.equals("b") || name.equals("/b")
                        || name.equals("i") || name.equals("/i")
                        || name.equals("color") || name.equals("/color")
                        || name.equals("font") || name.equals("/font")
                        || name.equals("edited") || name.equals("/edited")
                        || name.equals("=") || name.equals("/=");
                if (styleTag && current.length() > 0) {
                    runs.add(new Run(current.toString(), previousBold, previousItalic, previousColor,
                            runStart, previousFont, previousEdited));
                    runStart = count;
                    current.setLength(0);
                }

                switch (name) {
                    case "b" -> bold = true;
                    case "/b" -> bold = false;
                    case "i" -> italic = true;
                    case "/i" -> italic = false;
                    case "color" -> {
                        try { color = dev.dokicraft.renpy.Py.parseColor(unquote(value)); }
                        catch (RuntimeException e) { color = 0; }
                    }
                    case "/color" -> color = 0;
                    case "font" -> font = normalizeFont(unquote(value));
                    case "/font" -> font = null;
                    case "edited" -> {
                        edited = true;
                        if (font == null) font = EDITED_FONT;
                    }
                    case "/edited" -> {
                        edited = false;
                        if (font != null && font.equals(EDITED_FONT)) font = null;
                    }
                    case "=" -> {
                        edited = "edited".equalsIgnoreCase(value) || value == null;
                        if (edited && font == null) font = EDITED_FONT;
                    }
                    case "/=" -> {
                        edited = false;
                        if (font != null && font.equals(EDITED_FONT)) font = null;
                    }
                    case "w" -> waits.add(new Wait(count, value == null ? -1 : parseD(value)));
                    case "p" -> { current.append('\n'); count++; waits.add(new Wait(count, value == null ? -1 : parseD(value))); }
                    case "nw" -> noWait = true;
                    default -> { /* unknown Ren'Py text tags are intentionally non-fatal */ }
                }
                previousBold = bold || edited;
                previousItalic = italic;
                previousColor = color;
                previousFont = font;
                previousEdited = edited;
                continue;
            }
            current.append(c);
            count++;
        }
        if (current.length() > 0)
            runs.add(new Run(current.toString(), previousBold, previousItalic, previousColor,
                    runStart, previousFont, previousEdited));
        return new Parsed(runs, waits, noWait, count);
    }

    private static String normalizeFont(String value) {
        if (value == null || value.isBlank()) return null;
        String font = value.replace('\\', '/').trim();
        if ((font.startsWith("'") && font.endsWith("'")) || (font.startsWith("\"") && font.endsWith("\"")))
            font = font.substring(1, font.length() - 1);
        if (!font.contains("/")) font = "gui/font/" + font;
        if (!font.toLowerCase(java.util.Locale.ROOT).endsWith(".ttf")
                && !font.toLowerCase(java.util.Locale.ROOT).endsWith(".otf")) font += ".ttf";
        return font;
    }

    private static String unquote(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.length() >= 2 && ((v.startsWith("'") && v.endsWith("'"))
                || (v.startsWith("\"") && v.endsWith("\"")))) return v.substring(1, v.length() - 1);
        return v;
    }

    private static double parseD(String s) {
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return -1; }
    }
    private RichText() {}
}
