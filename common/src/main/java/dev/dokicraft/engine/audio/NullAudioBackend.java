package dev.dokicraft.engine.audio;

import java.util.*;

/** Ничего не воспроизводит, но помнит состояние — удобно для тестов. */
public final class NullAudioBackend implements AudioBackend {
    public final Map<String, String> started = new LinkedHashMap<>();
    public final Map<String, Float> gains = new HashMap<>();
    public final Map<String, Float> pitches = new HashMap<>();
    private final Set<String> playing = new HashSet<>();
    private final Set<String> paused = new HashSet<>();
    @Override public void start(String ch, byte[] d, String ext, boolean loop, float gain) { started.put(ch, ext + ":" + d.length + (loop ? ":loop" : "")); gains.put(ch, gain); paused.remove(ch); playing.add(ch); }
    @Override public void setGain(String ch, float g) { gains.put(ch, g); }
    @Override public void setPitch(String ch, float pitch) { pitches.put(ch, pitch); }
    @Override public void pause(String ch) { if (playing.remove(ch)) paused.add(ch); }
    @Override public void resume(String ch) { if (paused.remove(ch)) playing.add(ch); }
    @Override public boolean isPaused(String ch) { return paused.contains(ch); }
    @Override public void stop(String ch) { playing.remove(ch); paused.remove(ch); }
    @Override public boolean isPlaying(String ch) { return playing.contains(ch); }
    public void finish(String ch) { playing.remove(ch); }
}
