package dev.runrender.playback;

/** Deterministic skill & phase clock tracking total elapsed time, per-phase time, and phase visit counter. */
public final class PhaseClock {
    private double effectTime;
    private double phaseTime;
    private double phaseDuration;
    private int phaseVisit;

    public void reset(double phaseDuration) {
        this.effectTime = 0.0;
        this.phaseTime = 0.0;
        this.phaseDuration = Math.max(0.05, phaseDuration);
        this.phaseVisit = 1;
    }

    public void advance(double dt) {
        this.effectTime += dt;
        this.phaseTime += dt;
    }

    void advanceHeld(double dt) {
        effectTime += dt;
        phaseTime = Math.min(phaseDuration, phaseTime + dt);
    }

    public void enterPhase(double duration, boolean resetPhaseTime) {
        this.phaseDuration = Math.max(0.05, duration);
        if (resetPhaseTime) {
            this.phaseTime = 0.0;
        }
        this.phaseVisit++;
    }

    public boolean isPhaseEnded() {
        return phaseTime + 1e-9 >= phaseDuration;
    }

    public void rewindPhase() {
        this.phaseTime = 0.0;
        this.phaseVisit++;
    }

    public double effectTime() { return effectTime; }
    public double phaseTime() { return phaseTime; }
    public double phaseDuration() { return phaseDuration; }
    public int phaseVisit() { return phaseVisit; }
}
