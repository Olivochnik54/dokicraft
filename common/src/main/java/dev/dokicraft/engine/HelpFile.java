package dev.dokicraft.engine;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

final class HelpFile {
    private static final int MAX_PARENTS = 6;

    static Optional<Path> find(Path gameDir) {
        Path dir = gameDir == null ? null : gameDir.toAbsolutePath().normalize().getParent();
        for (int i = 0; i < MAX_PARENTS && dir != null; i++, dir = dir.getParent()) {
            Path readme = dir.resolve("README.html");
            if (Files.isRegularFile(readme)) return Optional.of(readme);
            Path name = dir.getFileName();
            if (name != null && !List.of("autorun", "Resources", "Contents", "DDLC.app").contains(name.toString())) break;
        }
        return Optional.empty();
    }

    static void open(Path file, Consumer<String> log) {
        Thread thread = new Thread(() -> browse(file, log), "dokicraft-help");
        thread.setDaemon(true);
        thread.start();
    }

    private static void browse(Path file, Consumer<String> log) {
        try {
            if (!GraphicsEnvironment.isHeadless() && Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(file.toUri());
                return;
            }
        } catch (IOException | RuntimeException e) {
            log.accept("[help] desktop browse failed: " + e.getMessage());
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String target = file.toAbsolutePath().toString();
        List<String> command = os.contains("win") ? List.of("rundll32", "url.dll,FileProtocolHandler", target)
                : os.contains("mac") ? List.of("open", target) : List.of("xdg-open", target);
        try {
            new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            log.accept("[help] cannot open " + target + ": " + e.getMessage());
        }
    }

    private HelpFile() {}
}
