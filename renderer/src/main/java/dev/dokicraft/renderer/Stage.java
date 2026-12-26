package dev.dokicraft.renderer;

/** Виртуальная «сцена» (по умолчанию 1280×720), вписанная в экран с полями. */
public record Stage(float ox, float oy, float scale, int vw, int vh) {
    public static Stage fit(int sw, int sh, int vw, int vh) {
        float s = Math.min(sw / (float) vw, sh / (float) vh);
        return new Stage((sw - vw * s) / 2f, (sh - vh * s) / 2f, s, vw, vh);
    }
    public float x(float vx) { return ox + vx * scale; }
    public float y(float vy) { return oy + vy * scale; }
    public float vx(float sx) { return (sx - ox) / scale; }
    public float vy(float sy) { return (sy - oy) / scale; }
}
