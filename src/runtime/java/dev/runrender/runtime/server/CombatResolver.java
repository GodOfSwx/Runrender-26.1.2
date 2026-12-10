package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.EffectSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.HitTriggerSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.SkillStageSpec;
import dev.runrender.engine.model.StatusReactionSpec;
import dev.runrender.engine.model.StatusSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SkillArchetypeMath;
import dev.runrender.engine.rules.StatusReactionResolver;
import dev.runrender.engine.rules.StatusTracker;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.api.EntityVfxFit;
import dev.runrender.runtime.api.VfxAnchor;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Resolves skill damage, knockback, caster mobility, mark detonations, hit triggers,
 * status effects, and transient attribute modifiers using per-server scratch buffers.
 */
final class CombatResolver {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Identifier STATUS_MOVE_MODIFIER_ID =
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "status_move_scale");
    private static final TagKey<DamageType> MELEE = TagKey.create(Registries.DAMAGE_TYPE,
            Identifier.fromNamespaceAndPath(RunRenderMod.ID, "is_melee"));

    private interface ReflectedDamageMarker {}

    private CombatResolver() {}

    static float yawDegFromAim(Vec3 aim) {
        return (float) Math.toDegrees(Math.atan2(-aim.x, aim.z));
    }

    static float pitchDegFromAim(Vec3 aim) {
        return (float) Math.toDegrees(Math.asin(Math.clamp(-aim.y, -1.0, 1.0)));
    }

    static Entity resolveCasterEntity(ServerLevel level, UUID casterUuid, WeakReference<Entity> fallback) {
        Entity e = level.getEntity(casterUuid);
        if (e != null) return e;
        if (level.getServer() != null) {
            ServerPlayer p = level.getServer().getPlayerList().getPlayer(casterUuid);
            if (p != null) return p;
        }
        Entity cached = fallback != null ? fallback.get() : null;
        return cached != null && !cached.isRemoved() ? cached : null;
    }

    static DamageSource skillDamageSource(ServerLevel level, Entity caster, boolean melee, boolean bypassCooldown) {
        DamageSource base = caster != null
                ? level.damageSources().indirectMagic(caster, caster)
                : level.damageSources().magic();
        if (!melee && !bypassCooldown) {
            return base;
        }
        return new DamageSource(base.typeHolder(), caster, caster) {
            @Override public boolean is(TagKey<DamageType> tag) {
                return (melee && MELEE.equals(tag))
                        || (bypassCooldown && DamageTypeTags.BYPASSES_COOLDOWN.equals(tag))
                        || super.is(tag);
            }
        };
    }

    static DamageSource meleeMagicSource(ServerLevel level, Entity caster) {
        return skillDamageSource(level, caster, true, false);
    }

    static DamageSource bypassCooldownMagicSource(ServerLevel level, Entity caster) {
        return skillDamageSource(level, caster, false, true);
    }

    static boolean tryClaimHitIcd(EngineServerState st, LivingEntity target, StageInstance inst, long now) {
        if (st == null || target == null || inst == null) return true;
        int hitIcd = inst.stage().effects().hitIcdTicks();
        if (hitIcd <= 0) return true;
        String key = "hit_icd:" + inst.context.castId() + ":" + inst.stage().id();
        HitOutcome touch = HitOutcome.of(true, 1.0, false);
        if (!st.triggers.tryBegin(target.getUUID(), key, HitOutcome.Condition.ON_TOUCH, hitIcd, touch, now)) {
            return false;
        }
        st.triggers.end(target.getUUID(), key);
        return true;
    }

    static DamageSource reflectedMagicSource(ServerLevel level, Entity caster) {
        DamageSource base = caster != null
                ? level.damageSources().indirectMagic(caster, caster)
                : level.damageSources().magic();
        class ReflectedMagicSource extends DamageSource implements ReflectedDamageMarker {
            ReflectedMagicSource() {
                super(base.typeHolder(), caster, caster);
            }

            @Override
            public boolean is(TagKey<DamageType> tag) {
                return DamageTypeTags.BYPASSES_COOLDOWN.equals(tag) || super.is(tag);
            }
        }
        return new ReflectedMagicSource();
    }

    static boolean isReflectedDamage(DamageSource source) {
        return source instanceof ReflectedDamageMarker;
    }

    static void handleStageProjectileContact(
            EngineServerState st, ServerLevel level, UUID casterUuid, SkillSpec spec, SkillStageSpec stage,
            double chargeRatio, ProjectileKinematics kinematics, int entityId, double x, double z, boolean reentry,
            StageInstance inst
    ) {
        if (!(level.getEntity(entityId) instanceof LivingEntity target)) return;
        Entity caster = level.getEntity(casterUuid);
        var fx = stage.effects();
        DamageSource source = skillDamageSource(level, caster, fx.meleeDamageSource(), reentry || fx.bypassVanillaIframes());
        double aoeRadius = Math.max(1.0, inst != null ? inst.scaledDetectorRadius() : stage.detector().radius());
        double targetDist = caster != null ? caster.position().distanceTo(target.getBoundingBox().getCenter()) : 0.0;
        double dmg = EngineExprSupport.evalStageDamage(st, spec, stage, inst, chargeRatio, caster, target, targetDist, level.getGameTime())
                + EngineExprSupport.evalStageDirectBonus(st, spec, stage, inst, chargeRatio, caster, target, targetDist, level.getGameTime());
        double heal = EngineExprSupport.evalStageHeal(st, spec, stage, inst, chargeRatio, caster, target, targetDist, level.getGameTime());
        HitOutcome out = resolveSkillHit(st, level, caster, casterUuid, target, spec, source,
                dmg, heal,
                x, z, kinematics.dirX(), kinematics.dirZ(),
                fx.knockbackStrength(), fx.knockbackLift(),
                0.0, aoeRadius,
                new Vec3(x, target.getY(), z), inst);
        recordKillIfDead(inst, out, target);
    }

    static void recordKillIfDead(StageInstance inst, HitOutcome outcome, LivingEntity target) {
        if (inst != null && outcome != null && target != null) {
            if (outcome.touched()) {
                inst.recordTouchTarget(target.getUUID());
            }
            if (outcome.killed()) {
                Vec3 c = target.getBoundingBox().getCenter();
                inst.recordKill(c.x, c.y, c.z, target.getUUID());
            }
        }
    }

    static HitOutcome applyHitDamage(
            ServerLevel level, DamageSource source, LivingEntity target, double damage
    ) {
        if (target == null || !target.isAlive() || target.isRemoved()) {
            return HitOutcome.NONE;
        }
        double hpBefore = target.getHealth() + target.getAbsorptionAmount();
        boolean hurtApplied = false;
        if (damage > 0.0) {
            hurtApplied = target.hurtServer(level, source, (float) damage);
        }
        boolean aliveAfter = target.isAlive() && !target.isRemoved();
        double hpAfter = aliveAfter ? (target.getHealth() + target.getAbsorptionAmount()) : 0.0;
        double actualDamage = hurtApplied ? Math.max(0.0, hpBefore - hpAfter) : 0.0;
        return HitOutcome.of(true, actualDamage, !aliveAfter);
    }

    static HitOutcome applyDamageAndOrHeal(
            ServerLevel level, DamageSource source, LivingEntity target, double damage, double heal
    ) {
        if (target == null || !target.isAlive() || target.isRemoved()) {
            return HitOutcome.NONE;
        }
        if (damage <= 0.0 && heal > 0.0) {
            target.heal((float) heal);
            boolean aliveAfter = target.isAlive() && !target.isRemoved();
            return HitOutcome.of(true, 0.0, !aliveAfter);
        }
        HitOutcome out = applyHitDamage(level, source, target, damage);
        if (heal > 0.0 && target.isAlive() && !target.isRemoved()) {
            target.heal((float) heal);
        }
        return out;
    }

    static HitOutcome resolveSkillHit(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target, SkillSpec spec,
            DamageSource source, double damage,
            double originX, double originZ, double fallbackDirX, double fallbackDirZ,
            double kbStrength, double kbLift, double dist, double radius, Vec3 hitPos
    ) {
        return resolveSkillHit(st, level, caster, casterUuid, target, spec, source, damage, 0.0,
                originX, originZ, fallbackDirX, fallbackDirZ, kbStrength, kbLift, dist, radius, hitPos, null);
    }

    static HitOutcome resolveSkillHit(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target, SkillSpec spec,
            DamageSource source, double damage,
            double originX, double originZ, double fallbackDirX, double fallbackDirZ,
            double kbStrength, double kbLift, double dist, double radius, Vec3 hitPos, StageInstance inst
    ) {
        return resolveSkillHit(st, level, caster, casterUuid, target, spec, source, damage, 0.0,
                originX, originZ, fallbackDirX, fallbackDirZ, kbStrength, kbLift, dist, radius, hitPos, inst);
    }

    static HitOutcome resolveSkillHit(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target, SkillSpec spec,
            DamageSource source, double damage, double heal,
            double originX, double originZ, double fallbackDirX, double fallbackDirZ,
            double kbStrength, double kbLift, double dist, double radius, Vec3 hitPos, StageInstance inst
    ) {
        if (!tryClaimHitIcd(st, target, inst, level.getGameTime())) {
            return HitOutcome.NONE;
        }
        if (st.tracing(inst)) st.trace.event(level.getGameTime(), "hit target=" + target.getUUID() + " stage=" + inst.stage().id());
        HitOutcome outcome;
        st.suppressDamageOnHitDepth++;
        try {
            outcome = applyDamageAndOrHeal(level, source, target, damage, heal);
        } finally {
            st.suppressDamageOnHitDepth--;
        }
        if (!outcome.touched()) return HitOutcome.NONE;
        if ((kbStrength > 0.0 || kbLift > 0.0) && target.isAlive() && !target.isRemoved()) {
            applyKnockbackTarget(st, target, originX, originZ, fallbackDirX, fallbackDirZ,
                    kbStrength, kbLift, dist, radius);
        }
        applySkillHitEffects(st, level, caster, casterUuid, target, spec, hitPos, outcome, inst);
        return outcome;
    }

    static void applySkillHitEffects(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target,
            SkillSpec spec, Vec3 hitPos, HitOutcome outcome
    ) {
        applySkillHitEffects(st, level, caster, casterUuid, target, spec, hitPos, outcome, null);
    }

    static void applySkillHitEffects(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target,
            SkillSpec spec, Vec3 hitPos, HitOutcome outcome, StageInstance inst
    ) {
        // A lethal contact can still detonate a mark and hit nearby entities.
        if (target == null || outcome == null || !outcome.touched()) return;
        long now = level.getGameTime();
        List<StatusSpec.DetonateRule> rules = spec.statuses().detonateMarks();
        if (!rules.isEmpty()) {
            EngineServerState.DetonationScratchFrame scratch = st.acquireDetonationScratch();
            try {
                for (int r = 0; r < rules.size(); r++) {
                    StatusSpec.DetonateRule rule = rules.get(r);
                    String triggerId = "detonate:" + rule.markId();
                    if (st.triggers.canTrigger(casterUuid, triggerId, rule.trigger(), rule.icdTicks(), outcome, now)) {
                        scratch.rules.add(rule);
                    }
                }
                if (!scratch.rules.isEmpty()) {
                    st.status.evaluateDetonations(target.getUUID(), scratch.rules, now, scratch.results);
                }
                if (!scratch.results.isEmpty()) {
                    DamageSource detSrc = bypassCooldownMagicSource(level, caster);
                    for (int d = 0; d < scratch.results.size(); d++) {
                        StatusTracker.DetonateResult det = scratch.results.get(d);
                        StatusSpec.DetonateRule matchedRule = findDetonateRule(scratch.rules, det.markId());
                        String triggerId = "detonate:" + det.markId();
                        HitOutcome.Condition cond = matchedRule != null ? matchedRule.trigger() : HitOutcome.Condition.ON_TOUCH;
                        int icd = matchedRule != null ? matchedRule.icdTicks() : 0;
                        if (!st.triggers.tryBegin(casterUuid, triggerId, cond, icd, outcome, now)) {
                            continue;
                        }
                        try {
                            if (det.removedVfxId() > 0L) VfxServerRuntime.stop(det.removedVfxId());
                            Vec3 tc = target.getBoundingBox().getCenter();
                            Identifier detVfxId = EngineHudSync.resolveAssetId(st, LOGGER, det.vfxAsset());
                            if (detVfxId != null) {
                                VfxServerRuntime.start(detVfxId,
                                        VfxAnchor.world(level, tc.x, tc.y, tc.z, 0.0f, 0.0f),
                                        null, false, Map.of(), 1.2);
                            }
                            level.playSound(null, tc.x, tc.y, tc.z,
                                    SoundEvents.LIGHTNING_BOLT_IMPACT, SoundSource.PLAYERS, 0.85f, 1.3f);
                            if (det.bonusDamage() > 0.0 && target.isAlive() && !target.isRemoved()) {
                                applyHitDamage(level, detSrc, target, det.bonusDamage());
                            }
                            if (det.chainRadius() > 0.0 && det.chainDamage() > 0.0) {
                                double r = det.chainRadius();
                                AABB cBox = new AABB(tc.x - r, tc.y - r, tc.z - r, tc.x + r, tc.y + r, tc.z + r);
                                List<Entity> nearby = level.getEntities(target, cBox,
                                        e -> SkillAimQueries.canTarget(caster, casterUuid, e, spec.targetFilter()));
                                for (Entity e : nearby) {
                                    LivingEntity other = (LivingEntity) e;
                                    if (Math.sqrt(other.getBoundingBox().distanceToSqr(tc)) <= r) {
                                        if (det.vfxAsset() != null && !det.vfxAsset().isBlank()) {
                                            spawnElectricArcVfx(st, level, det.vfxAsset(),
                                                    tc, other.getBoundingBox().getCenter());
                                        }
                                        other.hurtServer(level, detSrc, (float) det.chainDamage());
                                    }
                                }
                            }
                            for (StatusSpec.Entry post : det.applyOnDetonate()) {
                                applyStatusEntry(st, level, caster, casterUuid, target, post, now);
                            }
                        } finally {
                            st.triggers.end(casterUuid, triggerId);
                        }
                    }
                    if (target.isAlive() && !target.isRemoved()) {
                        syncEntityStatusModifiers(st, target, now);
                    }
                }
            } finally {
                st.releaseDetonationScratch();
            }
        }
        if (!spec.hitTriggers().isEmpty() && casterUuid != null) {
            for (int t = 0; t < spec.hitTriggers().size(); t++) {
                HitTriggerSpec trig = spec.hitTriggers().get(t);
                String triggerId = "hittrig:" + trig.id();
                if (!st.triggers.tryBegin(casterUuid, triggerId, trig.condition(), trig.icdTicks(), outcome, now)) {
                    continue;
                }
                try {
                    double targetDist = caster != null && target != null ? caster.position().distanceTo(target.getBoundingBox().getCenter()) : 0.0;
                    applyHitTriggerAction(st, level, caster, casterUuid, target, targetDist, spec, trig, outcome, inst, now);
                } finally {
                    st.triggers.end(casterUuid, triggerId);
                }
            }
        }
        if (target.isAlive() && !target.isRemoved()) {
            double targetDist = caster != null ? caster.position().distanceTo(target.getBoundingBox().getCenter()) : 0.0;
            for (StatusSpec.Entry entry : spec.statuses().onHit()) {
                String triggerId = "status:" + entry.id();
                if (!st.triggers.tryBegin(casterUuid, triggerId, entry.trigger(), entry.icdTicks(), outcome, now)) {
                    continue;
                }
                try {
                    applyStatusEntry(st, level, caster, casterUuid, target, entry, spec.id(), inst, targetDist, now);
                } finally {
                    st.triggers.end(casterUuid, triggerId);
                }
            }
            forgetInactiveStatusTarget(st, target.getUUID());
        } else {
            clearStatusTarget(st, target.getUUID());
        }
        if (!spec.displacements().isEmpty()) {
            Vec3 center = inst != null ? new Vec3(inst.posX, inst.posY, inst.posZ) : hitPos;
            Vec3 aim = inst != null
                    ? new Vec3(inst.dirX, inst.dirY, inst.dirZ)
                    : (caster != null ? caster.getLookAngle() : new Vec3(0.0, 0.0, 1.0));
            double r = inst != null ? inst.scaledDetectorRadius() : 0.0;
            var ctx = inst != null ? inst.context : null;
            DisplacementService.applyEvent(
                    st, level, DisplacementSpec.TriggerEvent.ON_ENTITY_HIT,
                    caster, casterUuid, target, spec, ctx, center, aim, r, now);
            if (outcome.killed()) {
                DisplacementService.applyEvent(
                        st, level, DisplacementSpec.TriggerEvent.ON_KILL,
                        caster, casterUuid, target, spec, ctx, center, aim, r, now);
            }
        }
        if (inst != null && !inst.stage().extraEffects().isEmpty()) {
            Vec3 aim = new Vec3(inst.dirX, inst.dirY, inst.dirZ);
            EffectRunner.runEffects(
                    st, level, caster, casterUuid, target, spec.id(),
                    "stage[" + inst.stage().id() + "].on_hit_effects",
                    inst.context, inst.comboStepIndex, hitPos, aim, 0.0,
                    inst.stage().extraEffects(), now);
        }
        if (caster instanceof ServerPlayer casterPlayer) {
            PassiveService.fireOnHit(
                    st, level, casterPlayer, target,
                    inst != null ? inst.context : null,
                    inst != null ? inst.comboStepIndex : 0,
                    hitPos, outcome.actualDamageDealt(), now);
        }
    }

    static void spawnElectricArcVfx(EngineServerState st, ServerLevel level, String assetStr, Vec3 start, Vec3 end) {
        Identifier assetId = EngineHudSync.resolveAssetId(st, LOGGER, assetStr);
        if (assetId == null) return;
        Vec3 delta = end.subtract(start);
        double dist = delta.length();
        if (dist <= 1.0e-5) return;
        Vec3 dir = delta.scale(1.0 / dist);
        VfxServerRuntime.startBeam(
                assetId,
                VfxAnchor.world(level, start.x, start.y, start.z, yawDegFromAim(dir), pitchDegFromAim(dir)),
                0.55, start, dir, "reach", dist);
    }

    private static void applyHitTriggerAction(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid,
            LivingEntity hitTarget, double targetDistance,
            SkillSpec sourceSpec, HitTriggerSpec trig, HitOutcome outcome, StageInstance inst, long now
    ) {
        double amount = EngineExprSupport.evalHitTriggerAmount(
                st, sourceSpec, trig, outcome, inst, caster, hitTarget, targetDistance, now);
        switch (trig.action()) {
            case HEAL_SELF -> {
                if (amount > 0.0 && caster instanceof LivingEntity livingCaster && livingCaster.isAlive()) {
                    livingCaster.heal((float) amount);
                }
            }
            case RESTORE_ENERGY -> {
                if (amount > 0.0) {
                    st.energy.refund(casterUuid, amount, now);
                    if (caster instanceof ServerPlayer sp) EngineHudSync.syncHud(st, sp, "");
                }
            }
            case REDUCE_COOLDOWN -> {
                int ticks = (int) Math.round(amount);
                if (ticks > 0) {
                    String targetSkillId = trig.targetSkillId().isBlank()
                            ? sourceSpec.id()
                            : SkillCatalog.normalizeId(trig.targetSkillId());
                    SkillSpec targetSpec = SkillCatalog.get(targetSkillId);
                    int cap = targetSpec != null ? targetSpec.maxCharges() : sourceSpec.maxCharges();
                    SkillSpec cdSpec = targetSpec != null ? targetSpec : sourceSpec;
                    int cd = EngineExprSupport.evalCooldownTicks(st, cdSpec, caster, 0, now);
                    st.skillCharges.reduceCooldown(casterUuid, targetSkillId, cap, cd, ticks, now);
                    if (caster instanceof ServerPlayer sp) EngineHudSync.syncHud(st, sp, "");
                }
            }
            case APPLY_SELF_STATUS -> {
                if (caster instanceof LivingEntity livingCaster && trig.selfStatus() != null) {
                    applyStatusEntry(st, level, caster, casterUuid, livingCaster, trig.selfStatus(),
                            sourceSpec.id(), inst, 0.0, now);
                }
            }
        }
    }

    private static StatusSpec.DetonateRule findDetonateRule(List<StatusSpec.DetonateRule> rules, String markId) {
        for (int i = 0; i < rules.size(); i++) {
            StatusSpec.DetonateRule r = rules.get(i);
            if (r.markId().equals(markId)) return r;
        }
        return null;
    }

    static void applyStatusEntry(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target,
            StatusSpec.Entry entry, long now
    ) {
        applyStatusEntry(st, level, caster, casterUuid, target, entry, "<inline>", null, 0.0, now);
    }

    static void applyStatusEntry(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target,
            StatusSpec.Entry entry, String skillId, StageInstance inst, double targetDistance, long now
    ) {
        if (target == null || !target.isAlive() || target.isRemoved()) return;
        double potency = EngineExprSupport.evalStatusPotency(st, skillId, entry, inst, caster, target, targetDistance, now);
        UUID targetUuid = target.getUUID();
        List<StatusReactionSpec> catalog = SkillCatalog.reactions();
        StatusReactionResolver.ReactionMatch match = null;
        if (!catalog.isEmpty()) {
            st.status.collectActive(targetUuid, now, st.statusSnapshotsScratch);
            HitOutcome gateOutcome = HitOutcome.of(true, 1.0, false);
            match = StatusReactionResolver.selectBestMatch(
                    catalog, st.statusSnapshotsScratch, entry,
                    (rId, icd) -> st.triggers.canTrigger(
                            targetUuid, "reaction:" + rId, HitOutcome.Condition.ON_TOUCH, icd, gateOutcome, now));
        }

        if (match != null && (match.consumesExisting() || match.consumesIncoming())) {
            String rGateId = "reaction:" + match.reaction().id();
            HitOutcome gateOutcome = HitOutcome.of(true, 1.0, false);
            if (st.triggers.tryBegin(targetUuid, rGateId, HitOutcome.Condition.ON_TOUCH,
                    match.reaction().icdTicks(), gateOutcome, now)) {
                try {
                    if (match.consumesExisting()) {
                        long stoppedVfx = st.status.consumeById(
                                targetUuid, match.existingStatusId(), match.reaction().consumeExistingStacks());
                        if (stoppedVfx > 0L) VfxServerRuntime.stop(stoppedVfx);
                    }
                    if (!match.consumesIncoming()) {
                        applyStatusEntryDirect(st, level, caster, casterUuid, target, entry, potency, now);
                    } else {
                        st.statusLevels.put(targetUuid, level);
                        st.statusEntities.put(targetUuid, new WeakReference<>(target));
                    }
                    executeStatusReaction(st, level, caster, casterUuid, target, match.reaction(), now);
                    if (target.isAlive() && !target.isRemoved()) {
                        syncEntityStatusModifiers(st, target, now);
                        if (match.consumesExisting() && target instanceof ServerPlayer sp) {
                            EngineHudSync.syncHud(st, sp, "");
                        }
                        forgetInactiveStatusTarget(st, targetUuid);
                    } else {
                        clearStatusTarget(st, targetUuid);
                    }
                    return;
                } finally {
                    st.triggers.end(targetUuid, rGateId);
                }
            }
        }

        applyStatusEntryDirect(st, level, caster, casterUuid, target, entry, potency, now);

        if (match != null && !match.consumesExisting() && !match.consumesIncoming()) {
            String rGateId = "reaction:" + match.reaction().id();
            HitOutcome gateOutcome = HitOutcome.of(true, 1.0, false);
            if (st.triggers.tryBegin(targetUuid, rGateId, HitOutcome.Condition.ON_TOUCH,
                    match.reaction().icdTicks(), gateOutcome, now)) {
                try {
                    executeStatusReaction(st, level, caster, casterUuid, target, match.reaction(), now);
                } finally {
                    st.triggers.end(targetUuid, rGateId);
                }
            }
        }
    }

    private static void applyStatusEntryDirect(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target,
            StatusSpec.Entry entry, double potency, long now
    ) {
        if (target == null || !target.isAlive() || target.isRemoved()) return;
        UUID targetUuid = target.getUUID();
        var res = st.status.apply(targetUuid, casterUuid, entry, potency, now);
        if (!res.applied()) return;
        st.statusLevels.put(targetUuid, level);
        st.statusEntities.put(targetUuid, new WeakReference<>(target));
        if (res.replacedVfxId() > 0L) {
            VfxServerRuntime.stop(res.replacedVfxId());
        }
        if (res.needsVfxStart() && !entry.vfxAsset().isBlank()) {
            startStatusVfx(st, target, entry.id(), entry.vfxAsset(), entry.durationTicks());
        }
        if (entry.kind() == StatusSpec.EffectKind.STUN || entry.kind() == StatusSpec.EffectKind.SILENCE) {
            if (target instanceof ServerPlayer sp) {
                st.bufferedPresses.remove(sp.getUUID());
                CastCoordinator.cancelWindupOnCc(st, sp);
            }
        }
        if (entry.kind() == StatusSpec.EffectKind.STUN) {
            if (target instanceof Mob mob) {
                mob.getNavigation().stop();
            } else if (target instanceof ServerPlayer sp) {
                var held = st.charges.forceClearHold(sp.getUUID());
                if (held != null) VfxServerRuntime.stop(held.vfxInstanceId());
            }
        }
        syncEntityStatusModifiers(st, target, now);
        if (entry.kind() == StatusSpec.EffectKind.SHIELD && target instanceof ServerPlayer sp) {
            EngineHudSync.syncHud(st, sp, "");
        }
    }

    private static void executeStatusReaction(
            EngineServerState st, ServerLevel level, Entity caster, UUID casterUuid, LivingEntity target,
            StatusReactionSpec reaction, long now
    ) {
        var fx = reaction.effects();
        Vec3 center = target.getBoundingBox().getCenter();
        Identifier vfxId = EngineHudSync.resolveAssetId(st, LOGGER, fx.vfxAsset());
        if (vfxId != null) {
            VfxServerRuntime.start(vfxId, VfxAnchor.world(level, center.x, center.y, center.z, 0.0f, 0.0f),
                    null, false, fx.aoeRadius() > 0.0 ? Map.of("radius", fx.aoeRadius(), "diameter", fx.aoeRadius() * 2.0) : Map.of(), 1.2);
        }
        StageDetectorRunner.playCue(level, center.x, center.y, center.z,
                fx.sound(), SoundEvents.GENERIC_EXPLODE.value(), 0.7f, 1.3f);

        DamageSource src = bypassCooldownMagicSource(level, caster);
        if (fx.damage() > 0.0 && target.isAlive() && !target.isRemoved()) {
            applyHitDamage(level, src, target, fx.damage());
        }
        if (fx.aoeRadius() > 0.0 && fx.aoeDamage() > 0.0) {
            double r = fx.aoeRadius();
            AABB box = new AABB(center.x - r, center.y - r, center.z - r,
                    center.x + r, center.y + r, center.z + r);
            List<Entity> nearby = level.getEntities(target, box,
                    e -> SkillAimQueries.canTarget(caster, casterUuid, e, TargetFilter.DEFAULT));
            for (int i = 0; i < nearby.size(); i++) {
                LivingEntity other = (LivingEntity) nearby.get(i);
                if (Math.sqrt(other.getBoundingBox().distanceToSqr(center)) <= r) {
                    applyHitDamage(level, src, other, fx.aoeDamage());
                }
            }
        }
        if (target.isAlive() && !target.isRemoved()) {
            for (int i = 0; i < fx.applyStatuses().size(); i++) {
                applyStatusEntry(st, level, caster, casterUuid, target, fx.applyStatuses().get(i), now);
            }
        }
        if (!fx.extraEffects().isEmpty()) {
            Vec3 aim = caster != null ? caster.getLookAngle() : new Vec3(0.0, 0.0, 1.0);
            EffectRunner.runEffects(
                    st, level, caster, casterUuid, target, reaction.id(),
                    "$.effects.extra_effects", null, 0, center, aim, 0.0,
                    fx.extraEffects(), now);
        }
        if (caster instanceof ServerPlayer casterPlayer) {
            EngineHudSync.sendCombatToast(casterPlayer,
                    dev.runrender.runtime.network.EnginePayloads.TOAST_REACTION,
                    reaction.id(), fx.damage() + fx.aoeDamage());
            PassiveService.fireOnReaction(st, level, casterPlayer, target, now);
        }
    }

    private static void startStatusVfx(EngineServerState st, LivingEntity target, String statusId,
                                       String asset, int durationTicks) {
        Identifier assetId = EngineHudSync.resolveAssetId(st, LOGGER, asset);
        if (assetId == null) return;
        long id = VfxServerRuntime.start(
                assetId,
                VfxAnchor.entity(target),
                null,
                false,
                EntityVfxFit.statusParams(target),
                Math.max(1.0, durationTicks / ThreeBeatEnvelope.TICKS_PER_SECOND + 1.0));
        st.status.attachVfx(target.getUUID(), statusId, id);
    }

    private static void forgetInactiveStatusTarget(EngineServerState st, UUID targetUuid) {
        if (!st.status.activeTargetIds().contains(targetUuid)) {
            st.statusLevels.remove(targetUuid);
            st.statusEntities.remove(targetUuid);
        }
    }

    private static LivingEntity resolveStatusLiving(EngineServerState st, UUID targetUuid) {
        ServerLevel level = st.statusLevels.get(targetUuid);
        Entity entity = level == null ? null : level.getEntity(targetUuid);
        if (entity == null) {
            var ref = st.statusEntities.get(targetUuid);
            if (ref != null) entity = ref.get();
        }
        return entity instanceof LivingEntity living ? living : null;
    }

    static void stepStatuses(EngineServerState st, long now) {
        if (st.status.activeTargetIds().isEmpty()) return;

        st.statusPruneIdsScratch.clear();
        for (UUID targetUuid : st.status.activeTargetIds()) {
            LivingEntity living = resolveStatusLiving(st, targetUuid);
            if (living == null || !living.isAlive() || living.isRemoved()) {
                st.statusPruneIdsScratch.add(targetUuid);
            } else if (st.status.isStunned(targetUuid, now) && living instanceof Mob mob) {
                mob.getNavigation().stop();
            }
        }
        for (int i = 0; i < st.statusPruneIdsScratch.size(); i++) {
            clearStatusTarget(st, st.statusPruneIdsScratch.get(i));
        }

        st.status.stepTick(now, st.statusPulsesScratch, st.statusExpiredScratch, st.statusVfxRenewalsScratch);
        // The final pulse and expiration can fall on the same tick.
        for (int i = 0; i < st.statusPulsesScratch.size(); i++) {
            var pulse = st.statusPulsesScratch.get(i);
            ServerLevel level = st.statusLevels.get(pulse.targetUuid());
            LivingEntity target = resolveStatusLiving(st, pulse.targetUuid());
            if (target == null || !target.isAlive() || target.isRemoved()) {
                continue;
            }
            if (target.level() instanceof ServerLevel targetLevel && targetLevel != level) {
                level = targetLevel;
                st.statusLevels.put(pulse.targetUuid(), targetLevel);
            }
            if (level == null || target.level() != level) {
                continue;
            }
            Entity caster = resolveCasterEntity(level, pulse.casterUuid(), null);
            st.suppressDamageOnHitDepth++;
            try {
                target.hurtServer(level, bypassCooldownMagicSource(level, caster), (float) pulse.damage());
            } finally {
                st.suppressDamageOnHitDepth--;
            }
        }
        for (var exp : st.statusExpiredScratch) {
            if (exp.vfxInstanceId() > 0L) VfxServerRuntime.stop(exp.vfxInstanceId());
            LivingEntity living = resolveStatusLiving(st, exp.targetUuid());
            if (living != null) {
                syncEntityStatusModifiers(st, living, now);
                if (exp.kind() == StatusSpec.EffectKind.SHIELD && living instanceof ServerPlayer sp) {
                    EngineHudSync.syncHud(st, sp, "");
                }
            }
            forgetInactiveStatusTarget(st, exp.targetUuid());
        }
        for (var renewal : st.statusVfxRenewalsScratch) {
            VfxServerRuntime.stop(renewal.previousId());
            ServerLevel level = st.statusLevels.get(renewal.targetUuid());
            LivingEntity target = resolveStatusLiving(st, renewal.targetUuid());
            if (level != null && target != null && target.isAlive()) {
                startStatusVfx(st, target, renewal.statusId(), renewal.asset(), renewal.durationTicks());
            }
        }
    }

    static void clearStatusTarget(EngineServerState st, UUID targetUuid) {
        if (targetUuid == null) return;
        ServerLevel level = st.statusLevels.remove(targetUuid);
        var cachedRef = st.statusEntities.remove(targetUuid);
        List<StatusTracker.ExpiredEvent> removed = st.status.clearTarget(targetUuid);
        for (int i = 0; i < removed.size(); i++) {
            long vfxId = removed.get(i).vfxInstanceId();
            if (vfxId > 0L) VfxServerRuntime.stop(vfxId);
        }
        Entity entity = level != null ? level.getEntity(targetUuid) : null;
        if (entity == null && cachedRef != null) entity = cachedRef.get();
        if (entity instanceof LivingEntity living) {
            removeModifierIfPresent(living.getAttribute(Attributes.MOVEMENT_SPEED), STATUS_MOVE_MODIFIER_ID);
            if (st.sentEntityStatusMasks.remove(targetUuid) != null) {
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                        living, new dev.runrender.runtime.network.EnginePayloads.EntityStatusVisuals(living.getId(), 0));
            }
        } else {
            st.sentEntityStatusMasks.remove(targetUuid);
        }
    }

    static void cleanupBrokenShieldVisuals(EngineServerState st, LivingEntity living, List<StatusTracker.ExpiredEvent> broken) {
        if (broken == null || broken.isEmpty()) return;
        for (int i = 0; i < broken.size(); i++) {
            long vfxId = broken.get(i).vfxInstanceId();
            if (vfxId > 0L) VfxServerRuntime.stop(vfxId);
        }
        forgetInactiveStatusTarget(st, living.getUUID());
        if (living.level() instanceof ServerLevel sl) {
            syncEntityStatusVisuals(st, living, sl.getGameTime());
        }
    }

    static int cleanseStatuses(
            EngineServerState st, ServerLevel level, LivingEntity target, UUID targetUuid,
            EffectSpec.CleanseRule rule, long now
    ) {
        if (st == null || targetUuid == null || rule == null || !rule.isConfigured()) return 0;
        int removed = st.status.cleanse(targetUuid, rule, now, st.cleanseScratch);
        if (removed <= 0) return 0;
        boolean removedShield = false;
        for (int i = 0; i < st.cleanseScratch.size(); i++) {
            var ev = st.cleanseScratch.get(i);
            if (ev.vfxInstanceId() > 0L) VfxServerRuntime.stop(ev.vfxInstanceId());
            if (ev.kind() == StatusSpec.EffectKind.SHIELD) removedShield = true;
        }
        if (target != null && target.isAlive() && !target.isRemoved()) {
            syncEntityStatusModifiers(st, target, now);
        }
        forgetInactiveStatusTarget(st, targetUuid);
        if (removedShield && target instanceof ServerPlayer sp) {
            EngineHudSync.syncHud(st, sp, "");
        }
        return removed;
    }

    private static void syncEntityStatusModifiers(EngineServerState st, LivingEntity target, long now) {
        double mul = st.status.effectiveMoveMultiplier(target.getUUID(), now);
        AttributeInstance moveAttr = target.getAttribute(Attributes.MOVEMENT_SPEED);
        if (moveAttr != null) {
            if (Math.abs(mul - 1.0) <= 1.0e-4) {
                removeModifierIfPresent(moveAttr, STATUS_MOVE_MODIFIER_ID);
            } else {
                double delta = mul - 1.0;
                AttributeModifier existing = moveAttr.getModifier(STATUS_MOVE_MODIFIER_ID);
                if (existing == null || Math.abs(existing.amount() - delta) > 1.0e-4) {
                    moveAttr.addOrUpdateTransientModifier(new AttributeModifier(
                            STATUS_MOVE_MODIFIER_ID, delta, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
                }
            }
        }
        syncEntityStatusVisuals(st, target, now);
    }

    static int computeVisualStatusMask(EngineServerState st, UUID targetUuid, long now) {
        st.status.collectActive(targetUuid, now, st.statusSnapshotsScratch);
        int mask = 0;
        for (int i = 0; i < st.statusSnapshotsScratch.size(); i++) {
            var snap = st.statusSnapshotsScratch.get(i);
            mask |= classifyStatusVisual(snap.id(), snap.kind(), snap.tags());
        }
        return mask;
    }

    static int classifyStatusVisual(String statusId, StatusSpec.EffectKind kind, java.util.Collection<String> tags) {
        int mask = 0;
        if (kind == StatusSpec.EffectKind.SHIELD) {
            mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_SHIELD_BIT;
        } else if (kind == StatusSpec.EffectKind.STUN) {
            mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_STUN_BIT;
        } else if (kind == StatusSpec.EffectKind.SLOW || kind == StatusSpec.EffectKind.ROOT) {
            mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_FROST_BIT;
        }
        String lowerId = statusId == null ? "" : statusId.toLowerCase(java.util.Locale.ROOT);
        if (lowerId.contains("frost") || lowerId.contains("ice") || lowerId.contains("chill") || lowerId.contains("freeze")) {
            mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_FROST_BIT;
        }
        if (lowerId.contains("shock") || lowerId.contains("storm") || lowerId.contains("volt") || lowerId.contains("arc") || lowerId.contains("lightning")) {
            mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_SHOCK_BIT;
        }
        if (lowerId.contains("burn") || lowerId.contains("fire") || lowerId.contains("flame") || lowerId.contains("ignite") || lowerId.contains("scorch")) {
            mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_BURN_BIT;
        }
        if (tags != null) {
            for (String rawTag : tags) {
                if (rawTag == null) continue;
                String tag = rawTag.toLowerCase(java.util.Locale.ROOT);
                if (tag.equals("frost") || tag.equals("ice") || tag.equals("chill")) {
                    mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_FROST_BIT;
                } else if (tag.equals("shock") || tag.equals("storm") || tag.equals("lightning")) {
                    mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_SHOCK_BIT;
                } else if (tag.equals("burn") || tag.equals("fire") || tag.equals("flame")) {
                    mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_BURN_BIT;
                }
            }
        }
        if (mask == 0 && (kind == StatusSpec.EffectKind.MARK || kind == StatusSpec.EffectKind.DOT)) {
            mask |= dev.runrender.runtime.network.EnginePayloads.VISUAL_MARK_BIT;
        }
        return mask;
    }

    static void syncEntityStatusVisuals(EngineServerState st, LivingEntity target, long now) {
        if (target == null) return;
        UUID uuid = target.getUUID();
        int mask = computeVisualStatusMask(st, uuid, now);
        Integer prev = st.sentEntityStatusMasks.get(uuid);
        int prevMask = prev != null ? prev : 0;
        if (mask == prevMask) return;
        if (mask == 0) {
            st.sentEntityStatusMasks.remove(uuid);
        } else {
            st.sentEntityStatusMasks.put(uuid, mask);
        }
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayersTrackingEntityAndSelf(
                target, new dev.runrender.runtime.network.EnginePayloads.EntityStatusVisuals(target.getId(), mask));
    }

    static void sendStatusVisualToTracker(EngineServerState st, ServerPlayer watcher, LivingEntity target) {
        if (watcher == null || watcher.connection == null || target == null) return;
        Integer mask = st.sentEntityStatusMasks.get(target.getUUID());
        if (mask != null && mask != 0) {
            net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(
                    watcher, new dev.runrender.runtime.network.EnginePayloads.EntityStatusVisuals(target.getId(), mask));
        }
    }

    private static boolean removeModifierIfPresent(AttributeInstance attr, Identifier id) {
        return attr != null && attr.removeModifier(id);
    }

    static void applyKnockbackTarget(
            EngineServerState st, LivingEntity target,
            double originX, double originZ, double fallbackDirX, double fallbackDirZ,
            double kbStrength, double kbLift, double dist, double radius
    ) {
        if ((kbStrength > 0.0 || kbLift > 0.0) && target.isAlive() && !target.isRemoved()) {
            Vec3 center = target.getBoundingBox().getCenter();
            ProjectileKinematics.knockbackVector(originX, originZ, center.x, center.z, fallbackDirX, fallbackDirZ,
                    kbStrength, kbLift, dist, radius, st.vecScratch);
            target.setDeltaMovement(target.getDeltaMovement().add(
                    st.vecScratch[0], st.vecScratch[1], st.vecScratch[2]));
            target.hurtMarked = true;
        }
    }

    static void applyMobility(EngineServerState st, ServerPlayer player, SkillSpec spec, Vec3 aim) {
        var mob = spec.mobility();
        if (!mob.active()) return;
        SkillArchetypeMath.mobilityImpulse(mob, aim.x, aim.y, aim.z, st.vecScratch);
        if (st.vecScratch[0] == 0.0 && st.vecScratch[1] == 0.0 && st.vecScratch[2] == 0.0) return;
        Vec3 cur = player.getDeltaMovement();
        SkillArchetypeMath.blendCasterVelocity(
                cur.x, cur.y, cur.z,
                st.vecScratch[0], st.vecScratch[1], st.vecScratch[2],
                st.vecScratch
        );
        player.setDeltaMovement(st.vecScratch[0], st.vecScratch[1], st.vecScratch[2]);
        player.hurtMarked = true;
        player.fallDistance = 0.0F;
    }
}
