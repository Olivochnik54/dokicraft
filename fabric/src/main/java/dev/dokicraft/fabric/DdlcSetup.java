package dev.dokicraft.fabric;

import dev.dokicraft.engine.DokiConfig;
import dev.dokicraft.resources.DdlcLocator;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

final class DdlcSetup {
    static Optional<Path> locate(Path configFile) {
        DokiConfig config = DokiConfig.load(configFile);
        Optional<Path> chosen = DdlcLocator.configured(config.ddlcPath());
        if (chosen.isPresent()) return chosen;
        Optional<Path> detected = DdlcLocator.autoDetect();
        if (detected.isPresent() && config.ddlcPath().isBlank() && DokiConfig.isReadable(configFile)) {
            try {
                config.withDdlcPath(detected.get().toString()).save(configFile);
            } catch (IOException e) {
                return detected;
            }
        }
        return detected;
    }

    static DokiConfig prepare(Path configFile, Logger log) {
        Optional<Path> found = locate(configFile);
        DokiConfig config = DokiConfig.load(configFile);
        if (!config.ddlcPath().isBlank() && DdlcLocator.configured(config.ddlcPath()).isEmpty())
            log.warn("No DDLC files in the configured folder {}", config.ddlcPath());
        return found.map(path -> config.withDdlcPath(path.toString())).orElse(config);
    }

    static boolean save(Path configFile, DokiConfig config, Logger log) {
        try {
            config.save(configFile);
            return true;
        } catch (IOException e) {
            log.error("Cannot save {}", configFile, e);
            return false;
        }
    }

    private DdlcSetup() {}
}
