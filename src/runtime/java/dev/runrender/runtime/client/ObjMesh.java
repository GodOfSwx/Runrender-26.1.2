package dev.runrender.runtime.client;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Immutable baked representation of a Wavefront {@code .obj} mesh supporting both
 * zero-allocation frame quad batching (small particles/headless tests) and
 * deduplicated indexed triangle buffers for static GPU VBO/IBO rendering.
 */
public final class ObjMesh {
    public static final ObjMesh EMPTY = new ObjMesh(
            0, new float[0], new float[0], new float[0], new float[0],
            0, 0, new float[0], new float[0], new float[0], new float[0], new int[0],
            null);

    private final int quadCount;
    private final float[] positions;
    private final float[] normals;
    private final float[] uvs;
    private final float[] colors;

    private final int triangleCount;
    private final int gpuVertexCount;
    private final float[] triPositions;
    private final float[] triNormals;
    private final float[] triUvs;
    private final float[] triColors;
    private final int[] triIndices;

    private final String defaultTextureMap;
    private final double boundingRadius;
    private final float minY;
    private final float inverseHeight;

    private ObjMesh(
            int quadCount, float[] positions, float[] normals, float[] uvs, float[] colors,
            int triangleCount, int gpuVertexCount,
            float[] triPositions, float[] triNormals, float[] triUvs, float[] triColors, int[] triIndices,
            String defaultTextureMap
    ) {
        this.quadCount = quadCount;
        this.positions = positions;
        this.normals = normals;
        this.uvs = uvs;
        this.colors = colors;
        this.triangleCount = triangleCount;
        this.gpuVertexCount = gpuVertexCount;
        this.triPositions = triPositions;
        this.triNormals = triNormals;
        this.triUvs = triUvs;
        this.triColors = triColors;
        this.triIndices = triIndices;
        this.defaultTextureMap = defaultTextureMap;
        // Only baked face vertices count; unused OBJ vertex declarations must not move the pivot.
        float low = Float.POSITIVE_INFINITY;
        float high = Float.NEGATIVE_INFINITY;
        double maxSquared = 0;
        for (int i = 1; i < positions.length; i += 3) {
            double x = positions[i - 1], y = positions[i], z = positions[i + 1];
            maxSquared = Math.max(maxSquared, x * x + y * y + z * z);
            low = Math.min(low, positions[i]);
            high = Math.max(high, positions[i]);
        }
        this.boundingRadius = Math.sqrt(maxSquared);
        this.minY = Float.isFinite(low) ? low : 0.0f;
        double span = (double) high - low;
        this.inverseHeight = Double.isFinite(span) && span > 1e-6 ? (float) (1.0 / span) : 0.0f;
    }

    double boundingRadius() { return boundingRadius; }
    public int quadCount() { return quadCount; }
    public float[] positions() { return positions; }
    public float[] normals() { return normals; }
    public float[] uvs() { return uvs; }
    public float[] colors() { return colors; }

    public int triangleCount() { return triangleCount; }
    public int gpuVertexCount() { return gpuVertexCount; }
    public float[] triPositions() { return triPositions; }
    public float[] triNormals() { return triNormals; }
    public float[] triUvs() { return triUvs; }
    public float[] triColors() { return triColors; }
    public int[] triIndices() { return triIndices; }

    public String defaultTextureMap() { return defaultTextureMap; }
    public float minY() { return minY; }
    public float inverseHeight() { return inverseHeight; }

    public static ObjMesh parse(String objSource, String mtlSource, boolean flipV) {
        if (objSource == null || objSource.isBlank()) {
            return EMPTY;
        }
        Map<String, Integer> matIds = new HashMap<>();
        FloatList matColors = new FloatList(16 * 3);
        matColors.add3(1.0f, 1.0f, 1.0f); // matId 0 = default white
        String firstMapKd = parseMtl(mtlSource, matIds, matColors);

        int approxVerts = Math.max(32, objSource.length() / 48);
        FloatList rawPos = new FloatList(approxVerts * 3);
        FloatList rawCol = new FloatList(approxVerts * 3);
        FloatList rawUv = new FloatList(approxVerts * 2);
        FloatList rawNorm = new FloatList(approxVerts * 3);

        FloatList outPos = new FloatList(approxVerts * 4);
        FloatList outNorm = new FloatList(approxVerts * 4);
        FloatList outUv = new FloatList(approxVerts * 3);
        FloatList outCol = new FloatList(approxVerts * 4);

        GpuVertexDeduplicator gpuVerts = new GpuVertexDeduplicator(approxVerts);
        IntList outTriIndices = new IntList(approxVerts * 3);

        int activeMatId = 0;
        int faceCounter = 0;
        int[] faceVerts = new int[24]; // 3 ints per vertex: v, vt, vn

        int len = objSource.length();
        int pos = 0;
        int lineNum = 0;
        while (pos < len) {
            int lineEnd = objSource.indexOf('\n', pos);
            if (lineEnd < 0) lineEnd = len;
            lineNum++;

            int a = skipWs(objSource, pos, lineEnd);
            int b = trimEndWs(objSource, a, lineEnd);
            pos = lineEnd + 1;
            if (a >= b || objSource.charAt(a) == '#') continue;

            char c0 = objSource.charAt(a);
            if (c0 == 'v' && a + 1 < b) {
                char c1 = objSource.charAt(a + 1);
                if (c1 == ' ' || c1 == '\t') {
                    int t0s = skipWs(objSource, a + 2, b), t0e = nextWs(objSource, t0s, b);
                    int t1s = skipWs(objSource, t0e, b), t1e = nextWs(objSource, t1s, b);
                    int t2s = skipWs(objSource, t1e, b), t2e = nextWs(objSource, t2s, b);
                    if (t0s >= b || t1s >= b || t2s >= b) {
                        throw new IllegalArgumentException("Invalid OBJ vertex on line " + lineNum);
                    }
                    rawPos.add3(
                            parseFloat(objSource, t0s, t0e),
                            parseFloat(objSource, t1s, t1e),
                            parseFloat(objSource, t2s, t2e));
                    int t3s = skipWs(objSource, t2e, b), t3e = nextWs(objSource, t3s, b);
                    int t4s = skipWs(objSource, t3e, b), t4e = nextWs(objSource, t4s, b);
                    int t5s = skipWs(objSource, t4e, b), t5e = nextWs(objSource, t5s, b);
                    if (t5s < b) {
                        rawCol.add3(
                                clamp01(parseFloat(objSource, t3s, t3e)),
                                clamp01(parseFloat(objSource, t4s, t4e)),
                                clamp01(parseFloat(objSource, t5s, t5e)));
                    } else {
                        rawCol.add3(1.0f, 1.0f, 1.0f);
                    }
                } else if (c1 == 't' && a + 2 < b && isWs(objSource.charAt(a + 2))) {
                    int t0s = skipWs(objSource, a + 3, b), t0e = nextWs(objSource, t0s, b);
                    int t1s = skipWs(objSource, t0e, b), t1e = nextWs(objSource, t1s, b);
                    if (t0s >= b || t1s >= b) {
                        throw new IllegalArgumentException("Invalid OBJ texcoord on line " + lineNum);
                    }
                    float u = parseFloat(objSource, t0s, t0e);
                    float v = parseFloat(objSource, t1s, t1e);
                    rawUv.add2(u, flipV ? 1.0f - v : v);
                } else if (c1 == 'n' && a + 2 < b && isWs(objSource.charAt(a + 2))) {
                    int t0s = skipWs(objSource, a + 3, b), t0e = nextWs(objSource, t0s, b);
                    int t1s = skipWs(objSource, t0e, b), t1e = nextWs(objSource, t1s, b);
                    int t2s = skipWs(objSource, t1e, b), t2e = nextWs(objSource, t2s, b);
                    if (t0s >= b || t1s >= b || t2s >= b) {
                        throw new IllegalArgumentException("Invalid OBJ normal on line " + lineNum);
                    }
                    rawNorm.add3(
                            parseFloat(objSource, t0s, t0e),
                            parseFloat(objSource, t1s, t1e),
                            parseFloat(objSource, t2s, t2e));
                }
            } else if (c0 == 'u' && regionMatches(objSource, a, b, "usemtl")) {
                int ms = skipWs(objSource, a + 6, b);
                String matName = ms < b ? objSource.substring(ms, b) : "";
                activeMatId = matIds.getOrDefault(matName, 0);
            } else if (c0 == 'f' && a + 1 < b && isWs(objSource.charAt(a + 1))) {
                int vCount = rawPos.size / 3;
                int vtCount = rawUv.size / 2;
                int m = 0;
                int cur = skipWs(objSource, a + 2, b);
                while (cur < b) {
                    int tokEnd = nextWs(objSource, cur, b);
                    if ((m + 1) * 3 > faceVerts.length) {
                        faceVerts = Arrays.copyOf(faceVerts, faceVerts.length * 2);
                    }
                    parseFaceVertex(objSource, cur, tokEnd, vCount, vtCount, rawNorm, lineNum, faceVerts, m * 3);
                    m++;
                    cur = skipWs(objSource, tokEnd, b);
                }
                if (m < 3) continue;

                faceCounter++;
                float[] fallbackNormal = computeNewellNormal(faceVerts, m, rawPos);
                float mr = matColors.data[activeMatId * 3];
                float mg = matColors.data[activeMatId * 3 + 1];
                float mb = matColors.data[activeMatId * 3 + 2];

                emitPolygonAsQuads(faceVerts, m, fallbackNormal, rawPos, rawCol, rawUv, rawNorm,
                        mr, mg, mb, outPos, outNorm, outUv, outCol);
                emitPolygonAsIndexedTriangles(faceVerts, m, faceCounter, activeMatId, fallbackNormal,
                        rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, gpuVerts, outTriIndices);
            }
        }

        int quadCount = outPos.size / 12;
        if (quadCount == 0) {
            return EMPTY;
        }
        int triCount = outTriIndices.size / 3;
        return new ObjMesh(
                quadCount, outPos.toArray(), outNorm.toArray(), outUv.toArray(), outCol.toArray(),
                triCount, gpuVerts.count,
                gpuVerts.pos.toArray(), gpuVerts.norm.toArray(), gpuVerts.uv.toArray(), gpuVerts.col.toArray(),
                outTriIndices.toArray(),
                firstMapKd);
    }

    private static String parseMtl(String mtlSource, Map<String, Integer> matIds, FloatList matColors) {
        if (mtlSource == null || mtlSource.isBlank()) return null;
        int currentId = -1;
        String firstMapKd = null;
        int len = mtlSource.length();
        int pos = 0;
        while (pos < len) {
            int lineEnd = mtlSource.indexOf('\n', pos);
            if (lineEnd < 0) lineEnd = len;
            int a = skipWs(mtlSource, pos, lineEnd);
            int b = trimEndWs(mtlSource, a, lineEnd);
            pos = lineEnd + 1;
            if (a >= b || mtlSource.charAt(a) == '#') continue;

            if (regionMatches(mtlSource, a, b, "newmtl")) {
                int ns = skipWs(mtlSource, a + 6, b);
                if (ns < b) {
                    String name = mtlSource.substring(ns, b);
                    Integer existing = matIds.get(name);
                    if (existing == null) {
                        currentId = matColors.size / 3;
                        matIds.put(name, currentId);
                        matColors.add3(1.0f, 1.0f, 1.0f);
                    } else {
                        currentId = existing;
                    }
                }
            } else if (currentId >= 0 && regionMatches(mtlSource, a, b, "Kd")) {
                int t0s = skipWs(mtlSource, a + 2, b), t0e = nextWs(mtlSource, t0s, b);
                int t1s = skipWs(mtlSource, t0e, b), t1e = nextWs(mtlSource, t1s, b);
                int t2s = skipWs(mtlSource, t1e, b), t2e = nextWs(mtlSource, t2s, b);
                if (t2s < b) {
                    int base = currentId * 3;
                    matColors.data[base] = clamp01(parseFloat(mtlSource, t0s, t0e));
                    matColors.data[base + 1] = clamp01(parseFloat(mtlSource, t1s, t1e));
                    matColors.data[base + 2] = clamp01(parseFloat(mtlSource, t2s, t2e));
                }
            } else if (firstMapKd == null && regionMatches(mtlSource, a, b, "map_Kd")) {
                int ms = skipWs(mtlSource, a + 6, b);
                if (ms < b) {
                    firstMapKd = mtlSource.substring(ms, b);
                }
            }
        }
        return firstMapKd;
    }

    static String extractFirstMtllib(String objSource) {
        if (objSource == null || objSource.isBlank()) return null;
        int len = objSource.length();
        int pos = 0;
        while (pos < len) {
            int lineEnd = objSource.indexOf('\n', pos);
            if (lineEnd < 0) lineEnd = len;
            int a = skipWs(objSource, pos, lineEnd);
            int b = trimEndWs(objSource, a, lineEnd);
            pos = lineEnd + 1;
            if (a < b && regionMatches(objSource, a, b, "mtllib")) {
                int ls = skipWs(objSource, a + 6, b);
                if (ls < b) return objSource.substring(ls, b);
            }
        }
        return null;
    }

    private static void parseFaceVertex(
            String s, int start, int end,
            int vCount, int vtCount, FloatList rawNorm, int lineNumber,
            int[] out, int outOff
    ) {
        int s1 = indexOfChar(s, '/', start, end);
        int vEnd = s1 < 0 ? end : s1;
        out[outOff] = resolveIndex(parseInt(s, start, vEnd), vCount, "vertex", lineNumber);
        if (s1 < 0) {
            out[outOff + 1] = -1;
            out[outOff + 2] = -1;
            return;
        }
        int s2 = indexOfChar(s, '/', s1 + 1, end);
        int vtEnd = s2 < 0 ? end : s2;
        out[outOff + 1] = (s1 + 1 < vtEnd)
                ? resolveIndex(parseInt(s, s1 + 1, vtEnd), vtCount, "texcoord", lineNumber) : -1;
        if (s2 >= 0 && s2 + 1 < end) {
            int vn = resolveIndex(parseInt(s, s2 + 1, end), rawNorm.size / 3, "normal", lineNumber);
            // A fallback normal belongs to this face, not to the shared OBJ normal index.
            // Mark it missing before both bakes so indexed vertices also use the face-local key.
            int n = vn * 3;
            float nx = rawNorm.data[n], ny = rawNorm.data[n + 1], nz = rawNorm.data[n + 2];
            out[outOff + 2] = nx * nx + ny * ny + nz * nz > 1e-12f ? vn : -1;
        } else {
            out[outOff + 2] = -1;
        }
    }

    private static int resolveIndex(int raw, int size, String kind, int lineNumber) {
        int resolved = raw > 0 ? raw - 1 : size + raw;
        if (resolved < 0 || resolved >= size) {
            throw new IllegalArgumentException("Out-of-bounds OBJ " + kind + " index " + raw + " on line " + lineNumber);
        }
        return resolved;
    }

    private static void emitPolygonAsQuads(
            int[] fv, int m, float[] fallbackNormal,
            FloatList rawPos, FloatList rawCol, FloatList rawUv, FloatList rawNorm,
            float mr, float mg, float mb,
            FloatList outPos, FloatList outNorm, FloatList outUv, FloatList outCol
    ) {
        if (m == 3) {
            emitQuad(fv, 0, 3, 6, 6, fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
            return;
        }
        if (m == 4) {
            emitQuad(fv, 0, 3, 6, 9, fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
            return;
        }
        int i = 1;
        while (i + 2 < m) {
            emitQuad(fv, 0, i * 3, (i + 1) * 3, (i + 2) * 3, fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
            i += 2;
        }
        if (i + 1 < m) {
            emitQuad(fv, 0, i * 3, (i + 1) * 3, (i + 1) * 3, fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
        }
    }

    private static void emitQuad(
            int[] fv, int ao, int bo, int co, int doOff, float[] fallbackNormal,
            FloatList rawPos, FloatList rawCol, FloatList rawUv, FloatList rawNorm,
            float mr, float mg, float mb,
            FloatList outPos, FloatList outNorm, FloatList outUv, FloatList outCol
    ) {
        emitVertex(fv[ao], fv[ao + 1], fv[ao + 2], fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
        emitVertex(fv[bo], fv[bo + 1], fv[bo + 2], fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
        emitVertex(fv[co], fv[co + 1], fv[co + 2], fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
        emitVertex(fv[doOff], fv[doOff + 1], fv[doOff + 2], fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb, outPos, outNorm, outUv, outCol);
    }

    private static void emitVertex(
            int vIdx, int vtIdx, int vnIdx, float[] fallbackNormal,
            FloatList rawPos, FloatList rawCol, FloatList rawUv, FloatList rawNorm,
            float mr, float mg, float mb,
            FloatList outPos, FloatList outNorm, FloatList outUv, FloatList outCol
    ) {
        int vi = vIdx * 3;
        outPos.add3(rawPos.data[vi], rawPos.data[vi + 1], rawPos.data[vi + 2]);
        outCol.add3(rawCol.data[vi] * mr, rawCol.data[vi + 1] * mg, rawCol.data[vi + 2] * mb);

        if (vtIdx >= 0) {
            int ti = vtIdx * 2;
            outUv.add2(rawUv.data[ti], rawUv.data[ti + 1]);
        } else {
            outUv.add2(0.0f, 0.0f);
        }

        if (vnIdx >= 0) {
            int ni = vnIdx * 3;
            float nx = rawNorm.data[ni];
            float ny = rawNorm.data[ni + 1];
            float nz = rawNorm.data[ni + 2];
            float inv = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz));
            outNorm.add3(nx * inv, ny * inv, nz * inv);
            return;
        }
        outNorm.add3(fallbackNormal[0], fallbackNormal[1], fallbackNormal[2]);
    }

    private static void emitPolygonAsIndexedTriangles(
            int[] fv, int m, int faceCounter, int matId, float[] fallbackNormal,
            FloatList rawPos, FloatList rawCol, FloatList rawUv, FloatList rawNorm,
            float mr, float mg, float mb,
            GpuVertexDeduplicator gpuVerts, IntList outIndices
    ) {
        int i0 = gpuVerts.getOrAdd(fv[0], fv[1], fv[2], faceCounter, matId, fallbackNormal,
                rawPos, rawCol, rawUv, rawNorm, mr, mg, mb);
        int prev = gpuVerts.getOrAdd(fv[3], fv[4], fv[5], faceCounter, matId, fallbackNormal,
                rawPos, rawCol, rawUv, rawNorm, mr, mg, mb);
        for (int k = 2; k < m; k++) {
            int off = k * 3;
            int next = gpuVerts.getOrAdd(fv[off], fv[off + 1], fv[off + 2], faceCounter, matId, fallbackNormal,
                    rawPos, rawCol, rawUv, rawNorm, mr, mg, mb);
            outIndices.add3(i0, prev, next);
            prev = next;
        }
    }

    private static float[] computeNewellNormal(int[] fv, int m, FloatList rawPos) {
        float nx = 0f, ny = 0f, nz = 0f;
        for (int i = 0; i < m; i++) {
            int i0 = fv[i * 3] * 3;
            int i1 = fv[((i + 1) % m) * 3] * 3;
            float x0 = rawPos.data[i0], y0 = rawPos.data[i0 + 1], z0 = rawPos.data[i0 + 2];
            float x1 = rawPos.data[i1], y1 = rawPos.data[i1 + 1], z1 = rawPos.data[i1 + 2];
            nx += (y0 - y1) * (z0 + z1);
            ny += (z0 - z1) * (x0 + x1);
            nz += (x0 - x1) * (y0 + y1);
        }
        float lenSq = nx * nx + ny * ny + nz * nz;
        if (lenSq <= 1e-12f) return new float[]{0.0f, 1.0f, 0.0f};
        float inv = (float) (1.0 / Math.sqrt(lenSq));
        return new float[]{nx * inv, ny * inv, nz * inv};
    }

    private static boolean isWs(char c) {
        return c <= ' ';
    }

    private static int skipWs(String s, int i, int end) {
        while (i < end && s.charAt(i) <= ' ') i++;
        return i;
    }

    private static int trimEndWs(String s, int start, int end) {
        while (end > start && s.charAt(end - 1) <= ' ') end--;
        return end;
    }

    private static int nextWs(String s, int i, int end) {
        while (i < end && s.charAt(i) > ' ') i++;
        return i;
    }

    private static int indexOfChar(String s, char ch, int i, int end) {
        for (; i < end; i++) {
            if (s.charAt(i) == ch) return i;
        }
        return -1;
    }

    private static boolean regionMatches(String s, int a, int b, String keyword) {
        int kwLen = keyword.length();
        return (b - a) >= kwLen && s.regionMatches(a, keyword, 0, kwLen)
                && ((b - a) == kwLen || isWs(s.charAt(a + kwLen)));
    }

    private static int parseInt(String s, int a, int b) {
        return Integer.parseInt(s, a, b, 10);
    }

    private static float parseFloat(String s, int a, int b) {
        if (a >= b) throw new IllegalArgumentException("Empty float token");
        int i = a;
        boolean neg = false;
        char c = s.charAt(i);
        if (c == '-') {
            neg = true;
            i++;
        } else if (c == '+') {
            i++;
        }
        if (i >= b) throw new IllegalArgumentException("Invalid float token");

        int mantissa = 0;
        int fracDigits = 0;
        boolean seenDot = false;
        boolean seenDigit = false;
        for (; i < b; i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') {
                seenDigit = true;
                // Before each digit the coefficient is at most 2^24, so the next multiply fits int.
                mantissa = mantissa * 10 + (ch - '0');
                if (seenDot) fracDigits++;
                if (mantissa > (1 << Float.PRECISION) || fracDigits >= POW10.length) {
                    // The original token includes its sign. Never truncate digits or negate it again.
                    return Float.parseFloat(s.substring(a, b));
                }
            } else if (ch == '.' && !seenDot) {
                seenDot = true;
            } else {
                return Float.parseFloat(s.substring(a, b));
            }
        }
        if (!seenDigit) throw new IllegalArgumentException("Invalid float token");
        // Both operands are exact floats (5^10 < 2^24); division rounds only once.
        float val = mantissa / POW10[fracDigits];
        return neg ? -val : val;
    }

    private static final float[] POW10 = {
            1f, 10f, 1e2f, 1e3f, 1e4f, 1e5f, 1e6f, 1e7f, 1e8f, 1e9f, 1e10f
    };

    private static float clamp01(float v) {
        return Math.clamp(v, 0.0f, 1.0f);
    }

    private static final class GpuVertexDeduplicator {
        private final FloatList pos;
        private final FloatList norm;
        private final FloatList uv;
        private final FloatList col;
        private int count;

        // Open-addressed hash table keyed by (vIdx, vtIdx, effVnIdx, matId)
        private int mask;
        private int threshold;
        private long[] keyHi;
        private long[] keyLo;
        private int[] value;

        private GpuVertexDeduplicator(int expectedVerts) {
            int cap = 16;
            int target = Math.max(16, (int) (expectedVerts * 1.5));
            while (cap < target) cap <<= 1;
            this.mask = cap - 1;
            this.threshold = (cap * 2) / 3;
            this.keyHi = new long[cap];
            this.keyLo = new long[cap];
            this.value = new int[cap];
            Arrays.fill(this.value, -1);

            this.pos = new FloatList(expectedVerts * 3);
            this.norm = new FloatList(expectedVerts * 3);
            this.uv = new FloatList(expectedVerts * 2);
            this.col = new FloatList(expectedVerts * 3);
        }

        private int getOrAdd(
                int vIdx, int vtIdx, int vnIdx, int faceCounter, int matId, float[] fallbackNormal,
                FloatList rawPos, FloatList rawCol, FloatList rawUv, FloatList rawNorm,
                float mr, float mg, float mb
        ) {
            int effVn = vnIdx >= 0 ? vnIdx : (-1 - faceCounter);
            long hi = (((long) vIdx) << 32) | (vtIdx & 0xFFFFFFFFL);
            long lo = (((long) effVn) << 32) | (matId & 0xFFFFFFFFL);
            int slot = mix(hi, lo) & mask;
            while (true) {
                int existing = value[slot];
                if (existing < 0) break;
                if (keyHi[slot] == hi && keyLo[slot] == lo) return existing;
                slot = (slot + 1) & mask;
            }

            int idx = count++;
            emitVertex(vIdx, vtIdx, vnIdx, fallbackNormal, rawPos, rawCol, rawUv, rawNorm, mr, mg, mb,
                    pos, norm, uv, col);
            keyHi[slot] = hi;
            keyLo[slot] = lo;
            value[slot] = idx;
            if (count >= threshold) rehash();
            return idx;
        }

        private void rehash() {
            int newCap = value.length << 1;
            int newMask = newCap - 1;
            long[] nHi = new long[newCap];
            long[] nLo = new long[newCap];
            int[] nVal = new int[newCap];
            Arrays.fill(nVal, -1);
            for (int i = 0; i < value.length; i++) {
                int v = value[i];
                if (v < 0) continue;
                int slot = mix(keyHi[i], keyLo[i]) & newMask;
                while (nVal[slot] >= 0) slot = (slot + 1) & newMask;
                nHi[slot] = keyHi[i];
                nLo[slot] = keyLo[i];
                nVal[slot] = v;
            }
            this.keyHi = nHi;
            this.keyLo = nLo;
            this.value = nVal;
            this.mask = newMask;
            this.threshold = (newCap * 2) / 3;
        }

        private static int mix(long hi, long lo) {
            long h = hi * 0x9E3779B97F4A7C15L ^ lo * 0xBF58476D1CE4E5B9L;
            h ^= (h >>> 30);
            h *= 0xBF58476D1CE4E5B9L;
            h ^= (h >>> 27);
            return (int) (h ^ (h >>> 31));
        }
    }

    private static final class FloatList {
        private float[] data;
        private int size;

        private FloatList(int initialCapacity) {
            this.data = new float[Math.max(16, initialCapacity)];
        }

        private void ensure(int extra) {
            if (size + extra > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, size + extra));
            }
        }

        private void add2(float a, float b) {
            ensure(2);
            data[size++] = a;
            data[size++] = b;
        }

        private void add3(float a, float b, float c) {
            ensure(3);
            data[size++] = a;
            data[size++] = b;
            data[size++] = c;
        }

        private float[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }

    private static final class IntList {
        private int[] data;
        private int size;

        private IntList(int initialCapacity) {
            this.data = new int[Math.max(16, initialCapacity)];
        }

        private void add3(int a, int b, int c) {
            if (size + 3 > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, size + 3));
            }
            data[size++] = a;
            data[size++] = b;
            data[size++] = c;
        }

        private int[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }
}
