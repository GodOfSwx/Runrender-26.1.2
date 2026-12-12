package dev.runrender.model;

/** Central structural limits shared between VDF definition validation and simulation pools. */
public final class VdfLimits {
    public static final int MAX_EMITTERS_PER_PHASE = 64;
    public static final int MIN_POOL_CAPACITY = 32;
    public static final double REFERENCE_SUBSTEP_HZ = 120.0;

    // Independent of render culling: one phase may emit more particles than its pool retains.
    public static final int MAX_BURST_PER_PHASE = 4_096;
    public static final int MAX_POOL_CAPACITY = 4_096;
    public static final int MAX_PARTICLE_TRAIL_POINTS = 256;
    public static final int MAX_PARTICLE_TRAIL_SLOTS = 65_536;

    private VdfLimits() {}

    public record ParticlePool(int capacity, int maxTrailPoints) {}

    /** Shared by the loader (including PackLint) and simulator, never called from a tick. */
    public static ParticlePool particlePool(Iterable<SkillDefinition.PhaseSpec> phases) {
        int capacity = MIN_POOL_CAPACITY;
        int points = 2;
        for (var phase : phases) {
            long phaseCapacity = 0;
            long phaseBurst = 0;
            for (var element : phase.elements()) {
                var emitter = element.emitter();
                if (emitter == null) continue;
                phaseCapacity += emitter.capacity();
                phaseBurst += emitter.burst();
                if (phaseCapacity > MAX_POOL_CAPACITY) {
                    throw new VdfException("MODEL_EMIT", "phases." + phase.id() + ".elements",
                            "Total particle capacity per phase exceeds " + MAX_POOL_CAPACITY);
                }
                if (phaseBurst > MAX_BURST_PER_PHASE) {
                    throw new VdfException("MODEL_EMIT", "phases." + phase.id() + ".elements",
                            "Total burst per phase exceeds " + MAX_BURST_PER_PHASE);
                }
                if (emitter.trail() != null) points = Math.max(points, emitter.trail().maxPoints());
            }
            capacity = Math.max(capacity, (int) phaseCapacity);
        }
        // The shared pool uses both global maxima, even if they occur in different phases.
        checkedTrailSlots(capacity, points);
        return new ParticlePool(capacity, points);
    }

    public static int checkedTrailSlots(int capacity, int points) {
        long slots = (long) capacity * points;
        if (capacity < MIN_POOL_CAPACITY || capacity > MAX_POOL_CAPACITY
                || points < 2 || points > MAX_PARTICLE_TRAIL_POINTS || slots > MAX_PARTICLE_TRAIL_SLOTS) {
            throw new VdfException("MODEL_EMIT", "phases",
                    "Particle pool " + capacity + " x " + points + " exceeds simulation limits (max "
                            + MAX_POOL_CAPACITY + " particles, " + MAX_PARTICLE_TRAIL_POINTS
                            + " points per trail, " + MAX_PARTICLE_TRAIL_SLOTS + " trail slots)");
        }
        return (int) slots;
    }
}
