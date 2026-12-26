package dev.dokicraft.fabric;

import dev.dokicraft.engine.audio.AudioBackend;
import dev.dokicraft.engine.audio.WavDecoder;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.libc.LibCStdlib;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Собственные источники OpenAL (в контексте, который уже создал Minecraft) + декодер STB Vorbis из LWJGL.
 * Поддерживаются OGG Vorbis и WAV (PCM16). MP3/Opus не поддерживаются и пропускаются с предупреждением.
 */
final class OpenAlAudioBackend implements AudioBackend {
    private record Voice(int source, int buffer) {}
    private final Map<String, Voice> voices = new HashMap<>();
    private final Consumer<String> warn;

    OpenAlAudioBackend(Consumer<String> warn) { this.warn = warn; }

    @Override public void start(String channel, byte[] data, String ext, boolean loop, float gain) {
        start(channel, data, ext, loop, gain, 0.0);
    }

    @Override public void start(String channel, byte[] data, String ext, boolean loop, float gain, double startAtSeconds) {
        stop(channel);

        int buffer = 0;
        int source = 0;
        ShortBuffer pcm = null;
        boolean pcmOwnedByStb = false;
        boolean pcmOwnedByMemoryUtil = false;
        boolean installed = false;

        try {
            int format;
            int rate;

            if (ext.equals("ogg")) {
                // Input buffer belongs to LWJGL's allocator and must be released with MemoryUtil.memFree.
                ByteBuffer encoded = MemoryUtil.memAlloc(data.length);
                try (MemoryStack st = MemoryStack.stackPush()) {
                    encoded.put(data).flip();
                    IntBuffer ch = st.mallocInt(1);
                    IntBuffer sr = st.mallocInt(1);
                    pcm = STBVorbis.stb_vorbis_decode_memory(encoded, ch, sr);
                    if (pcm == null) throw new IOException("Vorbis decode failed");

                    // stb_vorbis_decode_memory returns a malloc()'ed C buffer, not a MemoryUtil allocation.
                    // Freeing it with MemoryUtil.memFree can corrupt the native allocator heap (jemalloc.dll).
                    pcmOwnedByStb = true;
                    format = ch.get(0) == 1 ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
                    rate = sr.get(0);
                } finally {
                    MemoryUtil.memFree(encoded);
                }
            } else if (ext.equals("wav")) {
                WavDecoder.Pcm decoded = WavDecoder.decode(data);
                format = decoded.channels() == 1 ? AL10.AL_FORMAT_MONO16 : AL10.AL_FORMAT_STEREO16;
                rate = decoded.sampleRate();
                pcm = MemoryUtil.memAllocShort(decoded.samples().length);
                pcmOwnedByMemoryUtil = true;
                pcm.put(decoded.samples()).flip();
            } else {
                warn.accept("Unsupported audio format: ." + ext + " (use OGG or WAV)");
                return;
            }

            buffer = AL10.alGenBuffers();
            AL10.alBufferData(buffer, format, pcm, rate);

            source = AL10.alGenSources();
            AL10.alSourcei(source, AL10.AL_BUFFER, buffer);
            AL10.alSourcei(source, AL10.AL_LOOPING, loop ? AL10.AL_TRUE : AL10.AL_FALSE);
            AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE); // без 3D-затухания
            AL10.alSource3f(source, AL10.AL_POSITION, 0f, 0f, 0f);
            AL10.alSourcef(source, AL10.AL_GAIN, gain);
            AL10.alSourcePlay(source);
            // Seeking immediately after starting is supported by OpenAL for a
            // playing source and avoids implementations rejecting an offset on
            // an AL_INITIAL source.
            if (startAtSeconds > 0.0 && Double.isFinite(startAtSeconds))
                AL10.alSourcef(source, AL11.AL_SEC_OFFSET, (float) Math.max(0.0, startAtSeconds));

            int err = AL10.alGetError();
            if (err != AL10.AL_NO_ERROR) {
                throw new IOException("OpenAL error " + err + " while starting " + channel);
            }

            voices.put(channel, new Voice(source, buffer));
            installed = true;
        } catch (IOException | RuntimeException e) {
            warn.accept("Audio failed (" + channel + "): " + e.getMessage());
        } finally {
            // Each decoded PCM buffer must be released by the allocator that created it.
            if (pcmOwnedByStb) {
                LibCStdlib.free(pcm);
            } else if (pcmOwnedByMemoryUtil) {
                MemoryUtil.memFree(pcm);
            }

            // Avoid leaking partially-created OpenAL objects if setup failed.
            if (!installed) {
                if (source != 0) AL10.alDeleteSources(source);
                if (buffer != 0) AL10.alDeleteBuffers(buffer);
            }
        }
    }

    @Override public void setGain(String channel, float gain) {
        Voice v = voices.get(channel);
        if (v != null) AL10.alSourcef(v.source(), AL10.AL_GAIN, Math.max(0f, Math.min(1f, gain)));
    }

    @Override public void setPitch(String channel, float pitch) {
        Voice v = voices.get(channel);
        if (v != null) AL10.alSourcef(v.source(), AL10.AL_PITCH, Math.max(0.25f, Math.min(2.0f, pitch)));
    }

    @Override public Double getPositionSeconds(String channel) {
        Voice v = voices.get(channel);
        if (v == null) return null;
        int state = AL10.alGetSourcei(v.source(), AL10.AL_SOURCE_STATE);
        if (state != AL10.AL_PLAYING && state != AL10.AL_PAUSED) return null;
        float seconds = AL10.alGetSourcef(v.source(), AL11.AL_SEC_OFFSET);
        return Float.isFinite(seconds) && seconds >= 0f ? (double) seconds : null;
    }

    @Override public void seek(String channel, double positionSeconds) {
        Voice v = voices.get(channel);
        if (v == null || !Double.isFinite(positionSeconds)) return;
        AL10.alSourcef(v.source(), AL11.AL_SEC_OFFSET, (float) Math.max(0.0, positionSeconds));
    }

    @Override public boolean isPlaying(String channel) {
        Voice v = voices.get(channel);
        return v != null && AL10.alGetSourcei(v.source(), AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING;
    }

    @Override public void pause(String channel) {
        Voice v = voices.get(channel);
        if (v != null && AL10.alGetSourcei(v.source(), AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING)
            AL10.alSourcePause(v.source());
    }

    @Override public void resume(String channel) {
        Voice v = voices.get(channel);
        if (v != null && AL10.alGetSourcei(v.source(), AL10.AL_SOURCE_STATE) == AL10.AL_PAUSED)
            AL10.alSourcePlay(v.source());
    }

    @Override public boolean isPaused(String channel) {
        Voice v = voices.get(channel);
        return v != null && AL10.alGetSourcei(v.source(), AL10.AL_SOURCE_STATE) == AL10.AL_PAUSED;
    }

    @Override public void stop(String channel) {
        Voice v = voices.remove(channel);
        if (v == null) return;
        AL10.alSourceStop(v.source());
        AL10.alDeleteSources(v.source());
        AL10.alDeleteBuffers(v.buffer());
    }

    @Override public void close() { for (String c : new java.util.ArrayList<>(voices.keySet())) stop(c); }
}
