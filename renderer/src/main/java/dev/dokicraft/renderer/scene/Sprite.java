package dev.dokicraft.renderer.scene;

import java.util.ArrayList;
import java.util.List;

/** Изображение на сцене (фон или персонаж). */
public final class Sprite {
    public final String tag;
    public final List<String> name;       // слова имени изображения (для сохранений и атрибутов)
    /** Mutable only for dynamic displayables (ConditionSwitch): refreshed every frame by SceneState.tick. */
    public ImageSource source;
    /** Re-evaluated each frame (e.g. y_kill reads persistent.yuri_kill); null for static displayables. */
    public java.util.function.Supplier<ImageSource> dynamicSource;
    /** Particle emitter (blood_particle) for effect sprites; drawn instead of an image. */
    public BloodEmitter emitter;
    public String emitterImage;
    public final boolean background;
    public Transform transform;
    public final List<String> atNames = new ArrayList<>();
    public int zorder;
    /** Explicit DDLC character layout centre, retained independently of pose transforms. */
    public Float centerX;
    public long order;
    public Anim anim;
    /** Момент (по часам сцены), с которого отсчитывается ATL-анимация трансформа. */
    public double atlStart;
    /**
     * Start (scene clock) of this sprite's Image.atl timeline. Kept across re-shows of the same tag with the
     * same timeline, so the frames keep advancing through dialogue clicks instead of restarting each line.
     */
    public double cueStart;

    /** `onlayer front`: above the textbox, untouched by `show layer master`. */
    public boolean front;
    /** transforms.rpy entrance / move / hop that is currently playing, or null. */
    public Motion motion;
    /** Where the renderer last drew this sprite (NaN = not drawn yet): the start of the next move. */
    public float drawnCenterX = Float.NaN, drawnZoom = Float.NaN;

    /**
     * tcommon / focus / leftin / hop / hopfocus / dip from transforms.rpy. {@code fromX} and {@code fromZoom} are
     * NaN when that property does not move.
     */
    public record Motion(float fromX, float fromZoom, boolean entering, float hop, boolean dip, double start) {
        private static float easein(double t, double duration) {
            return (float) Math.sin(Math.max(0, Math.min(1, t / duration)) * Math.PI / 2);
        }
        private static float easeout(double t, double duration) {
            return (float) (1 - Math.cos(Math.max(0, Math.min(1, t / duration)) * Math.PI / 2));
        }
        public float x(float target, double clock) {
            return Float.isNaN(fromX) ? target : fromX + (target - fromX) * easein(clock - start, 0.25);
        }
        public float zoom(float target, double clock) {
            float p = easein(clock - start, 0.25);
            if (entering) return target * (0.95f + 0.05f * p);
            return Float.isNaN(fromZoom) ? target : fromZoom + (target - fromZoom) * p;
        }
        public float alpha(double clock) { return entering ? easein(clock - start, 0.25) : 1f; }
        public float yoffset(double clock) {
            double t = clock - start;
            float y = entering ? -20f * (1 - easein(t, 0.25)) : 0f;
            if (hop != 0f) {
                double half = dip ? 0.25 : 0.1;
                float peak = dip ? hop : -hop;
                y += t < half ? peak * easein(t, half) : peak * (1 - easeout(t - half, half));
            }
            return y;
        }
    }

    public Sprite(String tag, List<String> name, ImageSource source, boolean background, Transform transform) {
        this.tag = tag; this.name = name; this.source = source; this.background = background; this.transform = transform;
    }

    /** Анимация появления/исчезновения. alpha и сдвиг по X (в долях ширины сцены). */
    public record Anim(float a0, float a1, float dx0, float dx1, double delay, double dur, double start) {
        public float alpha(double clock) { return lerp(a0, a1, clock); }
        public float dx(double clock) { return lerp(dx0, dx1, clock); }
        public boolean done(double clock) { return clock >= start + delay + dur; }
        private float lerp(float p, float q, double clock) {
            double t = clock - start - delay;
            if (t <= 0) return p;
            if (dur <= 0 || t >= dur) return q;
            return (float) (p + (q - p) * (t / dur));
        }
    }

    public float alpha(double clock) { return anim == null ? 1f : anim.alpha(clock); }
    public float dx(double clock) { return anim == null ? 0f : anim.dx(clock); }
}
