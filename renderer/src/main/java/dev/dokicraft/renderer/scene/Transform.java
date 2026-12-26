package dev.dokicraft.renderer.scene;

import dev.dokicraft.renpy.AtlProgram;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ATL transform properties used by the scene renderer. Long values represent
 * pixels while Double values represent a fraction of the parent dimension.
 */
public final class Transform {
    public final Map<String, Object> props = new LinkedHashMap<>();
    /** ATL programs are evaluated against the scene clock on each frame. */
    public final List<AtlProgram> programs = new ArrayList<>();

    public Transform() {}
    public Transform(Map<String, Object> p) { if (p != null) props.putAll(p); }
    public Transform with(String k, Object v) { props.put(k, v); return this; }
    public static Object coordinateValue(float value) {
        // Avoid Java's numeric conditional promotion (Long/Double would both become Double).
        if (Math.abs(value) > 1f) return Long.valueOf(Math.round(value));
        return Double.valueOf(value);
    }
    public static Transform animated(AtlProgram p) { Transform t = new Transform(); t.programs.add(p); return t; }
    public boolean animated() { return !programs.isEmpty(); }

    /** Effective static properties at the specified time after the displayable appeared. */
    public Transform at(double elapsed) {
        Transform eff = new Transform(props);
        for (AtlProgram p : programs)
            eff = eff.merged(new Transform(p.evaluate(elapsed, eff.props)));
        return eff;
    }
    public Transform placeAt(double elapsed, int imgW, int imgH, int vw, int vh, boolean characterDefaults) {
        return (animated() ? at(elapsed) : this);
    }
    public Placement place(int imgW, int imgH, int vw, int vh, boolean characterDefaults, double elapsed) {
        return (animated() ? at(elapsed) : this).place(imgW, imgH, vw, vh, characterDefaults);
    }
    public Transform merged(Transform over) {
        Transform t = new Transform(props);
        t.programs.addAll(programs);
        if (over != null) {
            t.programs.addAll(over.programs);
            // Position pairs are mutually exclusive in Ren'Py: the most recently
            // applied pair replaces the earlier alignment/anchor coordinate.
            if (over.props.containsKey("xalign")) { t.props.remove("xpos"); t.props.remove("xanchor"); t.props.remove("xcenter"); }
            if (over.props.containsKey("yalign")) { t.props.remove("ypos"); t.props.remove("yanchor"); t.props.remove("ycenter"); }
            if (over.props.containsKey("xcenter")) { t.props.remove("xalign"); t.props.remove("xpos"); t.props.remove("xanchor"); }
            if (over.props.containsKey("ycenter")) { t.props.remove("yalign"); t.props.remove("ypos"); t.props.remove("yanchor"); }
            if (over.props.containsKey("xpos") || over.props.containsKey("xanchor")) { t.props.remove("xalign"); t.props.remove("xcenter"); }
            if (over.props.containsKey("ypos") || over.props.containsKey("yanchor")) { t.props.remove("yalign"); t.props.remove("ycenter"); }
            t.props.putAll(over.props);
        }
        return t;
    }

    /** Geometry and GPU-independent ATL effects for one displayable. */
    public record Placement(float x, float y, float w, float h, float alpha,
                            float rotation, int xTiles, int yTiles, float additive) {}

    private static double num(Object o, double dflt) {
        if (o instanceof Number n) return n.doubleValue();
        if (o instanceof Boolean b) return b ? 1.0 : 0.0;
        return dflt;
    }
    private static double res(Object o, double span, double dflt) {
        if (o == null) return dflt;
        if (o instanceof Long || o instanceof Integer) return ((Number) o).doubleValue();
        return ((Number) o).doubleValue() * span;
    }
    private static int tiles(Object value) {
        int result = (int) Math.round(num(value, 1.0));
        return Math.max(1, Math.min(32, result));
    }

    /**
     * Places and sizes the transformed texture. Rotation uses the enclosing
     * axis-aligned bounds; the platform backend bakes the same rotation into a
     * cached texture, so position and rendered bounds stay in agreement.
     */
    public Placement place(int imgW, int imgH, int vw, int vh, boolean characterDefaults) {
        double zoom = Math.max(0.001, num(props.get("zoom"), 1.0));
        double tileX = tiles(props.get("xtile"));
        double tileY = tiles(props.get("ytile"));
        double baseW = imgW * zoom * num(props.get("xzoom"), 1.0) * tileX;
        double baseH = imgH * zoom * num(props.get("yzoom"), 1.0) * tileY;
        double rotation = num(props.get("rotate"), 0.0);
        double radians = Math.toRadians(rotation);
        double cos = Math.abs(Math.cos(radians)), sin = Math.abs(Math.sin(radians));
        double w = baseW * cos + baseH * sin;
        double h = baseW * sin + baseH * cos;

        double px, ax, py, ay;
        if (props.containsKey("xalign")) { double a = num(props.get("xalign"), 0); px = a * vw; ax = a * w; }
        else if (props.containsKey("xcenter")) { px = res(props.get("xcenter"), vw, 0); ax = 0.5 * w; }
        else {
            px = res(props.get("xpos"), vw, characterDefaults ? 0.5 * vw : 0);
            ax = props.containsKey("xanchor") ? res(props.get("xanchor"), w, 0)
                    : (characterDefaults && !props.containsKey("xpos") ? 0.5 * w : 0);
        }
        if (props.containsKey("yalign")) { double a = num(props.get("yalign"), 0); py = a * vh; ay = a * h; }
        else if (props.containsKey("ycenter")) { py = res(props.get("ycenter"), vh, 0); ay = 0.5 * h; }
        else {
            py = res(props.get("ypos"), vh, characterDefaults ? vh : 0);
            ay = props.containsKey("yanchor") ? res(props.get("yanchor"), h, 0)
                    : (characterDefaults && !props.containsKey("ypos") ? h : 0);
        }
        double additive = num(props.get("additive"), 0.0);
        double alpha = Math.max(0.0, Math.min(1.0, num(props.get("alpha"), 1.0)));
        return new Placement((float) (px - ax + num(props.get("xoffset"), 0)),
                (float) (py - ay + num(props.get("yoffset"), 0)),
                (float) w, (float) h, (float) alpha, (float) rotation,
                (int) tileX, (int) tileY, (float) Math.max(0.0, Math.min(4.0, additive)));
    }
}
