package dev.tetraform.client.render;

import dev.tetraform.math.SliceFrame;

/**
 * The slice seen edge-on: a straight line through the z-w plane, cut into the pieces that lie in each unit square.
 * Walking it square by square finds exactly the blocks a render section shows, once for all 256 (x, y) at a time.
 */
final class SliceLine {
    /** Edges of a unit square: z-, z+, w-, w+ (Direction4 ordinal minus 4). */
    static final int Z0 = 0, Z1 = 1, W0 = 2, W1 = 3;

    int count;
    final int[] z = new int[48], w = new int[48];
    /** Piece i runs from u0 to u1 along the view's own z' axis, entering through edge in and leaving through edge out. */
    final double[] u0 = new double[48], u1 = new double[48];
    final int[] in = new int[48], out = new int[48];

    double c, s, depth;

    /** Direction of z' in the (z, w) plane, and the offset of the slice along its normal. */
    void set(SliceFrame f, double depth) {
        c = f.get(1, 1);
        s = f.get(2, 1);
        this.depth = depth;
    }

    /** Collects the squares whose centres project into [lo, hi) on the z' axis (each square has one owner). */
    void walk(double lo, double hi) {
        count = 0;
        double u = lo - 1.5, end = hi + 1.5;
        int zi = (int) Math.floor(c * u - s * depth), wi = (int) Math.floor(s * u + c * depth);
        int zs = c > 0 ? 1 : -1, ws = s > 0 ? 1 : -1;
        int edge = Z0;
        while (u < end) {
            // crossings come from the grid line itself, not from adding steps up, so neighbours agree to the last bit
            double uz = Math.abs(c) < 1.0E-12 ? Double.POSITIVE_INFINITY : ((zs > 0 ? zi + 1 : zi) + s * depth) / c;
            double uw = Math.abs(s) < 1.0E-12 ? Double.POSITIVE_INFINITY : ((ws > 0 ? wi + 1 : wi) - c * depth) / s;
            boolean viaZ = uz <= uw;
            double next = viaZ ? uz : uw;
            double centre = c * (zi + 0.5) + s * (wi + 0.5);
            if (centre >= lo && centre < hi && next - u > 1.0E-5) {
                int i = count++;
                z[i] = zi;
                w[i] = wi;
                u0[i] = u;
                u1[i] = next;
                in[i] = edge;
                out[i] = viaZ ? (zs > 0 ? Z1 : Z0) : (ws > 0 ? W1 : W0);
            }
            if (viaZ) {
                zi += zs;
                edge = zs > 0 ? Z0 : Z1;
            } else {
                wi += ws;
                edge = ws > 0 ? W0 : W1;
            }
            u = next;
        }
    }

    /** True when z' runs mostly along z, false when it runs mostly along w (ties go to z). */
    boolean alongZ() {
        return Math.abs(c) >= Math.abs(s) - 1.0E-9;
    }

    /** True when the model axis (z or w, whichever the slice follows) runs backwards along z'. */
    boolean mirrored() {
        return (alongZ() ? c : s) < 0;
    }

    /** How far point u is across square i along the followed axis, 0 to 1. */
    float across(int i, double u) {
        double t = alongZ() ? c * u - s * depth - z[i] : s * u + c * depth - w[i];
        return t < 0 ? 0f : t > 1 ? 1f : (float) t;
    }
}
