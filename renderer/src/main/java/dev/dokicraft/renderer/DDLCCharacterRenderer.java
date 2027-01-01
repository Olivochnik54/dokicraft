package dev.dokicraft.renderer;

import dev.dokicraft.renderer.scene.SceneState;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class DDLCCharacterRenderer {
    private final Map<String, Float> focusByCharacter = new HashMap<>();
    static final int OVERLAY_ZORDER = 4;
    private static final class CreditsSticker {
        private final StickerMotion motion = new StickerMotion(new java.util.Random());
        private double start = Double.NaN;
        private double last;
    }
    private final Map<String, CreditsSticker> creditsStickers = new java.util.HashMap<>();

    private StickerMotion creditsSticker(Sprite sprite, double clock) {
        CreditsSticker state = creditsStickers.get(sprite.tag);
        if (state == null || state.start != sprite.atlStart) {
            state = new CreditsSticker();
            state.start = sprite.atlStart;
            state.last = clock;
            creditsStickers.put(sprite.tag, state);
        }
        state.motion.update(Math.max(0.0, clock - state.last));
        state.last = clock;
        return state.motion;
    }
    private static final double FOCUS_ZOOM = 0.7875;
    private List<Sprite> deferredUiSprites = List.of();
    private Map<String, Float> deferredFocus = Map.of();
    private int deferredActorCount;

    public void render(RenderBackend b, Stage st, SceneState scene) {
        render(b, st, scene, null, 0.0);
    }

    public void render(RenderBackend b, Stage st, SceneState scene, String activeSpeaker, double dt) {
        renderInternal(b, st, scene, activeSpeaker, dt, false, true);
    }

    public void renderBeforeUi(RenderBackend b, Stage st, SceneState scene, String activeSpeaker, double dt) {
        renderInternal(b, st, scene, activeSpeaker, dt, true, false);
    }

    public void renderAboveUi(RenderBackend b, Stage st, SceneState scene) {
        for (Sprite sprite : deferredUiSprites)
            draw(b, st, sprite, scene.clock, deferredFocus.getOrDefault(sprite.tag, 0f), deferredActorCount);
        deferredUiSprites = List.of();
        deferredFocus = Map.of();
    }

    private void renderInternal(RenderBackend b, Stage st, SceneState scene, String activeSpeaker,
                                double dt, boolean deferHighZorder, boolean drawDeferredImmediately) {
        natsuki = null;
        String speaker = canonicalCharacter(activeSpeaker);
        double blend = Math.min(1.0, Math.max(0.0, dt) * 7.5);
        List<Sprite> live = new ArrayList<>();
        for (Sprite s : scene.sprites()) if (!s.background && !s.front && !isNoise(s)) live.add(s);
        Set<String> liveGroups = new HashSet<>();
        Set<String> charactersOnStage = new HashSet<>();
        for (Sprite sprite : live) {
            String character = characterOf(sprite);
            if (character != null) charactersOnStage.add(character);
        }
        int actorCount = charactersOnStage.size();
        Map<String, Float> groupFocusFrame = new HashMap<>();
        Map<String, Float> focusFrame = new HashMap<>();
        for (Sprite s : live) {
            String group = focusGroup(s);
            liveGroups.add(group);
            Float shared = groupFocusFrame.get(group);
            if (shared == null) {
                boolean target = speaker != null && speaker.equals(characterOf(s));
                float previous = focusByCharacter.getOrDefault(group, 0f);
                float next = (float) (previous + ((target ? 1f : 0f) - previous) * blend);
                if (Math.abs(next) < 0.001f) next = 0f;
                if (Math.abs(1f - next) < 0.001f) next = 1f;
                focusByCharacter.put(group, next);
                shared = next;
                groupFocusFrame.put(group, shared);
            }
            focusFrame.put(s.tag, shared);
        }
        focusByCharacter.keySet().removeIf(group -> !liveGroups.contains(group));

        List<Sprite> ghosts = new ArrayList<>();
        for (Sprite s : scene.ghosts()) if (!s.background && !s.front && !isNoise(s)) ghosts.add(s);
        for (Sprite s : scene.exitingSprites()) if (!s.background && !s.front && !isNoise(s) && !ghosts.contains(s)) ghosts.add(s);
        ghosts.sort(SceneState.DRAW_ORDER);
        for (Sprite s : ghosts) draw(b, st, s, scene.clock, 0f, actorCount);

        List<Sprite> ordinary = new ArrayList<>();
        List<Sprite> deferred = new ArrayList<>();
        boolean poemSheet = live.stream().anyMatch(sprite -> sprite.tag.equals("paper_glitch") || sprite.tag.equals("poem"));
        for (Sprite sprite : live) {
            boolean characterSprite = characterOf(sprite) != null;
            if (deferHighZorder && !poemSheet && sprite.zorder >= 3 && (!characterSprite || sprite.zorder >= OVERLAY_ZORDER)) deferred.add(sprite);
            else ordinary.add(sprite);
        }
        ordinary.sort(Comparator
                .comparingInt((Sprite s) -> {
                    if (s.zorder >= 3) return s.zorder;
                    return focusFrame.getOrDefault(s.tag, 0f) > 0.001f ? 2 : 1;
                })
                .thenComparing(SceneState.DRAW_ORDER));
        deferred.sort(SceneState.DRAW_ORDER);
        for (Sprite sprite : ordinary)
            if (sprite.emitter == null) draw(b, st, sprite, scene.clock, focusFrame.getOrDefault(sprite.tag, 0f), actorCount);
        for (Sprite sprite : ordinary)
            if (sprite.emitter != null) draw(b, st, sprite, scene.clock, 0f, actorCount);
        if (deferHighZorder) {
            deferredUiSprites = List.copyOf(deferred);
            deferredFocus = Map.copyOf(focusFrame);
            deferredActorCount = actorCount;
        } else if (drawDeferredImmediately) {
            for (Sprite sprite : deferred) draw(b, st, sprite, scene.clock,
                    focusFrame.getOrDefault(sprite.tag, 0f), actorCount);
            deferredUiSprites = List.of();
            deferredFocus = Map.of();
        }

        SceneState.Overlay ov = scene.overlay();
        if (ov != null && ov.wipe()) wipeLeft(b, st, ov, scene.clock);
        else if (ov != null) {
            float a = ov.alpha(scene.clock);
            if (a > 0) Draw.rect(b, st, 0, 0, st.vw(), st.vh(), Draw.withAlpha(ov.argb(), a));
        }
    }

    private static final int WIPE_STRIPS = 24;
    private static final float[] VEIN_X = {-5f, 5f, 0f, 5f, -5f, 0f, -5f};
    private static final double[] VEIN_SECONDS = {2.0, 1.0, 1.0, 2.0, 1.0, 1.0};

    private static float veinDrift(double age) {
        double at = age % 8.0;
        for (int i = 0; i < VEIN_SECONDS.length; i++) {
            if (at < VEIN_SECONDS[i]) {
                double eased = 0.5 - Math.cos(Math.PI * at / VEIN_SECONDS[i]) / 2.0;
                return (float) (VEIN_X[i] + (VEIN_X[i + 1] - VEIN_X[i]) * eased);
            }
            at -= VEIN_SECONDS[i];
        }
        return VEIN_X[0];
    }

    private static void wipeLeft(RenderBackend b, Stage st, SceneState.Overlay ov, double clock) {
        double t = clock - ov.start();
        float width = st.vw(), ramp = width / 4f, strip = ramp / WIPE_STRIPS;
        boolean covering = t < ov.out();
        double progress = covering ? t / Math.max(0.001, ov.out())
                : (t - ov.out() - ov.hold()) / Math.max(0.001, ov.in());
        if (!covering && progress <= 0) {
            Draw.rect(b, st, 0, 0, width, st.vh(), ov.argb());
            return;
        }
        float travel = (float) Math.max(0.0, Math.min(1.0, progress)) * (width + ramp);
        float edge = covering ? width - travel : width + ramp - travel - ramp;
        float solidFrom = covering ? edge + ramp : 0f;
        float solidTo = covering ? width : edge;
        if (solidTo > Math.max(0f, solidFrom))
            Draw.rect(b, st, Math.max(0f, solidFrom), 0, solidTo - Math.max(0f, solidFrom), st.vh(), ov.argb());
        for (int i = 0; i < WIPE_STRIPS; i++) {
            float x = edge + i * strip, from = Math.max(0f, x), to = Math.min(width, x + strip);
            if (to <= from) continue;
            float level = (i + 0.5f) / WIPE_STRIPS;
            Draw.rect(b, st, from, 0, to - from, st.vh(), Draw.withAlpha(ov.argb(), covering ? level : 1f - level));
        }
    }

    void drawFront(RenderBackend b, Stage st, Sprite s, double clock) { draw(b, st, s, clock, 0f, 1); }

    private void draw(RenderBackend b, Stage st, Sprite s, double clock, float focus, int actorCount) {
        if (EndGlitch.draw(b, st, s, clock)) return;
        if (s.emitter != null) { drawEmitter(b, st, s, clock); return; }
        if (s.source.isText()) { drawText(b, st, s, clock); return; }
        boolean credits = s.tag.startsWith("credits_") || s.atNames.stream().anyMatch(n -> n.startsWith("credits_"));
        if (!credits && (s.source.hasCues() || s.source.animatedFrames())) {
            dev.dokicraft.renderer.scene.ImageSource animated = s.source;
            dev.dokicraft.renderer.scene.ImageSource current = animated.hasCues()
                    ? animated.cueAt(clock - s.cueStart).current()
                    : dev.dokicraft.renderer.scene.ImageSource.file(animated.frameAt(clock - s.atlStart));
            s.source = current;
            try { draw(b, st, s, clock, focus, actorCount); }
            finally { s.source = animated; }
            return;
        }
        if (s.source.style() != null && s.source.style().startsWith("rects:")) { drawRects(b, st, s, clock); return; }
        if ("console_bg".equalsIgnoreCase(s.tag)) {
            float a = s.alpha(clock);
            if (a > 0f) Draw.rect(b, st, 0, 0, 480, 180, Draw.withAlpha(0xFF333333, 0.75f * a));
            return;
        }
        if (s.source.solid()) {
            Transform eff = s.transform.at(clock - s.atlStart);
            if (!eff.props.containsKey("xsize") && !eff.props.containsKey("ysize")) return;
            int w = (int) Math.round(number(eff.props.get("xsize"), st.vw()));
            int h = (int) Math.round(number(eff.props.get("ysize"), st.vh()));
            Transform.Placement p = eff.place(w, h, (int) st.vw(), (int) st.vh(), false);
            float a = p.alpha() * s.alpha(clock) * ((s.source.argb() >>> 24) / 255f);
            if (a > 0f) Draw.rect(b, st, p.x(), p.y(), p.w(), p.h(), Draw.withAlpha(s.source.argb() | 0xFF000000, a));
            return;
        }
        String path = s.source.path();
        if (credits && s.source.hasCues()) path = s.source.cueAt(clock - s.cueStart).current().path();
        if (credits && path == null && !s.source.composite()) return;
        if (isEarlyEndingCg(s) && path != null) {
            int[] size = b.imageSize(path);
            if (size != null && size.length >= 2 && size[1] > 0) {
                float height = st.vh() * st.scale();
                float width = size[0] * (st.vh() / (float) size[1]) * st.scale();
                b.image(path, st.x(240f), st.y(0f), width, height, s.alpha(clock));
            }
            return;
        }
        int[] size = s.source.composite() ? Composite.size(b, s.source) : b.imageSize(path);
        if (size == null) return;
        Transform sized = s.transform.at(clock - s.atlStart);
        if (credits && sized.props.containsKey("xsize") && sized.props.containsKey("ysize"))
            size = new int[]{(int) number(sized.props.get("xsize"), size[0]), (int) number(sized.props.get("ysize"), size[1])};
        Transform effective = s.transform.at(clock - s.atlStart);
        boolean focusPreset = Boolean.TRUE.equals(effective.props.get("focusPreset"));
        boolean closeUpPreset = Boolean.TRUE.equals(effective.props.get("closeUpPreset"));
        double baseZoom = number(effective.props.get("zoom"), 1.0);
        double baseYOffset = number(effective.props.get("yoffset"), 0.0);
        if (focusPreset && !closeUpPreset) {
            baseZoom = 0.75;
            baseYOffset = 0.0;
        }
        if (focus > 0f && !closeUpPreset) {
            if (actorCount <= 1) {
                if (focusPreset) effective.with("zoom", FOCUS_ZOOM).with("yoffset", 0.0);
            } else {
                effective.with("zoom", baseZoom * (1.0 + 0.05 * focus));
                effective.with("yoffset", baseYOffset - 7.0 * focus);
            }
        } else if (focusPreset) {
            effective.with("zoom", actorCount <= 1 ? FOCUS_ZOOM : 0.75).with("yoffset", 0.0);
        }
        if (s.centerX != null) effective.with("xcenter", Transform.coordinateValue(s.centerX));
        float motionAlpha = 1f;
        if (characterOf(s) != null) {
            double zoom = number(effective.props.get("zoom"), 1.0);
            float x = s.centerX == null ? Float.NaN : s.centerX;
            if (s.motion != null) {
                zoom = s.motion.zoom((float) zoom, clock);
                if (!Float.isNaN(x)) x = s.motion.x(x, clock);
                effective.with("zoom", zoom).with("yoffset",
                        number(effective.props.get("yoffset"), 0.0) + s.motion.yoffset(clock));
                if (!Float.isNaN(x)) effective.with("xcenter", Long.valueOf(Math.round(x)));
                motionAlpha = s.motion.alpha(clock);
            }
            s.drawnZoom = (float) zoom;
            s.drawnCenterX = x;
        }
        Transform.Placement p = effective.place(size[0], size[1], st.vw(), st.vh(), !credits);
        float alpha = s.alpha(clock) * p.alpha() * motionAlpha;
        if (alpha <= 0f) return;
        float x = p.x() + s.dx(clock) * st.vw();
        if (path != null && (s.tag.equals("veins") || s.tag.equals("vignette"))) {
            float fade = s.tag.equals("veins") ? (float) Math.max(0.0, Math.min(1.0, (clock - s.atlStart) / 1.5)) : 1f;
            boolean veins = s.tag.equals("veins");
            float zoom = veins ? 1.10f : 1f;
            float drift = veins ? veinDrift(Math.max(0.0, clock - s.atlStart)) - 0.05f * st.vw() * zoom : 0f;
            b.imageTransformed(path, st.x(drift), st.y(0f), st.vw() * zoom * st.scale(),
                    st.vh() * zoom * st.scale(), alpha * fade, 0f, 1, 1, p.additive());
            return;
        }
        if (credits && path != null && s.tag.endsWith("_sticker")) {
            StickerMotion motion = creditsSticker(s, clock);
            float sx = st.x(x + motion.x()), sy = st.y(p.y() + motion.y());
            float sw = p.w() * st.scale(), sh = p.h() * st.scale();
            if (motion.mirrored()) b.imageMirrored(path, sx, sy, sw, sh, alpha);
            else b.image(path, sx, sy, sw, sh, alpha);
            return;
        }
        if (isFaceOverlay(s.tag)) {
            float base = s.tag.equals("n_moving_mouth") ? (float) number(effective.props.get("xoffset"), 0.0) : 0f;
            float k = faceScale();
            p = new Transform.Placement(faceX(p.x(), base), faceY(p.y()), p.w() * k, p.h() * k,
                    p.alpha(), p.rotation(), p.xTiles(), p.yTiles(), p.additive());
            x = p.x() + s.dx(clock) * st.vw();
        } else if ("natsuki".equals(characterOf(s))) {
            natsuki = new float[]{x, p.y(), p.w()};
        }
        boolean characterGroup = characterOf(s) != null;
        float drawX = st.x(x), drawY = st.y(p.y());
        float drawW = p.w() * st.scale(), drawH = p.h() * st.scale();
        if (s.source.composite() && Composite.hasPupils(s.source)) {
            Composite.draw(b, s.source, drawX, drawY, drawW, drawH, alpha,
                    characterGroup ? st.scale() : 0f, clock - s.atlStart);
        } else if (s.source.composite()) {
            if (!b.imageCompositeTransformed(s.source.layers(), size[0], size[1],
                    drawX, drawY, drawW, drawH, alpha,
                    p.rotation(), p.xTiles(), p.yTiles(), p.additive())) {
                Composite.draw(b, s.source, drawX, drawY, drawW, drawH, alpha,
                        characterGroup ? st.scale() : 0f);
            }
        } else {
            float overlap = characterGroup ? st.scale() : 0f;
            if (dev.dokicraft.renpy.AtlFunctions.isPupilLayer(path)) {
                double[] d = path.endsWith("yuri/eyes2.png")
                        ? dev.dokicraft.renpy.AtlFunctions.yuripupilsJitter(clock - s.atlStart)
                        : dev.dokicraft.renpy.AtlFunctions.pupilDrift(clock);
                drawX += (float) d[0] * st.scale();
                drawY += (float) d[1] * st.scale();
            }
            b.imageTransformed(path, drawX - overlap * 0.5f, drawY - overlap * 0.5f,
                    drawW + overlap, drawH + overlap, alpha,
                    p.rotation(), p.xTiles(), p.yTiles(), p.additive());
        }
    }

    private float[] natsuki;

    private float faceScale() { return natsuki == null ? 0.9375f : natsuki[2] / 768f; }

    private float faceX(float x, float base) {
        return natsuki == null ? 640f + (x - 640f) * 0.9375f : natsuki[0] + (x - base - 256f) * faceScale();
    }

    private float faceY(float y) {
        return natsuki == null ? 735f + (y - 741.6f) * 0.9375f : natsuki[1] + (y + 26.4f) * faceScale();
    }

    private static boolean isFaceOverlay(String tag) {
        return tag.startsWith("n_eye") || tag.startsWith("n_rects") || tag.equals("n_moving_mouth")
                || tag.equals("natsuki_ghost_blood") || tag.equals("y_glitch_head");
    }

    private void drawRects(RenderBackend b, Stage st, Sprite s, double clock) {
        String[] spec = s.source.style().split(":");
        int count = Integer.parseInt(spec[1]), area = Integer.parseInt(spec[2]);
        float areaW = area / 10000, areaH = area % 10000;
        Transform eff = s.transform.at(clock - s.atlStart);
        float zoom = (float) number(eff.props.get("zoom"), 1.0);
        float px = (float) (number(eff.props.get("xpos"), 0) + number(eff.props.get("xoffset"), 0));
        float py = (float) (number(eff.props.get("ypos"), 0) + number(eff.props.get("yoffset"), 0));
        float alpha = (float) number(eff.props.get("alpha"), 1.0) * s.alpha(clock);
        if (alpha <= 0f) return;
        java.util.SplittableRandom random = new java.util.SplittableRandom((long) (clock * 30) ^ s.tag.hashCode());
        for (int i = 0; i < count; i++) {
            float x = px + (float) (random.nextDouble() - 0.5) * areaW * 2 * zoom;
            float y = py + (float) (random.nextDouble() - 0.5) * areaH * 2 * zoom;
            Draw.rect(b, st, faceX(x, 0f), faceY(y),
                    s.source.w() * zoom * faceScale(), s.source.h() * zoom * faceScale(), Draw.withAlpha(0xFF000000, alpha));
        }
    }

    private static double number(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static boolean isNoise(Sprite sprite) {
        return sprite != null && sprite.tag.equalsIgnoreCase("noise");
    }

    private static boolean isEarlyEndingCg(Sprite sprite) {
        if (sprite == null) return false;
        if (sprite.tag.equalsIgnoreCase("s_kill_early")) return true;
        String path = sprite.source.path();
        if (path == null) return false;
        String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
        return normalized.endsWith("/s_kill_early.png") || normalized.equals("s_kill_early.png");
    }

    private static String focusGroup(Sprite sprite) {
        String character = characterOf(sprite);
        return character == null ? "tag:" + sprite.tag : "character:" + character;
    }

    private static String characterOf(Sprite sprite) {
        String value = canonicalCharacter(sprite.tag);
        if (value != null) return value;
        if (sprite.name != null && !sprite.name.isEmpty()) {
            value = canonicalCharacter(sprite.name.get(0));
            if (value != null) return value;
        }
        String path = sprite.source.path();
        if (path != null) {
            String normalized = path.toLowerCase(Locale.ROOT).replace('\\', '/');
            for (String character : new String[]{"sayori", "natsuki", "yuri", "monika"})
                if (normalized.contains("/" + character + "/")) return character;
        }
        return null;
    }

    private static String canonicalCharacter(String value) {
        if (value == null) return null;
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        int space = normalized.indexOf(' ');
        if (space >= 0) normalized = normalized.substring(0, space);
        return switch (normalized) {
            case "s", "sayori" -> "sayori";
            case "n", "natsuki" -> "natsuki";
            case "y", "yuri" -> "yuri";
            case "m", "monika" -> "monika";
            default -> null;
        };
    }

    private void drawText(RenderBackend b, Stage st, Sprite s, double clock) {
        String text = typed(s, clock);
        double wipeStart = number(s.transform.props.get("wipe_start"), -1.0);
        String wiped = null;
        if (wipeStart >= 0) {
            double progress = (clock - s.atlStart - wipeStart)
                    / Math.max(0.001, number(s.transform.props.get("wipe_duration"), 1.0));
            if (progress <= 0) return;
            int[] mask = b.imageSize("images/menu/wipeleft.png");
            float front = (float) (progress * (mask == null ? 1280 : mask[0]));
            int end = 0;
            while (end < text.length() && b.textWidthWithFont(s.source.font(), text.substring(0, end + 1),
                    Math.max(1f, s.source.textSize()), false, false) <= front) end++;
            wiped = text.substring(0, end);
        }
        float fit = 1f;
        if (s.transform.props.get("lyric_row") instanceof java.util.List<?> row) {
            for (int i = 1; i < row.size(); i++) {
                java.util.List<?> left = (java.util.List<?>) row.get(i - 1), right = (java.util.List<?>) row.get(i);
                float need = (b.textWidthWithFont(s.source.font(), (String) left.get(1), s.source.textSize(), false, false)
                        + b.textWidthWithFont(s.source.font(), (String) right.get(1), s.source.textSize(), false, false)) / 2f + 6f;
                float apart = (float) (number(right.get(0), 0) - number(left.get(0), 0));
                if (need > apart) fit = Math.min(fit, apart / need);
            }
        }
        float size = Math.max(1f, s.source.textSize());
        String[] lines = text.split("\\n", -1);
        float[] lineWidths = new float[lines.length];
        float width = 0f;
        for (int i = 0; i < lines.length; i++) {
            lineWidths[i] = b.textWidthWithFont(s.source.font(), lines[i], size,
                    s.source.bold(), s.source.italic());
            width = Math.max(width, lineWidths[i]);
        }
        if (width <= 0f) {
            int longest = 0;
            for (String line : lines) longest = Math.max(longest, line.length());
            width = Math.max(size * 0.5f, longest * size * 0.58f);
            for (int i = 0; i < lines.length; i++)
                if (lineWidths[i] <= 0f) lineWidths[i] = lines[i].length() * size * 0.58f;
        }
        float lineHeight = size * 1.2f;
        float height = Math.max(size, lines.length * lineHeight);
        Transform.Placement p = s.transform.place(Math.max(1, (int) Math.ceil(width)),
                Math.max(1, (int) Math.ceil(height)), st.vw(), st.vh(), true, clock - s.atlStart);
        float alpha = s.alpha(clock) * p.alpha();
        if (alpha <= 0f) return;
        float x = p.x() + s.dx(clock) * st.vw();
        float zoom = fit * (float) number(s.transform.at(clock - s.atlStart).props.get("zoom"), 1.0);
        if (zoom != 1f) {
            size *= zoom;
            lineHeight *= zoom;
            for (int i = 0; i < lineWidths.length; i++) lineWidths[i] *= zoom;
        }
        float centerX = x + p.w() * 0.5f;
        boolean leftAligned = s.source.style() != null && s.source.style().toLowerCase(Locale.ROOT).startsWith("console_text");
        if (wiped != null) lines[0] = wiped;
        for (int i = 0; i < lines.length; i++) {
            float lineX = leftAligned ? x : centerX - lineWidths[i] * 0.5f;
            float lineY = p.y() + i * lineHeight;
            if ("poem_glitch".equalsIgnoreCase(s.source.style())) {
                b.textWithFont(s.source.font(), lines[i], st.x(lineX - 1.2f), st.y(lineY + 0.6f),
                        size * st.scale(), Draw.withAlpha(0xFF8A335C, alpha * 0.30f),
                        true, s.source.italic(), false);
                b.textWithFont(s.source.font(), lines[i], st.x(lineX + 1.0f), st.y(lineY - 0.4f),
                        size * st.scale(), Draw.withAlpha(0xFF3B263D, alpha * 0.24f),
                        true, s.source.italic(), false);
            }
            if (!leftAligned && hasDefaultOutline(s.source.style())) {
                b.textOutlinedWithFont(s.source.font(), lines[i], st.x(lineX), st.y(lineY), size * st.scale(),
                        s.source.textColor(), 0xAA000000, s.source.bold(), s.source.italic(), alpha,
                        2f * st.scale());
            } else {
                b.textWithFont(s.source.font(), lines[i], st.x(lineX), st.y(lineY), size * st.scale(),
                        Draw.withAlpha(s.source.textColor(), alpha), s.source.bold(), s.source.italic(), false);
            }
        }
    }

    static String typed(Sprite s, double clock) {
        String text = s.source.text();
        if (!"console_text_console".equalsIgnoreCase(s.source.style())) return text;
        int total = text.codePointCount(0, text.length());
        int shown = (int) Math.max(0.0, Math.floor((clock - s.cueStart) * 30.0 + 1e-6));
        return shown >= total ? text : text.substring(0, text.offsetByCodePoints(0, shown)) + "_";
    }

    private static boolean hasDefaultOutline(String style) {
        if (style == null) return true;
        String n = style.toLowerCase(java.util.Locale.ROOT);
        return n.equals("default") || n.equals("say_dialogue") || n.equals("normal");
    }

    private void drawEmitter(RenderBackend b, Stage st, Sprite s, double clock) {
        Transform effective = s.transform.at(clock - s.atlStart);
        Transform.Placement p = effective.place(1, 1, st.vw(), st.vh(), false);
        float alpha = s.alpha(clock) * p.alpha();
        if (alpha <= 0f) return;
        s.emitter.step(clock);
        int[] size = b.imageSize(s.emitterImage);
        if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) return;
        float w = size[0] * dev.dokicraft.renderer.scene.BloodEmitter.PARTICLE_ZOOM;
        float h = size[1] * dev.dokicraft.renderer.scene.BloodEmitter.PARTICLE_ZOOM;
        float originX = p.x(), originY = p.y();
        for (dev.dokicraft.renderer.scene.BloodEmitter.Particle q : s.emitter.particles()) {
            float a = q.alpha() * alpha;
            if (a <= 0.01f) continue;
            b.image(s.emitterImage, st.x(originX + q.x - w * 0.5f), st.y(originY + q.y - h * 0.5f),
                    w * st.scale(), h * st.scale(), a);
        }
    }
}
