package dev.runrender.model;

/** Shared numerical tolerances used across core math, playback clocks, and simulation solvers. */
public final class Epsilons {
    public static final double ZERO_LENGTH = 1e-12;
    public static final double TINY = 1e-10;
    public static final double TIME = 1e-9;
    public static final double DIRECTION = 1e-6;
    public static final double NORMAL = 1e-5;
    public static final float VISIBILITY = 1e-4f;

    private Epsilons() {}
}
