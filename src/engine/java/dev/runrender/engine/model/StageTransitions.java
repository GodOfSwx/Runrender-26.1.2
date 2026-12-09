package dev.runrender.engine.model;

/**
 * Declarative lifecycle transitions from one stage to another (or termination when target is blank).
 */
public record StageTransitions(
        Target onGroundHover,
        Target onBlockHit,
        Target onEntityHit,
        Target onExpire,
        Target onRecast,
        Target onKill
) {
    public record Target(String nextStageId, String vfxSignal, boolean excludeTriggerTarget) {
        public static final Target NONE = new Target("", "", false);

        public Target(String nextStageId, String vfxSignal) {
            this(nextStageId, vfxSignal, false);
        }

        public Target {
            nextStageId = nextStageId == null ? "" : nextStageId.trim();
            vfxSignal = vfxSignal == null ? "" : vfxSignal.trim();
        }

        public boolean isPresent() {
            return !nextStageId.isEmpty();
        }
    }

    public static final StageTransitions NONE =
            new StageTransitions(Target.NONE, Target.NONE, Target.NONE, Target.NONE, Target.NONE, Target.NONE);

    public StageTransitions(
            Target onGroundHover,
            Target onBlockHit,
            Target onEntityHit,
            Target onExpire,
            Target onRecast
    ) {
        this(onGroundHover, onBlockHit, onEntityHit, onExpire, onRecast, Target.NONE);
    }

    public StageTransitions {
        onGroundHover = onGroundHover == null ? Target.NONE : onGroundHover;
        onBlockHit = onBlockHit == null ? Target.NONE : onBlockHit;
        onEntityHit = onEntityHit == null ? Target.NONE : onEntityHit;
        onExpire = onExpire == null ? Target.NONE : onExpire;
        onRecast = onRecast == null ? Target.NONE : onRecast;
        onKill = onKill == null ? Target.NONE : onKill;
    }
}
