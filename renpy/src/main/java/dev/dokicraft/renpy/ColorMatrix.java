package dev.dokicraft.renpy;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ren'Py 5x5 colour matrix (im.matrix / TintMatrix / SaturationMatrix ...). Row-major, applied to the
 * column vector [r g b a 1] with every channel in 0..1. {@code a * b} applies b first, then a.
 */
public final class ColorMatrix implements PyBinaryOperator {
    private final double[] m;

    public ColorMatrix(double[] values) {
        if (values == null || values.length != 25) throw new RenPyException("TypeError: a colour matrix needs 25 values");
        this.m = values.clone();
    }

    public double[] values() { return m.clone(); }

    public static ColorMatrix identity() {
        double[] v = new double[25];
        for (int i = 0; i < 5; i++) v[i * 5 + i] = 1;
        return new ColorMatrix(v);
    }

    public static ColorMatrix tint(double r, double g, double b) {
        double[] v = identity().m; v[0] = r; v[6] = g; v[12] = b; return new ColorMatrix(v);
    }

    public static ColorMatrix saturation(double level, double dr, double dg, double db) {
        double s = 1 - level;
        double[] v = identity().m;
        v[0] = dr * s + level; v[1] = dg * s;         v[2] = db * s;
        v[5] = dr * s;         v[6] = dg * s + level; v[7] = db * s;
        v[10] = dr * s;        v[11] = dg * s;        v[12] = db * s + level;
        return new ColorMatrix(v);
    }

    public static ColorMatrix brightness(double amount) {
        double[] v = identity().m; v[4] = amount; v[9] = amount; v[14] = amount; return new ColorMatrix(v);
    }

    public static ColorMatrix contrast(double c) {
        double[] v = identity().m;
        double off = 0.5 * (1 - c);
        v[0] = c; v[6] = c; v[12] = c; v[4] = off; v[9] = off; v[14] = off;
        return new ColorMatrix(v);
    }

    public static ColorMatrix invert() {
        double[] v = identity().m;
        v[0] = -1; v[6] = -1; v[12] = -1; v[4] = 1; v[9] = 1; v[14] = 1;
        return new ColorMatrix(v);
    }

    public static ColorMatrix opacity(double o) {
        double[] v = identity().m; v[18] = o; return new ColorMatrix(v);
    }

    /** Maps black to {@code black} and white to {@code white} by luminance. */
    public static ColorMatrix colorize(double[] black, double[] white) {
        double[] v = new double[25];
        double[] lum = {0.2126, 0.7152, 0.0722};
        for (int row = 0; row < 3; row++) {
            double span = white[row] - black[row];
            for (int col = 0; col < 3; col++) v[row * 5 + col] = span * lum[col];
            v[row * 5 + 4] = black[row];
        }
        v[18] = 1; v[24] = 1;
        return new ColorMatrix(v);
    }

    public ColorMatrix multiply(ColorMatrix other) {
        double[] out = new double[25];
        for (int r = 0; r < 5; r++)
            for (int c = 0; c < 5; c++) {
                double sum = 0;
                for (int k = 0; k < 5; k++) sum += m[r * 5 + k] * other.m[k * 5 + c];
                out[r * 5 + c] = sum;
            }
        return new ColorMatrix(out);
    }

    @Override public Object applyBinary(String operator, Object right) {
        if (operator.equals("*") && right instanceof ColorMatrix other) return multiply(other);
        throw new RenPyException("TypeError: unsupported operand for colour matrix: " + operator);
    }

    /** Applies the matrix to one non-premultiplied ARGB pixel. */
    public int apply(int argb) {
        double a = ((argb >>> 24) & 255) / 255.0, r = ((argb >>> 16) & 255) / 255.0,
                g = ((argb >>> 8) & 255) / 255.0, b = (argb & 255) / 255.0;
        double nr = m[0] * r + m[1] * g + m[2] * b + m[3] * a + m[4];
        double ng = m[5] * r + m[6] * g + m[7] * b + m[8] * a + m[9];
        double nb = m[10] * r + m[11] * g + m[12] * b + m[13] * a + m[14];
        double na = m[15] * r + m[16] * g + m[17] * b + m[18] * a + m[19];
        return (to8(na) << 24) | (to8(nr) << 16) | (to8(ng) << 8) | to8(nb);
    }

    private static int to8(double v) { return (int) Math.round(Math.max(0, Math.min(1, v)) * 255); }

    // ----------------------------------------------------------------- derived displayables
    private static final String PREFIX = "\u0001src:";
    private static final Map<String, Object> DERIVED = new ConcurrentHashMap<>();
    private static final AtomicLong IDS = new AtomicLong();

    /** Registers a non-file displayable (colour-matrix image, nested composite) and returns a pseudo path. */
    public static String registerDerived(Object displayable) {
        String key = PREFIX + IDS.incrementAndGet();
        DERIVED.put(key, displayable);
        return key;
    }

    public static boolean isDerivedPath(String path) { return path != null && path.startsWith(PREFIX); }
    public static Object derived(String path) { return DERIVED.get(path); }

    /** Parses either 25 numbers or a list of 20/25 numbers. */
    public static ColorMatrix fromValues(List<Object> a) {
        List<Object> values = a.size() == 1 && a.get(0) instanceof List<?> l ? new java.util.ArrayList<>(l) : a;
        if (values.size() != 25 && values.size() != 20) throw new RenPyException("TypeError: im.matrix expects 20 or 25 values");
        double[] v = new double[25];
        for (int i = 0; i < values.size(); i++) v[i] = Py.dbl(values.get(i));
        if (values.size() == 20) v[24] = 1;
        return new ColorMatrix(v);
    }
}
