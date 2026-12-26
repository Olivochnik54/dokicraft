package dev.dokicraft.resources;

import java.awt.Font;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only анализатор ресурсов главного меню. Читает байты через ResourceProvider (включая RpaProvider),
 * но не извлекает игровые файлы на диск и не исполняет скомпилированный Ren'Py bytecode.
 */
public final class MenuResourceInspector {
    private static final List<String> MENU_IMAGES = List.of(
            "gui/menu_bg.png", "gui/menu_bg_m.png", "gui/logo.png", "gui/menu_particle.png",
            "gui/menu_art_s.png", "gui/menu_art_n.png", "gui/menu_art_y.png", "gui/menu_art_m.png",
            "gui/menu_art_s_ghost.png", "gui/menu_art_n_ghost.png", "gui/menu_art_y_ghost.png", "gui/menu_art_m_ghost.png",
            "gui/menu_art_s_break.png", "gui/overlay/main_menu.png",
            "gui/button/idle_background.png", "gui/button/hover_background.png");
    private static final List<String> MENU_AUDIO = List.of(
            "gui/sfx/hover.ogg", "gui/sfx/select.ogg", "gui/sfx/select_glitch.ogg");
    private static final List<String> MENU_FONTS = List.of(
            "gui/font/aller_rg.ttf", "gui/font/rifficfree-bold.ttf", "gui/font/halogen.ttf",
            "gui/font/f25_bank_printer.ttf", "gui/font/vera.ttf", "gui/font/verilyserifmono.otf",
            "gui/font/m1.ttf", "gui/font/n1.ttf", "gui/font/s1.ttf", "gui/font/y1.ttf",
            "gui/font/y2.ttf", "gui/font/y3.ttf");
    private static final List<String> MENU_SCRIPTS = List.of(
            "screens.rpyc", "gui.rpyc", "definitions.rpyc", "transforms.rpyc", "splash.rpyc");

    public static String inspect(ResourceProvider resources) {
        StringBuilder out = new StringBuilder();
        out.append("DokiCraft local menu-resource analysis\n")
                .append("=====================================\n")
                .append("Source: ResourceProvider; RPA archives are read in place.\n")
                .append("Original assets are not copied to this report or the mod JAR.\n\n");

        out.append("[MENU IMAGES]\n");
        for (String path : MENU_IMAGES) {
            Optional<byte[]> data = resources.read(path);
            if (data.isEmpty()) { out.append("MISSING  ").append(path).append('\n'); continue; }
            byte[] bytes = data.get();
            ImageMeta meta = imageMeta(bytes);
            out.append("FOUND    ").append(path).append("  bytes=").append(bytes.length);
            if (meta != null) {
                out.append("  pixels=").append(meta.width()).append('x').append(meta.height());
                if (meta.alphaBounds() != null) out.append("  alphaBounds=").append(meta.alphaBounds());
            } else out.append("  pixels=unknown");
            out.append("  signature=").append(signature(bytes)).append('\n');
        }

        out.append("\n[MENU FONTS]\n");
        for (String path : MENU_FONTS) {
            Optional<byte[]> data = resources.read(path);
            if (data.isEmpty()) { out.append("MISSING  ").append(path).append('\n'); continue; }
            byte[] bytes = data.get();
            out.append("FOUND    ").append(path).append("  bytes=").append(bytes.length);
            try {
                Font f = Font.createFont(Font.TRUETYPE_FONT, new ByteArrayInputStream(bytes));
                out.append("  family=\"").append(f.getFamily(Locale.ROOT)).append("\"  name=\"")
                        .append(f.getFontName(Locale.ROOT)).append('"');
            } catch (Exception e) { out.append("  family=unreadable(").append(e.getClass().getSimpleName()).append(')'); }
            out.append('\n');
        }

        out.append("\n[MENU AUDIO AND ALL BGM TRACKS]\n");
        Set<String> audioPaths = new java.util.TreeSet<>(MENU_AUDIO);
        for (String path : resources.list()) {
            if (path.startsWith("bgm/") && ResourcePaths.isAudio(path)) audioPaths.add(path);
        }
        for (String path : audioPaths) {
            Optional<byte[]> data = resources.read(path);
            if (data.isEmpty()) { out.append("MISSING  ").append(path).append('\n'); continue; }
            byte[] bytes = data.get();
            OggInfo info = oggInfo(bytes);
            out.append("FOUND    ").append(path).append("  bytes=").append(bytes.length);
            if (info.valid()) {
                out.append("  vorbis=yes  channels=").append(info.channels())
                        .append("  sampleRate=").append(info.sampleRate())
                        .append("  duration≈").append(String.format(Locale.ROOT, "%.2f", info.durationSeconds())).append("s");
            } else out.append("  vorbis=not-confirmed");
            List<String> tags = audioTags(bytes);
            if (!tags.isEmpty()) out.append("  tags=").append(String.join("; ", tags));
            out.append('\n');
        }

        out.append("\n[COMPILED MENU SCRIPT STRINGS — NOT DECOMPILED]\n");
        out.append("These are printable string constants only. They are useful for cross-checking identifiers,\n")
                .append("but do not preserve Ren'Py screen control flow or exact ATL keyframe timings.\n");
        for (String path : MENU_SCRIPTS) {
            Optional<byte[]> data = resources.read(path);
            if (data.isEmpty()) continue;
            List<String> matches = interestingStrings(data.get());
            out.append("-- ").append(path).append(" (bytes=").append(data.get().length)
                    .append(", matching constants=").append(matches.size()).append(") --\n");
            for (String value : matches) out.append("  ").append(value).append('\n');
        }
        out.append("\n[INTERPRETATION LIMIT]\n")
                .append("Exact original screen placement, screen transitions and ATL timing must be checked against a readable\n")
                .append("source/decompilation or an in-game capture. This report deliberately does not invent these values.\n");
        return out.toString();
    }

    public static void write(ResourceProvider resources, Path file) throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(file, inspect(resources), StandardCharsets.UTF_8);
    }

    private record ImageMeta(int width, int height, String alphaBounds) {}

    private static ImageMeta imageMeta(byte[] bytes) {
        try {
            var image = javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) return null;
            int minX = image.getWidth(), minY = image.getHeight(), maxX = -1, maxY = -1;
            if (image.getColorModel().hasAlpha()) {
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    if (((image.getRGB(x, y) >>> 24) & 255) > 16) {
                        if (x < minX) minX = x;
                        if (y < minY) minY = y;
                        if (x > maxX) maxX = x;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            String bounds = maxX < minX ? "empty" : minX + "," + minY + " " + (maxX - minX + 1) + "x" + (maxY - minY + 1);
            ImageMeta meta = new ImageMeta(image.getWidth(), image.getHeight(), image.getColorModel().hasAlpha() ? bounds : null);
            image.flush();
            return meta;
        } catch (IOException ignored) { return null; }
    }

    private static String signature(byte[] bytes) {
        if (ImageCodec.isPng(bytes)) return "PNG";
        if (bytes.length > 3 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216) return "JPEG";
        if (bytes.length > 4 && bytes[0] == 'O' && bytes[1] == 'g' && bytes[2] == 'g' && bytes[3] == 'S') return "OGG";
        return bytes.length >= 4 ? String.format(Locale.ROOT, "%02X%02X%02X%02X", bytes[0] & 255, bytes[1] & 255, bytes[2] & 255, bytes[3] & 255) : "short";
    }

    private static List<String> audioTags(byte[] bytes) {
        List<String> tags = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        for (byte raw : bytes) {
            int c = raw & 255;
            if (c >= 32 && c <= 126) { if (run.length() < 1024) run.append((char) c); }
            else {
                String value = run.toString().trim();
                String upper = value.toUpperCase(Locale.ROOT);
                if (upper.startsWith("TITLE=") || upper.startsWith("ARTIST=") || upper.startsWith("ALBUM=")
                        || upper.startsWith("COMMENT=") || upper.startsWith("TRACKNUMBER=")) tags.add(value);
                run.setLength(0);
            }
        }
        String value = run.toString().trim();
        String upper = value.toUpperCase(Locale.ROOT);
        if (upper.startsWith("TITLE=") || upper.startsWith("ARTIST=") || upper.startsWith("ALBUM=")
                || upper.startsWith("COMMENT=") || upper.startsWith("TRACKNUMBER=")) tags.add(value);
        return tags.stream().distinct().limit(8).toList();
    }

    private record OggInfo(boolean valid, int channels, int sampleRate, long granule) {
        double durationSeconds() { return sampleRate <= 0 || granule < 0 ? 0 : granule / (double) sampleRate; }
    }

    /** Минимальный read-only анализ Ogg page header: подтверждает Vorbis rate и duration по последней granule position. */
    private static OggInfo oggInfo(byte[] bytes) {
        int rate = 0, channels = 0;
        long lastGranule = -1;
        for (int i = 0; i + 27 <= bytes.length; i++) {
            if (bytes[i] != 'O' || bytes[i + 1] != 'g' || bytes[i + 2] != 'g' || bytes[i + 3] != 'S') continue;
            int segments = bytes[i + 26] & 255;
            if (i + 27 + segments > bytes.length) continue;
            int payload = i + 27 + segments;
            if (payload + 16 <= bytes.length && bytes[payload] == 1
                    && bytes[payload + 1] == 'v' && bytes[payload + 2] == 'o'
                    && bytes[payload + 3] == 'r' && bytes[payload + 4] == 'b' && bytes[payload + 5] == 'i'
                    && bytes[payload + 6] == 's') {
                channels = bytes[payload + 11] & 255;
                rate = le32(bytes, payload + 12);
            }
            long granule = le64(bytes, i + 6);
            if (granule >= 0) lastGranule = Math.max(lastGranule, granule);
        }
        return new OggInfo(rate > 0 && channels > 0 && lastGranule >= 0, channels, rate, lastGranule);
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 255) | ((b[p + 1] & 255) << 8) | ((b[p + 2] & 255) << 16) | ((b[p + 3] & 255) << 24);
    }
    private static long le64(byte[] b, int p) {
        long value = 0;
        for (int i = 0; i < 8; i++) value |= (long) (b[p + i] & 255) << (i * 8);
        return value;
    }

    /** Извлекает только печатные ASCII строки и оставляет относящиеся к меню/анимации. */
    private static List<String> interestingStrings(byte[] bytes) {
        Set<String> result = new LinkedHashSet<>();
        StringBuilder run = new StringBuilder();
        for (byte raw : bytes) {
            int c = raw & 255;
            if (c >= 32 && c <= 126) {
                if (run.length() < 512) run.append((char) c);
            } else {
                collectString(result, run);
            }
        }
        collectString(result, run);
        return result.stream().limit(400).toList();
    }

    private static void collectString(Set<String> result, StringBuilder run) {
        if (run.length() >= 4) {
            String s = run.toString().trim();
            String lower = s.toLowerCase(Locale.ROOT);
            if (lower.contains("menu") || lower.contains("logo") || lower.contains("particle")
                    || lower.contains("menu_art") || lower.contains("menu_bg") || lower.contains("main_menu")
                    || lower.contains("linear") || lower.contains("ease") || lower.contains("repeat")
                    || lower.contains("pause") || lower.contains("transition") || lower.contains("hover")
                    || lower.contains("select") || lower.contains("background") || lower.contains("music")) {
                result.add(s);
            }
        }
        run.setLength(0);
    }

    /** Командная строка: MenuResourceInspector <папка установки или game/> [out.txt]. */
    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("usage: MenuResourceInspector <install dir or game dir> [out.txt]");
            System.exit(2);
        }
        DDLCResourceLoader.Result opened = DDLCResourceLoader.open(Path.of(args[0]), null, null);
        try {
            opened.notes().forEach(System.err::println);
            Path out = args.length > 1 ? Path.of(args[1]) : Path.of("menu-resource-analysis.txt");
            write(opened.provider(), out);
            System.out.println("Menu resource analysis written: " + out.toAbsolutePath());
        } finally { opened.provider().close(); }
    }

    private MenuResourceInspector() {}
}
