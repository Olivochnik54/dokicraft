package dev.dokicraft.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.LinkedHashMap;
import java.util.Map;

public record DokiConfig(String ddlcPath, String startLabel, int virtualWidth, int virtualHeight, int rpycSlot) {
    public DokiConfig(String ddlcPath, String startLabel, int virtualWidth, int virtualHeight) {
        this(ddlcPath, startLabel, virtualWidth, virtualHeight, 2);
    }

    public DokiConfig {
        if (rpycSlot != 1 && rpycSlot != 2) rpycSlot = 2;
        if (startLabel == null || startLabel.isBlank()) startLabel = "start";
    }
    public static DokiConfig load(Path file) {
        try {
            if (Files.isRegularFile(file)) {
                Map<String, Object> m = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
                DokiConfig loaded = new DokiConfig(str(m, "ddlcPath", ""), str(m, "startLabel", "start"),
                        num(m, "virtualWidth", 1280), num(m, "virtualHeight", 720), slot(m, "rpycSlot", 2));
                if (m.containsKey("packPath")) loaded.save(file);
                return loaded;
            }
            DokiConfig created = new DokiConfig("", "start", 1280, 720);
            created.save(file);
            return created;
        } catch (IOException | RuntimeException e) { return new DokiConfig("", "start", 1280, 720); }
    }
    public void save(Path file) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Map<String, Object> merged = new LinkedHashMap<>();
        if (Files.isRegularFile(file) && isReadable(file))
            merged.putAll(Json.parseObject(Files.readString(file, StandardCharsets.UTF_8)));
        merged.remove("packPath");
        merged.putAll(toMap());
        Files.writeString(file, Json.writePretty(merged), StandardCharsets.UTF_8);
    }
    public static boolean isReadable(Path file) {
        if (!Files.isRegularFile(file)) return true;
        try {
            Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            return true;
        } catch (IOException | RuntimeException e) { return false; }
    }
    public DokiConfig withDdlcPath(String path) {
        return new DokiConfig(path == null ? "" : path, startLabel, virtualWidth, virtualHeight, rpycSlot);
    }
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ddlcPath", ddlcPath); m.put("startLabel", startLabel);
        m.put("virtualWidth", (long) virtualWidth); m.put("virtualHeight", (long) virtualHeight); m.put("rpycSlot", (long) rpycSlot);
        return m;
    }
    private static String str(Map<String, Object> m, String k, String d) { return m.get(k) instanceof String s ? s : d; }
    private static int num(Map<String, Object> m, String k, int d) { return m.get(k) instanceof Number n ? n.intValue() : d; }
    private static int slot(Map<String, Object> m, String k, int d) { int value = num(m, k, d); return value == 1 || value == 2 ? value : d; }
}
