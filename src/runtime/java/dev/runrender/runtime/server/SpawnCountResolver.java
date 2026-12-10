package dev.runrender.runtime.server;

import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.SpawnPatternSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.runtime.SkillAimQueries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/** Evaluate once when a pattern is instantiated, never for each tick, slot, or delayed salvo. */
final class SpawnCountResolver {
    private static final int MAX_CANDIDATES = 64;
    private static final EntityTypeTest<Entity, LivingEntity> LIVING = EntityTypeTest.forClass(LivingEntity.class);

    private SpawnCountResolver() {}

    static SpawnPatternSpec resolve(EngineServerState st, ServerLevel level, Entity caster, UUID casterId,
                                    SkillSpec spec, SkillStageSpec stage, StageContext ctx, Vec3 origin,
                                    LivingEntity target, int comboStep, long now) {
        SpawnPatternSpec pattern = stage.spawnPattern();
        if (pattern.countExpr().isConstant()) return pattern;
        int nearby = 0;
        if (pattern.countExpr().compiled().usesNearbyTargets()) {
            double r = pattern.nearbyRadius();
            var candidates = st.nearbyCountScratch;
            candidates.clear();
            try {
                // Bound the expensive relation/status checks even in crowded sections.
                level.getEntities(LIVING, AABB.ofSize(origin, r * 2, r * 2, r * 2), e -> true, candidates, MAX_CANDIDATES);
                for (int i = 0; i < candidates.size() && nearby < SpawnPatternSpec.MAX_COUNT; i++) {
                    var e = candidates.get(i);
                    if (e.getBoundingBox().distanceToSqr(origin) <= r * r && !ctx.shouldExclude(e.getUUID())
                            && SkillAimQueries.canTarget(caster, casterId, e, spec.targetFilter())) nearby++;
                }
            } finally {
                candidates.clear();
            }
        }
        EngineExprSupport.populateContext(st, ctx.chargeRatio(), ctx.damageMultiplier(), ctx.speedMultiplier(),
                ctx.radiusMultiplier(), comboStep, caster, target, target == null ? 0.0 : Math.sqrt(target.distanceToSqr(origin)), now);
        st.exprScratch.setNearbyTargets(nearby);
        return pattern.resolved(EngineExprSupport.evalExprValue(st, spec.id(), "stage[" + stage.id() + "].spawn_pattern.count",
                pattern.countExpr(), caster, target, now));
    }
}
