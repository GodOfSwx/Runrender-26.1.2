package dev.runrender.engine.model;

import dev.runrender.engine.expr.ExprContext;
import dev.runrender.engine.rules.StatusTracker;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Declarative lifecycle transitions from one stage to another (or termination when target is blank).
 */
public record StageTransitions(
        Target onGroundHover,
        Routes blockHitRoutes,
        Routes entityHitRoutes,
        Routes expireRoutes,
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

    /** A null condition is an explicit, final fallback. */
    public record Branch(ConditionSpec when, Target target) {
        public Branch {
            Objects.requireNonNull(target);
            if (!target.isPresent()) throw new IllegalArgumentException("Branch requires a nonblank destination");
        }
    }

    /** Ordered immutable choices. indexed preserves source paths in /skill inspect and packlint diagnostics. */
    public record Routes(List<Branch> branches, boolean indexed) {
        public static final int MAX_BRANCHES = 32;
        public static final Routes NONE = new Routes(List.of(), false);

        public Routes {
            branches = List.copyOf(branches);
            if (branches.size() > MAX_BRANCHES || (!indexed && branches.size() > 1)) {
                throw new IllegalArgumentException("Too many transition branches");
            }
            for (int i = 0; i < branches.size() - 1; i++) {
                if (branches.get(i).when() == null) throw new IllegalArgumentException("Fallback must be last");
            }
        }

        public static Routes direct(Target target) {
            return target == null || !target.isPresent() ? NONE : new Routes(List.of(new Branch(null, target)), false);
        }

        public boolean conditional() {
            return !branches.isEmpty() && branches.getFirst().when() != null;
        }

        /** Legacy callers without an event may use only an unconditional destination. */
        public Target fallback() {
            return !branches.isEmpty() && branches.getLast().when() == null ? branches.getLast().target() : Target.NONE;
        }

        public String path(String field, int index) {
            return indexed ? field + "[" + index + "]" : field;
        }

        public Target select(ExprContext expr, StatusTracker status, UUID self, UUID hit,
                             ConditionSpec.EnvironmentFacts env, long now) {
            for (int i = 0; i < branches.size(); i++) {
                Branch branch = branches.get(i);
                ConditionSpec when = branch.when();
                if (when == null || ((hit != null || !when.referencesTarget())
                        && when.evaluate(expr, status, self, hit, env, now))) return branch.target();
            }
            return Target.NONE;
        }
    }

    public StageTransitions(Target onGroundHover, Target onBlockHit, Target onEntityHit, Target onExpire,
                            Target onRecast, Target onKill) {
        this(onGroundHover, Routes.direct(onBlockHit), Routes.direct(onEntityHit), Routes.direct(onExpire), onRecast, onKill);
    }

    public Target onBlockHit() { return blockHitRoutes.fallback(); }
    public Target onEntityHit() { return entityHitRoutes.fallback(); }
    public Target onExpire() { return expireRoutes.fallback(); }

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
        blockHitRoutes = blockHitRoutes == null ? Routes.NONE : blockHitRoutes;
        entityHitRoutes = entityHitRoutes == null ? Routes.NONE : entityHitRoutes;
        expireRoutes = expireRoutes == null ? Routes.NONE : expireRoutes;
        onRecast = onRecast == null ? Target.NONE : onRecast;
        onKill = onKill == null ? Target.NONE : onKill;
    }
}
