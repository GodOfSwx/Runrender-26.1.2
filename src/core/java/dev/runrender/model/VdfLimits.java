package dev.runrender.model;

/** Central structural limits shared between VDF definition validation and simulation pools. */
public final class VdfLimits {
    public static final int MAX_EMITTERS_PER_PHASE = 64;
    public static final int MIN_POOL_CAPACITY = 32;
    public static final double REFERENCE_SUBSTEP_HZ = 120.0;

    private VdfLimits() {}
}
