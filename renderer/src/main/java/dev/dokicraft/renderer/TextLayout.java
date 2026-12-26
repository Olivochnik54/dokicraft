package dev.dokicraft.renderer;

import java.util.ArrayList;
import java.util.List;

/** Перенос строк по словам с учётом шрифтов и стилей. Ширины — в виртуальных единицах. */
public final class TextLayout {
    /** gui.text_width: the dialogue column is 760 px wide. */
    public static final float TEXT_WIDTH = 760f;
    /** Ren'Py kerning=8 of the `edited` style: extra pixels after every character. */
    public static final float EDITED_KERNING = 8f;

    public record Piece(String text, boolean bold, boolean italic, int color, int start,
                        float x, float width, String font, boolean edited) {
        public Piece(String text, boolean bold, boolean italic, int color, int start, float x, float width) {
            this(text, bold, italic, color, start, x, width, null, false);
        }
    }
    public record Line(List<Piece> pieces) {}

    public static List<Line> wrap(RichText.Parsed parsed, RenderBackend backend, Stage stage,
                                  float size, float maxWidth) {
        List<Line> lines = new ArrayList<>();
        List<Piece> current = new ArrayList<>();
        float x = 0;
        for (RichText.Run run : parsed.runs()) {
            String text = run.text();
            int index = run.start();
            int offset = 0;
            while (offset < text.length()) {
                char ch = text.charAt(offset);
                if (ch == '\n') {
                    lines.add(new Line(List.copyOf(current)));
                    current.clear(); x = 0; index++; offset++; continue;
                }
                int end = offset;
                while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != ' ') end++;
                while (end < text.length() && text.charAt(end) == ' ') end++;
                String word = text.substring(offset, end);
                float width = measure(backend, stage, run, word, size);
                float trimmedWidth = measure(backend, stage, run, word.stripTrailing(), size);
                if (x + trimmedWidth > maxWidth && x > 0) {
                    lines.add(new Line(List.copyOf(current)));
                    current.clear(); x = 0;
                }
                if (trimmedWidth > maxWidth) {
                    // A long glitch string without spaces: break it by width instead of overflowing the textbox.
                    int cut = 0;
                    while (cut < word.length()) {
                        int next = cut;
                        float used = 0f;
                        while (next < word.length()) {
                            int step = Character.charCount(word.codePointAt(next));
                            float w = measure(backend, stage, run, word.substring(cut, next + step), size);
                            if (w > maxWidth && next > cut) break;
                            used = w; next += step;
                        }
                        String part = word.substring(cut, next);
                        if (x > 0 && x + used > maxWidth) {
                            lines.add(new Line(List.copyOf(current)));
                            current.clear(); x = 0;
                        }
                        current.add(new Piece(part, run.bold(), run.italic(), run.color(), index + cut,
                                x, used, run.font(), run.edited()));
                        x += used;
                        cut = next;
                        if (cut < word.length()) {
                            lines.add(new Line(List.copyOf(current)));
                            current.clear(); x = 0;
                        }
                    }
                    index += word.length(); offset = end;
                    continue;
                }
                current.add(new Piece(word, run.bold(), run.italic(), run.color(), index,
                        x, width, run.font(), run.edited()));
                x += width; index += word.length(); offset = end;
            }
        }
        lines.add(new Line(List.copyOf(current)));
        return lines;
    }

    private static float measure(RenderBackend backend, Stage stage, RichText.Run run,
                                 String text, float size) {
        if (run.edited()) return editedWidth(backend, stage, run, text, size);
        if (run.font() != null && !run.font().isBlank())
            return Draw.widthWithFont(backend, stage, run.font(), text, size, run.bold(), run.italic());
        return Draw.width(backend, stage, text, size, run.bold(), run.italic());
    }

    /** Edited text is kerned: every character advances by its own width + 8 px. */
    static float editedWidth(RenderBackend backend, Stage stage, RichText.Run run, String text, float size) {
        float total = 0f;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i); i += Character.charCount(cp);
            String ch = new String(Character.toChars(cp));
            total += (run.font() != null && !run.font().isBlank()
                    ? Draw.widthWithFont(backend, stage, run.font(), ch, size, run.bold(), run.italic())
                    : Draw.width(backend, stage, ch, size, run.bold(), run.italic())) + EDITED_KERNING;
        }
        return total;
    }
    private TextLayout() {}
}
