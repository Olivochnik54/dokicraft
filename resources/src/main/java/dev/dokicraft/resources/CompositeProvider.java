package dev.dokicraft.resources;

import java.util.*;

/**
 * Первый провайдер, у которого есть файл, побеждает. Step 12.86: lookups are case-insensitive (all providers
 * normalise to lower case), tolerate a leading "game/", prefer translated "name_ru.ext" images, and fall back to a
 * file with the same base name anywhere in the archives (translation mods move fonts around).
 */
public final class CompositeProvider implements ResourceProvider {
    private final List<ResourceProvider> providers = new ArrayList<>();
    private Map<String, String> byFileName;
    private int indexedProviders = -1;

    public CompositeProvider add(ResourceProvider p) { providers.add(p); byFileName = null; return this; }
    public List<ResourceProvider> providers() { return providers; }
    @Override public String id() { return "composite"; }

    @Override public Optional<byte[]> read(String path) {
        String actual = resolve(path);
        if (actual == null) return Optional.empty();
        for (ResourceProvider p : providers) { Optional<byte[]> r = p.read(actual); if (r.isPresent()) return r; }
        return Optional.empty();
    }
    @Override public boolean exists(String path) { return resolve(path) != null; }

    private boolean has(String normalized) {
        for (ResourceProvider p : providers) if (p.exists(normalized)) return true;
        return false;
    }

    /** The real path that satisfies a request, or null. */
    public String resolve(String path) {
        String n = ResourcePaths.normalize(path);
        if (n.isEmpty()) return null;
        if (ResourcePaths.isImage(n)) {                       // Russian packs ship "name_ru.png" next to "name.png"
            int dot = n.lastIndexOf('.');
            if (dot > 0 && !n.substring(0, dot).endsWith("_ru")) {
                String translated = n.substring(0, dot) + "_ru" + n.substring(dot);
                if (has(translated)) return translated;
            }
        }
        if (has(n)) return n;
        if (n.startsWith("game/") && has(n.substring(5))) return n.substring(5);
        if (has("game/" + n)) return "game/" + n;
        if (n.contains("/font") || n.endsWith(".ttf") || n.endsWith(".otf")) {   // fonts: same file name anywhere
            String found = fileNameIndex().get(n.substring(n.lastIndexOf('/') + 1));
            if (found != null) return found;
        }
        return null;
    }

    private Map<String, String> fileNameIndex() {
        if (byFileName == null || indexedProviders != providers.size()) {
            Map<String, String> m = new HashMap<>();
            for (ResourceProvider p : providers)
                for (String entry : p.list()) {
                    String lower = entry.toLowerCase(Locale.ROOT);
                    if (lower.endsWith(".ttf") || lower.endsWith(".otf"))
                        m.putIfAbsent(lower.substring(lower.lastIndexOf('/') + 1), lower);
                }
            byFileName = m; indexedProviders = providers.size();
        }
        return byFileName;
    }

    @Override public Collection<String> list() {
        Set<String> all = new LinkedHashSet<>();
        for (ResourceProvider p : providers) all.addAll(p.list());
        return all;
    }
    @Override public void close() { for (ResourceProvider p : providers) p.close(); }
}
