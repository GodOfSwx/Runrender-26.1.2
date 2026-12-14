package dev.runrender.simulation;

import dev.runrender.model.*;
import dev.runrender.presentation.*;

import java.util.Arrays;
import java.util.List;

/**
 * Evaluates trajectories, expressions, particle physics, ribbons, and volumetric smoke into
 * pre-allocated RenderSnapshot buffers with zero steady-state heap allocation.
 */
public final class SkillSimulator {
    private static final class ReusableEvalContext implements ScalarExpr.EvalContext {
        double effectTime, phaseTime, elementAge, lifeProgress;
        String[] paramNames;
        double[] paramValues;
        int paramCount;

        void set(double eTime, double pTime, double age, double progress, String[] names, double[] values, int count) {
            this.effectTime = eTime;
            this.phaseTime = pTime;
            this.elementAge = age;
            this.lifeProgress = progress;
            this.paramNames = names;
            this.paramValues = values;
            this.paramCount = count;
        }

        @Override public double effectTime() { return effectTime; }
        @Override public double phaseTime() { return phaseTime; }
        @Override public double elementAge() { return elementAge; }
        @Override public double lifeProgress() { return lifeProgress; }

        @Override
        public double param(String name) {
            for (int i = 0; i < paramCount; i++) {
                if (paramNames[i].equals(name)) return paramValues[i];
            }
            return 0.0;
        }
    }

    private final SpaceTransform space;
    private final ParticleSimulator particles;
    private final RibbonSimulator ribbons;
    private final ArcGenerator arcs = new ArcGenerator();
    private final ReusableEvalContext evalCtx = new ReusableEvalContext();
    private final ReusableEvalContext subCtx = new ReusableEvalContext();
    private final RateOrigins rateOrigins = new RateOrigins();

    private final double[] tmpPos = new double[3];
    private final double[] tmpOffset = new double[3];
    private final double[] tmpScale = new double[3];
    private final double[] tmpRot = new double[3];
    private final double[] tmpColor = new double[3];
    private final double[] tmpBasis = new double[9];
    private final double[] meshTransform = new double[30];
    private final double[] subPos = new double[3];
    private final double[] subOffset = new double[3];
    private final TerrainSample terrainTmp = new TerrainSample();

    private String[] anchorIds;
    private double[] anchorX, anchorY, anchorZ, anchorSurfaceY;
    private boolean[] anchorValid;
    private int anchorCount;
    private int lastPhaseVisit = -1;

    public SkillSimulator(SkillDefinition def, SpaceTransform space) {
        this.space = space != null ? space : SpaceTransform.IDENTITY;

        int maxElements = 4;
        var pool = VdfLimits.particlePool(def.phases().values());
        var ribbonPool = VdfLimits.ribbonPool(def.phases().values());
        for (SkillDefinition.PhaseSpec phase : def.phases().values()) {
            maxElements = Math.max(maxElements, phase.elements().size());
        }

        this.particles = new ParticleSimulator(pool.capacity(), pool.maxTrailPoints());
        this.ribbons = new RibbonSimulator(ribbonPool.strips(), ribbonPool.pointsPerStrip());

        int cap = Math.max(8, maxElements);
        this.anchorIds = new String[cap];
        this.anchorX = new double[cap];
        this.anchorY = new double[cap];
        this.anchorZ = new double[cap];
        this.anchorSurfaceY = new double[cap];
        this.anchorValid = new boolean[cap];
    }

    public void resetAll() {
        particles.resetAll();
        ribbons.resetAll();
        anchorCount = 0;
        lastPhaseVisit = -1;
        Arrays.fill(anchorValid, false);
    }

    public boolean hasTrailingActivity() {
        return particles.hasAliveParticles() || ribbons.hasActivePoints();
    }

    public boolean readAnchor(String elementId, double[] outPos3) {
        for (int i = 0; i < anchorCount; i++) {
            if (anchorIds[i].equals(elementId) && anchorValid[i]) {
                outPos3[0] = anchorX[i];
                outPos3[1] = anchorY[i];
                outPos3[2] = anchorZ[i];
                return true;
            }
        }
        return false;
    }

    public void stepPhaseTick(
            SkillDefinition.PhaseSpec phase, int phaseVisit, double phaseTime, double effectTime, double dt,
            String[] paramNames, double[] paramValues, int paramCount,
            RenderSnapshot out
    ) {
        stepPhaseTick(phase, phaseVisit, phaseTime, effectTime, dt, paramNames, paramValues, paramCount, out, phaseTime);
    }

    /** At an automatic transition only the upper rate bound may reach the exact phase boundary. */
    public void stepPhaseTick(
            SkillDefinition.PhaseSpec phase, int phaseVisit, double phaseTime, double effectTime, double dt,
            String[] paramNames, double[] paramValues, int paramCount,
            RenderSnapshot out, double ratePhaseTime
    ) {
        particles.beginTick(phaseVisit, dt, space);
        ribbons.advanceAges(dt, phaseVisit);

        FrameBuffer fb = out.elements();
        VolumeBuffer vb = out.volumes();
        ArcBuffer ab = out.arcs();
        fb.reset(phaseVisit, phase.id(), effectTime, phaseTime);
        vb.clear();
        ab.clear();

        List<SkillDefinition.ElementSpec> elements = phase.elements();
        ensureAnchorCapacity(elements.size());
        if (phaseVisit != lastPhaseVisit) {
            Arrays.fill(anchorValid, false);
            lastPhaseVisit = phaseVisit;
        }
        anchorCount = elements.size();

        int nextEmitterSlot = 0;
        for (int i = 0; i < elements.size(); i++) {
            SkillDefinition.ElementSpec el = elements.get(i);
            int emitterSlot = el.emitter() != null ? nextEmitterSlot++ : -1;
            anchorIds[i] = el.id();
            double elAge = phaseTime - el.startDelay();
            boolean isActive = phaseTime + 1e-9 >= el.startDelay() && elAge <= el.duration() + 1e-9;
            // Rate integrates only the overlap of (previous, now] with the element's window.
            // An exact start still delivers its burst, even at dt=0, but earns no rate time.
            double emitDt = emitterSlot < 0 || dt <= 0.0 ? 0.0 : Math.max(0.0,
                    Math.min(ratePhaseTime - el.startDelay(), el.duration())
                            - Math.max(0.0, phaseTime - dt - el.startDelay()));
            if (!isActive && emitDt == 0.0) {
                anchorValid[i] = false;
                writeInactive(fb, i, el);
                continue;
            }

            // A short emitter may finish between samples. Evaluate its last valid endpoint
            // (including path, material, terrain and rate), never a time past the window.
            double lag = isActive ? 0.0 : elAge - el.duration();
            double clampedAge = isActive ? Math.max(0.0, elAge) : el.duration();
            double progress = Math.clamp(clampedAge / el.duration(), 0.0, 1.0);
            evalCtx.set(effectTime - lag, phaseTime - lag, clampedAge, progress, paramNames, paramValues, paramCount);

            String errorTag = el.id();
            VisualSpec.MaterialSpec mat = el.material();
            mat.colorRgb().evalInto(evalCtx, errorTag, tmpColor, 0);
            double alpha = mat.alpha().eval(evalCtx, errorTag);
            float rr = (float) Math.clamp(tmpColor[0], 0.0, 1.0);
            float gg = (float) Math.clamp(tmpColor[1], 0.0, 1.0);
            float bb = (float) Math.clamp(tmpColor[2], 0.0, 1.0);
            float aa = (float) Math.clamp(alpha, 0.0, 1.0);

            el.path().sampleInto(progress, tmpPos, tmpBasis);
            boolean followMeshPath = el.visual() instanceof VisualSpec.Mesh mesh && mesh.followPathBetweenTicks()
                    && !el.ground().enabled();
            double pathX = tmpPos[0], pathY = tmpPos[1], pathZ = tmpPos[2];

            float surfNx = 0.0f, surfNy = 1.0f, surfNz = 0.0f;
            GroundFollowSpec ground = el.ground();
            double previousSurfaceY = Double.NaN;
            double surfaceY = Double.NaN;
            if (!ground.enabled()) {
                if (!isActive) {
                    resolveWorldPointWithOffset(el, tmpPos, tmpOffset, evalCtx, errorTag);
                } else if (el.path().space() == el.orientationSpace()) {
                    applyOffsetAndRotation(el, errorTag);
                    resolveBoth(el.path().space());
                } else {
                    // Path point resolves in path.space(), local offset/rotation resolve independently
                    el.offset().evalInto(evalCtx, errorTag, tmpOffset, 0);
                    el.rotationExpr().evalInto(evalCtx, errorTag, tmpRot, 0);
                    Orientation.rotateEuler(tmpBasis, 0,
                            el.baseRotationRad().x() + tmpRot[0],
                            el.baseRotationRad().y() + tmpRot[1],
                            el.baseRotationRad().z() + tmpRot[2]);
                    space.resolvePoint(el.path().space(), tmpPos, 0);
                    space.resolveVector(el.path().space(), tmpOffset, 0);
                    tmpPos[0] += tmpOffset[0];
                    tmpPos[1] += tmpOffset[1];
                    tmpPos[2] += tmpOffset[2];
                    space.resolveBasis(el.orientationSpace(), tmpBasis, 0);
                }
            } else {
                resolveWorldPointWithOffset(el, tmpPos, tmpOffset, evalCtx, errorTag);
                space.resolveBasis(el.orientationSpace(), tmpBasis, 0);
                // Keep the actual previous surface separate from the displaced visual anchor.
                if (anchorValid[i]) previousSurfaceY = anchorSurfaceY[i];
                double refY = Double.isFinite(previousSurfaceY) ? previousSurfaceY : tmpPos[1];
                if (space.sampleTerrain(tmpPos[0], refY, tmpPos[2], ground.stepUp(), ground.maxDrop(), terrainTmp)) {
                    surfaceY = terrainTmp.surfaceY;
                    tmpPos[1] = surfaceY + ground.offsetY();
                    surfNx = (float) terrainTmp.normalX;
                    surfNy = (float) terrainTmp.normalY;
                    surfNz = (float) terrainTmp.normalZ;
                    if (ground.alignNormal()) {
                        alignBasisUpToNormal(tmpBasis, terrainTmp.normalX, terrainTmp.normalY, terrainTmp.normalZ);
                    }
                    double tint = ground.tintFromBlock();
                    if (tint > 0.0) {
                        rr = (float) Math.clamp(rr + (terrainTmp.r - rr) * tint, 0.0, 1.0);
                        gg = (float) Math.clamp(gg + (terrainTmp.g - gg) * tint, 0.0, 1.0);
                        bb = (float) Math.clamp(bb + (terrainTmp.b - bb) * tint, 0.0, 1.0);
                    }
                } else if (ground.whenMissing() == GroundFollowSpec.MissingBehavior.HIDE) {
                    if (isActive && el.visual() instanceof VisualSpec.Ribbon ribbon) {
                        // DISTANCE still needs valid observations on the near side of the gap.
                        if (ribbon.sampling() == VisualSpec.Ribbon.Sampling.DISTANCE) {
                            pushRibbonSubsamples(i, phaseVisit, el, ribbon, mat, clampedAge, dt, rr, gg, bb, aa, previousSurfaceY);
                        }
                        ribbons.markBreak(i, phaseVisit);
                    }
                    anchorValid[i] = false;
                    writeInactive(fb, i, el);
                    continue;
                }
                if (isActive) {
                    el.rotationExpr().evalInto(evalCtx, errorTag, tmpRot, 0);
                    Orientation.rotateEuler(tmpBasis, 0,
                            el.baseRotationRad().x() + tmpRot[0],
                            el.baseRotationRad().y() + tmpRot[1],
                            el.baseRotationRad().z() + tmpRot[2]);
                }
            }

            el.scale().evalInto(evalCtx, errorTag, tmpScale, 0);
            if (el.emitter() != null) {
                EmitterSpec.Spec em = el.emitter();
                double rate = em.rate().eval(evalCtx, errorTag);
                double uniScale = (Math.abs(tmpScale[0]) + Math.abs(tmpScale[1]) + Math.abs(tmpScale[2])) / 3.0;
                // Ground-follow needs a resolved surface (or a gap), not an interpolated
                // height. Terrain-texture hits also decide whether to consume UV RNG draws.
                RateOrigins sampler = null;
                if (em.ratePlacement() == EmitterSpec.RatePlacement.BIRTH_TIME && !ground.enabled()
                        && (em.mesh() == null || !em.mesh().terrainTexture())) {
                    sampler = rateOrigins;
                    sampler.element = el;
                    sampler.endAge = Math.min(ratePhaseTime - el.startDelay(), el.duration());
                }
                particles.emitForElement(emitterSlot, phaseVisit, em, mat,
                        tmpPos[0], tmpPos[1], tmpPos[2], uniScale, rr, gg, bb, aa, rate, emitDt, space, sampler);
            }
            if (!isActive) {
                // Spawned particles can outlive the element. Its visual and anchor cannot.
                anchorValid[i] = false;
                writeInactive(fb, i, el);
                continue;
            }

            // Refreshes/redirects can move the pose with no elapsed simulation time.
            // An unchanged refresh, including the initial pose, must not disturb the carry.
            if (dt == 0.0 && anchorValid[i] && el.visual() instanceof VisualSpec.Ribbon ribbon
                    && ribbon.sampling() == VisualSpec.Ribbon.Sampling.DISTANCE
                    && (anchorX[i] != tmpPos[0] || anchorY[i] != tmpPos[1] || anchorZ[i] != tmpPos[2])) {
                ribbons.markBreak(i, phaseVisit);
            }
            anchorX[i] = tmpPos[0];
            anchorY[i] = tmpPos[1];
            anchorZ[i] = tmpPos[2];
            if (ground.enabled()) anchorSurfaceY[i] = surfaceY;
            anchorValid[i] = true;

            boolean additive = mat.blend() == BlendMode.ADDITIVE;

            byte kind = FrameBuffer.KIND_NONE;
            boolean axialBeam = false;
            float gw = 0f, gh = 0f;
            double spin = 0.0;
            String meshResource = null;
            VisualSpec.Mesh dissolveMesh = null;
            float scrollU = 0f, scrollV = 0f;

            if (el.visual() instanceof VisualSpec.Billboard b) {
                kind = FrameBuffer.KIND_BILLBOARD;
                axialBeam = b.axialBeam();
                gw = (float) b.width();
                gh = (float) b.height();
                spin = b.spin().eval(evalCtx, errorTag);
            } else if (el.visual() instanceof VisualSpec.Plane plane) {
                kind = FrameBuffer.KIND_PLANE;
                gw = (float) plane.width();
                gh = (float) plane.height();
            } else if (el.visual() instanceof VisualSpec.Radial radial) {
                kind = radial.facing() == VisualSpec.Radial.Facing.ELEMENT
                        ? FrameBuffer.KIND_RADIAL_ELEMENT : FrameBuffer.KIND_RADIAL_CAMERA;
                gw = (float) radial.diameter();
                gh = (float) radial.innerDiameter();
            } else if (el.visual() instanceof VisualSpec.Ribbon r) {
                kind = FrameBuffer.KIND_RIBBON;
                pushRibbonSubsamples(i, phaseVisit, el, r, mat, clampedAge, dt, rr, gg, bb, aa, previousSurfaceY);
                ribbons.pushSample(i, phaseVisit, r, mat, tmpPos[0], tmpPos[1], tmpPos[2], rr, gg, bb, aa, surfNx, surfNy, surfNz);
            } else if (el.visual() instanceof VisualSpec.VolumeSmoke vs) {
                kind = FrameBuffer.KIND_VOLUME_SMOKE;
                vb.add(i, phaseVisit, vs, tmpPos[0], tmpPos[1], tmpPos[2],
                        tmpScale[0], tmpScale[1], tmpScale[2], tmpBasis, 0, effectTime, progress);
            } else if (el.visual() instanceof VisualSpec.Arc arc) {
                kind = FrameBuffer.KIND_ARC;
                arcs.appendArcs(i, phaseVisit, arc, mat, tmpPos[0], tmpPos[1], tmpPos[2],
                        tmpScale[0], tmpScale[1], tmpScale[2], tmpBasis, clampedAge, rr, gg, bb, aa,
                        ground, space, terrainTmp, ab);
            } else if (el.visual() instanceof VisualSpec.Distortion dist) {
                kind = FrameBuffer.KIND_DISTORTION;
                axialBeam = dist.cameraFacing();
                gw = (float) dist.minRadius();
                gh = (float) dist.maxRadius();
                scrollU = (float) dist.strength();
                scrollV = (float) dist.thicknessRatio();
                spin = dist.facets();
            } else if (el.visual() instanceof VisualSpec.Mesh mesh) {
                kind = FrameBuffer.KIND_MESH;
                axialBeam = mesh.flipV();
                gw = (float) mesh.shading();
                gh = (float) mesh.rimStrength();
                meshResource = mesh.resource();
                scrollU = (float) mesh.uvScrollU();
                scrollV = (float) mesh.uvScrollV();
                if (mesh.hasDissolve()) dissolveMesh = mesh;
            }

            fb.writeElement(i, i, el.id(), true, kind, axialBeam, additive, mat.texture(), meshResource,
                    scrollU, scrollV,
                    tmpPos[0], tmpPos[1], tmpPos[2], tmpScale[0], tmpScale[1], tmpScale[2],
                    tmpBasis, spin, rr, gg, bb, aa, gw, gh, clampedAge, el.duration());
            if (followMeshPath) storeMeshPath(fb, i, el, pathX, pathY, pathZ);
            if (dissolveMesh != null) {
                fb.setMeshDissolve(i, dissolveMesh, (float) dissolveMesh.dissolveOverLife().sample(progress));
            }
        }

        particles.exportTo(out.particles(), out.trails());
        ribbons.exportTo(out.ribbons());
    }

    public void stepTrailingOnly(double effectTime, double dt, RenderSnapshot out) {
        particles.stepTrailingOnly(dt, space);
        ribbons.advanceAges(dt);
        out.elements().reset(out.elements().phaseVisit(), out.elements().phaseId(), effectTime, out.elements().phaseTime());
        out.volumes().clear();
        out.arcs().clear();
        particles.exportTo(out.particles(), out.trails());
        ribbons.exportTo(out.ribbons());
    }

    /** Synchronous scratch sampler: use the current transform, never bridge two anchor poses. */
    private final class RateOrigins implements ParticleSimulator.BirthSampler {
        private SkillDefinition.ElementSpec element;
        private double endAge;

        @Override
        public void sample(double lag, double[] out) {
            double age = Math.max(0.0, endAge - lag);
            double progress = age / element.duration();
            element.path().samplePositionInto(progress, out);
            // The rate window may close at an exact transition slightly beyond the head clock.
            double delta = age - evalCtx.elementAge;
            subCtx.set(evalCtx.effectTime + delta, evalCtx.phaseTime + delta, age, progress,
                    evalCtx.paramNames, evalCtx.paramValues, evalCtx.paramCount);
            resolveWorldPointWithOffset(element, out, subOffset, subCtx, element.id());
        }
    }

    private void pushRibbonSubsamples(
            int elementSlot, int phaseVisit, SkillDefinition.ElementSpec el,
            VisualSpec.Ribbon spec, VisualSpec.MaterialSpec mat,
            double clampedAge, double dt, float r, float g, float b, float a, double subRefY
    ) {
        if (dt <= 0.0 || clampedAge <= 1e-6 || el.path() instanceof PathSpec.Point) {
            return;
        }
        double startAge = Math.max(0.0, clampedAge - dt);
        double prevProg = Math.clamp(startAge / el.duration(), 0.0, 1.0);
        double currProg = Math.clamp(clampedAge / el.duration(), 0.0, 1.0);
        GroundFollowSpec ground = el.ground();
        final int substeps = Math.max(2, (int) Math.round(dt * VdfLimits.REFERENCE_SUBSTEP_HZ));
        for (int step = 1; step < substeps; step++) {
            double p = prevProg + (currProg - prevProg) * ((double) step / substeps);
            el.path().samplePositionInto(p, subPos);
            // The offset can depend on any clock. Leave the head context intact
            // for other expressions such as an emitter rate on this same element.
            double age = p * el.duration();
            double lag = clampedAge - age;
            subCtx.set(evalCtx.effectTime - lag, evalCtx.phaseTime - lag, age, p,
                    evalCtx.paramNames, evalCtx.paramValues, evalCtx.paramCount);
            resolveWorldPointWithOffset(el, subPos, subOffset, subCtx, el.id());
            float nx = 0.0f, ny = 1.0f, nz = 0.0f;
            float sr = r, sg = g, sb = b;
            if (ground.enabled()) {
                double queryY = Double.isFinite(subRefY) ? subRefY : subPos[1];
                if (space.sampleTerrain(subPos[0], queryY, subPos[2], ground.stepUp(), ground.maxDrop(), terrainTmp)) {
                    subRefY = terrainTmp.surfaceY;
                    subPos[1] = subRefY + ground.offsetY();
                    nx = (float) terrainTmp.normalX;
                    ny = (float) terrainTmp.normalY;
                    nz = (float) terrainTmp.normalZ;
                    double tint = ground.tintFromBlock();
                    if (tint > 0.0) {
                        sr = (float) Math.clamp(sr + (terrainTmp.r - sr) * tint, 0.0, 1.0);
                        sg = (float) Math.clamp(sg + (terrainTmp.g - sg) * tint, 0.0, 1.0);
                        sb = (float) Math.clamp(sb + (terrainTmp.b - sb) * tint, 0.0, 1.0);
                    }
                } else if (ground.whenMissing() == GroundFollowSpec.MissingBehavior.HIDE) {
                    ribbons.markBreak(elementSlot, phaseVisit);
                    continue;
                }
            }
            ribbons.pushSample(elementSlot, phaseVisit, spec, mat,
                    subPos[0], subPos[1], subPos[2], sr, sg, sb, a, nx, ny, nz, lag);
        }
    }

    private void resolveWorldPointWithOffset(SkillDefinition.ElementSpec el, double[] posOut, double[] offScratch,
                                             ReusableEvalContext context, String errorTag) {
        el.offset().evalInto(context, errorTag, offScratch, 0);
        if (el.path().space() == el.orientationSpace()) {
            posOut[0] += offScratch[0];
            posOut[1] += offScratch[1];
            posOut[2] += offScratch[2];
            space.resolvePoint(el.path().space(), posOut, 0);
        } else {
            space.resolvePoint(el.path().space(), posOut, 0);
            space.resolveVector(el.path().space(), offScratch, 0);
            posOut[0] += offScratch[0];
            posOut[1] += offScratch[1];
            posOut[2] += offScratch[2];
        }
    }

    private static void alignBasisUpToNormal(double[] basis, double nx, double ny, double nz) {
        double nLen = Math.hypot(Math.hypot(nx, ny), nz);
        if (nLen < 1e-9) return;
        nx /= nLen; ny /= nLen; nz /= nLen;
        if (ny > 1.0 - 1e-9) return;
        if (ny < -1.0 + 1e-9) {
            for (int col = 0; col < 3; col++) {
                int c = col * 3;
                basis[c + 1] = -basis[c + 1];
                basis[c + 2] = -basis[c + 2];
            }
            return;
        }
        double f = 1.0 / (1.0 + ny);
        double r00 = 1.0 - f * nx * nx, r01 = nx, r02 = -f * nx * nz;
        double r10 = -nx,               r11 = ny, r12 = -nz;
        double r20 = -f * nx * nz,      r21 = nz, r22 = 1.0 - f * nz * nz;
        for (int col = 0; col < 3; col++) {
            int c = col * 3;
            double vx = basis[c], vy = basis[c + 1], vz = basis[c + 2];
            basis[c]     = r00 * vx + r01 * vy + r02 * vz;
            basis[c + 1] = r10 * vx + r11 * vy + r12 * vz;
            basis[c + 2] = r20 * vx + r21 * vy + r22 * vz;
        }
    }

    private void storeMeshPath(FrameBuffer fb, int i, SkillDefinition.ElementSpec el, double x, double y, double z) {
        // Store the path's world transform separately from the authored Euler rotation.
        // Keep the world origin plus the evaluated offset as the position residual.
        Orientation.setIdentity(meshTransform, 0);
        space.resolveBasis(el.path().space(), meshTransform, 0);
        Orientation.setIdentity(meshTransform, 9);
        space.resolveBasis(el.orientationSpace(), meshTransform, 9);
        Orientation.setIdentity(meshTransform, 18);
        Orientation.rotateEuler(meshTransform, 18, el.baseRotationRad().x() + tmpRot[0],
                el.baseRotationRad().y() + tmpRot[1], el.baseRotationRad().z() + tmpRot[2]);
        for (int row = 0; row < 3; row++) {
            meshTransform[27 + row] = tmpPos[row]
                    - (meshTransform[row] * x + meshTransform[3 + row] * y + meshTransform[6 + row] * z);
        }
        fb.setMeshPath(i, el.path(), meshTransform);
    }

    private void applyOffsetAndRotation(SkillDefinition.ElementSpec el, String errorTag) {
        el.offset().evalInto(evalCtx, errorTag, tmpOffset, 0);
        tmpPos[0] += tmpOffset[0];
        tmpPos[1] += tmpOffset[1];
        tmpPos[2] += tmpOffset[2];
        el.rotationExpr().evalInto(evalCtx, errorTag, tmpRot, 0);
        Orientation.rotateEuler(tmpBasis, 0,
                el.baseRotationRad().x() + tmpRot[0],
                el.baseRotationRad().y() + tmpRot[1],
                el.baseRotationRad().z() + tmpRot[2]);
    }

    private void resolveBoth(CoordSpace coordSpace) {
        space.resolvePoint(coordSpace, tmpPos, 0);
        space.resolveBasis(coordSpace, tmpBasis, 0);
    }

    private static void writeInactive(FrameBuffer fb, int i, SkillDefinition.ElementSpec el) {
        fb.writeElement(i, i, el.id(), false, FrameBuffer.KIND_NONE, false, false, null,
                0, 0, 0, 1, 1, 1, null, 0, 0, 0, 0, 0, 0, 0, 0, el.duration());
    }

    private void ensureAnchorCapacity(int n) {
        if (n <= anchorIds.length) return;
        int cap = Math.max(n, anchorIds.length * 2);
        anchorIds = Arrays.copyOf(anchorIds, cap);
        anchorX = Arrays.copyOf(anchorX, cap);
        anchorY = Arrays.copyOf(anchorY, cap);
        anchorZ = Arrays.copyOf(anchorZ, cap);
        anchorSurfaceY = Arrays.copyOf(anchorSurfaceY, cap);
        anchorValid = Arrays.copyOf(anchorValid, cap);
    }
}
