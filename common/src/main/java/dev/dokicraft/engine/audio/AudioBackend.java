package dev.dokicraft.engine.audio;

/** Платформенный вывод звука. Fabric-реализация — OpenAL + STB Vorbis; тесты используют NullAudioBackend. */
public interface AudioBackend extends AutoCloseable {
    /** Запустить поток. ext — расширение файла (ogg/wav/...). */
    void start(String channel, byte[] data, String ext, boolean loop, float gain);
    /** Starts at an offset in seconds. Backends without seeking support may ignore the offset. */
    default void start(String channel, byte[] data, String ext, boolean loop, float gain, double startAtSeconds) {
        start(channel, data, ext, loop, gain);
        if (startAtSeconds > 0) seek(channel, startAtSeconds);
    }
    /** Current decoder position in seconds, or null when the backend cannot report it. */
    default Double getPositionSeconds(String channel) { return null; }
    /** Seeks an active channel when supported by the backend. */
    default void seek(String channel, double positionSeconds) { }
    /** Pauses an active channel without releasing its source or decoder state. */
    default void pause(String channel) { }
    /** Resumes a channel previously paused with {@link #pause(String)}. */
    default void resume(String channel) { }
    /** True when a channel has a retained source in the paused state. */
    default boolean isPaused(String channel) { return false; }
    void setGain(String channel, float gain);
    /** Playback rate/pitch multiplier; 1.0 is normal speed. */
    default void setPitch(String channel, float pitch) { }
    void stop(String channel);
    boolean isPlaying(String channel);
    @Override default void close() {}
}
