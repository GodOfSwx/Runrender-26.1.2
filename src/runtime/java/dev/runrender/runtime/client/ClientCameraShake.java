package dev.runrender.runtime.client;

import net.minecraft.resources.Identifier;

/**
 * Zero-allocation additive camera shake driven by quadratic {@code trauma²} falloff and layered
 * incommensurate sine waves.
 */
public final class ClientCameraShake {
    public static final float DEFAULT_DECAY = 1.6F;
    public static final float DEFAULT_FREQUENCY = 22.0F;
    public static final double DEFAULT_MAX_RANGE_BLOCKS = 28.0;

    private static final float MAX_YAW_DEG = 2.4F;
    private static final float MAX_PITCH_DEG = 1.75F;
    private static final float MAX_ROLL_DEG = 1.9F;
    private static final float MAX_STEP_SECONDS = 0.05F;

    private static float trauma;
    private static float decay = DEFAULT_DECAY;
    private static float frequency = DEFAULT_FREQUENCY;
    private static double timeSeconds;
    private static float yawOffset;
    private static float pitchOffset;
    private static float rollOffset;
    private static long lastStepNanos;

    private ClientCameraShake() {}

    /** Adds instantaneous shake trauma in {@code [0, 1]} with default decay and frequency. */
    public static void add(float amount) {
        add(amount, DEFAULT_DECAY, DEFAULT_FREQUENCY);
    }

    /** Adds instantaneous shake trauma in {@code [0, 1]} and configures decay rate and wave frequency. */
    public static void add(float amount, float nextDecay, float nextFrequency) {
        if (!Float.isFinite(amount) || amount <= 0.0F) {
            return;
        }
        boolean dominant = trauma <= 1e-4F || amount >= trauma * 0.5F;
        trauma = Math.clamp(trauma + amount, 0.0F, 1.0F);
        if (Float.isFinite(nextDecay) && nextDecay > 0.0F) {
            decay = dominant ? nextDecay : Math.min(decay, nextDecay);
        }
        if (dominant && Float.isFinite(nextFrequency) && nextFrequency > 0.0F) {
            frequency = nextFrequency;
        }
    }

    /** Distance-attenuated trauma impulse using quadratic falloff within {@code maxRangeBlocks}. */
    public static void addAtDistance(
            float baseAmount,
            double sourceX,
            double sourceY,
            double sourceZ,
            double listenerX,
            double listenerY,
            double listenerZ,
            double maxRangeBlocks) {
        if (!Float.isFinite(baseAmount) || baseAmount <= 0.0F
                || !Double.isFinite(maxRangeBlocks) || maxRangeBlocks <= 0.0) {
            return;
        }
        double dx = sourceX - listenerX;
        double dy = sourceY - listenerY;
        double dz = sourceZ - listenerZ;
        double distSq = dx * dx + dy * dy + dz * dz;
        double maxSq = maxRangeBlocks * maxRangeBlocks;
        if (distSq >= maxSq) {
            return;
        }
        double dist = Math.sqrt(distSq);
        double falloff = 1.0 - (dist / maxRangeBlocks);
        add((float) (baseAmount * falloff * falloff));
    }

    /** Sustained rumble (high charge hold, channeling). Builds gently against {@link #decay}. */
    public static void rumble(float amountPerSecond, float dtSeconds) {
        if (!Float.isFinite(amountPerSecond) || amountPerSecond <= 0.0F
                || !Float.isFinite(dtSeconds) || dtSeconds <= 0.0F) {
            return;
        }
        trauma = Math.clamp(trauma + amountPerSecond * dtSeconds * 3.0F, 0.0F, 1.0F);
    }

    /** Maps semantic VFX cue names to base camera trauma impulses (asset-agnostic). */
    public static float baseTraumaForCue(Identifier effect) {
        if (effect == null) {
            return 0.0F;
        }
        String path = effect.getPath();
        if (path.contains("explosion") || path.contains("burst")) return 0.55F;
        if (path.contains("shockwave") || path.contains("supernova") || path.contains("dome")) return 0.50F;
        if (path.contains("impact") || path.contains("detonate") || path.contains("shatter") || path.contains("slam")) return 0.38F;
        if (path.contains("beam") || path.contains("rift") || path.contains("singularity")) return 0.28F;
        if (path.contains("slash") || path.contains("sweep") || path.contains("vortex") || path.contains("pulse")) return 0.20F;
        return 0.0F;
    }

    /** Triggers camera trauma for a VFX spawn packet relative to the local player position. */
    public static void onVfxCue(
            Identifier effect,
            double effectX,
            double effectY,
            double effectZ,
            double playerX,
            double playerY,
            double playerZ) {
        float base = baseTraumaForCue(effect);
        if (base > 0.0F) {
            addAtDistance(base, effectX, effectY, effectZ, playerX, playerY, playerZ, DEFAULT_MAX_RANGE_BLOCKS);
        }
    }

    /** Triggers camera trauma when a projectile/effect registers factual hit signal. */
    public static void onVfxImpact(
            double contactX,
            double contactY,
            double contactZ,
            double playerX,
            double playerY,
            double playerZ) {
        addAtDistance(0.36F, contactX, contactY, contactZ, playerX, playerY, playerZ, DEFAULT_MAX_RANGE_BLOCKS);
    }

    /** Advances shake simulation using frame nanoseconds, clamped for hitches/pause. */
    public static void stepFrame(long nowNanos, boolean active) {
        if (!active) {
            lastStepNanos = nowNanos;
            if (trauma <= 1e-4F) {
                yawOffset = 0.0F;
                pitchOffset = 0.0F;
                rollOffset = 0.0F;
            }
            return;
        }
        if (lastStepNanos == 0L) {
            lastStepNanos = nowNanos;
            return;
        }
        float dt = (nowNanos - lastStepNanos) * 1.0e-9F;
        lastStepNanos = nowNanos;
        if (dt <= 0.0F) {
            return;
        }
        step(Math.min(dt, MAX_STEP_SECONDS));
    }

    /** Deterministic shake step for fixed updates and unit/allocation tests. */
    public static void step(float dtSeconds) {
        if (!Float.isFinite(dtSeconds) || dtSeconds <= 0.0F) {
            return;
        }
        timeSeconds += dtSeconds;
        if (trauma <= 1e-4F) {
            trauma = 0.0F;
            yawOffset = 0.0F;
            pitchOffset = 0.0F;
            rollOffset = 0.0F;
            return;
        }

        float shake = trauma * trauma;
        double t = timeSeconds * frequency;

        double nx = Math.sin(t * 1.0) * 0.6 + Math.sin(t * 2.31 + 1.7) * 0.4;
        double ny = Math.sin(t * 1.37 + 4.2) * 0.6 + Math.sin(t * 2.79 + 0.3) * 0.4;
        double nz = Math.sin(t * 0.83 + 2.9) * 0.6 + Math.sin(t * 3.11 + 5.1) * 0.4;

        yawOffset = (float) (nx * shake * MAX_YAW_DEG);
        pitchOffset = (float) (ny * shake * MAX_PITCH_DEG);
        rollOffset = (float) (nz * shake * MAX_ROLL_DEG);

        trauma = Math.max(0.0F, trauma - decay * dtSeconds);
    }

    public static float trauma() {
        return trauma;
    }

    public static float yawOffset() {
        return yawOffset;
    }

    public static float pitchOffset() {
        return pitchOffset;
    }

    public static float rollOffset() {
        return rollOffset;
    }

    public static void reset() {
        trauma = 0.0F;
        decay = DEFAULT_DECAY;
        frequency = DEFAULT_FREQUENCY;
        timeSeconds = 0.0;
        yawOffset = 0.0F;
        pitchOffset = 0.0F;
        rollOffset = 0.0F;
        lastStepNanos = 0L;
    }
}
