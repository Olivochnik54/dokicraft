package dev.dokicraft.resources;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Подключение ЛОКАЛЬНОЙ копии игры пользователя. Моду не нужны и не передаются оригинальные файлы:
 * архивы читаются прямо из установленной игры на компьютере игрока, в JAR ничего не вшито.
 *
 * Порядок приоритета: пользовательский пакет (packDir) → loose-файлы game/ → *.rpa из game/ → резервный провайдер.
 */
public final class DDLCResourceLoader {
    public record Result(CompositeProvider provider, List<String> notes, boolean ddlcFound,
                         Path gameDir, boolean validRpaFound) {
        public Result(CompositeProvider provider, List<String> notes, boolean ddlcFound, Path gameDir) {
            this(provider, notes, ddlcFound, gameDir, false);
        }
        public Result(CompositeProvider provider, List<String> notes, boolean ddlcFound) {
            this(provider, notes, ddlcFound, null, false);
        }
    }

    /** Типичные места установки (Steam / ручная распаковка). Пользователь может указать путь в config/dokicraft.json. */
    public static List<Path> candidateInstallDirs() {
        List<Path> c = new ArrayList<>();
        String home = System.getProperty("user.home", ".");
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String game = "Doki Doki Literature Club";
        if (os.contains("win")) {
            for (String root : new String[]{"C:\\Program Files (x86)\\Steam", "C:\\Program Files\\Steam", "D:\\SteamLibrary", "D:\\Steam"})
                c.add(Paths.get(root, "steamapps", "common", game));
        } else if (os.contains("mac")) {
            c.add(Paths.get(home, "Library", "Application Support", "Steam", "steamapps", "common", game));
        } else {
            c.add(Paths.get(home, ".steam", "steam", "steamapps", "common", game));
            c.add(Paths.get(home, ".local", "share", "Steam", "steamapps", "common", game));
        }
        return c;
    }

    /** Находит каталог game/ внутри папки установки (или принимает сам game/). */
    public static Optional<Path> findGameDir(Path installOrGame) {
        if (installOrGame == null || !Files.isDirectory(installOrGame)) return Optional.empty();
        Path game = installOrGame.getFileName() != null && installOrGame.getFileName().toString().equalsIgnoreCase("game")
                ? installOrGame : installOrGame.resolve("game");
        if (Files.isDirectory(game) && hasContent(game)) return Optional.of(game);
        // macOS: DDLC-mac.app/Contents/Resources/autorun/game
        try (Stream<Path> s = Files.walk(installOrGame, 6)) {
            return s.filter(p -> Files.isDirectory(p) && p.getFileName().toString().equalsIgnoreCase("game") && hasContent(p)).findFirst();
        } catch (IOException e) { return Optional.empty(); }
    }

    private static boolean hasContent(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.anyMatch(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".rpa")
                    || Files.isDirectory(p) && p.getFileName().toString().equalsIgnoreCase("images"));
        } catch (IOException e) { return false; }
    }

    public static Result open(Path userConfiguredPath, Path packDir, ResourceProvider fallback) {
        CompositeProvider comp = new CompositeProvider();
        List<String> notes = new ArrayList<>();
        boolean found = false;
        boolean validRpaFound = false;

        if (packDir != null && Files.isDirectory(packDir)) {
            try { comp.add(new DirectoryProvider(packDir)); notes.add("Пакет: " + packDir); }
            catch (IOException e) { notes.add("Не удалось прочитать пакет " + packDir + ": " + e.getMessage()); }
        }

        List<Path> tries = new ArrayList<>();
        if (userConfiguredPath != null) tries.add(userConfiguredPath);
        else tries.addAll(candidateInstallDirs());

        Optional<Path> game = Optional.empty();
        for (Path t : tries) { game = findGameDir(t); if (game.isPresent()) break; }

        if (game.isPresent()) {
            Path g = game.get();
            try {
                comp.add(new DirectoryProvider(g));
                List<Path> rpas;
                try (Stream<Path> s = Files.list(g)) {
                    rpas = s.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".rpa")).sorted().toList();
                }
                // Translation / mod archives (rus.rpa, mod.rpa, zzz_patch.rpa ...) must override the stock DDLC archives
                // path-for-path, so they are mounted first, the alphabetically last one winning, like a patch stack.
                List<Path> stock = new ArrayList<>(), extra = new ArrayList<>();
                for (Path rpa : rpas) (isStockArchive(rpa) ? stock : extra).add(rpa);
                java.util.Collections.reverse(extra);
                List<Path> ordered = new ArrayList<>(extra);
                ordered.addAll(stock);
                rpas = ordered;
                for (Path rpa : rpas) {
                    try {
                        RpaProvider rp = new RpaProvider(rpa);
                        int entryCount = rp.list().size();
                        if (entryCount > 0) {
                            comp.add(rp);
                            if (isStockArchive(rpa)) validRpaFound = true;   // a lone translation archive is not DDLC
                            notes.add("Архив: " + rpa.getFileName() + " (" + entryCount + " файлов)");
                        } else notes.add("Архив пропущен " + rpa.getFileName() + ": индекс пуст");
                    } catch (IOException | RuntimeException e) {
                        notes.add("Архив пропущен " + rpa.getFileName() + ": " + e.getMessage());
                    }
                }
                found = true;
                if (!validRpaFound) notes.add("В каталоге game/ нет ни одного читаемого RPA с ресурсами DDLC.");
                notes.add("Локальная копия игры: " + g);
            } catch (IOException e) { notes.add("Не удалось прочитать " + g + ": " + e.getMessage()); }
        } else {
            notes.add("Локальная копия игры не найдена — используются только тестовые ресурсы. Укажите путь в config/dokicraft.json (ddlcPath).");
        }
        if (fallback != null) comp.add(fallback);
        return new Result(comp, notes, found, game.orElse(null), validRpaFound);
    }

    /** The four archives shipped with DDLC 1.1.1; anything else in game/ is treated as a mod or translation. */
    static boolean isStockArchive(Path rpa) {
        String name = rpa.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.equals("audio.rpa") || name.equals("fonts.rpa") || name.equals("images.rpa") || name.equals("scripts.rpa");
    }

    /**
     * Auto-registers local image displayables from both images/ and gui/. The
     * generated aliases retain their folder context (bg room, cg y_cg2_bg1,
     * yuri oneeye2, poemgame y_sticker_1) as well as a low-priority basename
     * alias. Explicit image declarations are added later and take precedence.
     * No image bytes are copied: values always point back to the user's provider.
     */
    public static Map<List<String>, String> autoImages(ResourceProvider p) {
        Map<List<String>, String> out = new LinkedHashMap<>();
        if (p == null) return out;
        List<String> paths = new ArrayList<>(p.list());
        paths.sort(String::compareToIgnoreCase);
        for (String rawPath : paths) {
            String path = ResourcePaths.normalize(rawPath);
            // The archive also contains a small number of root-level images (for
            // example the deliberately corrupted poem title). Index those too.
            if (!ResourcePaths.isImage(path)) continue;
            int dot = path.lastIndexOf('.');
            if (dot <= path.lastIndexOf('/')) continue;
            String withoutExtension = path.substring(0, dot);
            String relative = path.startsWith("images/") ? withoutExtension.substring("images/".length())
                    : path.startsWith("gui/") ? withoutExtension.substring("gui/".length())
                    : withoutExtension;
            String[] segments = relative.split("/");
            if (segments.length == 0) continue;
            String base = segments[segments.length - 1];
            LinkedHashSet<List<String>> aliases = new LinkedHashSet<>();

            // Folder-aware name: images/bg/club.png -> "bg club"; GUI files
            // also keep an explicit gui namespace (gui/frame.png -> "gui frame").
            if (segments.length >= 2) addAlias(aliases, segments[0], base);
            if (path.startsWith("gui/")) {
                List<String> guiName = new ArrayList<>();
                guiName.add("gui");
                for (int i = 0; i < segments.length; i++) {
                    if (i == segments.length - 1) guiName.addAll(words(segments[i]));
                    else guiName.add(cleanWord(segments[i]));
                }
                aliases.add(List.copyOf(guiName));
            }
            // Full logical namespace for deeper CG/GUI folders.
            if (segments.length > 2) {
                List<String> full = new ArrayList<>();
                for (int i = 0; i < segments.length - 1; i++) full.add(cleanWord(segments[i]));
                full.addAll(words(base));
                if (!full.isEmpty()) aliases.add(List.copyOf(full));
            }
            // Preserve the basename spelling used by the original definitions.rpy.
            List<String> basename = words(base);
            if (!basename.isEmpty()) aliases.add(List.copyOf(basename));

            // Character and common CG aliases need the parent folder to avoid
            // collisions between similarly named features belonging to different girls.
            if (segments.length >= 2) {
                String parent = cleanWord(segments[segments.length - 2]);
                List<String> local = new ArrayList<>();
                if (!parent.isBlank()) local.add(parent);
                local.addAll(words(base));
                if (!local.isEmpty()) aliases.add(List.copyOf(local));
            }
            // The path alias allows image declarations written as a resource path.
            aliases.add(List.of(withoutExtension));

            for (List<String> alias : aliases) if (!alias.isEmpty()) out.putIfAbsent(alias, path);
        }
        return out;
    }

    private static void addAlias(Set<List<String>> aliases, String folder, String base) {
        List<String> words = new ArrayList<>();
        String cleanedFolder = cleanWord(folder);
        if (!cleanedFolder.isBlank()) words.add(cleanedFolder);
        words.addAll(words(base));
        if (!words.isEmpty()) aliases.add(List.copyOf(words));
    }

    private static List<String> words(String value) {
        if (value == null || value.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        for (String part : value.trim().split("\\s+")) {
            String word = cleanWord(part);
            if (!word.isBlank()) result.add(word);
        }
        return result;
    }

    private static String cleanWord(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT).replace('\\', '_');
    }

    private DDLCResourceLoader() {}
}
