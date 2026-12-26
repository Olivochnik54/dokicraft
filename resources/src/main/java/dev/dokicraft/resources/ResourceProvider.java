package dev.dokicraft.resources;

import java.util.Collection;
import java.util.Optional;

public interface ResourceProvider extends AutoCloseable {
    String id();
    Optional<byte[]> read(String path);
    boolean exists(String path);
    Collection<String> list();
    @Override default void close() {}
}
