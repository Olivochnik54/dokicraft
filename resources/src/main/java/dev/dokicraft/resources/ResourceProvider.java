package dev.dokicraft.resources;

import java.util.Collection;
import java.util.Optional;

/** Источник ресурсов (папка, RPA-архив, память). Пути — с «/», регистр не важен. */
public interface ResourceProvider extends AutoCloseable {
    String id();
    Optional<byte[]> read(String path);
    boolean exists(String path);
    /** Все пути (в нормализованном виде, в нижнем регистре). */
    Collection<String> list();
    @Override default void close() {}
}
