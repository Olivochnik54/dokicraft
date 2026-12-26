package dev.dokicraft.engine.audio;

public interface AudioBackend extends AutoCloseable {
    void start(String channel, byte[] data, String ext, boolean loop, float gain);
    default void start(String channel, byte[] data, String ext, boolean loop, float gain, double startAtSeconds) {
        start(channel, data, ext, loop, gain);
        if (startAtSeconds > 0) seek(channel, startAtSeconds);
    }
    default Double getPositionSeconds(String channel) { return null; }
    default void seek(String channel, double positionSeconds) { }
    default void pause(String channel) { }
    default void resume(String channel) { }
    default boolean isPaused(String channel) { return false; }
    void setGain(String channel, float gain);
    default void setPitch(String channel, float pitch) { }
    void stop(String channel);
    boolean isPlaying(String channel);
    @Override default void close() {}
}
