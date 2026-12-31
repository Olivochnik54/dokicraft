package dev.dokicraft.renderer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

public final class ScreenFx {
    private static final class Piece {
        private final float start, end;
        private final double off, on;
        private int offset;

        private Piece(float start, float end, double off, double on) {
            this.start = start;
            this.end = end;
            this.off = off;
            this.on = on;
        }
    }

    public enum Cue { NONE, INVERT_START, INVERT_END }

    private final Random random = new Random();
    private final List<Piece> pieces = new ArrayList<>();
    private int minOffset, maxOffset;
    private double tearAge;
    private double invertAge = -1.0, invertDelay, invertLength;
    private boolean invertStarted;
    private boolean fakeSkip;

    public void tear(int number, double offMult, double onMult, int min, int max) {
        pieces.clear();
        minOffset = Math.min(min, max);
        maxOffset = Math.max(min, max);
        tearAge = 0.0;
        List<Float> points = new ArrayList<>(List.of(0f, 720f));
        for (int i = 0; i < Math.max(0, Math.min(40, number)); i++) points.add(10f + random.nextInt(701));
        points.sort(Float::compare);
        for (int i = 0; i + 1 < points.size(); i++)
            pieces.add(new Piece(points.get(i), points.get(i + 1),
                    (random.nextDouble() * 0.2 + 0.2) * offMult, (random.nextDouble() * 0.2 + 0.2) * onMult));
    }

    public void invert(double length, double delay) {
        invertLength = length;
        invertDelay = delay;
        invertAge = 0.0;
        invertStarted = false;
    }

    public void fakeSkip(boolean shown) { fakeSkip = shown; }
    public boolean fakeSkip() { return fakeSkip; }
    public void stopTear() { pieces.clear(); }
    public boolean stopInvert() {
        boolean active = invertStarted;
        invertAge = -1.0;
        invertStarted = false;
        return active;
    }
    public boolean tearing() { return !pieces.isEmpty(); }
    public boolean inverting() { return invertAge >= 0.0; }
    public boolean windowsHidden() { return tearing() || inverting(); }

    public void clear() {
        stopTear();
        stopInvert();
        fakeSkip = false;
    }

    public Cue update(double dt) {
        tearAge += dt;
        for (Piece piece : pieces) {
            double at = tearAge % Math.max(0.001, piece.off + piece.on);
            if (at > piece.off && piece.offset == 0)
                piece.offset = minOffset + random.nextInt(maxOffset - minOffset + 1);
            else if (at <= piece.off) piece.offset = 0;
        }
        if (invertAge < 0.0) return Cue.NONE;
        invertAge += dt;
        if (invertAge >= invertDelay + invertLength) {
            boolean active = stopInvert();
            return active ? Cue.INVERT_END : Cue.NONE;
        }
        if (!invertStarted && invertAge >= invertDelay) {
            invertStarted = true;
            return Cue.INVERT_START;
        }
        return Cue.NONE;
    }

    public void drawTear(RenderBackend b, Stage st, Consumer<Stage> scene) {
        for (Piece piece : pieces) {
            if (piece.offset == 0 || piece.end <= piece.start) continue;
            b.clip(Math.round(st.x(0f)), Math.round(st.y(piece.start)),
                    Math.round(st.x(st.vw())), Math.round(st.y(piece.end)));
            try {
                scene.accept(new Stage(st.ox() + piece.offset * st.scale(), st.oy(), st.scale(), st.vw(), st.vh()));
            } finally {
                b.unclip();
            }
        }
    }

    public void drawInvert(RenderBackend b, Stage st) {
        if (!invertStarted) return;
        b.invert(Math.round(st.x(0f)), Math.round(st.y(0f)), Math.round(st.x(st.vw())), Math.round(st.y(st.vh())));
    }
}
