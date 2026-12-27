package dev.dokicraft.renderer;

import dev.dokicraft.renderer.scene.Sprite;

final class EndGlitch {
    private EndGlitch() {}

    static boolean draw(RenderBackend b, Stage st, Sprite s, double clock) {
        if (!s.tag.equals("end_glitch1")) return false;
        double age = Math.max(0.0, clock - s.atlStart);
        if (age < 1.0) return true;
        int image = age < 9.45 ? 1 : age < 22.1 ? 2 : age < 28.65 ? 3
                : (age - 28.65) % 1.35 < 1.25 ? 4 : 3;
        double travel = age < 9.0 ? age - 1.0 : (age - 9.0) / 4.0;
        float height = st.vh();
        float y = (float) ((travel - Math.floor(travel)) * height);
        float alpha = s.alpha(clock);
        String path = "images/bg/end-glitch" + image + ".jpg";
        for (float top : new float[]{y - height, y})
            b.image(path, st.x(0f), st.y(top), st.vw() * st.scale(), height * st.scale(), alpha);
        return true;
    }
}
