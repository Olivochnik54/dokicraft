package dev.dokicraft.renderer;

import dev.dokicraft.renderer.scene.SceneState;
import dev.dokicraft.renderer.scene.ImageSource;
import dev.dokicraft.renderer.scene.Sprite;
import dev.dokicraft.renderer.scene.Transform;

import java.util.ArrayList;
import java.util.List;

/** Отрисовка фонов (включая «призраков» уходящих фонов при переходах). */
public final class DDLCBackgroundRenderer {
    public void render(RenderBackend b, Stage st, SceneState scene) {
        Draw.rect(b, st, 0, 0, st.vw(), st.vh(), Theme.BLACK);
        List<Sprite> list = new ArrayList<>();
        for (Sprite s : scene.ghosts()) if (s.background && !s.front && !isCover(s) && !isNoise(s)) list.add(s);
        for (Sprite s : scene.sprites()) if (s.background && !s.front && !isCover(s) && !isNoise(s)) list.add(s);
        list.sort(SceneState.DRAW_ORDER);
        liftHighlight(list);
        for (Sprite s : list) draw(b, st, s, scene.clock);
    }

    /** `show black zorder 4` / `show white zorder 4`: a solid fill raised above the characters. */
    private static boolean isCover(Sprite s) { return s.background && !s.front && s.zorder >= 4 && s.source.solid(); }

    public void renderCovers(RenderBackend b, Stage st, SceneState scene) {
        List<Sprite> list = new ArrayList<>();
        for (Sprite s : scene.ghosts()) if (isCover(s)) list.add(s);
        for (Sprite s : scene.sprites()) if (isCover(s)) list.add(s);
        list.sort(SceneState.DRAW_ORDER);
        for (Sprite s : list) draw(b, st, s, scene.clock);
    }

    /** The `front` layer, above every screen. */
    public void renderFront(RenderBackend b, Stage st, SceneState scene, DDLCCharacterRenderer characters) {
        List<Sprite> list = new ArrayList<>();
        for (Sprite s : scene.ghosts()) if (s.front) list.add(s);
        for (Sprite s : scene.exitingSprites()) if (s.front && !list.contains(s)) list.add(s);
        for (Sprite s : scene.sprites()) if (s.front) list.add(s);
        if (list.isEmpty()) return;
        list.sort(java.util.Comparator.comparingInt((Sprite s) -> s.zorder).thenComparingLong(s -> s.order));
        b.nextLayer();
        for (Sprite s : list) {
            if (s.background) draw(b, st, s, scene.clock);
            else characters.drawFront(b, st, s, scene.clock);
        }
    }

    /** Draws the animated noise after characters and text, as the final scene layer. */
    public void renderNoiseOverlays(RenderBackend b, Stage st, SceneState scene) {
        List<Sprite> list = new ArrayList<>();
        for (Sprite s : scene.sprites()) if (isNoise(s) && !s.front) list.add(s);
        list.sort(SceneState.DRAW_ORDER);
        for (Sprite s : list) draw(b, st, s, scene.clock);
    }

    private static boolean isNoise(Sprite sprite) {
        return sprite != null && sprite.tag.equalsIgnoreCase("noise") && sprite.source.animatedFrames();
    }

    private static boolean isHighlight(Sprite s, String file) {
        return s.tag.equals("monika_bg_highlight") || s.tag.equals("monika_room_highlight")
                || file != null && (file.endsWith("monika_bg_highlight.png") || file.endsWith("monika_room_highlight.png"));
    }

    /** The cosmos highlight is drawn directly over monika_bg, whichever of the two was shown first. */
    private static void liftHighlight(java.util.List<Sprite> list) {
        Sprite highlight = null;
        for (Sprite s : list) if (s.tag.equals("monika_bg_highlight")) highlight = s;
        if (highlight == null) return;
        for (int i = 0; i < list.size(); i++) if (list.get(i).tag.equals("monika_bg")) {
            list.remove(highlight);
            for (int j = 0; j < list.size(); j++) if (list.get(j).tag.equals("monika_bg")) { list.add(j + 1, highlight); return; }
        }
    }

    private void draw(RenderBackend b, Stage st, Sprite s, double clock) { draw(b, st, s, clock, 1f); }

    /** Image.atl timeline: draw the previous frame, then the current one dissolving over it. */
    private void drawCues(RenderBackend b, Stage st, Sprite s, double clock, float extraAlpha) {
        ImageSource.CueState state = s.source.cueAt(clock - s.cueStart);
        if (state.previous() != null) draw(b, st, cueView(s, state.previous()), clock, extraAlpha);
        draw(b, st, cueView(s, state.current()), clock, extraAlpha * state.mix());
    }

    private static Sprite cueView(Sprite s, ImageSource frame) {
        Sprite view = new Sprite(s.tag, s.name, frame, s.background, s.transform);
        view.atNames.addAll(s.atNames);
        view.zorder = s.zorder; view.centerX = s.centerX; view.order = s.order; view.anim = s.anim; view.atlStart = s.atlStart; view.cueStart = s.cueStart;
        return view;
    }

    private void draw(RenderBackend b, Stage st, Sprite s, double clock, float extraAlpha) {
        if (s.source.hasCues()) { drawCues(b, st, s, clock, extraAlpha); return; }
        Transform effective = s.transform.at(clock - s.atlStart);
        Transform.Placement screenPlacement = effective.place(st.vw(), st.vh(), st.vw(), st.vh(), false);
        float a = s.alpha(clock);
        if (a <= 0f) return;
        float opacity = a * s.source.opacity() * screenPlacement.alpha() * extraAlpha;
        String file = s.source.path();
        // Phase from the scene clock: re-showing the image must not restart the 25 s wait.
        if (isHighlight(s, file)) opacity *= (float) dev.dokicraft.renpy.AtlFunctions.monikaAlpha(clock);
        if (opacity <= 0f) return;
        if ("console_bg".equalsIgnoreCase(s.tag)) {
            Draw.rect(b, st, 0, 0, 480, 180, Draw.withAlpha(0xFF333333, 0.75f * opacity));
            return;
        }
        if (s.source.solid()) {
            // No additive blend for flat fills: `additive k` is approximated by a translucent tint.
            float additive = screenPlacement.additive();
            float tint = additive > 0f ? Math.max(0.35f, 1f - additive) : 1f;
            Draw.rect(b, st, 0, 0, st.vw(), st.vh(), Draw.withAlpha(s.source.argb(), tint * opacity * ((s.source.argb() >>> 24) / 255f)));
            return;
        }
        // Animated scene overlays retain the full-canvas default but honor ATL alpha,
        // rotation, tiling and additive properties like an ordinary displayable.
        if (s.source.animatedFrames()) {
            String frame = s.source.frameAt(clock - s.atlStart);
            b.imageTransformed(frame, st.x(screenPlacement.x()), st.y(screenPlacement.y()),
                    screenPlacement.w() * st.scale(), screenPlacement.h() * st.scale(),
                    Math.min(opacity, 1f), screenPlacement.rotation(), screenPlacement.xTiles(),
                    screenPlacement.yTiles(), screenPlacement.additive());
            return;
        }
        // The early-ending CG is a portrait/tall composition, not a 16:9 background.
        if (isEarlyEndingCg(s) && s.source.path() != null) {
            int[] size = b.imageSize(s.source.path());
            if (size != null && size.length >= 2 && size[1] > 0) {
                float height = st.vh() * st.scale();
                float width = (size[0] * (st.vh() / (float) size[1])) * st.scale();
                b.image(s.source.path(), st.x(240f), st.y(0f), width, height, opacity);
            }
            return;
        }
        // Act 1 ending and glitch_color layers: native image size under the exact ATL, not a stretched canvas.
        if (isNativeSizeLayer(s)) {
            String frame = s.source.animatedFrames() ? s.source.frameAt(clock - s.atlStart) : s.source.path();
            int[] size = frame == null ? null : b.imageSize(frame);
            if (size == null || size.length < 2) return;
            Transform.Placement p = effective.place(size[0], size[1], st.vw(), st.vh(), true);
            b.imageTransformed(frame, st.x(p.x()), st.y(p.y()), p.w() * st.scale(), p.h() * st.scale(),
                    Math.min(opacity, 1f), p.rotation(), p.xTiles(), p.yTiles(), p.additive());
            return;
        }
        // Step 12.86: the seated Monika / room layers never move. Whatever ATL the script attaches
        // (a scroll meant for the starfield), they stay at x = 0, y = 0 of the canvas.
        if (!s.source.composite() && isRoomLayer(s.source.path())) {
            b.image(s.source.path(), st.x(0f), st.y(0f), st.vw() * st.scale(), st.vh() * st.scale(), opacity);
            return;
        }
        // Generic backgrounds fill the 1280x720 canvas, but their ATL properties
        // now modify that canvas instead of being silently discarded.
        float x = st.x(screenPlacement.x()), y = st.y(screenPlacement.y());
        float width = screenPlacement.w() * st.scale(), height = screenPlacement.h() * st.scale();
        if (drawScrollingSpace(b, st, s, screenPlacement, effective, x, y, width, height, opacity, clock)) return;
        if (s.source.composite()) {
            if (!b.imageCompositeTransformed(s.source.layers(), s.source.w(), s.source.h(), x, y, width, height,
                    opacity, screenPlacement.rotation(), screenPlacement.xTiles(), screenPlacement.yTiles(),
                    screenPlacement.additive())) {
                Composite.draw(b, s.source, x, y, width, height, opacity);
            }
        } else if (s.source.path() != null) {
            b.imageTransformed(s.source.path(), x, y, width, height, opacity,
                    screenPlacement.rotation(), screenPlacement.xTiles(), screenPlacement.yTiles(),
                    screenPlacement.additive());
        }
    }

    /** Space drift speed in virtual pixels per second (leftwards). */
    private static final float SPACE_SCROLL_SPEED = 45f;
    /** Escape hatch: -Ddokicraft.scrollMonikaBg=true scrolls monika_bg(.png/_glitch) like Step 12.86 did. */
    private static final boolean LEGACY_SCROLL_BG = Boolean.getBoolean("dokicraft.scrollMonikaBg");

    /**
     * script-ch30.rpy: mask_2 loops xoffset 1280 -> 0 over 1200 s, mask_3 over 180 s (xtile 3). These two
     * starfield strips are the ONLY scrolling layers; monika_bg / monika_bg_glitch / monika_room /
     * room.png / highlights carry the seated Monika and the window frames and never move.
     */
    static float scrollSpeed(String path) {
        if (path == null) return 0f;
        String n = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        if (n.equals("mask_2.png")) return 1280f / 1200f;
        if (n.equals("mask_3.png")) return 1280f / 180f;
        if (LEGACY_SCROLL_BG && (n.equals("monika_bg.png") || n.equals("monika_bg_glitch.png"))) return SPACE_SCROLL_SPEED;
        return 0f;
    }

    private static boolean isSpaceLayer(String path) {
        if (path == null) return false;
        String n = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        return scrollSpeed(path) > 0f;
    }

    /** The fixed room layers: room.png, monika_room.png and monika_room_highlight.png (never scrolled). */
    static boolean isRoomLayer(String path) {
        if (path == null) return false;
        String n = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        boolean inMonikaCg = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/').contains("cg/monika/");
        return inMonikaCg && (n.equals("room.png") || n.equals("monika_room.png") || n.equals("monika_room_highlight.png")
                || (!LEGACY_SCROLL_BG && (n.equals("monika_bg.png") || n.equals("monika_bg_glitch.png")
                || n.equals("monika_bg_highlight.png"))));
    }

    /**
     * Acts 3 and 4: only the starfield layer (monika_bg / monika_bg_glitch) drifts, forever, behind
     * the windows. The room layers (monika_room, highlights, the seated Monika) are always composited
     * at the sprite's STATIC placement, so a script ATL that moves "the composite" can no longer drag a
     * duplicate of the room across the window panes. If the script's ATL moves the sprite, that motion is
     * applied to the starfield alone (wrapped seamlessly); otherwise the engine supplies the drift.
     */
    private boolean drawScrollingSpace(RenderBackend b, Stage st, Sprite s, Transform.Placement placement,
                                       Transform effective, float x, float y, float width, float height,
                                       float opacity, double clock) {
        java.util.List<String> backdrop = new ArrayList<>();
        java.util.List<ImageSource.Layer> rest = new ArrayList<>();
        int canvasW = 1280;
        if (s.source.composite() && s.source.layers() != null) {
            canvasW = Math.max(1, s.source.w());
            for (ImageSource.Layer layer : s.source.layers()) {
                if (isSpaceLayer(layer.path())) backdrop.add(layer.path()); else rest.add(layer);
            }
        } else if (isSpaceLayer(s.source.path())) {
            backdrop.add(s.source.path());
        }
        if (backdrop.isEmpty()) return false;
        int[] size = b.imageSize(backdrop.get(0));
        if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) return false;

        double t = clock - s.atlStart;
        float soon = s.transform.at(t + 0.5).place(st.vw(), st.vh(), st.vw(), st.vh(), false).x();
        boolean scriptMoves = Math.abs(soon - placement.x()) > 0.01f;
        float scaleX = width / canvasW;
        float tileW = Math.max(1f, size[0] * scaleX);
        float tileH = height * (s.source.composite() ? (size[1] / (float) Math.max(1, s.source.h())) : 1f);
        float origin = scriptMoves ? x : x - (float) ((clock * SPACE_SCROLL_SPEED * scaleX) % tileW);
        float first = origin - (float) Math.ceil(origin / tileW) * tileW;
        float right = st.x(st.vw());
        for (String path : backdrop) {
            int[] ps = b.imageSize(path);
            float pw = ps != null && ps.length >= 2 && ps[0] > 0 ? ps[0] * scaleX : tileW;
            float po = scriptMoves ? x : x - (float) ((clock * scrollSpeed(path) * scaleX) % pw);
            float pf = po - (float) Math.ceil(po / pw) * pw;
            for (float tx = pf; tx < right; tx += pw) b.image(path, tx, y, pw, tileH, opacity);
        }

        if (!rest.isEmpty()) {
            // Room layers (room.png + monika_room.png + monika_room_highlight.png, masks) ignore the sprite's
            // placement and ATL motion entirely: strictly x = 0, y = 0 over the whole 1280x720 canvas.
            float rx = st.x(0f), ry = st.y(0f);
            float rw = st.vw() * st.scale(), rh = st.vh() * st.scale();
            int cw = Math.max(1, s.source.w()), ch = Math.max(1, s.source.h());
            if (!b.imageCompositeTransformed(rest, cw, ch, rx, ry, rw, rh, opacity, 0f, 1, 1, 0f)) {
                Composite.draw(b, ImageSource.composite(cw, ch, rest), rx, ry, rw, rh, opacity);
            }
        }
        return true;
    }

    private static double number(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static boolean isNativeSizeLayer(Sprite sprite) {
        String tag = sprite.tag.toLowerCase(java.util.Locale.ROOT);
        if (tag.equals("s_kill_early")) return false;
        return tag.startsWith("s_kill") || tag.startsWith("glitch_color");
    }

    private static boolean isEarlyEndingCg(Sprite sprite) {
        if (sprite == null) return false;
        if ("s_kill_early".equalsIgnoreCase(sprite.tag)) return true;
        String path = sprite.source.path();
        if (path == null) return false;
        String normalized = path.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        return normalized.endsWith("/s_kill_early.png") || normalized.equals("s_kill_early.png");
    }

}
