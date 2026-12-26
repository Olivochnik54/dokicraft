package dev.dokicraft.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.LinkedHashMap;
import java.util.Map;

/** config/dokicraft.json: пути к локальной копии игры и к пользовательскому пакету сценариев. */
public record DokiConfig(String ddlcPath, String packPath, String startLabel, int virtualWidth, int virtualHeight, int rpycSlot) {
    /** Backwards-compatible constructor for callers that predate the RPC2 slot setting. */
    public DokiConfig(String ddlcPath, String packPath, String startLabel, int virtualWidth, int virtualHeight) {
        this(ddlcPath, packPath, startLabel, virtualWidth, virtualHeight, 2);
    }

    public DokiConfig {
        if (rpycSlot != 1 && rpycSlot != 2) rpycSlot = 2;
        if (startLabel == null || startLabel.isBlank()) startLabel = "start";
    }
    public static DokiConfig load(Path file) {
        try {
            if (Files.isRegularFile(file)) {
                Map<String, Object> m = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
                return new DokiConfig(str(m, "ddlcPath", ""), str(m, "packPath", ""), str(m, "startLabel", "start"),
                        num(m, "virtualWidth", 1280), num(m, "virtualHeight", 720), slot(m, "rpycSlot", 2));
            }
            DokiConfig d = new DokiConfig("", "", "start", 1280, 720);
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.writePretty(d.toMap()), StandardCharsets.UTF_8);
            return d;
        } catch (IOException | RuntimeException e) { return new DokiConfig("", "", "start", 1280, 720); }
    }
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ddlcPath", ddlcPath); m.put("packPath", packPath); m.put("startLabel", startLabel);
        m.put("virtualWidth", (long) virtualWidth); m.put("virtualHeight", (long) virtualHeight); m.put("rpycSlot", (long) rpycSlot);
        return m;
    }
    private static String str(Map<String, Object> m, String k, String d) { return m.get(k) instanceof String s ? s : d; }
    private static int num(Map<String, Object> m, String k, int d) { return m.get(k) instanceof Number n ? n.intValue() : d; }
    private static int slot(Map<String, Object> m, String k, int d) { int value = num(m, k, d); return value == 1 || value == 2 ? value : d; }
}
