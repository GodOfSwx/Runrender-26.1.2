package dev.runrender.runtime.client;

/** Geometry-only policy for one generated midpoint per source interval. No reindexing or history. */
final class RibbonTubeLod {
    private RibbonTubeLod() {}

    static boolean eligible(double[] xyzWidth, int rows, int sourcePoints, double fx, double fy, double fz) {
        // RibbonSpline can omit subdivisions on duplicates; stripPoint can also discard a row.
        // In either case parity no longer identifies generated points, so keep the complete strip.
        if (sourcePoints < 4 || rows != 2 * sourcePoints - 1) return false;
        double lengthSq = fx * fx + fy * fy + fz * fz;
        if (!(lengthSq > .99 && lengthSq < 1.01)) return false;
        for (int i = 0; i < rows * 7; i += 7) {
            double depth = xyzWidth[i] * fx + xyzWidth[i + 1] * fy + xyzWidth[i + 2] * fz;
            double width = xyzWidth[i + 3];
            if (!(Double.isFinite(depth) && depth >= 20 && width > 0 && width <= .18 && width * 160 <= depth)) {
                return false;
            }
        }
        return true;
    }

    static boolean redundant(int row, double[] strip, int[] colors, double[] dist, double twist, float tileLength) {
        int i = row * 7, a = i - 7, b = i + 7;
        // Preserve nonlinear taper, abrupt gradients and zero-alpha gaps, including feathered tips.
        double width = strip[i + 3];
        if (!(Math.abs(strip[a + 3] - strip[b + 3]) <= .2 * width
                && Math.abs(strip[a + 3] + strip[b + 3] - 2 * width) <= .001)) return false;
        int left = colors[row - 1], middle = colors[row], right = colors[row + 1];
        if ((left >>> 24) == 0 || (middle >>> 24) == 0 || (right >>> 24) == 0) return false;
        for (int shift = 0; shift < 32; shift += 8) {
            int l = left >>> shift & 255, m = middle >>> shift & 255, r = right >>> shift & 255;
            if (Math.abs(l - r) > 24 || Math.abs(l + r - 2 * m) > 2) return false;
        }

        // Keep absolute arc-length UVs; never span a large texture interval or a strong twist.
        double span = dist[row + 1] - dist[row - 1];
        if (!(span > 0 && span <= .25 * tileLength && Math.abs(twist * span) <= .16
                && Math.abs(dist[row - 1] + dist[row + 1] - 2 * dist[row]) <= .00002 * tileLength)) return false;

        double x = strip[b] - strip[a], y = strip[b + 1] - strip[a + 1], z = strip[b + 2] - strip[a + 2];
        double chordSq = x * x + y * y + z * z;
        if (!(chordSq > 1e-8 && chordSq <= .04)) return false;
        double ex = strip[i] - strip[a] - .5 * x;
        double ey = strip[i + 1] - strip[a + 1] - .5 * y;
        double ez = strip[i + 2] - strip[a + 2] - .5 * z;
        // Midpoint error <= 1/1000 block and <= 2% of the chord. Reject neighboring bends too:
        // their tangents determine the transported cross-section and its per-vertex lighting.
        return ex * ex + ey * ey + ez * ez <= Math.min(.000001, .0004 * chordSq)
                && aligned(strip, a - 7, x, y, z, chordSq) && aligned(strip, b, x, y, z, chordSq);
    }

    private static boolean aligned(double[] p, int i, double x, double y, double z, double chordSq) {
        double dx = p[i + 7] - p[i], dy = p[i + 8] - p[i + 1], dz = p[i + 9] - p[i + 2];
        double dot = x * dx + y * dy + z * dz;
        return dot > 0 && dot * dot >= .997 * chordSq * (dx * dx + dy * dy + dz * dz);
    }
}
