package dev.dokicraft.renderer.scene;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Native replacement of effects.rpy `Blood("blood_particle", dripChance=, numSquirts=, burstSize=)` (a SpriteManager).
 * Emits the `gui/blood_drop.png` droplet sprite: a few spurts followed by slow drips, simulated from the scene clock.
 * Deterministic for a given start time, advanced only by clock differences (no wall-clock reads).
 */
public final class BloodEmitter {
    public static final String PARTICLE_IMAGE = "gui/blood_drop.png";
    public static final float PARTICLE_ZOOM = 0.75f, PARTICLE_ALPHA = 0.75f;   // image blood_particle: zoom 0.75, alpha 0.75
    private static final float GRAVITY = 900f, SQUIRT_INTERVAL = 0.35f;

    public static final class Particle {
        public float x, y, vx, vy, age, life;
        public float alpha() { return PARTICLE_ALPHA * Math.max(0f, 1f - Math.max(0f, age - life * 0.6f) / (life * 0.4f)); }
    }

    private final double dripChance;
    private final int numSquirts, burstSize;
    private final Random random;
    private final List<Particle> particles = new ArrayList<>();
    private double lastClock = Double.NaN, startClock = Double.NaN;
    private int squirtsDone;
    private double nextSquirt;

    public BloodEmitter(double dripChance, int numSquirts, int burstSize, long seed) {
        this.dripChance = Math.max(0.0, Math.min(1.0, dripChance));
        this.numSquirts = Math.max(0, numSquirts);
        this.burstSize = Math.max(0, burstSize);
        this.random = new Random(seed);
    }

    /** Defaults of Blood(): a quick burst of squirts and occasional drips. */
    public static BloodEmitter standard(long seed) { return new BloodEmitter(0.05, 4, 40, seed); }

    public List<Particle> particles() { return particles; }

    /** Advances the simulation to the given scene clock (called once per rendered frame). */
    public void step(double clock) {
        if (Double.isNaN(startClock)) { startClock = clock; lastClock = clock; nextSquirt = clock; }
        double dt = Math.max(0.0, Math.min(0.1, clock - lastClock));
        lastClock = clock;
        while (squirtsDone < numSquirts && clock >= nextSquirt) {
            int count = burstSize / Math.max(1, numSquirts);
            double angle = -Math.PI / 2 + (random.nextDouble() - 0.5) * 1.4;
            double power = 260 + random.nextDouble() * 260;
            for (int i = 0; i < count; i++) {
                Particle p = new Particle();
                double a = angle + (random.nextDouble() - 0.5) * 0.5, v = power * (0.4 + random.nextDouble() * 0.6);
                p.vx = (float) (Math.cos(a) * v); p.vy = (float) (Math.sin(a) * v);
                p.life = 0.9f + random.nextFloat() * 0.8f;
                particles.add(p);
            }
            squirtsDone++; nextSquirt += SQUIRT_INTERVAL;
        }
        if (dt > 0 && dripChance > 0 && random.nextDouble() < dripChance * dt * 60.0) {
            Particle p = new Particle();
            p.x = (random.nextFloat() - 0.5f) * 24f; p.vx = 0f; p.vy = 20f + random.nextFloat() * 30f;
            p.life = 1.6f + random.nextFloat();
            particles.add(p);
        }
        float step = (float) dt;
        for (Particle p : particles) {
            p.age += step;
            p.vy += GRAVITY * step * (p.vx == 0f ? 0.25f : 1f);
            p.x += p.vx * step; p.y += p.vy * step;
        }
        particles.removeIf(p -> p.age >= p.life);
    }
}
