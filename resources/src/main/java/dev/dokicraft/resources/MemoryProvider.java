package dev.dokicraft.resources;

import java.util.*;

/** Ресурсы в памяти (тестовая игра, юнит-тесты). */
public class MemoryProvider implements ResourceProvider {
    private final String id;
    private final Map<String, byte[]> files = new LinkedHashMap<>();
    public MemoryProvider(String id) { this.id = id; }
    public MemoryProvider put(String path, byte[] data) { files.put(ResourcePaths.normalize(path), data); return this; }
    @Override public String id() { return id; }
    @Override public Optional<byte[]> read(String path) { return Optional.ofNullable(files.get(ResourcePaths.normalize(path))); }
    @Override public boolean exists(String path) { return files.containsKey(ResourcePaths.normalize(path)); }
    @Override public Collection<String> list() { return Collections.unmodifiableSet(files.keySet()); }
}
