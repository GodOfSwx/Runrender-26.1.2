package dev.runrender.runtime.client;

import dev.runrender.runtime.RunRenderMod;
import net.minecraft.resources.Identifier;

import java.util.Locale;

/**
 * Generates clean, outward-wound procedural 3D Wavefront OBJ meshes (with smooth vertex normals and UVs)
 * cached once by {@link ObjMeshCache} so GpuMeshCache and CPU fallback render real 3D geometry cleanly.
 */
final class ProceduralMesh3D {
    private static final String PREFIX = "procedural/";

    private ProceduralMesh3D() {}

    static boolean isProcedural(Identifier id) {
        return id != null && RunRenderMod.ID.equals(id.getNamespace()) && id.getPath().startsWith(PREFIX);
    }

    static ObjMesh build(Identifier id, boolean flipV) {
        if (!isProcedural(id)) return ObjMesh.EMPTY;
        String spec = id.getPath().substring(PREFIX.length());
        String[] parts = spec.split("/");
        if (parts.length == 0) return ObjMesh.EMPTY;

        String objSource = switch (parts[0]) {
            case "cube" -> buildCube();
            case "pyramid" -> buildPyramid();
            case "sphere" -> buildSphere(parsePrefixedInt(parts, 1, 'f', 16, 6, 48));
            case "cone" -> buildCone(parsePrefixedInt(parts, 1, 'f', 16, 3, 64));
            case "cylinder" -> buildCylinder(parsePrefixedInt(parts, 1, 'f', 16, 3, 64));
            case "torus" -> buildTorus(parts.length > 1 ? parts[1] : "");
            case "arc_blade" -> buildArcBlade(parts.length > 1 ? parts[1] : "");
            case "ring_shell" -> buildRingShell(parts.length > 1 ? parts[1] : "");
            default -> "";
        };
        return objSource.isEmpty() ? ObjMesh.EMPTY : ObjMesh.parse(objSource, null, flipV);
    }

    private static String buildCube() {
        return """
                v -0.5 -0.5  0.5
                v  0.5 -0.5  0.5
                v  0.5  0.5  0.5
                v -0.5  0.5  0.5
                v -0.5 -0.5 -0.5
                v  0.5 -0.5 -0.5
                v  0.5  0.5 -0.5
                v -0.5  0.5 -0.5
                vt 0 0
                vt 1 0
                vt 1 1
                vt 0 1
                vn  0  0  1
                vn  0  0 -1
                vn  0  1  0
                vn  0 -1  0
                vn  1  0  0
                vn -1  0  0
                f 1/1/1 2/2/1 3/3/1 4/4/1
                f 6/1/2 5/2/2 8/3/2 7/4/2
                f 4/1/3 3/2/3 7/3/3 8/4/3
                f 5/1/4 6/2/4 2/3/4 1/4/4
                f 2/1/5 6/2/5 7/3/5 3/4/5
                f 5/1/6 1/2/6 4/3/6 8/4/6
                """;
    }

    private static String buildPyramid() {
        return """
                v -0.5 -0.5  0.5
                v  0.5 -0.5  0.5
                v  0.5 -0.5 -0.5
                v -0.5 -0.5 -0.5
                v  0.0  0.5  0.0
                vt 0.0 0.0
                vt 1.0 0.0
                vt 1.0 1.0
                vt 0.0 1.0
                vt 0.5 1.0
                vn  0.0 -1.0  0.0
                vn  0.0  0.447214  0.894427
                vn  0.894427  0.447214  0.0
                vn  0.0  0.447214 -0.894427
                vn -0.894427  0.447214  0.0
                f 4/1/1 3/2/1 2/3/1 1/4/1
                f 1/1/2 2/2/2 5/5/2
                f 2/1/3 3/2/3 5/5/3
                f 3/1/4 4/2/4 5/5/4
                f 4/1/5 1/2/5 5/5/5
                """;
    }

    private static String buildSphere(int slices) {
        int stacks = Math.max(4, (slices * 3) / 4);
        var sb = new StringBuilder(slices * stacks * 96);
        for (int i = 0; i <= stacks; i++) {
            double v = (double) i / stacks;
            double phi = v * Math.PI;
            double y = -0.5 * Math.cos(phi);
            double r = 0.5 * Math.sin(phi);
            double ny = -Math.cos(phi);
            double sinPhi = Math.sin(phi);
            for (int j = 0; j <= slices; j++) {
                double u = (double) j / slices;
                double theta = u * Math.TAU;
                double c = Math.cos(theta), s = Math.sin(theta);
                double nx = sinPhi * c, nz = sinPhi * s;
                sb.append(String.format(Locale.ROOT, "v %.6f %.6f %.6f\n", r * c, y, r * s));
                sb.append(String.format(Locale.ROOT, "vt %.6f %.6f\n", u, v));
                sb.append(String.format(Locale.ROOT, "vn %.6f %.6f %.6f\n", nx, ny, nz));
            }
        }
        int rowStride = slices + 1;
        for (int i = 0; i < stacks; i++) {
            for (int j = 0; j < slices; j++) {
                int i0 = i * rowStride + j + 1;
                int i1 = (i + 1) * rowStride + j + 1;
                int i2 = (i + 1) * rowStride + j + 2;
                int i3 = i * rowStride + j + 2;
                appendQuad(sb, i0, i1, i2, i3);
            }
        }
        return sb.toString();
    }

    private static String buildCone(int facets) {
        var sb = new StringBuilder(facets * 140);
        double slopeY = 0.5 / Math.hypot(1.0, 0.5);
        double slopeR = 1.0 / Math.hypot(1.0, 0.5);

        // Vertices 1..facets+1: bottom ring for side; apex indices facets+2..2*facets+2; bottom cap center at 2*facets+3, ring 2*facets+4..3*facets+4
        for (int j = 0; j <= facets; j++) {
            double u = (double) j / facets;
            double th = u * Math.TAU;
            double c = Math.cos(th), s = Math.sin(th);
            sb.append(String.format(Locale.ROOT, "v %.6f -0.5 %.6f\n", 0.5 * c, 0.5 * s));
            sb.append(String.format(Locale.ROOT, "vt %.6f 0.0\n", u));
            sb.append(String.format(Locale.ROOT, "vn %.6f %.6f %.6f\n", c * slopeR, slopeY, s * slopeR));
        }
        for (int j = 0; j < facets; j++) {
            double u = (j + 0.5) / facets;
            double th = u * Math.TAU;
            double c = Math.cos(th), s = Math.sin(th);
            sb.append(String.format(Locale.ROOT, "v 0.0 0.5 0.0\nvt %.6f 1.0\nvn %.6f %.6f %.6f\n",
                    u, c * slopeR, slopeY, s * slopeR));
        }
        int capCenter = facets + 1 + facets + 1;
        sb.append("v 0.0 -0.5 0.0\nvt 0.5 0.5\nvn 0.0 -1.0 0.0\n");
        for (int j = 0; j <= facets; j++) {
            double th = (double) j / facets * Math.TAU;
            double c = Math.cos(th), s = Math.sin(th);
            sb.append(String.format(Locale.ROOT, "v %.6f -0.5 %.6f\nvt %.6f %.6f\nvn 0.0 -1.0 0.0\n",
                    0.5 * c, 0.5 * s, 0.5 + 0.5 * c, 0.5 + 0.5 * s));
        }
        for (int j = 0; j < facets; j++) {
            int b0 = j + 1, b1 = j + 2, apex = facets + 2 + j;
            appendTri(sb, b0, apex, b1);
            int cb0 = capCenter + 1 + j, cb1 = capCenter + 2 + j;
            appendTri(sb, capCenter, cb0, cb1);
        }
        return sb.toString();
    }

    private static String buildCylinder(int facets) {
        var sb = new StringBuilder(facets * 180);
        // Side vertices: bottom ring (1..facets+1), top ring (facets+2..2*facets+2)
        for (int row = 0; row <= 1; row++) {
            double y = row == 0 ? -0.5 : 0.5;
            for (int j = 0; j <= facets; j++) {
                double u = (double) j / facets;
                double th = u * Math.TAU;
                double c = Math.cos(th), s = Math.sin(th);
                sb.append(String.format(Locale.ROOT, "v %.6f %.6f %.6f\nvt %.6f %.1f\nvn %.6f 0.0 %.6f\n",
                        0.5 * c, y, 0.5 * s, u, (double) row, c, s));
            }
        }
        int topStart = facets + 2;
        for (int j = 0; j < facets; j++) {
            appendQuad(sb, j + 1, topStart + j, topStart + j + 1, j + 2);
        }

        // Caps: bottom (-Y) & top (+Y)
        int botCenter = (facets + 1) * 2 + 1;
        sb.append("v 0.0 -0.5 0.0\nvt 0.5 0.5\nvn 0.0 -1.0 0.0\n");
        for (int j = 0; j <= facets; j++) {
            double th = (double) j / facets * Math.TAU;
            double c = Math.cos(th), s = Math.sin(th);
            sb.append(String.format(Locale.ROOT, "v %.6f -0.5 %.6f\nvt %.6f %.6f\nvn 0.0 -1.0 0.0\n",
                    0.5 * c, 0.5 * s, 0.5 + 0.5 * c, 0.5 + 0.5 * s));
        }
        int topCenter = botCenter + facets + 2;
        sb.append("v 0.0 0.5 0.0\nvt 0.5 0.5\nvn 0.0 1.0 0.0\n");
        for (int j = 0; j <= facets; j++) {
            double th = (double) j / facets * Math.TAU;
            double c = Math.cos(th), s = Math.sin(th);
            sb.append(String.format(Locale.ROOT, "v %.6f 0.5 %.6f\nvt %.6f %.6f\nvn 0.0 1.0 0.0\n",
                    0.5 * c, 0.5 * s, 0.5 + 0.5 * c, 0.5 + 0.5 * s));
        }
        for (int j = 0; j < facets; j++) {
            appendTri(sb, botCenter, botCenter + 1 + j, botCenter + 2 + j);
            appendTri(sb, topCenter, topCenter + 2 + j, topCenter + 1 + j);
        }
        return sb.toString();
    }

    private static String buildTorus(String query) {
        double radius = parseMilliParam(query, "r", 0.75, 0.05, 16.0);
        double tubeRadius = parseMilliParam(query, "t", 0.22, 0.01, radius * 0.98);
        int segs = parseIntParam(query, "s", 24, 6, 64);
        int prof = parseIntParam(query, "p", 12, 4, 24);
        var sb = new StringBuilder(segs * prof * 96);
        for (int i = 0; i <= segs; i++) {
            double uFrac = (double) i / segs;
            double u = uFrac * Math.TAU;
            double cu = Math.cos(u), su = Math.sin(u);
            for (int j = 0; j <= prof; j++) {
                double vFrac = (double) j / prof;
                double v = vFrac * Math.TAU;
                double cv = Math.cos(v), sv = Math.sin(v);
                double rr = radius + tubeRadius * cv;
                sb.append(String.format(Locale.ROOT, "v %.6f %.6f %.6f\nvt %.6f %.6f\nvn %.6f %.6f %.6f\n",
                        rr * cu, tubeRadius * sv, rr * su,
                        uFrac, vFrac,
                        cv * cu, sv, cv * su));
            }
        }
        int stride = prof + 1;
        for (int i = 0; i < segs; i++) {
            for (int j = 0; j < prof; j++) {
                int a = i * stride + j + 1;
                int b = i * stride + j + 2;
                int c = (i + 1) * stride + j + 2;
                int d = (i + 1) * stride + j + 1;
                appendQuad(sb, a, b, c, d);
            }
        }
        return sb.toString();
    }

    private static String buildArcBlade(String query) {
        double radius = parseMilliParam(query, "r", 1.1, 0.05, 16.0);
        double width = parseMilliParam(query, "w", 0.45, 0.01, radius * 1.9);
        double thickness = parseMilliParam(query, "k", 0.12, 0.01, 2.0);
        double arcDeg = parseMilliParam(query, "a", 135.0, 5.0, 360.0);
        int segs = parseIntParam(query, "s", 16, 4, 64);
        double taperStart = parseMilliParam(query, "ts", 0.08, 0.0, 1.0);
        double taperEnd = parseMilliParam(query, "te", 0.08, 0.0, 1.0);

        double halfArc = Math.toRadians(arcDeg) * 0.5;
        double hw = width * 0.5;
        double ht = thickness * 0.5;
        // 4 beveled diamond profile offsets in (radial, height): outer edge (+), top, inner spine (-), bottom
        double[] profR = {hw, -hw * 0.2, -hw, -hw * 0.2};
        double[] profY = {0.0, ht, 0.0, -ht};
        var sb = new StringBuilder(segs * 4 * 96);

        for (int i = 0; i <= segs; i++) {
            double u = (double) i / segs;
            double scale = 1.0;
            if (taperStart > 1e-4 && u < taperStart) {
                double k = u / taperStart;
                scale = 0.05 + 0.95 * (k * k * (3.0 - 2.0 * k));
            } else if (taperEnd > 1e-4 && u > 1.0 - taperEnd) {
                double k = (1.0 - u) / taperEnd;
                scale = 0.05 + 0.95 * (k * k * (3.0 - 2.0 * k));
            }
            double ang = -halfArc + u * (halfArc * 2.0);
            double sa = Math.sin(ang), ca = Math.cos(ang); // centered forward (+Z)
            for (int p = 0; p <= 4; p++) {
                int pi = p % 4;
                double pr = radius + profR[pi] * scale;
                double py = profY[pi] * scale;
                double nr = pi == 0 ? 1.0 : pi == 2 ? -1.0 : 0.0;
                double ny = pi == 1 ? 1.0 : pi == 3 ? -1.0 : 0.0;
                sb.append(String.format(Locale.ROOT, "v %.6f %.6f %.6f\nvt %.6f %.6f\nvn %.6f %.6f %.6f\n",
                        pr * sa, py, pr * ca, u, p / 4.0, nr * sa, ny, nr * ca));
            }
        }
        int stride = 5;
        for (int i = 0; i < segs; i++) {
            for (int p = 0; p < 4; p++) {
                int a = i * stride + p + 1;
                int b = (i + 1) * stride + p + 1;
                int c = (i + 1) * stride + p + 2;
                int d = i * stride + p + 2;
                appendQuad(sb, a, b, c, d);
            }
        }
        if (arcDeg < 359.9) {
            appendQuad(sb, 1, 2, 3, 4);
            int last = segs * stride;
            appendQuad(sb, last + 4, last + 3, last + 2, last + 1);
        }
        return sb.toString();
    }

    private static String buildRingShell(String query) {
        double radius = parseMilliParam(query, "r", 1.0, 0.05, 16.0);
        double width = parseMilliParam(query, "w", 0.36, 0.01, radius * 1.9);
        double thickness = parseMilliParam(query, "k", 0.14, 0.01, 4.0);
        int segs = parseIntParam(query, "s", 24, 6, 64);
        int prof = parseIntParam(query, "p", 10, 4, 24);
        boolean closed = parseIntParam(query, "c", 1, 0, 1) == 1;

        double hw = width * 0.5;
        double ht = thickness * 0.5;
        double spanAngle = closed ? Math.TAU : Math.PI;
        var sb = new StringBuilder(segs * prof * 96);
        for (int i = 0; i <= segs; i++) {
            double uFrac = (double) i / segs;
            double u = uFrac * Math.TAU;
            double cu = Math.cos(u), su = Math.sin(u);
            for (int j = 0; j <= prof; j++) {
                double vFrac = (double) j / prof;
                double v = vFrac * spanAngle;
                double cv = Math.cos(v), sv = Math.sin(v);
                double rr = radius + hw * cv;
                double nxL = cv / hw, nyL = sv / ht;
                double nLen = Math.hypot(nxL, nyL);
                double nx = nxL / nLen, ny = nyL / nLen;
                sb.append(String.format(Locale.ROOT, "v %.6f %.6f %.6f\nvt %.6f %.6f\nvn %.6f %.6f %.6f\n",
                        rr * cu, ht * sv, rr * su, uFrac, vFrac, nx * cu, ny, nx * su));
            }
        }
        int stride = prof + 1;
        for (int i = 0; i < segs; i++) {
            for (int j = 0; j < prof; j++) {
                int a = i * stride + j + 1;
                int b = i * stride + j + 2;
                int c = (i + 1) * stride + j + 2;
                int d = (i + 1) * stride + j + 1;
                appendQuad(sb, a, b, c, d);
            }
        }
        return sb.toString();
    }

    private static void appendQuad(StringBuilder sb, int a, int b, int c, int d) {
        sb.append("f ").append(a).append('/').append(a).append('/').append(a)
                .append(' ').append(b).append('/').append(b).append('/').append(b)
                .append(' ').append(c).append('/').append(c).append('/').append(c)
                .append(' ').append(d).append('/').append(d).append('/').append(d).append('\n');
    }

    private static void appendTri(StringBuilder sb, int a, int b, int c) {
        sb.append("f ").append(a).append('/').append(a).append('/').append(a)
                .append(' ').append(b).append('/').append(b).append('/').append(b)
                .append(' ').append(c).append('/').append(c).append('/').append(c).append('\n');
    }

    private static int parsePrefixedInt(String[] parts, int idx, char prefix, int def, int min, int max) {
        if (parts.length <= idx || parts[idx].isEmpty() || parts[idx].charAt(0) != prefix) return def;
        try {
            return Math.clamp(Integer.parseInt(parts[idx].substring(1)), min, max);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static double parseMilliParam(String query, String key, double def, double min, double max) {
        String raw = findParamToken(query, key);
        if (raw == null) return def;
        try {
            return Math.clamp(Long.parseLong(raw) / 1000.0, min, max);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static int parseIntParam(String query, String key, int def, int min, int max) {
        String raw = findParamToken(query, key);
        if (raw == null) return def;
        try {
            return Math.clamp(Integer.parseInt(raw), min, max);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static String findParamToken(String query, String key) {
        if (query == null || query.isEmpty()) return null;
        for (String tok : query.split("_")) {
            if (tok.startsWith(key) && tok.length() > key.length()) {
                String rest = tok.substring(key.length());
                if (Character.isDigit(rest.charAt(0))) {
                    return rest;
                }
            }
        }
        return null;
    }
}
