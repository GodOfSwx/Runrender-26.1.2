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

    private static final int MIN_RIBBON_STRIPS = 8;
    private static final int MIN_RIBBON_POOL_POINTS = 8;
    // Bound the eager ring storage independently of live draw budgets (56 primitive bytes/slot).
    public static final int MAX_RIBBON_SLOTS = 65_536;
    public static final int MAX_RIBBON_POINTS = MAX_RIBBON_SLOTS / MIN_RIBBON_STRIPS;

    private VdfLimits() {}

    public record RibbonPool(int strips, int pointsPerStrip) {}

    /** Residual trails can coexist across visits; the current simulator uses one width for every ring. */
    public static RibbonPool ribbonPool(Iterable<SkillDefinition.PhaseSpec> phases) {
        long count = 0;
        int widest = MIN_RIBBON_POOL_POINTS;
        for (var phase : phases) {
            for (var element : phase.elements()) {
                if (element.visual() instanceof VisualSpec.Ribbon ribbon) {
                    count++;
                    widest = Math.max(widest, ribbon.maxPoints());
                }
            }
        }
        return checkedRibbonPool(count * 2L, widest);
    }

    public static RibbonPool checkedRibbonPool(long strips, int pointsPerStrip) {
        long allocatedStrips = Math.max(MIN_RIBBON_STRIPS, strips);
        int allocatedPoints = Math.max(MIN_RIBBON_POOL_POINTS, pointsPerStrip);
        if (allocatedStrips > MAX_RIBBON_SLOTS / allocatedPoints) {
            throw new VdfException("MODEL_RIBBON", "phases",
                    "Ribbon pool " + allocatedStrips + " x " + allocatedPoints
                            + " exceeds " + MAX_RIBBON_SLOTS + " allocated point slots");
        }
        return new RibbonPool((int) allocatedStrips, allocatedPoints);
    }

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
