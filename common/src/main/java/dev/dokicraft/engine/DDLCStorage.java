package dev.dokicraft.engine;

import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.renpy.RenPyException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Сохранения (слоты), persistent и настройки — JSON-файлы в каталоге данных мода. */
public final class DDLCStorage {
    public static final int VERSION = 1;
    public static final int SLOTS = 54;

    public record SaveData(int version, long time, String title, int nodeId, List<Integer> stack,
                           Map<String, Object> vars, List<Object> scene, Map<String, Object> music) {}

    private final Path dir;

    public DDLCStorage(Path dir) { this.dir = dir; }
    public Path dir() { return dir; }

    private Path slotFile(int slot) { return dir.resolve("saves").resolve("slot-" + slot + ".json"); }

    public void writeSlot(int slot, SaveData d) throws IOException {
        writeSaveData(slotFile(slot), d);
    }

    /** Scene thumbnail (256x144 PNG) stored beside slot-N.json as slot-N.png. */
    private Path thumbnailFile(int slot) { return dir.resolve("saves").resolve("slot-" + slot + ".png"); }

    public void writeThumbnail(int slot, byte[] png) throws IOException {
        if (png == null || png.length == 0) { Files.deleteIfExists(thumbnailFile(slot)); return; }
        Files.createDirectories(thumbnailFile(slot).getParent());
        Path tmp = thumbnailFile(slot).resolveSibling("slot-" + slot + ".png.tmp");
        Files.write(tmp, png);
        Files.move(tmp, thumbnailFile(slot), StandardCopyOption.REPLACE_EXISTING);
    }

    public Optional<byte[]> readThumbnail(int slot) {
        try {
            Path f = thumbnailFile(slot);
            return Files.isRegularFile(f) ? Optional.of(Files.readAllBytes(f)) : Optional.empty();
        } catch (IOException e) { return Optional.empty(); }
    }

    /** Ren'Py force_autosave() uses a private autosave file, never a user-visible manual slot. */
    public void writeAutosave(SaveData data) throws IOException {
        writeSaveData(dir.resolve("saves").resolve("autosave.json"), data);
    }

    private static void writeSaveData(Path target, SaveData d) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", (long) d.version()); m.put("time", d.time()); m.put("title", d.title()); m.put("node", (long) d.nodeId());
        List<Object> st = new ArrayList<>(); for (int i : d.stack()) st.add((long) i);
        m.put("stack", st); m.put("vars", d.vars()); m.put("scene", d.scene()); m.put("music", d.music());
        atomicWrite(target, Json.write(m));
    }

    /**
     * Returns the non-empty DokiCraft save slots using Ren'Py-style names.
     * The returned names are stable identifiers ("slot-1", "slot-2", ...), not
     * the underlying JSON filenames. A Python regexp is applied with match-at-start
     * semantics, matching renpy.list_saved_games().
     */
    public List<Object> listSavedGames(String regexp, boolean fast) {
        java.util.regex.Pattern filter;
        java.util.regex.Pattern fileNamePattern = java.util.regex.Pattern.compile("slot-(\\d+)\\.json");
        try {
            filter = regexp == null ? null : java.util.regex.Pattern.compile(regexp);
        } catch (java.util.regex.PatternSyntaxException e) {
            throw new RenPyException("re.error: invalid save-slot regular expression: " + e.getMessage());
        }

        List<String> names = new ArrayList<>();
        Path savesDirectory = dir.resolve("saves");
        if (!Files.isDirectory(savesDirectory)) return new ArrayList<>();
        try (var files = Files.list(savesDirectory)) {
            files.forEach(path -> {
                java.util.regex.Matcher matcher = fileNamePattern.matcher(path.getFileName().toString());
                if (!matcher.matches()) return;
                int slot;
                try { slot = Integer.parseInt(matcher.group(1)); }
                catch (NumberFormatException ignored) { return; }
                if (slot <= 0 || readSlot(slot).isEmpty()) return;
                String name = "slot-" + slot;
                if (filter != null && !filter.matcher(name).lookingAt()) return;
                names.add(name);
            });
        } catch (IOException e) {
            throw new RenPyException("renpy.list_saved_games() could not scan the saves directory: " + e.getMessage());
        }
        // Ren'Py returns slot names in string order.
        Collections.sort(names);

        if (fast) return new ArrayList<>(names);

        List<Object> rows = new ArrayList<>();
        for (String name : names) {
            int slot = Integer.parseInt(name.substring("slot-".length()));
            SaveData data = readSlot(slot).orElse(null);
            if (data == null) continue;
            double mtimeSeconds;
            try {
                mtimeSeconds = Files.getLastModifiedTime(slotFile(slot)).toMillis() / 1000.0;
            } catch (IOException e) {
                mtimeSeconds = data.time() / 1000.0;
            }
            // Ren'Py returns (slot, extra_info, screenshot, mtime). We do not yet
            // persist screenshots, so the third element is the Python None value.
            List<Object> row = new ArrayList<>(4);
            row.add(name);
            row.add(data.title() == null ? "" : data.title());
            row.add(null);
            row.add(mtimeSeconds);
            rows.add(row);
        }
        return rows;
    }

    /**
     * Deletes one DokiCraft slot by the Ren'Py identifier returned from list_saved_games(),
     * for example "slot-1". Numeric identifiers and the physical "slot-1.json" form are
     * accepted for compatibility. No arbitrary path is ever resolved from script input.
     * @return the numeric slot that was addressed
     */
    public int unlinkSave(String requestedName) {
        if (requestedName == null)
            throw new RenPyException("TypeError: renpy.unlink_save() save name must not be None");
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?:slot-)?([0-9]+)(?:\\.json)?")
                .matcher(requestedName.trim());
        if (!matcher.matches())
            throw new RenPyException("ValueError: invalid DokiCraft save name: " + requestedName);
        final int slot;
        try { slot = Integer.parseInt(matcher.group(1)); }
        catch (NumberFormatException e) {
            throw new RenPyException("ValueError: invalid DokiCraft save slot: " + requestedName);
        }
        if (slot <= 0) throw new RenPyException("ValueError: save slot must be positive");
        Path savesDirectory = dir.resolve("saves").toAbsolutePath().normalize();
        Path target = slotFile(slot).toAbsolutePath().normalize();
        if (!target.startsWith(savesDirectory))
            throw new RenPyException("ValueError: invalid DokiCraft save path");
        try {
            Files.deleteIfExists(target);
            Files.deleteIfExists(thumbnailFile(slot));
            return slot;
        } catch (IOException e) {
            throw new RenPyException("IOError: could not unlink save '" + requestedName + "': " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public Optional<SaveData> readSlot(int slot) {
        Path f = slotFile(slot);
        if (!Files.isRegularFile(f)) return Optional.empty();
        try {
            Map<String, Object> m = Json.parseObject(Files.readString(f, StandardCharsets.UTF_8));
            List<Integer> stack = new ArrayList<>(); for (Object o : (List<Object>) m.get("stack")) stack.add(((Long) o).intValue());
            return Optional.of(new SaveData(((Long) m.get("version")).intValue(), (Long) m.get("time"), (String) m.get("title"),
                    ((Long) m.get("node")).intValue(), stack, (Map<String, Object>) m.get("vars"),
                    (List<Object>) m.get("scene"), (Map<String, Object>) m.get("music")));
        } catch (IOException | RuntimeException e) { return Optional.empty(); }
    }

    /** Ren'Py persistent state belongs beside DokiCraft's save slots, not beside the mod config. */
    private Path persistentFile() { return dir.resolve("saves").resolve("persistent.json"); }
    /** First-run marker mirrors Ren'Py's loadable("firstrun") check, but stays inside DokiCraft. */
    private Path firstRunMarker() { return dir.resolve("saves").resolve("firstrun"); }
    public Path firstRunMarkerPath() { return firstRunMarker().toAbsolutePath().normalize(); }

    /** Reads the marker only when the physical saves/firstrun file exists. */
    public byte[] readFirstRunMarker() throws IOException {
        Path marker = firstRunMarker();
        return Files.isRegularFile(marker) ? Files.readAllBytes(marker) : null;
    }
    /** Read compatibility for builds which stored this file in the old data-directory root. */
    private Path legacyPersistentFile() { return dir.resolve("persistent.json"); }

    /**
     * Whether DokiCraft has committed persistent state at least once. The legacy file counts too,
     * so upgrading from earlier builds does not unexpectedly reseed deleted character files.
     */
    public boolean isFirstRunComplete() {
        return Files.isRegularFile(firstRunMarker())
                || Files.isRegularFile(persistentFile())
                || Files.isRegularFile(legacyPersistentFile());
    }

    /** Ren'Py's loadable("firstrun") is strictly a physical-file existence check. */
    public boolean isFirstRunMarkerPresent() { return Files.isRegularFile(firstRunMarker()); }

    private void writeFirstRunMarker() throws IOException {
        Path marker = firstRunMarker();
        Files.createDirectories(marker.getParent());
        if (!Files.exists(marker)) {
            Files.writeString(marker, "DokiCraft persistent state initialized\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        }
    }

    public void savePersistent(Map<String, Object> p) throws IOException {
        atomicWrite(persistentFile(), Json.write(p));
        // Match DDLC's first-run lifecycle: once persistent state is committed, `firstrun`
        // becomes loadable. Keep it in the saves folder so factory reset is user-accessible.
        writeFirstRunMarker();
    }

    /** Removes DokiCraft persistent state (including the legacy pre-saves location). */
    public void unlinkPersistent() throws IOException {
        Files.deleteIfExists(persistentFile());
        Files.deleteIfExists(legacyPersistentFile());
    }

    public Map<String, Object> loadPersistent() {
        Path current = persistentFile();
        Path source = Files.isRegularFile(current) ? current : legacyPersistentFile();
        try {
            return Files.isRegularFile(source)
                    ? Json.parseObject(Files.readString(source, StandardCharsets.UTF_8))
                    : new LinkedHashMap<>();
        } catch (IOException | RuntimeException e) {
            return new LinkedHashMap<>();
        }
    }

    public void saveSettings(VnSettings s) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("music", (double) s.musicVolume); m.put("sound", (double) s.soundVolume); m.put("cps", (long) s.cps);
        m.put("autoForward", (double) s.autoForwardTime);
        m.put("skipUnseen", s.skipUnseen);
        m.put("skipAfterChoices", s.skipAfterChoices);
        m.put("muteAll", s.muteAll);
        atomicWrite(dir.resolve("settings.json"), Json.write(m));
    }
    public void loadSettings(VnSettings s) {
        try {
            Path f = dir.resolve("settings.json");
            if (!Files.isRegularFile(f)) return;
            Map<String, Object> m = Json.parseObject(Files.readString(f, StandardCharsets.UTF_8));
            if (m.get("music") instanceof Number n) s.musicVolume = clamp(n.floatValue());
            if (m.get("sound") instanceof Number n) s.soundVolume = clamp(n.floatValue());
            if (m.get("cps") instanceof Number n) s.cps = Math.max(0, Math.min(VnSettings.CPS_MAX, n.intValue()));
            if (m.get("autoForward") instanceof Number n) s.autoForwardTime = Math.max(
                    VnSettings.AUTO_FORWARD_MIN, Math.min(VnSettings.AUTO_FORWARD_MAX, n.floatValue()));
            if (m.get("skipUnseen") instanceof Boolean b) s.skipUnseen = b;
            if (m.get("skipAfterChoices") instanceof Boolean b) s.skipAfterChoices = b;
            if (m.get("muteAll") instanceof Boolean b) s.muteAll = b;
        } catch (IOException | RuntimeException ignored) { }
    }
    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }

    private static void atomicWrite(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException e) { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING); }
    }
}
