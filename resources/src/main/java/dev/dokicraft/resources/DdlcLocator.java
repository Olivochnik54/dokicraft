package dev.dokicraft.resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;

public final class DdlcLocator {
    private static final List<String> LAYOUTS = List.of(
            "game", "", "DDLC.app/Contents/Resources/autorun/game", "Contents/Resources/autorun/game");

    public static boolean isGameDir(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return false;
        if (Files.isRegularFile(dir.resolve("script-ch0.rpyc")) || Files.isRegularFile(dir.resolve("script-ch0.rpy")))
            return true;
        Path scripts = dir.resolve("scripts.rpa");
        if (!Files.isRegularFile(scripts)) return false;
        try {
            return !new RpaProvider(scripts).list().isEmpty();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static Optional<Path> resolve(Path selected) {
        if (selected == null) return Optional.empty();
        for (String layout : LAYOUTS) {
            Path candidate = layout.isEmpty() ? selected : selected.resolve(layout);
            if (isGameDir(candidate)) return Optional.of(candidate.toAbsolutePath().normalize());
        }
        return Optional.empty();
    }

    public static Optional<Path> autoDetect() {
        for (Path candidate : DDLCResourceLoader.candidateInstallDirs()) {
            Optional<Path> found = resolve(candidate);
            if (found.isPresent()) return found;
        }
        return Optional.empty();
    }

    public static Optional<Path> configured(String path) {
        if (path == null || path.isBlank()) return Optional.empty();
        try {
            return resolve(Paths.get(path.trim()));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private DdlcLocator() {}
}
