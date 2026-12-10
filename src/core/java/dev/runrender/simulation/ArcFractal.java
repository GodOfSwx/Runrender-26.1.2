package dev.runrender.simulation;

/**
 * Pure-JVM, zero-allocation Lichtenberg fractal midpoint displacement and physical
 * 4-stage lightning discharge cadence shared by VDF arcs and entity lightning tethers.
 */
public final class ArcFractal {
    public static final int MAX_SEGMENTS = 64;
    private static final double TAU = Math.PI * 2.0;

    private ArcFractal() {}

    /**
     * Generates a multi-octave midpoint-displacement lightning channel between p0 and p1.
     * Caller owns all scratch arrays (outX/Y/Z length >= segs+1, stack arrays length >= 64, uTmp/vTmp length >= 3).
     */
    public static void subdivideChord(
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int segs, double jitter, double roughness, double driftPhase,
            long seed, int arcIdx, int pulseIdx, int branchId,
            double[] outX, double[] outY, double[] outZ,
            int[] stackLo, int[] stackHi, double[] stackAmp,
            double[] uTmp, double[] vTmp
    ) {
        int clampedSegs = Math.clamp(segs, 1, MAX_SEGMENTS);
        outX[0] = x0;
        outY[0] = y0;
        outZ[0] = z0;
        outX[clampedSegs] = x1;
        outY[clampedSegs] = y1;
        outZ[clampedSegs] = z1;
        if (clampedSegs <= 1) return;

        double chordLen = Math.hypot(Math.hypot(x1 - x0, y1 - y0), z1 - z0);
        if (chordLen < 1e-6) {
            for (int k = 1; k < clampedSegs; k++) {
                outX[k] = x0;
                outY[k] = y0;
                outZ[k] = z0;
            }
            return;
        }

        double rough = Math.clamp(roughness, 0.2, 0.95);
        int top = 0;
        stackLo[top] = 0;
        stackHi[top] = clampedSegs;
        stackAmp[top] = chordLen * Math.max(0.0, jitter);
        top++;

        int branchSalt = branchId * 131 + 17;
        while (top > 0) {
            top--;
            int lo = stackLo[top];
            int hi = stackHi[top];
            double amp = stackAmp[top];
            int span = hi - lo;
            if (span <= 1) continue;

            int mid = (lo + hi) >>> 1;
            double ax = outX[lo], ay = outY[lo], az = outZ[lo];
            double bx = outX[hi], by = outY[hi], bz = outZ[hi];
            double dx = bx - ax, dy = by - ay, dz = bz - az;
            double segLen = Math.hypot(Math.hypot(dx, dy), dz);
            double mx = (ax + bx) * 0.5;
            double my = (ay + by) * 0.5;
            double mz = (az + bz) * 0.5;

            if (segLen > 1e-6 && amp > 1e-6) {
                double invLen = 1.0 / segLen;
                double nx = dx * invLen, ny = dy * invLen, nz = dz * invLen;
                orthonormalFrame(nx, ny, nz, uTmp, vTmp);

                long h1 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 1);
                long h2 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 2);
                long h3 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 3);

                double theta = toUnit01(h1) * TAU;
                double rawMag = toUnit01(h2);
                // Coarse levels bias away from zero to form sharp directional lightning elbows.
                double mag = span >= 4
                        ? (0.38 + 0.62 * Math.pow(rawMag, 0.72))
                        : (0.16 + 0.84 * rawMag);
                double lateral = Math.min(amp * mag, segLen * 0.60);

                // Tiny micro-buzz along the rigid ionized channel (no wormy wobbling).
                double driftFreq = 12.0 + 8.0 * toUnit01(h3);
                double dAngle = theta + Math.sin(driftPhase * driftFreq + rawMag * TAU) * 0.025;
                double dScale = 1.0 + 0.015 * Math.cos(driftPhase * (driftFreq * 1.25) + mid * 1.7);
                double cosA = Math.cos(dAngle);
                double sinA = Math.sin(dAngle);
                double latMag = lateral * dScale;
                double along = toSigned(h3) * Math.min(segLen * 0.13, amp * 0.35);

                outX[mid] = mx + nx * along + (uTmp[0] * cosA + vTmp[0] * sinA) * latMag;
                outY[mid] = my + ny * along + (uTmp[1] * cosA + vTmp[1] * sinA) * latMag;
                outZ[mid] = mz + nz * along + (uTmp[2] * cosA + vTmp[2] * sinA) * latMag;
            } else {
                outX[mid] = mx;
                outY[mid] = my;
                outZ[mid] = mz;
            }

            double nextAmp = amp * rough;
            if (hi - mid > 1 && top < stackLo.length) {
                stackLo[top] = mid;
                stackHi[top] = hi;
                stackAmp[top] = nextAmp;
                top++;
            }
            if (mid - lo > 1 && top < stackLo.length) {
                stackLo[top] = lo;
                stackHi[top] = mid;
                stackAmp[top] = nextAmp;
                top++;
            }
        }
    }

    /**
     * Generates a ground-spreading Lichtenberg lightning channel whose elbows deflect strongly
     * across the horizontal XZ plane with subtle upward-only plasma hops (never dipping underground).
     */
    public static void subdivideGroundChord(
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            int segs, double jitter, double roughness, double driftPhase,
            long seed, int arcIdx, int pulseIdx, int branchId,
            double[] outX, double[] outY, double[] outZ,
            int[] stackLo, int[] stackHi, double[] stackAmp
    ) {
        int clampedSegs = Math.clamp(segs, 1, MAX_SEGMENTS);
        outX[0] = x0;
        outY[0] = Math.max(0.0, y0);
        outZ[0] = z0;
        outX[clampedSegs] = x1;
        outY[clampedSegs] = Math.max(0.0, y1);
        outZ[clampedSegs] = z1;
        if (clampedSegs <= 1) return;

        double chordLen = Math.hypot(x1 - x0, z1 - z0);
        if (chordLen < 1e-6) {
            for (int k = 1; k < clampedSegs; k++) {
                outX[k] = x0;
                outY[k] = Math.max(0.0, y0);
                outZ[k] = z0;
            }
            return;
        }

        double rough = Math.clamp(roughness, 0.2, 0.95);
        int top = 0;
        stackLo[top] = 0;
        stackHi[top] = clampedSegs;
        stackAmp[top] = chordLen * Math.max(0.0, jitter);
        top++;

        int branchSalt = branchId * 131 + 43;
        while (top > 0) {
            top--;
            int lo = stackLo[top];
            int hi = stackHi[top];
            double amp = stackAmp[top];
            int span = hi - lo;
            if (span <= 1) continue;

            int mid = (lo + hi) >>> 1;
            double ax = outX[lo], ay = outY[lo], az = outZ[lo];
            double bx = outX[hi], by = outY[hi], bz = outZ[hi];
            double dx = bx - ax, dz = bz - az;
            double segLen = Math.hypot(dx, dz);
            double mx = (ax + bx) * 0.5;
            double my = (ay + by) * 0.5;
            double mz = (az + bz) * 0.5;

            if (segLen > 1e-6 && amp > 1e-6) {
                double invLen = 1.0 / segLen;
                double hx = dx * invLen, hz = dz * invLen;
                double px = -hz, pz = hx; // horizontal perpendicular

                long h1 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 21);
                long h2 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 22);
                long h3 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 23);

                double rawSide = toSigned(h1);
                double sign = rawSide >= 0.0 ? 1.0 : -1.0;
                double mag = span >= 4
                        ? (0.36 + 0.64 * Math.pow(Math.abs(rawSide), 0.72))
                        : (0.18 + 0.82 * Math.abs(rawSide));
                // Keep ground lightning channels rigid and crisp (no swaying/wobbling in place).
                double lateral = sign * Math.min(amp * mag, segLen * 0.62);
                double along = toSigned(h3) * Math.min(segLen * 0.12, amp * 0.30);
                // Upward-only micro-crackle hop so ground arcs ride cleanly above blocks
                double uMid = (double) mid / clampedSegs;
                double hopEnv = Math.sin(uMid * Math.PI);
                double lift = Math.min(0.28, amp * 0.20) * (0.15 + 0.85 * toUnit01(h2)) * hopEnv;

                outX[mid] = mx + hx * along + px * lateral;
                outY[mid] = Math.max(0.0, my + lift);
                outZ[mid] = mz + hz * along + pz * lateral;
            } else {
                outX[mid] = mx;
                outY[mid] = Math.max(0.0, my);
                outZ[mid] = mz;
            }

            double nextAmp = amp * rough;
            if (hi - mid > 1 && top < stackLo.length) {
                stackLo[top] = mid;
                stackHi[top] = hi;
                stackAmp[top] = nextAmp;
                top++;
            }
            if (mid - lo > 1 && top < stackLo.length) {
                stackLo[top] = lo;
                stackHi[top] = mid;
                stackAmp[top] = nextAmp;
                top++;
            }
        }
    }

    /**
     * Generates a fractal lightning channel crawling over a sphere of radius {@code surfR}
     * from unit direction {@code d0} along tangent {@code tan0} through angular arc {@code arcAngle}.
     */
    public static void subdivideSurfaceArc(
            double d0x, double d0y, double d0z,
            double tanX, double tanY, double tanZ,
            double surfR, double arcAngle,
            int segs, double jitter, double roughness, double driftPhase,
            long seed, int arcIdx, int pulseIdx, int branchId,
            double[] outX, double[] outY, double[] outZ,
            int[] stackLo, int[] stackHi, double[] stackAmp,
            double[] uTmp, double[] vTmp
    ) {
        int clampedSegs = Math.clamp(segs, 1, MAX_SEGMENTS);
        double endCos = Math.cos(arcAngle);
        double endSin = Math.sin(arcAngle);
        double x0 = d0x * surfR;
        double y0 = d0y * surfR;
        double z0 = d0z * surfR;
        double x1 = (d0x * endCos + tanX * endSin) * surfR;
        double y1 = (d0y * endCos + tanY * endSin) * surfR;
        double z1 = (d0z * endCos + tanZ * endSin) * surfR;

        outX[0] = x0;
        outY[0] = y0;
        outZ[0] = z0;
        outX[clampedSegs] = x1;
        outY[clampedSegs] = y1;
        outZ[clampedSegs] = z1;
        if (clampedSegs <= 1) return;

        double arcLen = Math.max(0.05, Math.abs(arcAngle) * surfR);
        double rough = Math.clamp(roughness, 0.2, 0.95);
        int top = 0;
        stackLo[top] = 0;
        stackHi[top] = clampedSegs;
        stackAmp[top] = arcLen * Math.max(0.0, jitter);
        top++;

        int branchSalt = branchId * 131 + 29;
        while (top > 0) {
            top--;
            int lo = stackLo[top];
            int hi = stackHi[top];
            double amp = stackAmp[top];
            int span = hi - lo;
            if (span <= 1) continue;

            int mid = (lo + hi) >>> 1;
            double ax = outX[lo], ay = outY[lo], az = outZ[lo];
            double bx = outX[hi], by = outY[hi], bz = outZ[hi];
            double mx = (ax + bx) * 0.5;
            double my = (ay + by) * 0.5;
            double mz = (az + bz) * 0.5;
            double mLen = Math.hypot(Math.hypot(mx, my), mz);
            if (mLen < 1e-6) {
                double midU = (double) mid / clampedSegs;
                double c = Math.cos(midU * arcAngle), s = Math.sin(midU * arcAngle);
                mx = (d0x * c + tanX * s) * surfR;
                my = (d0y * c + tanY * s) * surfR;
                mz = (d0z * c + tanZ * s) * surfR;
                mLen = surfR;
            }
            // Radial outward normal at spherical midpoint
            double rnx = mx / mLen, rny = my / mLen, rnz = mz / mLen;
            // Tangent along segment projected onto sphere tangent plane
            double dx = bx - ax, dy = by - ay, dz = bz - az;
            double segLen = Math.hypot(Math.hypot(dx, dy), dz);
            double dotR = dx * rnx + dy * rny + dz * rnz;
            double tx = dx - rnx * dotR, ty = dy - rny * dotR, tz = dz - rnz * dotR;
            double tLen = Math.hypot(Math.hypot(tx, ty), tz);
            if (tLen > 1e-6) {
                tx /= tLen; ty /= tLen; tz /= tLen;
            } else {
                orthonormalFrame(rnx, rny, rnz, uTmp, vTmp);
                tx = uTmp[0]; ty = uTmp[1]; tz = uTmp[2];
            }
            // Side vector lying in sphere tangent plane (perpendicular to both radial and chord tangent)
            double sx = rny * tz - rnz * ty;
            double sy = rnz * tx - rnx * tz;
            double sz = rnx * ty - rny * tx;

            long h1 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 11);
            long h2 = hash(seed, arcIdx ^ branchSalt, pulseIdx, mid * 5 + 12);
            double raw = toSigned(h1);
            double sign = raw >= 0.0 ? 1.0 : -1.0;
            double mag = span >= 4 ? (0.35 + 0.65 * Math.abs(raw)) : Math.abs(raw);
            double drift = 1.0 + 0.08 * Math.sin(driftPhase * (11.0 + 7.0 * toUnit01(h2)) + mid);
            double sideOff = sign * Math.min(amp * mag * drift, Math.max(0.02, segLen * 0.58));
            double radialLift = toSigned(h2) * Math.min(amp * 0.14, surfR * 0.08);

            double px = rnx * surfR + sx * sideOff;
            double py = rny * surfR + sy * sideOff;
            double pz = rnz * surfR + sz * sideOff;
            double pLen = Math.hypot(Math.hypot(px, py), pz);
            double targetR = Math.max(0.02, surfR + radialLift);
            double invP = pLen > 1e-6 ? targetR / pLen : 0.0;
            outX[mid] = px * invP;
            outY[mid] = py * invP;
            outZ[mid] = pz * invP;

            double nextAmp = amp * rough;
            if (hi - mid > 1 && top < stackLo.length) {
                stackLo[top] = mid;
                stackHi[top] = hi;
                stackAmp[top] = nextAmp;
                top++;
            }
            if (mid - lo > 1 && top < stackLo.length) {
                stackLo[top] = lo;
                stackHi[top] = mid;
                stackAmp[top] = nextAmp;
                top++;
            }
        }
    }

    /**
     * Evaluates the physical 4-stage lightning discharge cadence at normalized strike progress {@code tau} in [0, 1).
     * Writes {@code out4 = [leaderProgress, intensity, heat, widthScale]}.
     */
    public static void evaluateCadence(
            double tau, double leaderFraction, int restrikeCount, long strikeHash, double[] out4
    ) {
        double t = Math.clamp(tau, 0.0, 0.999999);
        double leaderEnd = Math.clamp(leaderFraction, 0.0, 0.60);
        double flashDur = Math.min(0.14, (1.0 - leaderEnd) * 0.25);
        double flashEnd = leaderEnd + flashDur;
        double decayStart = Math.max(flashEnd + 0.08, 0.64);

        if (leaderEnd > 1e-4 && t < leaderEnd) {
            // Stage 1: Stepped Leader darts from root toward target.
            double u = t / leaderEnd;
            double progress = Math.pow(u, 0.82);
            out4[0] = progress;
            out4[1] = 0.54 + 0.28 * u;
            out4[2] = 0.56 + 0.24 * u;
            out4[3] = 0.66 + 0.20 * u;
            return;
        }

        if (t < flashEnd) {
            // Stage 2: Return Stroke — instant incandescent core snap & plasma expansion.
            double f = flashDur > 1e-5 ? (t - leaderEnd) / flashDur : 0.0;
            double snap = Math.exp(-f * 2.2);
            out4[0] = 1.0;
            out4[1] = 0.86 + 0.14 * snap;
            out4[2] = 0.90 + 0.10 * snap;
            out4[3] = 1.04 + 0.44 * snap;
            return;
        }

        if (t < decayStart) {
            // Stage 3: Ionized Channel Hold + irregular secondary restrike strobes along same channel.
            double h = (t - flashEnd) / Math.max(1e-5, decayStart - flashEnd);
            double baseIntensity = 0.68 - 0.24 * h;
            double baseHeat = 0.72 - 0.34 * h;
            double baseWidth = 0.98 - 0.18 * h;

            if (restrikeCount > 0) {
                double bestPulse = 0.0;
                double dipFactor = 0.42;
                double slotSpan = 1.0 / restrikeCount;
                for (int r = 0; r < restrikeCount; r++) {
                    long rh = mix64(strikeHash ^ (r * 0x9E3779B97F4A7C15L + 31L));
                    double center = (r + 0.28 + 0.44 * toUnit01(rh)) * slotSpan;
                    double dt = h - center;
                    if (dt >= 0.0) {
                        double pulse = Math.exp(-dt * (16.0 + restrikeCount * 4.5));
                        if (pulse > bestPulse) bestPulse = pulse;
                    } else if (dt > -0.05) {
                        // Brief dark pre-restrike dip makes the snap-back read unmistakably like lightning.
                        double pre = 1.0 + dt / 0.05;
                        dipFactor = Math.min(dipFactor, 0.30 + 0.12 * (1.0 - pre));
                    }
                }
                double mod = Math.max(dipFactor, bestPulse);
                double intensity = Math.clamp(baseIntensity * 0.48 + 0.56 * mod, 0.16, 1.0);
                double heat = Math.clamp(baseHeat * 0.40 + 0.62 * bestPulse, 0.18, 0.98);
                double width = baseWidth * (0.76 + 0.44 * bestPulse);
                out4[0] = 1.0;
                out4[1] = intensity;
                out4[2] = heat;
                out4[3] = width;
                return;
            }

            out4[0] = 1.0;
            out4[1] = baseIntensity;
            out4[2] = baseHeat;
            out4[3] = baseWidth;
            return;
        }

        // Stage 4: Afterglow — white core cools rapidly while colored ionized plasma lingers & fades.
        double d = (t - decayStart) / Math.max(1e-5, 1.0 - decayStart);
        double inv = 1.0 - d;
        out4[0] = 1.0;
        out4[1] = 0.68 * inv * inv;
        out4[2] = Math.max(0.0, 0.52 * (1.0 - d * 2.35));
        out4[3] = Math.max(0.20, 0.86 - 0.62 * d);
    }

    /**
     * Per-node afterglow breakup multiplier in [0, 1] so dying lightning channels dissolve into
     * fragmented glowing beads rather than fading uniformly.
     */
    public static double afterglowBreakup(double tau, double decayStart, long strikeHash, int nodeIndex) {
        if (tau <= decayStart) return 1.0;
        double d = Math.clamp((tau - decayStart) / Math.max(1e-5, 1.0 - decayStart), 0.0, 1.0);
        if (d < 0.18) return 1.0;
        long nh = mix64(strikeHash ^ (nodeIndex * 0xBF58476D1CE4E5B9L + 911L));
        double surviveUntil = 0.24 + 0.74 * toUnit01(nh);
        double over = (d - surviveUntil) * 5.2;
        if (over <= 0.0) return 1.0;
        return Math.max(0.0, 1.0 - over);
    }

    public static void orthonormalFrame(double nx, double ny, double nz, double[] u3, double[] v3) {
        double ax = Math.abs(ny) < 0.95 ? 0.0 : 1.0;
        double ay = Math.abs(ny) < 0.95 ? 1.0 : 0.0;
        double ux = ay * nz;
        double uy = -ax * nz;
        double uz = ax * ny - ay * nx;
        double uLen = Math.hypot(Math.hypot(ux, uy), uz);
        if (uLen > 1e-8) {
            ux /= uLen;
            uy /= uLen;
            uz /= uLen;
        } else {
            ux = 1.0;
            uy = 0.0;
            uz = 0.0;
        }
        u3[0] = ux; u3[1] = uy; u3[2] = uz;
        v3[0] = ny * uz - nz * uy;
        v3[1] = nz * ux - nx * uz;
        v3[2] = nx * uy - ny * ux;
    }

    public static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    public static long hash(long seed, int a, int b, int c) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h = mix64(h ^ a);
        h = mix64(h ^ b);
        return mix64(h ^ c);
    }

    public static double toUnit01(long h) {
        return (h >>> 11) * (1.0 / (1L << 53));
    }

    public static double toSigned(long h) {
        return toUnit01(h) * 2.0 - 1.0;
    }

    public static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
