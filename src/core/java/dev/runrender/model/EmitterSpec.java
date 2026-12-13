package dev.runrender.model;

/** Pure particle emission, motion kinematics, vortex confinement, and trailing strip specs. */
public final class EmitterSpec {
    private EmitterSpec() {}

    public enum RatePlacement { ENDPOINT, BIRTH_TIME }
    public enum SpawnShape { POINT, SPHERE, BOX, RING, RING_STRATIFIED }
    public enum MeshOrientation { EULER, VELOCITY }
    public enum MeshForwardAxis { POS_Z, POS_Y, POS_X }

    public record Vortex(
            double swirlSpeed,
            double pullIn,
            double lift,
            double baseRadius,
            double topRadius,
            double height
    ) {
        public static final Vortex NONE = new Vortex(0.0, 0.0, 0.0, 0.25, 0.25, 1.0);

        public Vortex {
            if (!Double.isFinite(swirlSpeed) || !Double.isFinite(pullIn) || pullIn < 0.0
                    || !Double.isFinite(lift)
                    || !Double.isFinite(baseRadius) || baseRadius < 0.0
                    || !Double.isFinite(topRadius) || topRadius < 0.0
                    || !Double.isFinite(height) || height <= 0.0) {
                throw new VdfException("MODEL_EMIT", "vortex", "Invalid vortex parameters");
            }
        }

        public boolean isActive() {
            return Math.abs(swirlSpeed) > 1e-6 || pullIn > 1e-6 || Math.abs(lift) > 1e-6;
        }
    }

    public record Bounce(
            boolean enabled,
            double groundOffsetY,
            double restitution,
            double friction,
            boolean followTerrain,
            double stepUp,
            double maxDrop,
            boolean blockFaces
    ) {
        public Bounce(boolean enabled, double groundOffsetY, double restitution, double friction,
                      boolean followTerrain, double stepUp, double maxDrop) {
            this(enabled, groundOffsetY, restitution, friction, followTerrain, stepUp, maxDrop, false);
        }

        public static final Bounce NONE = new Bounce(false, 0.0, 0.45, 0.72, false, 2.0, 12.0);

        public Bounce(boolean enabled, double groundOffsetY, double restitution, double friction) {
            this(enabled, groundOffsetY, restitution, friction, false, 2.0, 12.0);
        }

        public Bounce {
            if (!Double.isFinite(groundOffsetY)
                    || !Double.isFinite(restitution) || restitution < 0.0 || restitution > 1.2
                    || !Double.isFinite(friction) || friction < 0.0 || friction > 1.0
                    || !Double.isFinite(stepUp) || stepUp < 0.0
                    || !Double.isFinite(maxDrop) || maxDrop <= 0.0) {
                throw new VdfException("MODEL_EMIT", "bounce", "Invalid ground bounce parameters");
            }
        }
    }

    public record ParticleMesh(
            String resource,
            double shading,
            double rimStrength,
            boolean flipV,
            boolean terrainTexture,
            MeshOrientation orientation,
            MeshForwardAxis forwardAxis
    ) {
        public ParticleMesh(String resource, double shading, double rimStrength, boolean flipV) {
            this(resource, shading, rimStrength, flipV, false, MeshOrientation.EULER, MeshForwardAxis.POS_Z);
        }

        public ParticleMesh(String resource, double shading, double rimStrength, boolean flipV, boolean terrainTexture) {
            this(resource, shading, rimStrength, flipV, terrainTexture, MeshOrientation.EULER, MeshForwardAxis.POS_Z);
        }

        public ParticleMesh {
            if (orientation == null) orientation = MeshOrientation.EULER;
            if (forwardAxis == null) forwardAxis = MeshForwardAxis.POS_Z;
            if (resource == null || resource.isBlank()
                    || !Double.isFinite(shading) || shading < 0.0 || shading > 1.0
                    || !Double.isFinite(rimStrength) || rimStrength < 0.0 || rimStrength > 2.0) {
                throw new VdfException("MODEL_EMIT", "particle.mesh", "Invalid particle mesh parameters");
            }
        }
    }

    public record ParticleTrail(
            double lifetime,
            double sampleSpacing,
            int maxPoints,
            Curve widthOverLife,
            Curve.ColorCurve colorOverLife
    ) {
        public ParticleTrail {
            if (!Double.isFinite(lifetime) || lifetime <= 0 || !Double.isFinite(sampleSpacing)
                    || sampleSpacing <= 0 || maxPoints < 2 || maxPoints > VdfLimits.MAX_PARTICLE_TRAIL_POINTS) {
                throw new VdfException("MODEL_EMIT", "trail", "ParticleTrail requires positive lifetime/spacing and maxPoints in 2.."
                        + VdfLimits.MAX_PARTICLE_TRAIL_POINTS);
            }
        }
    }

    public record Spec(
            int burst,
            ScalarExpr rate,
            SpawnShape spawnShape,
            Vec3 spawnSpread,
            Vec3 velocity,
            Vec3 velocityJitter,
            Vec3 acceleration,
            double drag,
            long seed,
            int capacity,
            double particleLifetime,
            CoordSpace simulationSpace,
            Curve sizeOverLife,
            Curve alphaOverLife,
            Curve.ColorCurve colorOverLife,
            ParticleTrail trail,
            Vortex vortex,
            double radialSpeed,
            double spinSpeed,
            double turbulence,
            Bounce bounce,
            ParticleMesh mesh,
            double terrainTint,
            int tiles,
            double sizeJitter,
            RatePlacement ratePlacement
    ) {
        public Spec(
                int burst, ScalarExpr rate, SpawnShape spawnShape, Vec3 spawnSpread,
                Vec3 velocity, Vec3 velocityJitter, Vec3 acceleration, double drag,
                long seed, int capacity, double particleLifetime, CoordSpace simulationSpace,
                Curve sizeOverLife, Curve alphaOverLife, Curve.ColorCurve colorOverLife,
                ParticleTrail trail, Vortex vortex, double radialSpeed, double spinSpeed, double turbulence,
                Bounce bounce, ParticleMesh mesh, double terrainTint, int tiles, double sizeJitter
        ) {
            this(burst, rate, spawnShape, spawnSpread, velocity, velocityJitter, acceleration, drag,
                    seed, capacity, particleLifetime, simulationSpace, sizeOverLife, alphaOverLife, colorOverLife,
                    trail, vortex, radialSpeed, spinSpeed, turbulence, bounce, mesh, terrainTint, tiles, sizeJitter,
                    RatePlacement.ENDPOINT);
        }

        public Spec(
                int burst, ScalarExpr rate, SpawnShape spawnShape, Vec3 spawnSpread,
                Vec3 velocity, Vec3 velocityJitter, Vec3 acceleration, double drag,
                long seed, int capacity, double particleLifetime, CoordSpace simulationSpace,
                Curve sizeOverLife, Curve alphaOverLife, Curve.ColorCurve colorOverLife,
                ParticleTrail trail
        ) {
            this(burst, rate, spawnShape, spawnSpread, velocity, velocityJitter, acceleration, drag,
                    seed, capacity, particleLifetime, simulationSpace, sizeOverLife, alphaOverLife, colorOverLife,
                    trail, Vortex.NONE, 0.0, 0.0, 0.0, Bounce.NONE, null, 0.0, 1, 0.0);
        }

        public Spec(
                int burst, ScalarExpr rate, SpawnShape spawnShape, Vec3 spawnSpread,
                Vec3 velocity, Vec3 velocityJitter, Vec3 acceleration, double drag,
                long seed, int capacity, double particleLifetime, CoordSpace simulationSpace,
                Curve sizeOverLife, Curve alphaOverLife, Curve.ColorCurve colorOverLife,
                ParticleTrail trail, Vortex vortex
        ) {
            this(burst, rate, spawnShape, spawnSpread, velocity, velocityJitter, acceleration, drag,
                    seed, capacity, particleLifetime, simulationSpace, sizeOverLife, alphaOverLife, colorOverLife,
                    trail, vortex, 0.0, 0.0, 0.0, Bounce.NONE, null, 0.0, 1, 0.0);
        }

        public Spec(
                int burst, ScalarExpr rate, SpawnShape spawnShape, Vec3 spawnSpread,
                Vec3 velocity, Vec3 velocityJitter, Vec3 acceleration, double drag,
                long seed, int capacity, double particleLifetime, CoordSpace simulationSpace,
                Curve sizeOverLife, Curve alphaOverLife, Curve.ColorCurve colorOverLife,
                ParticleTrail trail, Vortex vortex,
                double radialSpeed, double spinSpeed, double turbulence,
                Bounce bounce, ParticleMesh mesh
        ) {
            this(burst, rate, spawnShape, spawnSpread, velocity, velocityJitter, acceleration, drag,
                    seed, capacity, particleLifetime, simulationSpace, sizeOverLife, alphaOverLife, colorOverLife,
                    trail, vortex, radialSpeed, spinSpeed, turbulence, bounce, mesh, 0.0, 1, 0.0);
        }

        public Spec(
                int burst, ScalarExpr rate, SpawnShape spawnShape, Vec3 spawnSpread,
                Vec3 velocity, Vec3 velocityJitter, Vec3 acceleration, double drag,
                long seed, int capacity, double particleLifetime, CoordSpace simulationSpace,
                Curve sizeOverLife, Curve alphaOverLife, Curve.ColorCurve colorOverLife,
                ParticleTrail trail, Vortex vortex,
                double radialSpeed, double spinSpeed, double turbulence,
                Bounce bounce, ParticleMesh mesh, double terrainTint
        ) {
            this(burst, rate, spawnShape, spawnSpread, velocity, velocityJitter, acceleration, drag,
                    seed, capacity, particleLifetime, simulationSpace, sizeOverLife, alphaOverLife, colorOverLife,
                    trail, vortex, radialSpeed, spinSpeed, turbulence, bounce, mesh, terrainTint, 1, 0.0);
        }

        public Spec {
            if (burst < 0 || burst > VdfLimits.MAX_BURST_PER_PHASE) {
                throw new VdfException("MODEL_EMIT", "emit.burst", "Burst must be in 0.." + VdfLimits.MAX_BURST_PER_PHASE);
            }
            if (capacity < 1 || capacity > VdfLimits.MAX_POOL_CAPACITY
                    || !Double.isFinite(particleLifetime) || particleLifetime <= 0
                    || !Double.isFinite(drag) || drag < 0
                    || !Double.isFinite(radialSpeed) || !Double.isFinite(spinSpeed)
                    || !Double.isFinite(turbulence) || turbulence < 0.0
                    || !Double.isFinite(terrainTint) || terrainTint < 0.0 || terrainTint > 1.0
                    || tiles < 1 || tiles > 8
                    || !Double.isFinite(sizeJitter) || sizeJitter < 0.0 || sizeJitter > 0.95) {
                throw new VdfException("MODEL_EMIT", "emit", "Invalid particle emitter capacity/lifetime/drag");
            }
            if (ratePlacement == null) ratePlacement = RatePlacement.ENDPOINT;
            if (vortex == null) vortex = Vortex.NONE;
            if (bounce == null) bounce = Bounce.NONE;
        }
    }
}
