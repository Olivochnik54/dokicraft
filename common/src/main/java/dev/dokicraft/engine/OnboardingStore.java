package dev.dokicraft.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** First-run state kept in {@code <dokicraft dir>/launcher.json}: onboarding done + default launch mode. */
public final class OnboardingStore {
    public static final String MINECRAFT = "minecraft", DDLC = "ddlc";
    private final Path file;
    private boolean done;
    private String launchMode = MINECRAFT;

    public OnboardingStore(Path dataDir) {
        this.file = dataDir.resolve("launcher.json");
        try {
            if (Files.isRegularFile(file)) {
                Map<String, Object> m = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
                done = Boolean.TRUE.equals(m.get("onboardingDone"));
                if (DDLC.equals(m.get("launchMode"))) launchMode = DDLC;
            }
        } catch (IOException | RuntimeException ignored) { /* treat an unreadable file as a first run */ }
    }

    public boolean done() { return done; }
    public String launchMode() { return launchMode; }
    public boolean launchesIntoDdlc() { return DDLC.equals(launchMode); }

    public void choose(String mode) {
        launchMode = DDLC.equals(mode) ? DDLC : MINECRAFT;
        done = true;
        try {
            Files.createDirectories(file.getParent());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("onboardingDone", Boolean.TRUE);
            m.put("launchMode", launchMode);
            Files.writeString(file, Json.writePretty(m), StandardCharsets.UTF_8);
        } catch (IOException e) { /* the choice still applies for this session */ }
    }
}
