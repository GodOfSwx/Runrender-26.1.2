package dev.runrender.runtime.client;

/** Client-thread admission policy for cosmetic starts. Controls for admitted sessions never pass this gate. */
final class SyncedVfxBudget {
    private final int maxActive;
    private final int reservedActive;
    private final int maxStarts;
    private final int reservedStarts;
    private int starts;

    SyncedVfxBudget(int maxActive, int reservedActive, int maxStarts, int reservedStarts) {
        if (maxActive < 1 || reservedActive < 0 || reservedActive >= maxActive
                || maxStarts < 1 || reservedStarts < 0 || reservedStarts >= maxStarts) {
            throw new IllegalArgumentException("Invalid synced VFX budget");
        }
        this.maxActive = maxActive;
        this.reservedActive = reservedActive;
        this.maxStarts = maxStarts;
        this.reservedStarts = reservedStarts;
    }

    boolean tryStart(int active, boolean replacesExisting, boolean priority) {
        int startLimit = priority || replacesExisting ? maxStarts : maxStarts - reservedStarts;
        int activeLimit = priority ? maxActive : maxActive - reservedActive;
        if (starts >= startLimit || (!replacesExisting && active >= activeLimit)) return false;
        starts++; // Count attempted asset load/allocation, including failures.
        return true;
    }

    void nextTick() {
        starts = 0;
    }
}
