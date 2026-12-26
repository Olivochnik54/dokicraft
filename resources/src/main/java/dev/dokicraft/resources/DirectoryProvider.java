package dev.dokicraft.resources;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/** Ресурсы из обычной папки (например, game/ локальной копии игры или пользовательский пакет). */
public final class DirectoryProvider implements ResourceProvider {
    private final Path root;
    private final Map<String, Path> index = new LinkedHashMap<>();

    public DirectoryProvider(Path root) throws IOException {
        this.root = root;
        try (Stream<Path> s = Files.walk(root)) {
            s.filter(Files::isRegularFile).forEach(p -> index.put(ResourcePaths.normalize(root.relativize(p).toString()), p));
        }
    }
    @Override public String id() { return "dir:" + root; }
    @Override public Optional<byte[]> read(String path) {
        Path p = index.get(ResourcePaths.normalize(path));
        if (p == null) return Optional.empty();
        try { return Optional.of(Files.readAllBytes(p)); } catch (IOException e) { return Optional.empty(); }
    }
    @Override public boolean exists(String path) { return index.containsKey(ResourcePaths.normalize(path)); }
    @Override public Collection<String> list() { return Collections.unmodifiableSet(index.keySet()); }
}
