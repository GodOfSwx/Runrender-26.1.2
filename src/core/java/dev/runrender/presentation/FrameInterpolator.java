package dev.runrender.presentation;

import dev.runrender.model.Orientation;
import dev.runrender.model.PathSpec;

/** Zero-allocation sub-tick interpolator producing smooth interpolated RenderSnapshots across tick boundaries. */
public final class FrameInterpolator {
    private final double[] tmpBasis = new double[9];
    private final double[] tmpParticleBasisA = new double[9];
    private final double[] tmpParticleBasisB = new double[9];
    private final double[] meshPathPosition = new double[3];
    private final double[] meshPathBasis = new double[9];
    private final double[] meshTransform = new double[9];
    private final double[] meshComposedBasis = new double[9];
    private final double[] tmpQuatA = new double[4];
    private final double[] tmpQuatB = new double[4];

    public void interpolate(RenderSnapshot prev, RenderSnapshot curr, double alpha, RenderSnapshot out) {
        interpolate(prev, curr, Math.clamp(alpha, 0.0, 1.0), out, false);
    }

    /**
     * Extraction-only scratch for mesh selection. Never read or publish its particle
     * velocity basis array: those entries are deliberately left untouched. Resolve each
     * drawn velocity mesh before mutating either source snapshot or starting a new sample.
     */
    public static final class MeshSelection {
        private final FrameInterpolator sampler = new FrameInterpolator();
        private ParticleBuffer prev, curr;
        private double t;

        public void prepare(RenderSnapshot previous, RenderSnapshot current, double alpha, RenderSnapshot scratch) {
            prev = previous.particles();
            curr = current.particles();
            t = Math.clamp(alpha, 0.0, 1.0);
            sampler.interpolate(previous, current, t, scratch, true);
        }

        /** Index is in current snapshot order, not grant order. Match ParticleBuffer.add's float rounding. */
        public void resolveVelocityBasis(int i, double[] basis) {
            int match = prev.findMatching(curr.poolIndex(i), curr.spawnEpoch(i), curr.phaseVisit(i));
            sampler.velocityBasis(prev, curr, match, i, t);
            for (int k = 0; k < 9; k++) basis[k] = (float) sampler.tmpBasis[k];
        }
    }

    private void interpolate(RenderSnapshot prev, RenderSnapshot curr, double t, RenderSnapshot out, boolean selection) {
        interpolateElements(prev.elements(), curr.elements(), t, out.elements());
        interpolateParticles(prev.particles(), curr.particles(), t, out.particles(), selection);
        interpolateTrails(prev.trails(), curr.trails(), t, out.trails());
        interpolateRibbons(prev.ribbons(), curr.ribbons(), t, out.ribbons());
        interpolateVolumes(prev.volumes(), curr.volumes(), t, out.volumes());
        interpolateArcs(prev.arcs(), curr.arcs(), t, out.arcs());
    }

    private void interpolateElements(FrameBuffer prev, FrameBuffer curr, double t, FrameBuffer out) {
        boolean samePhase = prev.phaseVisit() == curr.phaseVisit();
        double eTime = samePhase ? lerp(prev.effectTime(), curr.effectTime(), t) : curr.effectTime();
        double pTime = samePhase ? lerp(prev.phaseTime(), curr.phaseTime(), t) : curr.phaseTime();
        out.reset(curr.phaseVisit(), curr.phaseId(), eTime, pTime);

        int n = curr.count();
        for (int i = 0; i < n; i++) {
            if (!curr.active(i)) {
                out.writeElement(i, curr.elementSlot(i), curr.id(i), false, curr.visualKind(i),
                        curr.axialBeam(i), curr.additive(i), curr.texture(i), null,
                        0, 0, 0, 1, 1, 1, null, 0, 0, 0, 0, 0, 0, 0, 0, curr.duration(i));
                continue;
            }
            boolean canLerp = samePhase && i < prev.count() && prev.active(i)
                    && prev.elementSlot(i) == curr.elementSlot(i);
            if (!canLerp) {
                System.arraycopy(curr.rawBasis(), i * 9, tmpBasis, 0, 9);
                out.writeElement(i, curr.elementSlot(i), curr.id(i), true, curr.visualKind(i),
                        curr.axialBeam(i), curr.additive(i), curr.texture(i), curr.meshResource(i),
                        curr.meshScrollU(i), curr.meshScrollV(i),
                        curr.x(i), curr.y(i), curr.z(i),
                        curr.scaleX(i), curr.scaleY(i), curr.scaleZ(i),
                        tmpBasis, curr.spinAngle(i),
                        curr.r(i), curr.g(i), curr.b(i), curr.a(i),
                        curr.geomWidth(i), curr.geomHeight(i),
                        curr.age(i), curr.duration(i));
                if (curr.meshDissolveSpec(i) != null) {
                    out.setMeshDissolve(i, curr.meshDissolveSpec(i), curr.meshDissolve(i));
                }
                continue;
            }
            double age = lerp(prev.age(i), curr.age(i), t);
            MeshPathFrames prevMesh = prev.meshPaths(), currMesh = curr.meshPaths();
            PathSpec path = currMesh == null ? null : currMesh.path(i);
            double x, y, z;
            if (t > 0.0 && t < 1.0 && path != null && prevMesh != null && path == prevMesh.path(i)) {
                // Path sampling supplies both position and basis; the fallback chord and SLERP are unused.
                sampleMeshPath(path, prevMesh, currMesh, i, t, age / curr.duration(i));
                x = meshPathPosition[0];
                y = meshPathPosition[1];
                z = meshPathPosition[2];
            } else {
                interpolateBasis(prev.rawBasis(), i * 9, curr.rawBasis(), i * 9, t, tmpBasis);
                x = lerp(prev.x(i), curr.x(i), t);
                y = lerp(prev.y(i), curr.y(i), t);
                z = lerp(prev.z(i), curr.z(i), t);
            }
            out.writeElement(
                    i, curr.elementSlot(i), curr.id(i), true, curr.visualKind(i),
                    curr.axialBeam(i), curr.additive(i), curr.texture(i), curr.meshResource(i),
                    curr.meshScrollU(i), curr.meshScrollV(i),
                    x, y, z,
                    lerp(prev.scaleX(i), curr.scaleX(i), t),
                    lerp(prev.scaleY(i), curr.scaleY(i), t),
                    lerp(prev.scaleZ(i), curr.scaleZ(i), t),
                    tmpBasis,
                    lerp(prev.spinAngle(i), curr.spinAngle(i), t),
                    lerpF(prev.r(i), curr.r(i), t),
                    lerpF(prev.g(i), curr.g(i), t),
                    lerpF(prev.b(i), curr.b(i), t),
                    lerpF(prev.a(i), curr.a(i), t),
                    lerpF(prev.geomWidth(i), curr.geomWidth(i), t),
                    lerpF(prev.geomHeight(i), curr.geomHeight(i), t),
                    age, curr.duration(i)
            );
            var mesh = curr.meshDissolveSpec(i);
            if (mesh != null) {
                float dissolve = prev.meshDissolveSpec(i) == mesh
                        ? lerpF(prev.meshDissolve(i), curr.meshDissolve(i), t) : curr.meshDissolve(i);
                out.setMeshDissolve(i, mesh, dissolve);
            }
        }
    }

    private void sampleMeshPath(PathSpec path, MeshPathFrames prev, MeshPathFrames curr,
                                int i, double t, double progress) {
        double[] a = prev.transforms(), b = curr.transforms();
        int offset = curr.offset(i);
        path.sampleInto(progress, meshPathPosition, meshPathBasis);
        int posOffset = offset + MeshPathFrames.POSITION_BASIS;
        interpolateBasis(a, posOffset, b, posOffset, t, meshTransform);
        double x = meshPathPosition[0], y = meshPathPosition[1], z = meshPathPosition[2];
        for (int row = 0; row < 3; row++) {
            int origin = offset + MeshPathFrames.ORIGIN + row;
            meshPathPosition[row] = lerp(a[origin], b[origin], t)
                    + meshTransform[row] * x + meshTransform[3 + row] * y + meshTransform[6 + row] * z;
        }
        int oriOffset = offset + MeshPathFrames.ORIENTATION_BASIS;
        interpolateBasis(a, oriOffset, b, oriOffset, t, meshTransform);
        multiplyBasis(meshTransform, meshPathBasis, meshComposedBasis);
        int rotationOffset = offset + MeshPathFrames.AUTHORED_ROTATION;
        interpolateBasis(a, rotationOffset, b, rotationOffset, t, meshTransform);
        multiplyBasis(meshComposedBasis, meshTransform, tmpBasis);
    }

    private static void multiplyBasis(double[] left, double[] right, double[] out) {
        for (int col = 0; col < 9; col += 3) {
            for (int row = 0; row < 3; row++) {
                out[col + row] = left[row] * right[col] + left[row + 3] * right[col + 1]
                        + left[row + 6] * right[col + 2];
            }
        }
    }

    private void interpolateParticles(ParticleBuffer prev, ParticleBuffer curr, double t, ParticleBuffer out,
                                      boolean selection) {
        out.clear();
        int n = curr.count();
        for (int i = 0; i < n; i++) {
            int pIdx = curr.poolIndex(i);
            int epoch = curr.spawnEpoch(i);
            int visit = curr.phaseVisit(i);
            int prevIdx = prev.findMatching(pIdx, epoch, visit);
            boolean canLerp = prevIdx >= 0;
            double x = canLerp ? lerp(prev.x(prevIdx), curr.x(i), t) : curr.x(i);
            double y = canLerp ? lerp(prev.y(prevIdx), curr.y(i), t) : curr.y(i);
            double z = canLerp ? lerp(prev.z(prevIdx), curr.z(i), t) : curr.z(i);
            float size = canLerp ? lerpF(prev.size(prevIdx), curr.size(i), t) : curr.size(i);
            float red = canLerp ? lerpF(prev.r(prevIdx), curr.r(i), t) : curr.r(i);
            float green = canLerp ? lerpF(prev.g(prevIdx), curr.g(i), t) : curr.g(i);
            float blue = canLerp ? lerpF(prev.b(prevIdx), curr.b(i), t) : curr.b(i);
            float alpha = canLerp ? lerpF(prev.a(prevIdx), curr.a(i), t) : curr.a(i);
            float rx = canLerp ? lerpF(prev.rotX(prevIdx), curr.rotX(i), t) : curr.rotX(i);
            float ry = canLerp ? lerpF(prev.rotY(prevIdx), curr.rotY(i), t) : curr.rotY(i);
            float rz = canLerp ? lerpF(prev.rotZ(prevIdx), curr.rotZ(i), t) : curr.rotZ(i);
            byte orientation = curr.orientMode(i);
            double[] outBasis = null;
            if (!selection && orientation == ParticleBuffer.ORIENT_VELOCITY) {
                velocityBasis(prev, curr, prevIdx, i, t);
                outBasis = tmpBasis;
            }
            out.add(pIdx, epoch, visit, curr.additive(i), curr.texture(i), x, y, z,
                    size, red, green, blue, alpha, curr.meshResource(i), rx, ry, rz,
                    curr.meshShading(i), curr.meshRim(i), curr.meshFlipV(i),
                    curr.u0(i), curr.v0(i), curr.u1(i), curr.v1(i), orientation, outBasis, 0);
        }
    }

    private void velocityBasis(ParticleBuffer prev, ParticleBuffer curr, int match, int i, double t) {
        if (match >= 0 && prev.orientMode(match) == ParticleBuffer.ORIENT_VELOCITY) {
            copyBasis(prev.rawBasis(), match * 9, tmpParticleBasisA);
            copyBasis(curr.rawBasis(), i * 9, tmpParticleBasisB);
            slerpBasis(tmpParticleBasisA, 0, tmpParticleBasisB, 0, t, tmpQuatA, tmpQuatB, tmpBasis, 0);
        } else {
            copyBasis(curr.rawBasis(), i * 9, tmpBasis);
        }
    }

    private static void copyBasis(float[] source, int sourceOffset, double[] target) {
        for (int i = 0; i < 9; i++) target[i] = source[sourceOffset + i];
    }

    private static void interpolateTrails(TrailBuffer prev, TrailBuffer curr, double t, TrailBuffer out) {
        out.clear();
        int strips = curr.stripCount();
        for (int s = 0; s < strips; s++) {
            int pIdx = curr.stripPoolIndex(s);
            int epoch = curr.stripEpoch(s);
            int visit = curr.stripPhaseVisit(s);
            int len = curr.stripLength(s);
            if (len < 2) continue;

            int outStrip = out.beginStrip(pIdx, epoch, visit, curr.stripAdditive(s), curr.stripTexture(s));
            int start = curr.stripStart(s);
            int prevStrip = prev.findMatchingStrip(pIdx, epoch, visit);
            int end = start + len;
            if (t < 1 && prev.snapshotTime() < curr.snapshotTime()) {
                revealTrail(prev, curr, prevStrip, s, start, end, t, out, outStrip);
            } else {
                for (int p = start; p < end; p++) {
                    // Untimed buffers retain the original single moving-head behavior.
                    if (p == end - 1 && prevStrip >= 0 && prev.stripLength(prevStrip) > 0
                            && Double.isNaN(curr.snapshotTime()) && t < 1) {
                        blendTrailPoint(prev, prev.stripStart(prevStrip) + prev.stripLength(prevStrip) - 1,
                                curr, p, t, out, outStrip);
                    } else {
                        copyTrailPoint(curr, p, out, outStrip);
                    }
                }
            }
        }
    }

    private static void revealTrail(TrailBuffer prev, TrailBuffer curr, int prevStrip, int strip,
                                    int start, int end, double t, TrailBuffer out, int outStrip) {
        double before = prev.snapshotTime();
        double at = lerp(before, curr.snapshotTime(), t);
        double eps = 4 * Math.ulp(curr.snapshotTime());
        // The ring is chronological. Its retained prefix is a suffix of the previous strip.
        int fresh = end;
        while (fresh > start && curr.born(fresh - 1) > before) fresh--;
        int prevStart = prevStrip < 0 ? 0 : prev.stripStart(prevStrip);
        int prevEnd = prevStrip < 0 ? 0 : prevStart + prev.stripLength(prevStrip);
        int match = prevEnd - (fresh - start);
        double expired = curr.expiredThrough(strip);
        boolean continuous = prevEnd > prevStart && match >= prevStart && prev.born(prevEnd - 1) > expired;

        // Reveal in actual sample-time order, including an uneven input/phase split.
        int arrived = fresh;
        while (arrived < end && curr.born(arrived) <= at + eps) arrived++;
        double tipStart = arrived == fresh ? before : curr.born(arrived - 1);
        boolean partial = arrived < end && (arrived > start || continuous) && at > tipStart + eps;

        // Each not-yet-visible replacement leaves room for one ring-displaced row.
        // Rows removed by lifetime expiry, rather than capacity, must stay gone.
        if (continuous) {
            int pending = end - arrived - (partial ? 1 : 0);
            for (int p = Math.max(prevStart, match - pending); p < match; p++) {
                if (prev.born(p) > expired) copyTrailPoint(prev, p, out, outStrip);
            }
        }
        // Historical positions are immutable. Keep the existing stepped styling on
        // interior rows, but return exact previous attributes at the left endpoint.
        if (continuous && t == 0) {
            copyTrailRange(prev, match, prevEnd, out, outStrip);
        } else {
            boolean fadeHead = continuous && fresh == end;
            int copyEnd = fadeHead ? arrived - 1 : arrived;
            copyTrailRange(curr, start, copyEnd, out, outStrip);
            if (fadeHead) blendTrailPoint(prev, prevEnd - 1, curr, end - 1, t, out, outStrip);
        }
        if (partial) {
            double blend = (at - tipStart) / (curr.born(arrived) - tipStart);
            if (arrived == fresh && continuous) {
                blendTrailPoint(prev, prevEnd - 1, curr, arrived, blend, out, outStrip);
            } else {
                blendTrailPoint(curr, arrived - 1, curr, arrived, blend, out, outStrip);
            }
        }
        out.discardStripIfSinglePoint(outStrip);
    }

    private static void copyTrailRange(TrailBuffer src, int first, int end, TrailBuffer out, int strip) {
        // Short ranges at birth and drain are cheaper than setting up eight array copies.
        if (end - first <= 3) {
            for (int p = first; p < end; p++) copyTrailPoint(src, p, out, strip);
        } else {
            out.appendUntimedPoints(strip, src, first, end);
        }
    }

    private static void copyTrailPoint(TrailBuffer b, int p, TrailBuffer out, int strip) {
        out.appendPoint(strip, b.x(p), b.y(p), b.z(p), b.width(p), b.r(p), b.g(p), b.b(p), b.a(p));
    }

    private static void blendTrailPoint(TrailBuffer a, int i, TrailBuffer b, int j,
                                        double t, TrailBuffer out, int strip) {
        out.appendPoint(strip, lerp(a.x(i), b.x(j), t), lerp(a.y(i), b.y(j), t), lerp(a.z(i), b.z(j), t),
                lerpF(a.width(i), b.width(j), t), lerpF(a.r(i), b.r(j), t),
                lerpF(a.g(i), b.g(j), t), lerpF(a.b(i), b.b(j), t), lerpF(a.a(i), b.a(j), t));
    }

    private static void interpolateRibbons(RibbonBuffer prev, RibbonBuffer curr, double t, RibbonBuffer out) {
        out.clear();
        int strips = curr.stripCount();
        for (int s = 0; s < strips; s++) {
            int slot = curr.elementSlot(s);
            int visit = curr.phaseVisit(s);
            int seq = curr.stripSeq(s);
            byte facingMode = curr.facingMode(s);
            int tubeSides = curr.tubeSides(s);
            int len = curr.stripLength(s);
            if (len < 2) continue;

            int outStrip = out.beginStrip(slot, visit, seq, curr.additive(s), curr.texture(s),
                    facingMode, tubeSides, curr.tileLength(s));
            if (curr.distanceSampled(s)) out.markDistanceSampled(outStrip);
            int subdivisions = curr.subdivisions(s);
            if (subdivisions > 0) {
                out.configureStyle(outStrip, curr.style(s), subdivisions, curr.edgeSoftness(s),
                        curr.uvScroll(s), curr.twistRate(s));
            }
            int start = curr.stripStart(s);
            int prevStrip = prev.findMatchingStrip(slot, visit, seq);
            boolean hasPrev = prevStrip >= 0 && prev.stripLength(prevStrip) >= 1;
            int pPtr = hasPrev ? prev.stripStart(prevStrip) : 0;
            int pEnd = hasPrev ? pPtr + prev.stripLength(prevStrip) : 0;
            int prevHeadIdx = hasPrev ? pEnd - 1 : -1;

            int tip = -1;
            int tipFrom = -1;
            RibbonBuffer tipSource = prev;
            double tipBlend = 0;
            if (hasPrev && t < 1.0) {
                // Advance along the new samples, not straight to the last one.
                // Otherwise an interior point can run ahead of the moving tip.
                int retained = len;
                while (retained > 0 && curr.pointSampleSeq(start + retained - 1) > prev.pointSampleSeq(prevHeadIdx)) {
                    retained--;
                }
                int added = len - retained;
                double advance = added * t;
                if (curr.distanceSampled(s) && retained == 0) {
                    // The first retained point may already be several intervals beyond the old
                    // tip. Budget that whole distance, not one interval, for its interpolation.
                    int gap = curr.pointSampleSeq(start) - prev.pointSampleSeq(prevHeadIdx);
                    if (gap > 1) {
                        double steps = (gap - 1.0 + added) * t;
                        advance = steps <= gap ? steps / gap : steps - (gap - 1.0);
                    }
                }
                int visible = (int) Math.ceil(advance);
                // When the ring wraps, retire old points as their replacements
                // become visible. Pure drain (added == 0) never resurrects points.
                int oldEnd = pEnd - retained;
                int oldCount = Math.min(oldEnd - pPtr, added - visible);
                for (int i = oldEnd - oldCount; i < oldEnd; i++) {
                    copyRibbonPoint(prev, i, out, outStrip, subdivisions);
                }
                len = retained + visible;
                if (visible > 0) {
                    tip = start + len - 1;
                    tipFrom = visible == 1 ? prevHeadIdx : tip - 1;
                    tipSource = visible == 1 ? prev : curr;
                    tipBlend = advance - (visible - 1);
                }
            }

            for (int k = 0; k < len; k++) {
                int cp = start + k;
                int cSampleSeq = curr.pointSampleSeq(cp);
                while (pPtr < pEnd && prev.pointSampleSeq(pPtr) < cSampleSeq) {
                    pPtr++;
                }
                RibbonBuffer source = cp == tip ? tipSource : prev;
                double blend = cp == tip ? tipBlend : t;
                int matchPrevIdx = cp == tip ? tipFrom : -1;
                if (pPtr < pEnd && prev.pointSampleSeq(pPtr) == cSampleSeq) {
                    matchPrevIdx = pPtr;
                }

                if (matchPrevIdx >= 0) {
                    float nx = lerpF(source.nx(matchPrevIdx), curr.nx(cp), blend);
                    float ny = lerpF(source.ny(matchPrevIdx), curr.ny(cp), blend);
                    float nz = lerpF(source.nz(matchPrevIdx), curr.nz(cp), blend);
                    double nLen = Math.hypot(Math.hypot(nx, ny), nz);
                    if (nLen > 1e-5) {
                        nx = (float) (nx / nLen);
                        ny = (float) (ny / nLen);
                        nz = (float) (nz / nLen);
                    } else {
                        nx = 0.0f; ny = 1.0f; nz = 0.0f;
                    }
                    out.appendPoint(outStrip,
                            lerp(source.x(matchPrevIdx), curr.x(cp), blend),
                            lerp(source.y(matchPrevIdx), curr.y(cp), blend),
                            lerp(source.z(matchPrevIdx), curr.z(cp), blend),
                            lerpF(source.width(matchPrevIdx), curr.width(cp), blend),
                            lerpF(source.r(matchPrevIdx), curr.r(cp), blend),
                            lerpF(source.g(matchPrevIdx), curr.g(cp), blend),
                            lerpF(source.b(matchPrevIdx), curr.b(cp), blend),
                            lerpF(source.a(matchPrevIdx), curr.a(cp), blend),
                            nx, ny, nz,
                            lerpF(source.dist(matchPrevIdx), curr.dist(cp), blend),
                            cSampleSeq);
                    if (subdivisions > 0) {
                        out.setLastPointAge(lerpF(source.ageFraction(matchPrevIdx), curr.ageFraction(cp), blend));
                    }
                } else {
                    copyRibbonPoint(curr, cp, out, outStrip, subdivisions);
                }
            }
        }
    }

    private static void copyRibbonPoint(RibbonBuffer source, int i, RibbonBuffer out, int strip, int subdivisions) {
        out.appendPoint(strip, source.x(i), source.y(i), source.z(i),
                source.width(i), source.r(i), source.g(i), source.b(i), source.a(i),
                source.nx(i), source.ny(i), source.nz(i), source.dist(i), source.pointSampleSeq(i));
        if (subdivisions > 0) out.setLastPointAge(source.ageFraction(i));
    }

    private void interpolateVolumes(VolumeBuffer prev, VolumeBuffer curr, double t, VolumeBuffer out) {
        out.clear();
        int n = curr.count();
        for (int i = 0; i < n; i++) {
            int slot = curr.elementSlot(i);
            int visit = curr.phaseVisit(i);
            int prevIdx = prev.findMatching(slot, visit);
            if (prevIdx < 0) {
                System.arraycopy(curr.rawBasis(), i * 9, tmpBasis, 0, 9);
                out.add(slot, visit, curr.spec(i),
                        curr.x(i), curr.y(i), curr.z(i),
                        curr.scaleX(i), curr.scaleY(i), curr.scaleZ(i),
                        tmpBasis, 0, curr.time(i), curr.lifeProgress(i));
            } else {
                interpolateBasis(prev.rawBasis(), prevIdx * 9, curr.rawBasis(), i * 9, t, tmpBasis);
                out.add(slot, visit, curr.spec(i),
                        lerp(prev.x(prevIdx), curr.x(i), t),
                        lerp(prev.y(prevIdx), curr.y(i), t),
                        lerp(prev.z(prevIdx), curr.z(i), t),
                        lerp(prev.scaleX(prevIdx), curr.scaleX(i), t),
                        lerp(prev.scaleY(prevIdx), curr.scaleY(i), t),
                        lerp(prev.scaleZ(prevIdx), curr.scaleZ(i), t),
                        tmpBasis, 0,
                        lerp(prev.time(prevIdx), curr.time(i), t),
                        lerp(prev.lifeProgress(prevIdx), curr.lifeProgress(i), t));
            }
        }
    }

    private static void interpolateArcs(ArcBuffer prev, ArcBuffer curr, double t, ArcBuffer out) {
        out.clear();
        int strips = curr.stripCount();
        for (int s = 0; s < strips; s++) {
            int slot = curr.elementSlot(s);
            int visit = curr.phaseVisit(s);
            int arcId = curr.arcId(s);
            int pulseIdx = curr.pulseIndex(s);
            int len = curr.nodeCount(s);
            if (len < 2) continue;

            int outStrip = out.beginStrip(slot, visit, arcId, pulseIdx,
                    curr.additive(s), curr.fork(s), curr.texture(s), curr.coreRatio(s),
                    curr.glowRatio(s), curr.branchDepth(s));
            int cStart = curr.nodeStart(s);
            int prevStrip = prev.findMatchingStrip(slot, visit, arcId, pulseIdx);
            boolean canLerp = prevStrip >= 0 && prev.nodeCount(prevStrip) == len;
            int pStart = canLerp ? prev.nodeStart(prevStrip) : 0;

            for (int k = 0; k < len; k++) {
                int cp = cStart + k;
                if (canLerp) {
                    int pp = pStart + k;
                    out.appendNode(outStrip,
                            lerp(prev.x(pp), curr.x(cp), t),
                            lerp(prev.y(pp), curr.y(cp), t),
                            lerp(prev.z(pp), curr.z(cp), t),
                            lerpF(prev.width(pp), curr.width(cp), t),
                            lerpF(prev.r(pp), curr.r(cp), t),
                            lerpF(prev.g(pp), curr.g(cp), t),
                            lerpF(prev.b(pp), curr.b(cp), t),
                            lerpF(prev.a(pp), curr.a(cp), t),
                            lerpF(prev.heat(pp), curr.heat(cp), t));
                } else {
                    out.appendNode(outStrip,
                            curr.x(cp), curr.y(cp), curr.z(cp),
                            curr.width(cp), curr.r(cp), curr.g(cp), curr.b(cp), curr.a(cp),
                            curr.heat(cp));
                }
            }
        }
    }

    private void interpolateBasis(double[] a, int ao, double[] b, int bo, double t, double[] out) {
        slerpBasis(a, ao, b, bo, t, tmpQuatA, tmpQuatB, out, 0);
    }

    /** Zero-allocation shortest-arc quaternion SLERP between two column-major 3x3 rotation bases. */
    public static void slerpBasis(
            double[] a, int ao, double[] b, int bo, double t,
            double[] qScratchA, double[] qScratchB, double[] out, int outOffset
    ) {
        matrixToQuat(a, ao, qScratchA);
        matrixToQuat(b, bo, qScratchB);

        double ax = qScratchA[0], ay = qScratchA[1], az = qScratchA[2], aw = qScratchA[3];
        double bx = qScratchB[0], by = qScratchB[1], bz = qScratchB[2], bw = qScratchB[3];
        double dot = ax * bx + ay * by + az * bz + aw * bw;
        if (dot < 0.0) {
            bx = -bx; by = -by; bz = -bz; bw = -bw;
            dot = -dot;
        }

        double s0, s1;
        if (dot > 0.9999) {
            s0 = 1.0 - t;
            s1 = t;
        } else {
            double clampedDot = Math.clamp(dot, -1.0, 1.0);
            double theta0 = Math.acos(clampedDot);
            double sinTheta0 = Math.sin(theta0);
            if (sinTheta0 < 1e-12) {
                s0 = 1.0 - t;
                s1 = t;
            } else {
                double theta = theta0 * t;
                s0 = Math.sin(theta0 - theta) / sinTheta0;
                s1 = Math.sin(theta) / sinTheta0;
            }
        }

        double qx = s0 * ax + s1 * bx;
        double qy = s0 * ay + s1 * by;
        double qz = s0 * az + s1 * bz;
        double qw = s0 * aw + s1 * bw;
        double invLen = invQuatNorm(qx, qy, qz, qw);
        if (invLen == 0.0) {
            Orientation.setIdentity(out, outOffset);
            return;
        }
        qx *= invLen; qy *= invLen; qz *= invLen; qw *= invLen;

        double xx = qx * qx, yy = qy * qy, zz = qz * qz;
        double xy = qx * qy, xz = qx * qz, yz = qy * qz;
        double wx = qw * qx, wy = qw * qy, wz = qw * qz;

        out[outOffset]     = 1.0 - 2.0 * (yy + zz);
        out[outOffset + 1] = 2.0 * (xy + wz);
        out[outOffset + 2] = 2.0 * (xz - wy);
        out[outOffset + 3] = 2.0 * (xy - wz);
        out[outOffset + 4] = 1.0 - 2.0 * (xx + zz);
        out[outOffset + 5] = 2.0 * (yz + wx);
        out[outOffset + 6] = 2.0 * (xz + wy);
        out[outOffset + 7] = 2.0 * (yz - wx);
        out[outOffset + 8] = 1.0 - 2.0 * (xx + yy);
    }

    private static void matrixToQuat(double[] m, int off, double[] q) {
        double m00 = m[off],     m10 = m[off + 1], m20 = m[off + 2];
        double m01 = m[off + 3], m11 = m[off + 4], m21 = m[off + 5];
        double m02 = m[off + 6], m12 = m[off + 7], m22 = m[off + 8];
        double tr = m00 + m11 + m22;
        double qx, qy, qz, qw;
        if (tr > 0.0) {
            double s = Math.sqrt(tr + 1.0) * 2.0;
            qw = 0.25 * s;
            qx = (m21 - m12) / s;
            qy = (m02 - m20) / s;
            qz = (m10 - m01) / s;
        } else if (m00 > m11 && m00 > m22) {
            double s = Math.sqrt(Math.max(1e-12, 1.0 + m00 - m11 - m22)) * 2.0;
            qw = (m21 - m12) / s;
            qx = 0.25 * s;
            qy = (m01 + m10) / s;
            qz = (m02 + m20) / s;
        } else if (m11 > m22) {
            double s = Math.sqrt(Math.max(1e-12, 1.0 + m11 - m00 - m22)) * 2.0;
            qw = (m02 - m20) / s;
            qx = (m01 + m10) / s;
            qy = 0.25 * s;
            qz = (m12 + m21) / s;
        } else {
            double s = Math.sqrt(Math.max(1e-12, 1.0 + m22 - m00 - m11)) * 2.0;
            qw = (m10 - m01) / s;
            qx = (m02 + m20) / s;
            qy = (m12 + m21) / s;
            qz = 0.25 * s;
        }
        double invLen = invQuatNorm(qx, qy, qz, qw);
        if (invLen == 0.0) {
            q[0] = 0.0; q[1] = 0.0; q[2] = 0.0; q[3] = 1.0;
            return;
        }
        q[0] = qx * invLen;
        q[1] = qy * invLen;
        q[2] = qz * invLen;
        q[3] = qw * invLen;
    }

    private static double invQuatNorm(double x, double y, double z, double w) {
        double len = Math.hypot(Math.hypot(x, y), Math.hypot(z, w));
        return len > 1e-12 ? 1.0 / len : 0.0;
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static float lerpF(float a, float b, double t) {
        return (float) (a + (b - a) * t);
    }
}
