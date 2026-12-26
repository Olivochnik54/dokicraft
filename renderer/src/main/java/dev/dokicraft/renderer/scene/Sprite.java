package dev.dokicraft.renderer.scene;

import java.util.ArrayList;
import java.util.List;

public final class Sprite {
    public final String tag;
    public final List<String> name;
    public ImageSource source;
    public java.util.function.Supplier<ImageSource> dynamicSource;
    public BloodEmitter emitter;
    public String emitterImage;
    public final boolean background;
    public Transform transform;
    public final List<String> atNames = new ArrayList<>();
    public int zorder;
    public Float centerX;
    public long order;
    public Anim anim;
    public double atlStart;
    public double cueStart;

    public boolean front;
    public Motion motion;
    public float drawnCenterX = Float.NaN, drawnZoom = Float.NaN;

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
