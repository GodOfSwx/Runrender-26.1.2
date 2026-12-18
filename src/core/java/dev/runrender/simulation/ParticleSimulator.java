package dev.runrender.simulation;

import dev.runrender.model.*;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.TrailBuffer;

import java.util.Arrays;
import java.util.Objects;

/**
 * Deterministic, zero-allocation particle & particle-trail pool supporting
 * cross-phase trailing decay cleanly isolated by spawn epoch and phaseVisit.
 */
public final class ParticleSimulator {
    private static final int MAX_EMITTERS = VdfLimits.MAX_EMITTERS_PER_PHASE;
    private static final boolean FAST_VORTEX_MESH_BASIS =
            Boolean.parseBoolean(System.getProperty("runrender.fastVortexMeshBasis", "true"));

    private final int poolCapacity;
    private final int maxTrailPoints;

    private final boolean[] alive;
    private final int[] epoch;
    private final int[] pPhaseVisit;
    private final double[] px, py, pz;
    private final double[] vx, vy, vz;
    private final double[] vorOx, vorOy, vorOz;
    private final double[] vorAx, vorAy, vorAz;
    private final double[] floorY;
    private final double[] rotX, rotY, rotZ;
    private final double[] angVx, angVy, angVz;
    private final double[] meshBasis;
    private final Orientation.RollCache meshRolls = new Orientation.RollCache();
    private final double[] age, lifetime;
    private final EmitterSpec.Spec[] pEmitter;
    private final VisualSpec.MaterialSpec[] pMaterial;
    private final String[] pTexture;
    private final float[] pU0, pV0, pU1, pV1;
    private final float[] baseR, baseG, baseB, baseA;
    private final float[] emitterScale;

    // Per-particle ring buffer of trail samples
    private final double[] trX, trY, trZ;
    private final float[] trAge;
    // Birth clocks order interpolation knots, independently of the existing bulk fade ages.
    private final double[] trBorn, trExpiredThrough;
    private double simulationTime;
    private final int[] trHead, trCount;
    private final int[] activeSlots;
    private final int[] activePos;
    private final int[] burstSlots;
    private int activeCount; // live particles plus trailing-only slots (even a single trail knot)
    private int liveCount;

    // Per-element emitter accumulator state
    private int currentEmitterVisit = -1;
    private final boolean[] burstDone = new boolean[MAX_EMITTERS];
    private final double[] emitAccum = new double[MAX_EMITTERS];
    private final long[] rngState = new long[MAX_EMITTERS];

    private int nextAllocCursor = 0;
    private final float[] rgbaTmp = new float[4];
    private final float[] trailRgbaTmp = new float[4];
    private final TrailCurveCache trailCache;
    private final double[] spawnTmp = new double[3];
    private final TerrainSample terrainTmp = new TerrainSample();
    private final SurfaceContact surfaceHit = new SurfaceContact();

    public ParticleSimulator(int totalPoolCapacity, int maxTrailPointsPerParticle) {
        this.poolCapacity = Math.max(VdfLimits.MIN_POOL_CAPACITY, totalPoolCapacity);
        this.maxTrailPoints = Math.max(2, maxTrailPointsPerParticle);
        int totalTrailSlots = VdfLimits.checkedTrailSlots(poolCapacity, maxTrailPoints);

        this.alive = new boolean[poolCapacity];
        this.epoch = new int[poolCapacity];
        this.pPhaseVisit = new int[poolCapacity];
        this.px = new double[poolCapacity];
        this.py = new double[poolCapacity];
        this.pz = new double[poolCapacity];
        this.vx = new double[poolCapacity];
        this.vy = new double[poolCapacity];
        this.vz = new double[poolCapacity];
        this.vorOx = new double[poolCapacity];
        this.vorOy = new double[poolCapacity];
        this.vorOz = new double[poolCapacity];
        this.vorAx = new double[poolCapacity];
        this.vorAy = new double[poolCapacity];
        this.vorAz = new double[poolCapacity];
        this.floorY = new double[poolCapacity];
        this.rotX = new double[poolCapacity];
        this.rotY = new double[poolCapacity];
        this.rotZ = new double[poolCapacity];
        this.angVx = new double[poolCapacity];
        this.angVy = new double[poolCapacity];
        this.angVz = new double[poolCapacity];
        this.meshBasis = new double[poolCapacity * 9];
        this.age = new double[poolCapacity];
        this.lifetime = new double[poolCapacity];
        this.pEmitter = new EmitterSpec.Spec[poolCapacity];
        this.pMaterial = new VisualSpec.MaterialSpec[poolCapacity];
        this.pTexture = new String[poolCapacity];
        this.pU0 = new float[poolCapacity];
        this.pV0 = new float[poolCapacity];
        this.pU1 = new float[poolCapacity];
        this.pV1 = new float[poolCapacity];
        this.baseR = new float[poolCapacity];
        this.baseG = new float[poolCapacity];
        this.baseB = new float[poolCapacity];
        this.baseA = new float[poolCapacity];
        this.emitterScale = new float[poolCapacity];

        // Pools without trails also have a physical stride of two. Keep those and two-point
        // trails on the direct path rather than reserving extra storage for them.
        this.trailCache = maxTrailPoints > 2 ? new TrailCurveCache() : null;
        this.trX = new double[totalTrailSlots];
        this.trY = new double[totalTrailSlots];
        this.trZ = new double[totalTrailSlots];
        this.trAge = new float[totalTrailSlots];
        this.trBorn = new double[totalTrailSlots];
        this.trExpiredThrough = new double[poolCapacity];
        this.trHead = new int[poolCapacity];
        this.trCount = new int[poolCapacity];
        this.activeSlots = new int[poolCapacity];
        this.activePos = new int[poolCapacity];
        this.burstSlots = new int[poolCapacity];
        Arrays.fill(this.activePos, -1);
    }

    private void trackSlot(int slot) {
        if (activePos[slot] >= 0) return;
        activePos[slot] = activeCount;
        activeSlots[activeCount++] = slot;
    }

    private void untrackAt(int listIdx) {
        int removed = activeSlots[listIdx];
        int last = activeSlots[--activeCount];
        if (listIdx < activeCount) {
            activeSlots[listIdx] = last;
            activePos[last] = listIdx;
        }
        activePos[removed] = -1;
    }

    private EmitterSpec.ParticleMesh uniformExportMesh;
    private String uniformExportTexture;
    private boolean uniformExportAdditive;

    private void trackExportStyle(EmitterSpec.Spec spec, VisualSpec.MaterialSpec material) {
        // Only plain mesh emitters have fixed UVs and a fixed texture. A mixed
        // pool stays on the ordinary writer until all slots (including tails) drain.
        var mesh = spec.mesh();
        if (mesh == null || mesh.terrainTexture() || spec.tiles() > 1) {
            clearExportStyle();
            return;
        }
        boolean isAdditive = material.blend() == BlendMode.ADDITIVE;
        if (activeCount == 0) {
            uniformExportMesh = mesh;
            uniformExportTexture = material.texture();
            uniformExportAdditive = isAdditive;
        } else if (uniformExportMesh != null && (uniformExportAdditive != isAdditive
                || !Objects.equals(uniformExportTexture, material.texture()) || !sameExportMesh(uniformExportMesh, mesh))) {
            clearExportStyle();
        }
    }

    private void clearExportStyle() {
        uniformExportMesh = null;
        uniformExportTexture = null;
    }

    private static boolean sameExportMesh(EmitterSpec.ParticleMesh a, EmitterSpec.ParticleMesh b) {
        return a == b || (Objects.equals(a.resource(), b.resource()) && a.flipV() == b.flipV() && a.orientation() == b.orientation()
                && Float.floatToRawIntBits((float) a.shading()) == Float.floatToRawIntBits((float) b.shading())
                && Float.floatToRawIntBits((float) a.rimStrength()) == Float.floatToRawIntBits((float) b.rimStrength()));
    }

    public void resetAll() {
        Arrays.fill(alive, false);
        if (trailCache != null) Arrays.fill(trailCache.specs, null);
        Arrays.fill(trCount, 0);
        Arrays.fill(trHead, 0);
        Arrays.fill(burstDone, false);
        Arrays.fill(emitAccum, 0.0);
        Arrays.fill(activePos, -1);
        activeCount = 0;
        clearExportStyle();
        liveCount = 0;
        simulationTime = 0;
        currentEmitterVisit = -1;
        nextAllocCursor = 0;
    }

    public void beginTick(int phaseVisit, double dt) {
        beginTick(phaseVisit, dt, SpaceTransform.IDENTITY);
    }

    public void beginTick(int phaseVisit, double dt, SpaceTransform space) {
        if (phaseVisit != currentEmitterVisit) {
            currentEmitterVisit = phaseVisit;
            Arrays.fill(burstDone, false);
            Arrays.fill(emitAccum, 0.0);
        }
        advanceAlive(dt, space != null ? space : SpaceTransform.IDENTITY);
    }

    public void stepTrailingOnly(double dt) {
        stepTrailingOnly(dt, SpaceTransform.IDENTITY);
    }

    public void stepTrailingOnly(double dt, SpaceTransform space) {
        advanceAlive(dt, space != null ? space : SpaceTransform.IDENTITY);
    }

    public boolean hasAliveParticles() {
        for (int a = 0; a < activeCount; a++) {
            int i = activeSlots[a];
            if (alive[i] || trCount[i] >= 2) return true;
        }
        return false;
    }

    private void advanceAlive(double dt, SpaceTransform space) {
        if (dt <= 0.0) return;
        simulationTime += dt;
        // Cache only within this advance: input boundaries and seeks can change dt, and
        // still-live particles can retain different emitter specs after a phase handoff.
        double lastDrag = -1.0, dragDamp = 0.0;
        double vortexDamp = -1.0, trailVortexDamp = -1.0;
        for (int a = activeCount - 1; a >= 0; a--) {
            int i = activeSlots[a];
            if (trCount[i] > 0) {
                ageTrailPoints(i, (float) dt, pEmitter[i] != null && pEmitter[i].trail() != null
                        ? (float) pEmitter[i].trail().lifetime() : 0.25f);
            }
            if (!alive[i]) {
                if (trCount[i] == 0) {
                    pEmitter[i] = null;
                    pMaterial[i] = null;
                    untrackAt(a);
                }
                continue;
            }
            double nextAge = age[i] + dt;
            if (nextAge >= lifetime[i]) {
                alive[i] = false;
                liveCount--;
                if (trCount[i] == 0) {
                    pEmitter[i] = null;
                    pMaterial[i] = null;
                    untrackAt(a);
                }
                continue;
            }
            age[i] = nextAge;
            EmitterSpec.Spec spec = pEmitter[i];
            Vec3 acc = spec.acceleration();
            vx[i] += acc.x() * dt;
            vy[i] += acc.y() * dt;
            vz[i] += acc.z() * dt;
            if (spec.turbulence() > 0.0) {
                double turb = spec.turbulence();
                double phase = age[i] * 3.1 + i * 0.73;
                vx[i] += Math.sin(py[i] * 2.1 + phase) * turb * dt;
                vy[i] += Math.cos(px[i] * 1.9 + pz[i] * 1.7 + phase) * 0.55 * turb * dt;
                vz[i] += Math.sin(px[i] * 2.3 - phase) * turb * dt;
            }
            double drag = spec.drag();
            if (drag > 0.0) {
                if (drag != lastDrag) {
                    dragDamp = Math.exp(-drag * dt);
                    lastDrag = drag;
                }
                vx[i] *= dragDamp;
                vy[i] *= dragDamp;
                vz[i] *= dragDamp;
            }
            EmitterSpec.ParticleMesh mesh = spec.mesh();
            boolean velocityOriented = mesh != null
                    && mesh.orientation() == EmitterSpec.MeshOrientation.VELOCITY;
            if (velocityOriented) {
                // Authored spin remains a physical roll even when translation reaches zero.
                if (angVz[i] != 0.0) {
                    meshRolls.rotate(meshBasis, i * 9, mesh.forwardAxis(), angVz[i] * dt);
                }
            } else {
                rotX[i] += angVx[i] * dt;
                rotY[i] += angVy[i] * dt;
                rotZ[i] += angVz[i] * dt;
            }
            EmitterSpec.Vortex vortex = spec.vortex();
            if (vortex.isActive()) {
                double prevX = px[i], prevY = py[i], prevZ = pz[i];
                EmitterSpec.ParticleTrail trail = spec.trail();
                if (trail == null) {
                    if (vortexDamp < 0.0) vortexDamp = Math.exp(-3.0 * dt);
                    stepVortex(i, vortex, null, 1, dt, vortexDamp);
                } else {
                    double subDt = dt / 3;
                    if (trailVortexDamp < 0.0) trailVortexDamp = Math.exp(-3.0 * subDt);
                    stepVortex(i, vortex, trail, 3, subDt, trailVortexDamp);
                }
                if (velocityOriented) {
                    double dx = px[i] - prevX, dy = py[i] - prevY, dz = pz[i] - prevZ;
                    double moveSq = dx * dx + dy * dy + dz * dz;
                    if (moveSq > 1e-12) {
                        if (FAST_VORTEX_MESH_BASIS) {
                            Orientation.alignVortexMeshBasis(meshBasis, i * 9, mesh.forwardAxis(), dx, dy, dz, moveSq);
                        } else {
                            Orientation.alignBasisShortestArc(meshBasis, i * 9, mesh.forwardAxis(), dx, dy, dz);
                        }
                    }
                }
            } else {
                double prevX = px[i], prevY = py[i], prevZ = pz[i];
                px[i] += vx[i] * dt;
                py[i] += vy[i] * dt;
                pz[i] += vz[i] * dt;
                EmitterSpec.Bounce bounce = spec.bounce();
                if (bounce.enabled()) {
                    if (bounce.blockFaces()) {
                        bounceOffBlocks(i, prevX, prevY, prevZ, dt, space, bounce);
                    } else if (bounce.followTerrain()) {
                        double refY = prevY + Math.max(0.5, bounce.stepUp() * 0.5);
                        if (space.sampleTerrain(px[i], refY, pz[i], bounce.stepUp(), bounce.maxDrop(), terrainTmp)) {
                            double floor = terrainTmp.surfaceY + bounce.groundOffsetY();
                            double nx = terrainTmp.normalX, ny = terrainTmp.normalY, nz = terrainTmp.normalZ;
                            double vn = vx[i] * nx + vy[i] * ny + vz[i] * nz;
                            if (py[i] <= floor && (vn < 0.0 || vy[i] < 0.0 || prevY >= floor - bounce.stepUp())) {
                                py[i] = floor;
                                if (vn < 0.0) {
                                    reflectVelocity(i, nx, ny, nz, vn, bounce, Math.abs(acc.y()) > 1.0);
                                }
                            }
                        }
                    } else if (py[i] <= floorY[i] && vy[i] < 0.0) {
                        py[i] = floorY[i];
                        double restitution = bounce.restitution();
                        double friction = bounce.friction();
                        double nextVy = -vy[i] * restitution;
                        if (nextVy < 0.25 && Math.abs(acc.y()) > 1.0) {
                            vy[i] = 0.0;
                        } else {
                            vy[i] = nextVy;
                        }
                        vx[i] *= friction;
                        vz[i] *= friction;
                        angVx[i] *= friction;
                        angVy[i] *= friction;
                        angVz[i] *= friction;
                    }
                }
                if (spec.trail() != null) {
                    maybePushTrailSample(i, spec.trail(), px[i], py[i], pz[i], simulationTime);
                }
                if (velocityOriented) {
                    double speedSq = vx[i] * vx[i] + vy[i] * vy[i] + vz[i] * vz[i];
                    if (speedSq > 1e-10) {
                        Orientation.alignBasisShortestArc(meshBasis, i * 9, mesh.forwardAxis(), vx[i], vy[i], vz[i]);
                    }
                }
            }
        }
    }

    private void bounceOffBlocks(int i, double x, double y, double z, double dt,
                                 SpaceTransform space, EmitterSpec.Bounce bounce) {
        // Bound work at a tight corner. If the budget is spent, keep the last safe position.
        for (int contact = 0; contact < 4; contact++) {
            if (!space.sweepBlocks(x, y, z, px[i], py[i], pz[i], surfaceHit)) return;
            double f = surfaceHit.fraction;
            double nx = surfaceHit.nx, ny = surfaceHit.ny, nz = surfaceHit.nz;
            x += (px[i] - x) * f;
            y += (py[i] - y) * f;
            z += (pz[i] - z) * f;
            px[i] = x; py[i] = y; pz[i] = z;
            double vn = vx[i] * nx + vy[i] * ny + vz[i] * nz;
            if (surfaceHit.inside || vn >= 0) return;
            reflectVelocity(i, nx, ny, nz, vn, bounce, ny > 0 && pEmitter[i].acceleration().y() < -1);
            dt *= 1 - f;
            // Keep the next sweep on the outside even after rounding at a block boundary.
            x += nx * 1e-8; y += ny * 1e-8; z += nz * 1e-8;
            if (contact == 3) return;
            px[i] = x + vx[i] * dt;
            py[i] = y + vy[i] * dt;
            pz[i] = z + vz[i] * dt;
        }
    }

    private void reflectVelocity(int i, double nx, double ny, double nz, double vn,
                                 EmitterSpec.Bounce bounce, boolean settle) {
        double fric = bounce.friction();
        double out = -vn * bounce.restitution();
        if (settle && out < 0.25) out = 0;
        vx[i] = (vx[i] - nx * vn) * fric + nx * out;
        vy[i] = (vy[i] - ny * vn) * fric + ny * out;
        vz[i] = (vz[i] - nz * vn) * fric + nz * out;
        angVx[i] *= fric;
        angVy[i] *= fric;
        angVz[i] *= fric;
    }

    @FunctionalInterface
    interface BirthSampler {
        void sample(double lag, double[] out);
    }

    /** A caller providing only a resolved origin cannot reconstruct an authored path. */
    public void emitForElement(
            int emitterSlot, int phaseVisit, EmitterSpec.Spec spec, VisualSpec.MaterialSpec material,
            double originX, double originY, double originZ,
            double sizeScale, float matR, float matG, float matB, float matA,
            double evalRate, double dt, SpaceTransform space
    ) {
        emitForElement(emitterSlot, phaseVisit, spec, material, originX, originY, originZ,
                sizeScale, matR, matG, matB, matA, evalRate, dt, space, null);
    }

    void emitForElement(
            int emitterSlot, int phaseVisit, EmitterSpec.Spec spec, VisualSpec.MaterialSpec material,
            double originX, double originY, double originZ,
            double sizeScale, float matR, float matG, float matB, float matA,
            double evalRate, double dt, SpaceTransform space, BirthSampler sampler
    ) {
        if (emitterSlot < 0 || emitterSlot >= MAX_EMITTERS) return;

        if (!burstDone[emitterSlot]) {
            burstDone[emitterSlot] = true;
            long mixed = spec.seed() ^ ((long) emitterSlot * 0x9E3779B97F4A7C15L) ^ ((long) phaseVisit * 0xBF58476D1CE4E5B9L);
            rngState[emitterSlot] = mixed == 0 ? 0x123456789ABCDEFL : mixed;
            spawnCount(emitterSlot, phaseVisit, spec.burst(), true, spec, material,
                    originX, originY, originZ, sizeScale, matR, matG, matB, matA, space, null, 0.0, 0.0);
        }

        if (evalRate > 0.0 && dt > 0.0) {
            double accum = emitAccum[emitterSlot] + evalRate * dt;
            // Snap near-integer roundoff in particle units, retaining the signed residual
            // so repeated steps don't gain a bias. Consume excess whole births before
            // narrowing to int: saturation must never build up an emitter backlog.
            double whole = Math.max(0.0, Math.floor(accum + Epsilons.TINY));
            emitAccum[emitterSlot] = Double.isFinite(accum) ? accum - whole : 0.0;
            int toSpawn = (int) Math.min(whole, spec.capacity());
            if (toSpawn > 0) {
                spawnCount(emitterSlot, phaseVisit, toSpawn, false, spec, material,
                        originX, originY, originZ, sizeScale, matR, matG, matB, matA, space,
                        Double.isFinite(accum) ? sampler : null, evalRate, dt);
            }
        }
    }

    private void spawnCount(
            int emitterSlot, int phaseVisit, int count, boolean burst, EmitterSpec.Spec spec, VisualSpec.MaterialSpec material,
            double endpointX, double endpointY, double endpointZ, double sizeScale,
            float matR, float matG, float matB, float matA, SpaceTransform space,
            BirthSampler sampler, double rate, double dt
    ) {
        if (count == 0) return;
        if (DEFER_PARTICLE_EXPORT_STYLE) trackExportStyle(spec, material);
        var shape = spec.spawnShape();
        boolean ring = shape == EmitterSpec.SpawnShape.RING || shape == EmitterSpec.SpawnShape.RING_STRATIFIED;
        boolean stratify = burst && shape == EmitterSpec.SpawnShape.RING_STRATIFIED;
        int sectors = stratify ? Math.min(count, poolCapacity) : 0;
        // With no holes or residual tails, every slot has equal priority: the cursor
        // already visits distinct slots for the first lap, including stratified bursts.
        int reserved = liveCount == poolCapacity ? 0 : sectors;
        if (reserved > 0) reserveBurstSlots(reserved);
        // A separate seed hash rotates the whole ring without consuming the particle RNG sequence.
        double phase = stratify ? toUnitPositive(ArcFractal.hash(spec.seed(), emitterSlot, phaseVisit, 367)) : 0.0;
        for (int n = 0; n < count; n++) {
            double ox = endpointX, oy = endpointY, oz = endpointZ;
            if (sampler != null) {
                // Count backwards from the signed remainder: under saturation only the
                // latest 'count' crossings are retained, still emitted in chronological order.
                double lag = Math.clamp((count - 1 - n + emitAccum[emitterSlot]) / rate, 0.0, dt);
                sampler.sample(lag, spawnTmp);
                ox = spawnTmp[0];
                oy = spawnTmp[1];
                oz = spawnTmp[2];
            }
            int slot = n < reserved ? burstSlots[n] : findFreeSlot();

            long r = nextRng(emitterSlot);
            double u1 = toUnitSigned(r);
            r = nextRng(emitterSlot);
            double u2 = toUnitSigned(r);
            r = nextRng(emitterSlot);
            double u3 = toUnitSigned(r);

            double sx = 0, sy = 0, sz = 0;
            Vec3 spread = spec.spawnSpread();
            switch (shape) {
                case POINT -> {}
                case BOX -> {
                    sx = u1 * spread.x();
                    sy = u2 * spread.y();
                    sz = u3 * spread.z();
                }
                case SPHERE -> {
                    double len = Math.hypot(Math.hypot(u1, u2), u3);
                    if (len > 1e-6) {
                        double radial = Math.cbrt(toUnitPositive(nextRng(emitterSlot)));
                        sx = (u1 / len) * spread.x() * radial;
                        sy = (u2 / len) * spread.y() * radial;
                        sz = (u3 / len) * spread.z() * radial;
                    }
                }
                case RING, RING_STRATIFIED -> {
                    double uAngle = toUnitPositive(nextRng(emitterSlot));
                    double angle = uAngle * (Math.PI * 2.0);
                    if (stratify) {
                        // Keep the sample within the middle half of its sector. In an over-capacity
                        // burst, bind the sector to its slot so recycled particles do not bunch up.
                        int sector = count >= poolCapacity ? slot : n;
                        angle = (phase + (sector + 0.25 + 0.5 * uAngle) / sectors) * (Math.PI * 2.0);
                    }
                    double radial = Math.sqrt(0.45 + 0.55 * toUnitPositive(nextRng(emitterSlot)));
                    sx = Math.cos(angle) * spread.x() * radial;
                    sy = u2 * spread.y();
                    sz = Math.sin(angle) * spread.z() * radial;
                }
            }

            double rawSx = sx, rawSy = sy, rawSz = sz;
            if (spec.simulationSpace() == CoordSpace.LOCAL) {
                spawnTmp[0] = sx; spawnTmp[1] = sy; spawnTmp[2] = sz;
                space.resolveVector(CoordSpace.LOCAL, spawnTmp, 0);
                sx = spawnTmp[0];
                sy = spawnTmp[1];
                sz = spawnTmp[2];
            }

            double vxLocal = spec.velocity().x() + toUnitSigned(nextRng(emitterSlot)) * spec.velocityJitter().x();
            double vyLocal = spec.velocity().y() + toUnitSigned(nextRng(emitterSlot)) * spec.velocityJitter().y();
            double vzLocal = spec.velocity().z() + toUnitSigned(nextRng(emitterSlot)) * spec.velocityJitter().z();
            if (Math.abs(spec.radialSpeed()) > 1e-6) {
                double rx = rawSx, ry = (ring ? 0.0 : rawSy), rz = rawSz;
                double rLen = Math.hypot(Math.hypot(rx, ry), rz);
                if (rLen > 1e-5) {
                    double scaleR = spec.radialSpeed() / rLen;
                    vxLocal += rx * scaleR;
                    vyLocal += ry * scaleR;
                    vzLocal += rz * scaleR;
                } else {
                    double ang = toUnitPositive(nextRng(emitterSlot)) * (Math.PI * 2.0);
                    vxLocal += Math.cos(ang) * spec.radialSpeed();
                    vzLocal += Math.sin(ang) * spec.radialSpeed();
                }
            }
            if (spec.simulationSpace() == CoordSpace.LOCAL) {
                spawnTmp[0] = vxLocal; spawnTmp[1] = vyLocal; spawnTmp[2] = vzLocal;
                space.resolveVector(CoordSpace.LOCAL, spawnTmp, 0);
                vxLocal = spawnTmp[0];
                vyLocal = spawnTmp[1];
                vzLocal = spawnTmp[2];
            }

            if (!alive[slot]) {
                alive[slot] = true;
                liveCount++;
            }
            trackSlot(slot);
            epoch[slot]++;
            pPhaseVisit[slot] = phaseVisit;
            floorY[slot] = oy + (spec.bounce().enabled() ? spec.bounce().groundOffsetY() : 0.0);
            px[slot] = ox + sx;
            py[slot] = (!spec.bounce().blockFaces() && !spec.bounce().followTerrain() && spec.bounce().enabled())
                    ? Math.max(oy + sy, floorY[slot]) : (oy + sy);
            pz[slot] = oz + sz;
            float spawnR = matR, spawnG = matG, spawnB = matB;
            String spawnTex = material.texture();
            float su0 = 0.0f, sv0 = 0.0f, su1 = 1.0f, sv1 = 1.0f;
            boolean usesTerrainMesh = spec.mesh() != null && spec.mesh().terrainTexture();
            if ((spec.bounce().enabled() && spec.bounce().followTerrain()) || spec.terrainTint() > 0.0 || usesTerrainMesh) {
                double stepUp = spec.bounce().followTerrain() ? spec.bounce().stepUp() : 2.0;
                double maxDrop = spec.bounce().followTerrain() ? spec.bounce().maxDrop() : 10.0;
                if (space != null && space.sampleTerrain(px[slot], py[slot] + 0.5, pz[slot], stepUp, maxDrop, terrainTmp)) {
                    if (spec.bounce().enabled() && spec.bounce().followTerrain() && !spec.bounce().blockFaces()) {
                        py[slot] = Math.max(py[slot], terrainTmp.surfaceY + spec.bounce().groundOffsetY());
                    }
                    if (usesTerrainMesh && terrainTmp.blockTexture != null && !terrainTmp.blockTexture.isEmpty()) {
                        spawnTex = terrainTmp.blockTexture;
                        float du = terrainTmp.spriteU1 - terrainTmp.spriteU0;
                        float dv = terrainTmp.spriteV1 - terrainTmp.spriteV0;
                        double winU = 0.45 + 0.40 * toUnitPositive(nextRng(emitterSlot));
                        double winV = 0.45 + 0.40 * toUnitPositive(nextRng(emitterSlot));
                        double offU = toUnitPositive(nextRng(emitterSlot)) * (1.0 - winU);
                        double offV = toUnitPositive(nextRng(emitterSlot)) * (1.0 - winV);
                        su0 = (float) (terrainTmp.spriteU0 + du * offU);
                        sv0 = (float) (terrainTmp.spriteV0 + dv * offV);
                        su1 = (float) (terrainTmp.spriteU0 + du * (offU + winU));
                        sv1 = (float) (terrainTmp.spriteV0 + dv * (offV + winV));
                        spawnR = (float) Math.clamp(spawnR * terrainTmp.chunkR, 0.0, 1.0);
                        spawnG = (float) Math.clamp(spawnG * terrainTmp.chunkG, 0.0, 1.0);
                        spawnB = (float) Math.clamp(spawnB * terrainTmp.chunkB, 0.0, 1.0);
                    } else {
                        double tint = spec.terrainTint();
                        if (tint > 0.0) {
                            spawnR = (float) Math.clamp(spawnR + (terrainTmp.r - spawnR) * tint, 0.0, 1.0);
                            spawnG = (float) Math.clamp(spawnG + (terrainTmp.g - spawnG) * tint, 0.0, 1.0);
                            spawnB = (float) Math.clamp(spawnB + (terrainTmp.b - spawnB) * tint, 0.0, 1.0);
                        }
                    }
                }
            }
            int tiles = spec.tiles();
            if (!usesTerrainMesh && tiles > 1) {
                int tileCount = tiles * tiles;
                int pick = (int) (toUnitPositive(nextRng(emitterSlot)) * tileCount);
                if (pick >= tileCount) pick = tileCount - 1;
                int tx = pick % tiles;
                int ty = pick / tiles;
                float inv = 1.0f / tiles;
                su0 = tx * inv;
                su1 = (tx + 1) * inv;
                sv0 = ty * inv;
                sv1 = (ty + 1) * inv;
                if (toUnitPositive(nextRng(emitterSlot)) < 0.5) {
                    float tmp = su0;
                    su0 = su1;
                    su1 = tmp;
                }
                if (toUnitPositive(nextRng(emitterSlot)) < 0.5) {
                    float tmp = sv0;
                    sv0 = sv1;
                    sv1 = tmp;
                }
            }
            if (spec.mesh() != null) {
                // Consume the historical seven mesh draws in either mode so toggling orientation
                // preserves later particles' seeded trajectories and appearance choices.
                double randomRotX = toUnitSigned(nextRng(emitterSlot));
                double randomRotY = toUnitSigned(nextRng(emitterSlot));
                double randomRotZ = toUnitSigned(nextRng(emitterSlot));
                double ax = toUnitSigned(nextRng(emitterSlot));
                double ay = toUnitSigned(nextRng(emitterSlot));
                double az = toUnitSigned(nextRng(emitterSlot));
                double spinJitter = 0.55 + 0.75 * toUnitPositive(nextRng(emitterSlot));
                if (spec.mesh().orientation() == EmitterSpec.MeshOrientation.VELOCITY) {
                    rotZ[slot] = randomRotZ * Math.PI;
                    if (Math.abs(spec.spinSpeed()) <= 1e-6) rotZ[slot] = 0.0;
                    rotX[slot] = 0.0;
                    angVx[slot] = 0.0;
                    angVy[slot] = 0.0;
                    angVz[slot] = spec.spinSpeed();
                } else {
                    rotX[slot] = randomRotX * Math.PI;
                    rotY[slot] = randomRotY * Math.PI;
                    rotZ[slot] = randomRotZ * Math.PI;
                    double aLen = Math.hypot(Math.hypot(ax, ay), az);
                    double spinMag = spec.spinSpeed() * spinJitter;
                    if (aLen > 1e-5) {
                        double s = spinMag / aLen;
                        angVx[slot] = ax * s;
                        angVy[slot] = ay * s;
                        angVz[slot] = az * s;
                    } else {
                        angVx[slot] = spinMag;
                        angVy[slot] = 0.0;
                        angVz[slot] = 0.0;
                    }
                }
            } else {
                rotX[slot] = 0.0;
                rotY[slot] = 0.0;
                if (Math.abs(spec.spinSpeed()) > 1e-6) {
                    rotZ[slot] = toUnitPositive(nextRng(emitterSlot)) * (Math.PI * 2.0);
                    angVx[slot] = 0.0;
                    angVy[slot] = 0.0;
                    angVz[slot] = toUnitSigned(nextRng(emitterSlot)) * spec.spinSpeed();
                } else {
                    rotZ[slot] = 0.0;
                    angVx[slot] = 0.0;
                    angVy[slot] = 0.0;
                    angVz[slot] = 0.0;
                }
            }
            vx[slot] = vxLocal;
            vy[slot] = vyLocal;
            vz[slot] = vzLocal;
            if (spec.mesh() != null && spec.mesh().orientation() == EmitterSpec.MeshOrientation.VELOCITY) {
                double dx = vxLocal, dy = vyLocal, dz = vzLocal;
                double speedSq = dx * dx + dy * dy + dz * dz;
                if (speedSq <= 1e-10) {
                    if (spec.simulationSpace() == CoordSpace.LOCAL && space != null) {
                        spawnTmp[0] = 0.0; spawnTmp[1] = 0.0; spawnTmp[2] = 1.0;
                        space.resolveVector(CoordSpace.LOCAL, spawnTmp, 0);
                        dx = spawnTmp[0]; dy = spawnTmp[1]; dz = spawnTmp[2];
                        speedSq = dx * dx + dy * dy + dz * dz;
                    }
                    if (speedSq <= 1e-10) { dx = 0.0; dy = 0.0; dz = 1.0; }
                }
                Orientation.initVelocityBasis(dx, dy, dz, rotZ[slot],
                        spec.mesh().forwardAxis(), meshBasis, slot * 9);
            }
            vorOx[slot] = ox;
            vorOy[slot] = oy;
            vorOz[slot] = oz;
            if (spec.simulationSpace() == CoordSpace.LOCAL) {
                spawnTmp[0] = 0.0; spawnTmp[1] = 1.0; spawnTmp[2] = 0.0;
                space.resolveVector(CoordSpace.LOCAL, spawnTmp, 0);
                double aLen = Math.hypot(Math.hypot(spawnTmp[0], spawnTmp[1]), spawnTmp[2]);
                if (aLen > 1e-6) {
                    vorAx[slot] = spawnTmp[0] / aLen;
                    vorAy[slot] = spawnTmp[1] / aLen;
                    vorAz[slot] = spawnTmp[2] / aLen;
                } else {
                    vorAx[slot] = 0.0; vorAy[slot] = 1.0; vorAz[slot] = 0.0;
                }
            } else {
                vorAx[slot] = 0.0; vorAy[slot] = 1.0; vorAz[slot] = 0.0;
            }
            age[slot] = 0.0;
            lifetime[slot] = spec.particleLifetime();
            pEmitter[slot] = spec;
            pMaterial[slot] = material;
            pTexture[slot] = spawnTex;
            pU0[slot] = su0;
            pV0[slot] = sv0;
            pU1[slot] = su1;
            pV1[slot] = sv1;
            baseR[slot] = spawnR;
            baseG[slot] = spawnG;
            baseB[slot] = spawnB;
            baseA[slot] = matA;
            double scale = sizeScale;
            if (spec.sizeJitter() > 0.0) {
                scale *= Math.max(0.1, 1.0 + toUnitSigned(nextRng(emitterSlot)) * spec.sizeJitter());
            }
            emitterScale[slot] = (float) Math.max(0.05, scale);

            trCount[slot] = 0;
            trHead[slot] = 0;
            trExpiredThrough[slot] = Double.NEGATIVE_INFINITY;
            if (spec.trail() != null) {
                maybePushTrailSample(slot, spec.trail(), px[slot], py[slot], pz[slot], simulationTime);
            }
        }
    }

    private void reserveBurstSlots(int count) {
        int written = 0;
        // Scan the pre-burst state before writing any particles. The three tiers
        // are disjoint: unused slots, trailing-only slots, then older live particles.
        for (int tier = 0; tier < 3 && written < count; tier++) {
            // Cumulative limits skip empty tiers and stop when the last match was found.
            int limit = Math.min(count, switch (tier) {
                case 0 -> poolCapacity - activeCount;
                case 1 -> poolCapacity - liveCount;
                default -> poolCapacity;
            });
            int slot = nextAllocCursor;
            for (int seen = 0; seen < poolCapacity && written < limit; seen++) {
                int priority = alive[slot] ? 2 : trCount[slot] != 0 ? 1 : 0;
                int next = nextSlot(slot);
                if (priority == tier) {
                    burstSlots[written++] = slot;
                    nextAllocCursor = next;
                }
                slot = next;
            }
        }
    }

    private int nextSlot(int slot) {
        return slot + 1 == poolCapacity ? 0 : slot + 1;
    }

    private int takeCursorSlot() {
        int slot = nextAllocCursor;
        nextAllocCursor = nextSlot(slot);
        return slot;
    }

    private int findFreeSlot() {
        if (liveCount == poolCapacity) return takeCursorSlot();

        // Only search the highest-priority nonempty tier. A tracked, dead slot
        // still owns a trail and must survive until all unused slots are taken.
        boolean unused = activeCount < poolCapacity;
        int slot = nextAllocCursor;
        for (int seen = 0; seen < poolCapacity; seen++) {
            if (unused ? activePos[slot] < 0 : !alive[slot]) {
                nextAllocCursor = nextSlot(slot);
                return slot;
            }
            slot = nextSlot(slot);
        }
        return takeCursorSlot();
    }

    private int nextTrailHead(int head) {
        return head + 1 == maxTrailPoints ? 0 : head + 1;
    }

    private void maybePushTrailSample(int slot, EmitterSpec.ParticleTrail trail, double x, double y, double z, double at) {
        int base = slot * maxTrailPoints;
        int cap = Math.min(maxTrailPoints, trail.maxPoints());
        int count = trCount[slot];
        // The authored cap limits occupancy, not the physical stride of a mixed-spec pool.
        // Since count <= cap <= maxTrailPoints, a single wrap suffices even when full.
        int writeIdx = trHead[slot] + count;
        if (writeIdx >= maxTrailPoints) writeIdx -= maxTrailPoints;
        if (count > 0) {
            int idx = base + (writeIdx == 0 ? maxTrailPoints - 1 : writeIdx - 1);
            double dx = x - trX[idx];
            double dy = y - trY[idx];
            double dz = z - trZ[idx];
            if (dx * dx + dy * dy + dz * dz < trail.sampleSpacing() * trail.sampleSpacing()) {
                return;
            }
        }
        trX[base + writeIdx] = x;
        trY[base + writeIdx] = y;
        trZ[base + writeIdx] = z;
        trAge[base + writeIdx] = 0.0f;
        trBorn[base + writeIdx] = at;
        if (count == cap) {
            trHead[slot] = nextTrailHead(trHead[slot]);
        } else {
            trCount[slot] = count + 1;
        }
    }

    private void ageTrailPoints(int slot, float dt, float maxAge) {
        int base = slot * maxTrailPoints;
        int head = trHead[slot];
        int count = trCount[slot];
        // Age the two contiguous spans in place, preserving the original float accumulation.
        int first = Math.min(count, maxTrailPoints - head);
        for (int idx = base + head, end = idx + first; idx < end; idx++) trAge[idx] += dt;
        for (int idx = base, end = base + (count - first); idx < end; idx++) trAge[idx] += dt;
        while (trCount[slot] > 0) {
            int oldestIdx = base + trHead[slot];
            if (trAge[oldestIdx] > maxAge) {
                trExpiredThrough[slot] = trBorn[oldestIdx];
                trHead[slot] = nextTrailHead(trHead[slot]);
                trCount[slot]--;
            } else {
                break;
            }
        }
    }

    private static final boolean DEFER_PARTICLE_EXPORT_STYLE =
            Boolean.parseBoolean(System.getProperty("runrender.deferredParticleExportStyle", "true"));

    public void exportTo(ParticleBuffer pOut, TrailBuffer tOut) {
        exportTo(pOut, tOut, DEFER_PARTICLE_EXPORT_STYLE);
    }

    void exportTo(ParticleBuffer pOut, TrailBuffer tOut, boolean deferStyle) {
        pOut.clear();
        tOut.beginSnapshot(simulationTime);

        EmitterSpec.ParticleMesh uniformMesh = deferStyle ? uniformExportMesh : null;
        boolean uniformVelocity = uniformMesh != null
                && uniformMesh.orientation() == EmitterSpec.MeshOrientation.VELOCITY;
        byte uniformOrientation = uniformVelocity ? ParticleBuffer.ORIENT_VELOCITY : ParticleBuffer.ORIENT_EULER;
        for (int a = 0; a < activeCount; a++) {
            int i = activeSlots[a];
            EmitterSpec.Spec spec = pEmitter[i];
            VisualSpec.MaterialSpec mat = pMaterial[i];
            if (spec == null || mat == null) continue;
            boolean additive = mat.blend() == BlendMode.ADDITIVE;

            if (alive[i]) {
                double progress = Math.clamp(age[i] / lifetime[i], 0.0, 1.0);
                float size = (float) Math.max(0.005, spec.sizeOverLife().sample(progress) * emitterScale[i]);
                float alphaCurve = (float) spec.alphaOverLife().sample(progress);
                spec.colorOverLife().sample(progress, rgbaTmp, 0);

                float rr = (float) Math.clamp(rgbaTmp[0] * baseR[i], 0.0, 1.0);
                float gg = (float) Math.clamp(rgbaTmp[1] * baseG[i], 0.0, 1.0);
                float bb = (float) Math.clamp(rgbaTmp[2] * baseB[i], 0.0, 1.0);
                float aa = (float) Math.clamp(rgbaTmp[3] * baseA[i] * alphaCurve, 0.0, 1.0);
                if (aa > 1e-4f) {
                    if (uniformMesh != null) {
                        pOut.appendDeferredStyle(i, epoch[i], pPhaseVisit[i],
                                px[i], py[i], pz[i], size, rr, gg, bb, aa,
                                (float) rotX[i], (float) rotY[i], (float) rotZ[i],
                                uniformOrientation, uniformVelocity ? meshBasis : null, i * 9);
                    } else {
                        String tex = pTexture[i] != null ? pTexture[i] : mat.texture();
                        EmitterSpec.ParticleMesh mesh = spec.mesh();
                        if (mesh == null) {
                            pOut.add(i, epoch[i], pPhaseVisit[i], additive, tex,
                                    px[i], py[i], pz[i], size, rr, gg, bb, aa,
                                    null, 0f, 0f, (float) rotZ[i], 0f, 0f, false,
                                    pU0[i], pV0[i], pU1[i], pV1[i]);
                        } else if (mesh.orientation() == EmitterSpec.MeshOrientation.VELOCITY) {
                            pOut.add(i, epoch[i], pPhaseVisit[i], additive, tex,
                                    px[i], py[i], pz[i], size, rr, gg, bb, aa,
                                    mesh.resource(), (float) rotX[i], (float) rotY[i], (float) rotZ[i],
                                    (float) mesh.shading(), (float) mesh.rimStrength(), mesh.flipV(),
                                    pU0[i], pV0[i], pU1[i], pV1[i], ParticleBuffer.ORIENT_VELOCITY,
                                    meshBasis, i * 9);
                        } else {
                            pOut.add(i, epoch[i], pPhaseVisit[i], additive, tex,
                                    px[i], py[i], pz[i], size, rr, gg, bb, aa,
                                    mesh.resource(), (float) rotX[i], (float) rotY[i], (float) rotZ[i],
                                    (float) mesh.shading(), (float) mesh.rimStrength(), mesh.flipV(),
                                    pU0[i], pV0[i], pU1[i], pV1[i]);
                        }
                    }
                }
            }

            EmitterSpec.ParticleTrail trail = spec.trail();
            if (trail != null && trCount[i] >= 2) {
                int strip = tOut.beginStrip(i, epoch[i], pPhaseVisit[i], additive, mat.texture(), trExpiredThrough[i]);
                int base = i * maxTrailPoints;
                int head = trHead[i];
                int count = trCount[i];
                // Adjacent particles from the same emitter tend to share fade ages. Avoid
                // cache traffic on isolated strips (including interleaved single emitters).
                boolean shared = trailCache != null && ((a > 0 && pEmitter[activeSlots[a - 1]] == spec)
                        || (a + 1 < activeCount && pEmitter[activeSlots[a + 1]] == spec));
                TrailCurveCache cache = shared ? trailCache : null;
                float[] rgba = cache == null ? trailRgbaTmp : cache.rgba;
                int idx = base + head;
                int end = base + maxTrailPoints;
                for (int k = 0; k < count; k++) {
                    double width, fade;
                    int color;
                    if (cache != null) {
                        int entry = cache.sample(trail, trAge[idx]);
                        color = entry * 4;
                        width = cache.width[entry];
                        fade = cache.fade[entry];
                    } else {
                        double fraction = Math.clamp(trAge[idx] / trail.lifetime(), 0.0, 1.0);
                        width = trail.widthOverLife().sample(fraction);
                        fade = 1.0 - fraction * 0.25;
                        color = 0;
                        trail.colorOverLife().sample(fraction, rgba, color);
                    }
                    float w = (float) Math.max(0.002, width * emitterScale[i]);
                    float rr = (float) Math.clamp(rgba[color] * baseR[i], 0.0, 1.0);
                    float gg = (float) Math.clamp(rgba[color + 1] * baseG[i], 0.0, 1.0);
                    float bb = (float) Math.clamp(rgba[color + 2] * baseB[i], 0.0, 1.0);
                    float aa = (float) Math.clamp(rgba[color + 3] * baseA[i] * fade, 0.0, 1.0);
                    tOut.appendPoint(strip, trX[idx], trY[idx], trZ[idx], w, rr, gg, bb, aa, trBorn[idx]);
                    if (++idx == end) idx = base;
                }
                tOut.discardStripIfSinglePoint(strip);
            }
        }
        if (uniformMesh != null && pOut.count() > 0) {
            pOut.finishDeferredStyle(pOut.count(), uniformExportAdditive, uniformExportTexture,
                    uniformMesh.resource(), uniformOrientation,
                    (float) uniformMesh.shading(), (float) uniformMesh.rimStrength(), uniformMesh.flipV(),
                    0f, 0f, 1f, 1f);
        }
    }

    /** Direct-mapped scratch for immutable curves only. Tint, scale and knot birth clocks remain per slot. */
    private static final class TrailCurveCache {
        private static final int SIZE = 64;
        private final EmitterSpec.ParticleTrail[] specs = new EmitterSpec.ParticleTrail[SIZE];
        private final int[] ageBits = new int[SIZE];
        private final double[] width = new double[SIZE], fade = new double[SIZE];
        private final float[] rgba = new float[SIZE * 4];

        int sample(EmitterSpec.ParticleTrail trail, float age) {
            // Reference steps select a bucket, never quantize the input. Fractional steps,
            // seeks and overlapping phases may all put different samples in the same bucket.
            int entry = (int) (age * (float) VdfLimits.REFERENCE_SUBSTEP_HZ + 0.5f) & (SIZE - 1);
            int bits = Float.floatToRawIntBits(age);
            if (specs[entry] != trail || ageBits[entry] != bits) {
                double fraction = Math.clamp(age / trail.lifetime(), 0.0, 1.0);
                width[entry] = trail.widthOverLife().sample(fraction);
                fade[entry] = 1.0 - fraction * 0.25;
                trail.colorOverLife().sample(fraction, rgba, entry * 4);
                specs[entry] = trail;
                ageBits[entry] = bits;
            }
            return entry;
        }
    }

    private void stepVortex(int i, EmitterSpec.Vortex vortex, EmitterSpec.ParticleTrail trail,
                            int substeps, double subDt, double rDamp) {
        double ax = vorAx[i], ay = vorAy[i], az = vorAz[i];

        for (int step = 0; step < substeps; step++) {
            double dx = px[i] - vorOx[i], dy = py[i] - vorOy[i], dz = pz[i] - vorOz[i];
            double h = dx * ax + dy * ay + dz * az;
            double rx = dx - h * ax, ry = dy - h * ay, rz = dz - h * az;
            double r = Math.hypot(Math.hypot(rx, ry), rz);
            double uH = Math.clamp(h / vortex.height(), 0.0, 1.0);
            double targetR = vortex.baseRadius() + (vortex.topRadius() - vortex.baseRadius()) * Math.pow(uH, 1.35);

            if (r < 1e-5) {
                rx = (Math.abs(ay) < 0.9 ? 1.0 : 0.0) * Math.max(0.1, targetR);
                ry = 0.0;
                rz = (Math.abs(ay) >= 0.9 ? 1.0 : 0.0) * Math.max(0.1, targetR);
                double dot = rx * ax + ry * ay + rz * az;
                rx -= dot * ax; ry -= dot * ay; rz -= dot * az;
                r = Math.hypot(Math.hypot(rx, ry), rz);
            }

            double urx = rx / r, ury = ry / r, urz = rz / r;
            double tx = ay * urz - az * ury;
            double ty = az * urx - ax * urz;
            double tz = ax * ury - ay * urx;

            double rNext = Math.max(0.05, r + (targetR - r) * Math.min(1.0, vortex.pullIn() * subDt));
            double tanSpeed = vortex.swirlSpeed() * (1.35 - 0.35 * uH);
            double dTheta = (tanSpeed / Math.max(0.25, 0.5 * (r + rNext))) * subDt;
            double cosD = Math.cos(dTheta), sinD = Math.sin(dTheta);

            double rotX = (urx * cosD + tx * sinD) * rNext;
            double rotY = (ury * cosD + ty * sinD) * rNext;
            double rotZ = (urz * cosD + tz * sinD) * rNext;

            double vAx = vx[i] * ax + vy[i] * ay + vz[i] * az;
            double targetLift = vortex.lift() * (0.75 + 0.55 * uH);
            vAx += (targetLift - vAx) * Math.min(1.0, 5.0 * subDt);
            double hNext = h + vAx * subDt;

            // Keep tangent velocity updated coherently so any leftover ballistic motion matches the orbit.
            vx[i] = (vx[i] * rDamp) + (tx * tanSpeed + ax * targetLift) * (1.0 - rDamp);
            vy[i] = (vy[i] * rDamp) + (ty * tanSpeed + ay * targetLift) * (1.0 - rDamp);
            vz[i] = (vz[i] * rDamp) + (tz * tanSpeed + az * targetLift) * (1.0 - rDamp);

            px[i] = vorOx[i] + ax * hNext + rotX;
            py[i] = vorOy[i] + ay * hNext + rotY;
            pz[i] = vorOz[i] + az * hNext + rotZ;

            if (trail != null) {
                double at = simulationTime - (substeps - 1 - step) * subDt;
                maybePushTrailSample(i, trail, px[i], py[i], pz[i], at);
            }
        }
    }

    private long nextRng(int emitterSlot) {
        long x = rngState[emitterSlot];
        x ^= (x << 13);
        x ^= (x >>> 7);
        x ^= (x << 17);
        rngState[emitterSlot] = x;
        return x;
    }

    private static double toUnitPositive(long r) {
        return ((r >>> 11) * (1.0 / (1L << 53)));
    }

    private static double toUnitSigned(long r) {
        return toUnitPositive(r) * 2.0 - 1.0;
    }
}
