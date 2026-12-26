package dev.dokicraft.engine.audio;

import dev.dokicraft.renderer.VnSettings;
import dev.dokicraft.resources.ResourcePaths;
import dev.dokicraft.resources.ResourceProvider;

import java.util.*;
import java.util.function.Consumer;

/** Каналы music/sound/voice, fade in/out, очередь, канальная громкость. */
public final class AudioMixer {
    private record QueuedTrack(String file, boolean loop, double fadeIn, double relativeVolume,
                               double startAtSeconds, double loopStartSeconds) {}

    private static final class Ch {
        String file;
        boolean loop;
        float level = 1f, target = 1f;
        double rate;
        boolean stopping, active, paused, pausing;
        float resumeLevel = 1f;
        float relativeVolume = 1f;
        float pitch = 1f;
        final ArrayDeque<QueuedTrack> queue = new ArrayDeque<>();
        QueuedTrack pendingAfterFade;
        String mixerCategory;
        float scriptVolume = 1f, targetScriptVolume = 1f;
        double scriptVolumeRate;
        /** Approximate playback position for backends that cannot query their decoder. */
        double positionSeconds;
        /** Ren'Py <loop seconds> point, applied after the first complete pass. */
        double loopStartSeconds;
        /** Previous native playback position used to detect OpenAL's loop wrap. */
        double lastBackendPosition = Double.NaN;
    }

    private final AudioBackend backend;
    private final VnSettings settings;
    private final ResourceProvider res;
    private final Consumer<String> log;
    private final Map<String, Ch> channels = new LinkedHashMap<>();

    public AudioMixer(AudioBackend backend, VnSettings settings, ResourceProvider res, Consumer<String> log) {
        this.backend = backend;
        this.settings = settings;
        this.res = res;
        this.log = log;
    }

    private Ch ch(String name) { return channels.computeIfAbsent(name, k -> new Ch()); }

    /** Map a Ren'Py channel to its mixer (for example music_poem -> music). */
    public void setChannelMixer(String channel, String mixer) {
        if (channel == null || channel.isBlank()) return;
        String normalized = mixer == null ? "" : mixer.trim().toLowerCase(Locale.ROOT);
        if (!normalized.equals("music") && !normalized.equals("sound") && !normalized.equals("voice"))
            normalized = channel.equals("music") ? "music" : "sound";
        ch(channel).mixerCategory = normalized;
    }

    private float baseVolume(String channel, Ch c) {
        if (settings.muteAll) return 0f;
        String mixer = c.mixerCategory;
        if (mixer == null || mixer.isBlank())
            mixer = channel.equals("music") ? "music" : (channel.equals("voice") ? "voice" : "sound");
        return (mixer.equals("music") ? settings.musicVolume : settings.soundVolume) * c.scriptVolume;
    }

    /** Ren'Py set_volume; delay is expressed in seconds. */
    /** Sets playback rate (1.0 = normal); supported by the OpenAL backend. */
    public void setPitch(String channel, double pitch) {
        Ch c = ch(channel);
        float safe = (float) Math.max(0.25, Math.min(2.0, Double.isFinite(pitch) ? pitch : 1.0));
        c.pitch = safe;
        backend.setPitch(channel, safe);
    }

    public double getPitch(String channel) {
        Ch c = channels.get(channel);
        return c == null ? 1.0 : c.pitch;
    }

    public void setVolume(String channel, double volume, double delay) {
        Ch c = ch(channel);
        float target = (float) Math.max(0.0, Math.min(1.0, volume));
        c.targetScriptVolume = target;
        if (delay <= 0 || !Double.isFinite(delay)) {
            c.scriptVolume = target;
            c.scriptVolumeRate = 0;
            if (c.active) backend.setGain(channel, c.level * baseVolume(channel, c) * c.relativeVolume);
        } else {
            c.scriptVolumeRate = Math.abs(target - c.scriptVolume) / delay;
        }
    }

    public void play(String channel, String file, double fadeIn, boolean loop, boolean queue) {
        play(channel, file, 0, fadeIn, loop, queue, false, 1.0);
    }

    /** Full script-facing playback form, including if_changed, fadeout and relative volume. */
    public void play(String channel, String file, double fadeOut, double fadeIn,
                     boolean loop, boolean queue, boolean ifChanged, double relativeVolume) {
        play(channel, file, fadeOut, fadeIn, loop, queue, ifChanged, relativeVolume, 0.0);
    }

    /** Full playback form with Ren'Py <from seconds> and <loop seconds> metadata. */
    public void play(String channel, String file, double fadeOut, double fadeIn,
                     boolean loop, boolean queue, boolean ifChanged, double relativeVolume,
                     double startAtSeconds) {
        play(channel, file, fadeOut, fadeIn, loop, queue, ifChanged, relativeVolume,
                startAtSeconds, 0.0);
    }

    public void play(String channel, String file, double fadeOut, double fadeIn,
                     boolean loop, boolean queue, boolean ifChanged, double relativeVolume,
                     double startAtSeconds, double loopStartSeconds) {
        if (file == null || file.isBlank()) return;
        Ch c = ch(channel);
        if (ifChanged && c.active && !c.stopping && Objects.equals(c.file, file)) return;
        double safeRelativeVolume = Math.max(0.0, Math.min(1.0, relativeVolume));
        double safeStartAt = Double.isFinite(startAtSeconds) ? Math.max(0.0, startAtSeconds) : 0.0;
        double safeLoopStart = Double.isFinite(loopStartSeconds) ? Math.max(0.0, loopStartSeconds) : 0.0;
        QueuedTrack track = new QueuedTrack(file, loop, Math.max(0, fadeIn), safeRelativeVolume,
                safeStartAt, safeLoopStart);
        if (queue && c.active && !c.stopping) {
            c.queue.add(track);
            return;
        }
        // A regular play replaces the channel and discards its pending queue.
        if (!queue) c.queue.clear();
        if (fadeOut > 0 && c.active) {
            // A paused source cannot fade down. Replacing it starts the new track
            // immediately rather than leaving a pending replacement stuck forever.
            if (c.paused || c.pausing) {
                c.paused = false;
                c.pausing = false;
                backend.stop(channel);
                c.active = false;
            }
        }
        if (fadeOut > 0 && c.active) {
            c.pendingAfterFade = track;
            c.stopping = true;
            c.pausing = false;
            c.target = 0f;
            c.rate = Math.max(0.000001, c.level) / fadeOut;
            return;
        }
        c.pendingAfterFade = null;
        startNow(channel, c, file, loop, fadeIn, safeRelativeVolume, safeStartAt, safeLoopStart);
    }

    public void clearQueue(String channel) {
        Ch c = channels.get(channel);
        if (c != null) c.queue.clear();
    }

    private void startNow(String channel, Ch c, String file, boolean loop, double fadeIn,
                          double relativeVolume, double startAtSeconds, double loopStartSeconds) {
        Optional<byte[]> data = res.read(file);
        if (data.isEmpty()) { log.accept("Audio not found: " + file); return; }
        c.file = file;
        c.loop = loop;
        c.relativeVolume = (float) Math.max(0.0, Math.min(1.0, relativeVolume));
        c.stopping = false;
        c.paused = false;
        c.pausing = false;
        c.resumeLevel = 1f;
        c.active = true;
        c.target = 1f;
        c.rate = fadeIn > 0 ? 1.0 / fadeIn : 0;
        c.level = fadeIn > 0 ? 0f : 1f;
        c.positionSeconds = Math.max(0.0, startAtSeconds);
        c.loopStartSeconds = loop ? Math.max(0.0, loopStartSeconds) : 0.0;
        c.lastBackendPosition = Double.NaN;
        backend.start(channel, data.get(), ResourcePaths.extension(file), loop,
                c.level * baseVolume(channel, c) * c.relativeVolume, c.positionSeconds);
        backend.setPitch(channel, c.pitch);
        Double nativeStart = backend.getPositionSeconds(channel);
        if (nativeStart != null && Double.isFinite(nativeStart)) c.lastBackendPosition = nativeStart;
    }

    public void stop(String channel, double fadeOut) {
        Ch c = channels.get(channel);
        if (c == null) return;
        c.queue.clear();
        c.pendingAfterFade = null;
        if (!c.active) return;
        if (fadeOut <= 0 || c.paused) {
            backend.stop(channel);
            c.active = false;
            c.stopping = false;
            c.paused = false;
            c.pausing = false;
            c.file = null;
            c.level = 1f;
            c.target = 1f;
            c.rate = 0;
            c.positionSeconds = 0.0;
            c.loopStartSeconds = 0.0;
            c.lastBackendPosition = Double.NaN;
            return;
        }
        c.stopping = true;
        c.pausing = false;
        c.target = 0f;
        c.rate = Math.max(0.000001, c.level) / fadeOut;
    }

    /** Pause a channel, optionally fading it down before retaining the source. */
    public void pause(String channel, double fadeOut) {
        Ch c = channels.get(channel);
        if (c == null || !c.active || c.paused || c.pausing || c.stopping) return;
        c.resumeLevel = c.level;
        c.pendingAfterFade = null;
        if (fadeOut <= 0 || c.level <= 0f) {
            backend.pause(channel);
            c.paused = true;
            c.pausing = false;
            c.target = c.level;
            c.rate = 0;
            return;
        }
        c.pausing = true;
        c.target = 0f;
        c.rate = c.level / fadeOut;
    }

    /** Resume a retained channel, optionally fading it back to its pre-pause level. */
    public void unpause(String channel, double fadeIn) {
        Ch c = channels.get(channel);
        if (c == null || !c.active || (!c.paused && !c.pausing)) return;
        if (c.paused) {
            backend.resume(channel);
            c.paused = false;
            if (fadeIn > 0) c.level = 0f;
        }
        c.pausing = false;
        c.stopping = false;
        c.pendingAfterFade = null;
        c.target = Math.max(0f, Math.min(1f, c.resumeLevel));
        if (fadeIn > 0 && c.level < c.target) c.rate = (c.target - c.level) / fadeIn;
        else {
            c.level = c.target;
            c.rate = 0;
        }
        backend.setGain(channel, c.level * baseVolume(channel, c) * c.relativeVolume);
    }

    /** Immediately suspend every active channel while Minecraft owns the screen/world. */
    public void pauseAll(double fadeOut) {
        for (String name : new ArrayList<>(channels.keySet())) pause(name, fadeOut);
    }

    /** Resume exactly the retained sources and decoder positions after returning to DokiCraft. */
    public void unpauseAll(double fadeIn) {
        for (String name : new ArrayList<>(channels.keySet())) unpause(name, fadeIn);
    }

    public boolean anyPaused() {
        for (Ch channel : channels.values()) if (channel.active && (channel.paused || channel.pausing)) return true;
        return false;
    }

    public void stopAll() { for (String n : new ArrayList<>(channels.keySet())) stop(n, 0); }

    public String currentFile(String channel) {
        Ch c = channels.get(channel);
        return c != null && c.active && !c.stopping ? c.file : null;
    }

    public boolean currentLoop(String channel) { Ch c = channels.get(channel); return c != null && c.loop; }

    /**
     * Returns the current playback position in seconds, or null when the channel
     * is not actively playing. Uses the native decoder clock when available and a
     * tick-driven estimate for headless/test backends.
     */
    public Double getPositionSeconds(String channel) {
        Ch c = channels.get(channel);
        if (c == null || !c.active || c.stopping
                || (!backend.isPlaying(channel) && !backend.isPaused(channel))) return null;
        Double nativePosition = backend.getPositionSeconds(channel);
        if (nativePosition != null && Double.isFinite(nativePosition) && nativePosition >= 0.0)
            return nativePosition;
        return c.positionSeconds;
    }

    /** Ren'Py-style concise alias for the current channel position. */
    public Double getPos(String channel) { return getPositionSeconds(channel); }

    public void tick(double dt) {
        double step = Math.max(0.0, dt);
        for (Map.Entry<String, Ch> e : channels.entrySet()) {
            String name = e.getKey();
            Ch c = e.getValue();

            if (c.scriptVolumeRate > 0 && c.scriptVolume != c.targetScriptVolume) {
                if (c.scriptVolume < c.targetScriptVolume)
                    c.scriptVolume = (float) Math.min(c.targetScriptVolume, c.scriptVolume + c.scriptVolumeRate * step);
                else
                    c.scriptVolume = (float) Math.max(c.targetScriptVolume, c.scriptVolume - c.scriptVolumeRate * step);
                if (c.scriptVolume == c.targetScriptVolume) c.scriptVolumeRate = 0;
            }

            if (!c.active || c.paused) continue;
            if (!c.stopping && backend.isPlaying(name)) {
                Double nativePosition = backend.getPositionSeconds(name);
                if (nativePosition == null) {
                    c.positionSeconds += step;
                } else if (Double.isFinite(nativePosition) && nativePosition >= 0.0) {
                    // OpenAL's AL_LOOPING replays the whole decoded OGG. Ren'Py's
                    // `<loop 4.499>` means: play the intro once, then jump back to
                    // 4.499s whenever the native position wraps to zero. Polling is
                    // frame-based, so the discontinuity is bounded by one game tick.
                    if (c.loop && c.loopStartSeconds > 0.0
                            && Double.isFinite(c.lastBackendPosition)
                            && nativePosition + 0.02 < c.lastBackendPosition) {
                        backend.seek(name, c.loopStartSeconds);
                        nativePosition = c.loopStartSeconds;
                    }
                    c.lastBackendPosition = nativePosition;
                    c.positionSeconds = nativePosition;
                }
            }
            if (c.rate > 0 && c.level != c.target) {
                if (c.level < c.target) c.level = (float) Math.min(c.target, c.level + c.rate * step);
                else c.level = (float) Math.max(c.target, c.level - c.rate * step);
            }
            if (c.stopping && c.level <= 0f) {
                backend.stop(name);
                c.active = false;
                c.stopping = false;
                c.file = null;
                c.level = 1f;
                c.target = 1f;
                c.rate = 0;
                QueuedTrack pending = c.pendingAfterFade;
                c.pendingAfterFade = null;
                if (pending != null) startNow(name, c, pending.file(), pending.loop(), pending.fadeIn(),
                        pending.relativeVolume(), pending.startAtSeconds(), pending.loopStartSeconds());
                continue;
            }
            if (c.pausing && c.level <= 0f) {
                backend.pause(name);
                c.paused = true;
                c.pausing = false;
                c.level = 0f;
                c.target = 0f;
                c.rate = 0;
                continue;
            }
            backend.setGain(name, c.level * baseVolume(name, c) * c.relativeVolume);
            if (!backend.isPlaying(name)) {
                if (!c.queue.isEmpty()) {
                    QueuedTrack next = c.queue.poll();
                    c.active = false;
                    c.file = null;
                    c.positionSeconds = 0.0;
                    startNow(name, c, next.file(), next.loop(), next.fadeIn(), next.relativeVolume(),
                            next.startAtSeconds(), next.loopStartSeconds());
                } else {
                    c.active = false;
                    c.file = null;
                    c.positionSeconds = 0.0;
                }
            }
        }
    }
}
