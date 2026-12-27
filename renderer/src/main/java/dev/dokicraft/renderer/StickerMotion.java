package dev.dokicraft.renderer;

import java.util.Random;

public final class StickerMotion {
    private static final double STEP = 0.16;
    private static final double HOP = 0.72;
    private final Random random;
    private double wait;
    private double step = -1.0;
    private double hop = -1.0;
    private int direction;
    private float offset;
    private boolean mirrored;

    public StickerMotion(Random random) {
        this.random = random;
        this.wait = nextWait();
        this.direction = random.nextInt(3) - 1;
    }

    private double nextWait() { return random.nextDouble() * 4.0 + 4.0; }

    public void hop() {
        hop = 0.0;
        step = -1.0;
    }

    public void update(double dt) {
        if (hop >= 0.0) {
            hop += dt;
            if (hop >= HOP) hop = -1.0;
        } else if (step >= 0.0) {
            double used = Math.min(dt, STEP - step);
            if (direction != 0) mirrored = direction > 0;
            offset += (float) (used * 96.0 * direction);
            step += dt;
            if (step >= STEP) {
                step = -1.0;
                wait = nextWait();
            }
        } else {
            wait -= dt;
            if (wait <= 0.0) {
                direction = direction > 0 ? random.nextInt(2) - 1
                        : direction < 0 ? random.nextInt(2) : random.nextInt(3) - 1;
                if (offset * direction > 5f) direction = -direction;
                step = 0.0;
            }
        }
    }

    public boolean hopping() { return hop >= 0.0; }
    public boolean mirrored() { return mirrored; }
    public float x() { return offset; }

    public float y() {
        if (hop >= 0.0) return arc(hop % (HOP / 2.0), 0.18, 80f);
        return step < 0.0 ? 0f : arc(step, 0.08, 15f);
    }

    public static float arc(double time, double half, float height) {
        if (time < 0.0 || time >= half * 2.0) return 0f;
        double p = time < half ? time / half : 1.0 - (time - half) / half;
        return (float) (-height * (1.0 - (1.0 - p) * (1.0 - p)));
    }
}
