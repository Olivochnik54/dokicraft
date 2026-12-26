package dev.dokicraft.resources;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Текстовый отчёт о содержимом подключённых архивов и папок: что реально лежит в локальной копии игры.
 * Нужен, чтобы подбирать пути для menu-theme.json по факту, а не по догадкам.
 * Отчёт содержит только ИМЕНА файлов — сами ресурсы никуда не копируются.
 */
public final class ResourceIndexReport {
    private static final List<String> KEYWORDS = List.of("menu", "gui", "logo", "title", "button", "overlay", "main", "splash", "bg", "font");

    public static String build(CompositeProvider comp) {
        StringBuilder sb = new StringBuilder("DokiCraft resource index\n========================\n");
        int providers = 0;
        for (ResourceProvider p : comp.providers()) {
            if (p.id().equals("sample")) continue;               // встроенные тестовые ресурсы не интересны
            providers++;
            List<String> paths = new ArrayList<>(p.list()); Collections.sort(paths);
            sb.append("\n== ").append(p.id()).append(" — ").append(paths.size()).append(" files ==\n");

            TreeMap<String, Integer> byDir = new TreeMap<>(), byExt = new TreeMap<>();
            for (String path : paths) {
                int slash = path.indexOf('/');
                byDir.merge(slash < 0 ? "(root)" : path.substring(0, slash), 1, Integer::sum);
                String ext = ResourcePaths.extension(path);
                byExt.merge(ext.isEmpty() ? "(none)" : ext, 1, Integer::sum);
            }
            sb.append("Top-level folders: ");  byDir.forEach((k, v) -> sb.append(k).append(" (").append(v).append(")  ")); sb.append('\n');
            sb.append("Extensions: ");          byExt.forEach((k, v) -> sb.append(k).append(" (").append(v).append(")  ")); sb.append('\n');

            List<String> fonts = new ArrayList<>(), hits = new ArrayList<>();
            for (String path : paths) {
                String ext = ResourcePaths.extension(path);
                if (ext.equals("ttf") || ext.equals("otf") || ext.equals("woff")) fonts.add(path);
                else if (ResourcePaths.isImage(path)) { for (String k : KEYWORDS) if (path.contains(k)) { hits.add(path); break; } }
            }
            sb.append("\nFonts (").append(fonts.size()).append("):\n"); fonts.forEach(f -> sb.append("  ").append(f).append('\n'));
            sb.append("\nImages whose path contains one of ").append(KEYWORDS).append(" (").append(hits.size()).append("):\n");
            hits.forEach(h -> sb.append("  ").append(h).append('\n'));
            sb.append("\nAll files:\n");
            paths.forEach(f -> sb.append("  ").append(f).append('\n'));
        }
        if (providers == 0) sb.append("\n(no local game files are connected — set ddlcPath in config/dokicraft.json)\n");
        return sb.toString();
    }

    public static void write(CompositeProvider comp, Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, build(comp), StandardCharsets.UTF_8);
    }

    /** Командная строка: ResourceIndexReport <папка установки или game/> [выходной файл]. */
    public static void main(String[] args) throws IOException {
        if (args.length < 1) { System.err.println("usage: ResourceIndexReport <install dir or game dir> [out.txt]"); System.exit(2); }
        DDLCResourceLoader.Result r = DDLCResourceLoader.open(Paths.get(args[0]), null, null);
        r.notes().forEach(System.err::println);
        String report = build(r.provider());
        if (args.length > 1) Files.writeString(Paths.get(args[1]), report, StandardCharsets.UTF_8); else System.out.println(report);
        r.provider().close();
    }
    private ResourceIndexReport() {}
}
