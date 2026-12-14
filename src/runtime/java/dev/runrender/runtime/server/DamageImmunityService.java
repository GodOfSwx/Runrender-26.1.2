package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.DisplacementSpec;
import dev.runrender.engine.model.HitOutcome;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.rules.DamageImmunityTracker;
import dev.runrender.runtime.SkillAimQueries;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import org.slf4j.Logger;

import java.util.List;
import java.util.Map;

/**
 * Evaluates active damage-immunity windows, passive shield procs, and block reactions
 * (heal, cooldown reduction, damage reflect, knockback burst).
 */
final class DamageImmunityService {
    private static final Logger LOGGER = LogUtils.getLogger();

    private DamageImmunityService() {}

    static void onIncomingDamage(EngineServerState st, LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof LivingEntity living) || !(event.getAmount() > 0)
                || event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return;
        if (!(living.level() instanceof ServerLevel sl)) return;
        long now = sl.getGameTime();
        boolean isReflected = CombatResolver.isReflectedDamage(event.getSource());

        if (living instanceof ServerPlayer player) {
            var outcome = st.immunity.tryBlockWindow(
                    player.getUUID(), now, event.getSource(), event.getAmount(),
                    (src, name) -> hasDamageTag(st, src, name),
                    cost -> st.energy.trySpend(player.getUUID(), cost, now));
            if (outcome.blocked()) {
                event.setCanceled(true);
                applyBlockReaction(st, player, event.getSource(), outcome, isReflected);
                return;
            }
        }

        var shieldRes = st.status.consumeShield(living.getUUID(), event.getAmount(), now, st.shieldBrokenScratch);
        if (!st.shieldBrokenScratch.isEmpty()) {
            CombatResolver.cleanupBrokenShieldVisuals(st, living, st.shieldBrokenScratch);
        }
        if (shieldRes.absorbedDamage() > 0.0) {
            if (shieldRes.remainingDamage() <= 0.0) {
                event.setCanceled(true);
                sl.playSound(null, living.getX(), living.getEyeY(), living.getZ(),
                        SoundEvents.SHIELD_BLOCK.value(), SoundSource.PLAYERS, 0.85f,
                        shieldRes.brokenBucketCount() > 0 ? 0.75f : 1.15f);
                if (living instanceof ServerPlayer sp) {
                    EngineHudSync.syncHud(st, sp, "skill.runrender.feedback.shielded");
                    if (shieldRes.brokenBucketCount() > 0 && sp.isAlive() && !sp.isRemoved()) {
                        PassiveService.fireOnShieldBreak(st, sl, sp, now);
                    }
                }
                return;
            }
            event.setAmount((float) shieldRes.remainingDamage());
            if (shieldRes.brokenBucketCount() > 0) {
                sl.playSound(null, living.getX(), living.getEyeY(), living.getZ(),
                        SoundEvents.SHIELD_BLOCK.value(), SoundSource.PLAYERS, 0.8f, 0.65f);
            }
            if (living instanceof ServerPlayer sp) {
                EngineHudSync.syncHud(st, sp, "");
                if (shieldRes.brokenBucketCount() > 0 && sp.isAlive() && !sp.isRemoved()) {
                    PassiveService.fireOnShieldBreak(st, sl, sp, now);
                }
            }
        } else if (shieldRes.brokenBucketCount() > 0 && living instanceof ServerPlayer sp
                && sp.isAlive() && !sp.isRemoved()) {
            PassiveService.fireOnShieldBreak(st, sl, sp, now);
        }
    }

    static void onDamageBeforeHealthLoss(EngineServerState st, LivingDamageEvent.Pre event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !(event.getNewDamage() > 0)
                || event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return;
        long now = player.level().getGameTime();
        SkillSpec selected = SkillCatalog.get(EngineHudSync.getSelectedSkillId(st, player.getUUID()));
        var outcome = st.immunity.tryTriggerPassive(
                player.getUUID(), selected, now, player.getHealth(), player.getMaxHealth(),
                event.getSource(), event.getNewDamage(),
                (src, name) -> hasDamageTag(st, src, name),
                cost -> st.energy.trySpend(player.getUUID(), cost, now));
        if (!outcome.blocked()) {
            var globalShields = SkillCatalog.globalShields();
            for (int i = 0; i < globalShields.size(); i++) {
                SkillSpec candidate = globalShields.get(i);
                if (candidate == selected) continue;
                outcome = st.immunity.tryTriggerPassive(
                        player.getUUID(), candidate, now, player.getHealth(), player.getMaxHealth(),
                        event.getSource(), event.getNewDamage(),
                        (src, name) -> hasDamageTag(st, src, name),
                        cost -> st.energy.trySpend(player.getUUID(), cost, now));
                if (outcome.blocked()) break;
            }
        }
        if (outcome.blocked()) {
            event.setNewDamage(0);
            applyBlockReaction(st, player, event.getSource(), outcome, CombatResolver.isReflectedDamage(event.getSource()));
        }
    }

    private static boolean hasDamageTag(EngineServerState st, DamageSource source, String name) {
        TagKey<DamageType> tag = st.damageTags.get(name);
        if (tag == null) {
            Identifier tagId = EngineHudSync.resolveRegistryId(st, LOGGER, name);
            if (tagId == null) return false;
            tag = TagKey.create(Registries.DAMAGE_TYPE, tagId);
            st.damageTags.put(name, tag);
        }
        return source.is(tag);
    }

    private static void applyBlockReaction(
            EngineServerState st, ServerPlayer player, DamageSource source,
            DamageImmunityTracker.BlockOutcome outcome, boolean isReflected
    ) {
        ServerLevel level = player.level();
        long now = level.getGameTime();
        var reaction = outcome.reaction();
        level.playSound(null, player.getX(), player.getEyeY(), player.getZ(),
                SoundEvents.SHIELD_BLOCK.value(), SoundSource.PLAYERS, 0.95f, 1.15f);
        Identifier blockVfxId = EngineHudSync.resolveAssetId(st, LOGGER, reaction.blockVfxAsset());
        if (blockVfxId != null) {
            VfxServerRuntime.start(
                    blockVfxId,
                    VfxAnchor.entity(player),
                    null, false, Map.of(), 1.2);
        }
        if (reaction.healAmount() > 0.0 && player.isAlive()) {
            player.heal((float) reaction.healAmount());
        }
        if (reaction.cooldownReductionTicks() > 0) {
            String selId = EngineHudSync.getSelectedSkillId(st, player.getUUID());
            SkillSpec selSpec = SkillCatalog.get(selId);
            if (selSpec != null) {
                int effCd = EngineExprSupport.evalCooldownTicks(st, selSpec, player, 0, now);
                st.skillCharges.reduceCooldown(player.getUUID(), selId, selSpec.maxCharges(),
                        effCd, reaction.cooldownReductionTicks(), now);
            }
        }
        if (!isReflected && reaction.reflectDamage() > 0.0
                && source != null && source.getEntity() instanceof LivingEntity attacker
                && !attacker.getUUID().equals(player.getUUID())
                && attacker.isAlive() && !attacker.isRemoved()
                && SkillAimQueries.canTarget(player, player.getUUID(), attacker, outcome.targetFilter())) {
            if (st.triggers.tryBegin(player.getUUID(), "block:reflect", HitOutcome.Condition.ON_TOUCH,
                    1, HitOutcome.of(true, 1.0, false), now)) {
                try {
                    attacker.hurtServer(level, CombatResolver.reflectedMagicSource(level, player),
                            (float) reaction.reflectDamage());
                } finally {
                    st.triggers.end(player.getUUID(), "block:reflect");
                }
            }
        }
        if (reaction.knockbackStrength() > 0.0 || reaction.knockbackLift() > 0.0) {
            Vec3 look = player.getLookAngle();
            double r = reaction.knockbackRadius();
            if (r > 0.0) {
                AABB box = player.getBoundingBox().inflate(r);
                List<Entity> nearby = level.getEntities(player, box,
                        e -> SkillAimQueries.canTarget(player, player.getUUID(), e, outcome.targetFilter()));
                Vec3 center = player.position();
                for (Entity e : nearby) {
                    LivingEntity target = (LivingEntity) e;
                    double dist = Math.sqrt(target.getBoundingBox().distanceToSqr(center));
                    if (dist > r) continue;
                    CombatResolver.applyKnockbackTarget(st, target,
                            player.getX(), player.getZ(), look.x, look.z,
                            reaction.knockbackStrength(), reaction.knockbackLift(), dist, r);
                }
            } else if (source != null && source.getEntity() instanceof LivingEntity attacker
                    && SkillAimQueries.canTarget(player, player.getUUID(), attacker, outcome.targetFilter())) {
                double dist = Math.sqrt(attacker.getBoundingBox().distanceToSqr(player.position()));
                CombatResolver.applyKnockbackTarget(st, attacker,
                        player.getX(), player.getZ(), look.x, look.z,
                        reaction.knockbackStrength(), reaction.knockbackLift(), dist, Math.max(1.0, dist + 1.0));
            }
        }
        SkillSpec parrySpec = outcome.skillId().isBlank() ? null : SkillCatalog.get(outcome.skillId());
        LivingEntity parryAttacker = source != null && source.getEntity() instanceof LivingEntity ae
                && !ae.getUUID().equals(player.getUUID()) ? ae : null;
        if (parrySpec != null && !parrySpec.displacements().isEmpty()) {
            LivingEntity targetAttacker = parryAttacker != null
                    && SkillAimQueries.canTarget(player, player.getUUID(), parryAttacker, outcome.targetFilter())
                    ? parryAttacker : null;
            Vec3 look = player.getLookAngle();
            DisplacementService.applyEvent(
                    st, level, DisplacementSpec.TriggerEvent.ON_PARRY,
                    player, player.getUUID(), targetAttacker, parrySpec, null,
                    player.position(), look, reaction.knockbackRadius(), now);
        }
        PassiveService.fireOnParry(st, level, player, parryAttacker, now);
        EngineHudSync.syncHud(st, player, "skill.runrender.feedback.shielded");
    }
}
