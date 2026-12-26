package dev.dokicraft.renderer;

import java.util.List;

public record MenuTheme(
        int bgColor,
        Background background,
        List<Layer> layers,
        Buttons buttons,
        String logo,
        String font,
        String music,
        String hoverSound,
        String selectSound,
        String particle,
        List<CharacterArt> characters,
        Animation animation) {

    public record Background(String image, String mode) {}

    public record Layer(String image, String anchorX, String anchorY, float x, float y, float w, float h) {}

    public record Buttons(String style, float x, float y, float spacing, float size,
                          int color, int hover, int outline) {}

    public record CharacterArt(String image, float centerX, float bottomY, float height,
                               float delay, float duration, float bobAmplitude, float bobPeriod) {}

    public record Animation(float backgroundDuration, float characterStagger, float characterDuration,
                            float logoDelay, float logoDuration, float buttonsDelay, float buttonStagger,
                            float buttonDuration, int particleCount, float particleSpeed,
                            float backgroundDrift, float characterSettleDelay, float characterSettleDuration) {
        public static Animation defaults() {
            return new Animation(0.75f, 0.13f, 0.62f, 0.48f, 0.72f,
                    0.95f, 0.11f, 0.32f, 18, 19f, 2.5f, 0.75f, 1.50f);
        }
    }

    public MenuTheme(int bgColor, Background background, List<Layer> layers, Buttons buttons) {
        this(bgColor, background, layers, buttons, null, null, null, null, null,
                null, List.of(), Animation.defaults());
    }

    public MenuTheme {
        layers = layers == null ? List.of() : List.copyOf(layers);
        characters = characters == null ? List.of() : List.copyOf(characters);
        animation = animation == null ? Animation.defaults() : animation;
    }

    public static MenuTheme defaults() {
        return new MenuTheme(0xFFFFFFFF, null, List.of(),
                new Buttons("text", 96, 440, 58, 38, 0xFFFFFFFF, 0xFFFFF0A0, Theme.PINK_DARK));
    }

    public boolean hasDdlcPresentation() { return logo != null || !characters.isEmpty(); }
}
