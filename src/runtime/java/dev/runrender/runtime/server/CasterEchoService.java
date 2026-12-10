package dev.runrender.runtime.server;

import dev.runrender.engine.model.CasterEchoSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.runtime.SkillAimQueries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** All state is local to one server and accessed only on its game thread. */
final class CasterEchoService {
    private static final int CAP = 32;
    private final Map<UUID, Echo> byOwner = new HashMap<>();
    private final Echo[] scratch = new Echo[CAP];

    private static final class Echo {
        final ServerPlayer owner;
        final ServerLevel level;
        final CasterEchoBody body;
        final CasterEchoSpec config;
        final TargetFilter filter;
        final long expiry;
        long next;
        int actions;
        UUID pendingTarget;
        Echo(ServerPlayer owner, CasterEchoBody body, SkillSpec skill, long now) {
            this.owner = owner;
            this.level = owner.level();
            this.body = body;
            this.config = skill.casterEcho();
            this.filter = skill.targetFilter();
            expiry = now + config.durationTicks();
            next = now + config.intervalTicks();
        }
    }

    void onCast(ServerPlayer owner, SkillSpec skill, long now) {
        if (skill.casterEcho() == null || !EngineHudSync.canCast(owner)
                || byOwner.containsKey(owner.getUUID()) || byOwner.size() >= CAP) return;
        var level = owner.level();
        var body = new CasterEchoBody(level, owner);
        double yaw = Math.toRadians(owner.getYRot());
        for (int side : new int[]{1, -1}) {
            Vec3 feet = owner.position().add(side * 1.25 * Math.cos(yaw), 0, side * 1.25 * Math.sin(yaw));
            BlockPos pos = BlockPos.containing(feet);
            if (!level.isLoaded(pos) || !level.getWorldBorder().isWithinBounds(pos)) continue;
            body.snapTo(feet, owner.getYRot(), 0);
            body.setYHeadRot(owner.getYRot());
            if (!level.noCollision(body) || !SkillAimQueries.hasLineOfSight(level, owner.getEyePosition(), body.getEyePosition())) continue;
            if (level.addFreshEntity(body)) byOwner.put(owner.getUUID(), new Echo(owner, body, skill, now));
            return;
        }
    }

    /** Only a direct, landed vanilla melee hit qualifies; never a projectile, skill, echo or reflected hit. */
    void onLandedMelee(DamageSource source, LivingEntity victim, long now) {
        if (byOwner.isEmpty() || !(source.getDirectEntity() instanceof ServerPlayer owner)
                || source.getEntity() != owner || !source.is(DamageTypes.PLAYER_ATTACK)) return;
        Echo echo = byOwner.get(owner.getUUID());
        if (echo == null || echo.owner != owner || now >= echo.expiry || echo.pendingTarget != null
                || echo.config.mode() != CasterEchoSpec.Mode.REPEAT_STRIKE || !canStrike(echo, victim)) return;
        echo.pendingTarget = victim.getUUID();
        echo.next = now + echo.config.intervalTicks();
    }

    private static boolean canStrike(Echo e, LivingEntity victim) {
        if (victim.level() != e.level || e.owner.level() != e.level || !EngineHudSync.canCast(e.owner)
                || victim == e.owner || victim instanceof CasterEchoBody
                || !(SkillAimQueries.canTarget(e.owner, victim, TargetFilter.DEFAULT)
                    && SkillAimQueries.canTarget(e.owner, victim, e.filter))
                || (victim instanceof Player p && !e.owner.canHarmPlayer(p))) return false;
        double d2 = e.config.range() * e.config.range();
        return e.owner.distanceToSqr(victim) <= d2 && e.body.distanceToSqr(victim) <= d2
                && SkillAimQueries.hasLineOfSight(e.level, e.owner.getEyePosition(), victim.getEyePosition())
                && SkillAimQueries.hasLineOfSight(e.level, e.body.getEyePosition(), victim.getEyePosition());
    }

    void tick(long now) {
        if (byOwner.isEmpty()) return;
        // A damage/heal event may synchronously remove an echo or its owner.
        int n = byOwner.size();
        byOwner.values().toArray(scratch);
        for (int i = 0; i < n; i++) {
            Echo e = scratch[i];
            scratch[i] = null;
            UUID id = e.owner.getUUID();
            if (byOwner.get(id) != e) continue;
            if (now >= e.expiry || e.body.isRemoved() || e.body.level() != e.level || !EngineHudSync.canCast(e.owner)
                    || e.owner.level() != e.level || !e.level.isLoaded(e.body.blockPosition())) {
                remove(id);
                continue;
            }
            if (now < e.next) continue;
            if (e.config.mode() == CasterEchoSpec.Mode.SUPPORT_HEAL) {
                e.next = now + e.config.intervalTicks();
                if (e.owner.getHealth() >= e.owner.getMaxHealth()
                        || !SkillAimQueries.canTarget(e.owner, e.owner, e.filter)
                        || e.owner.distanceToSqr(e.body) > e.config.range() * e.config.range()
                        || !SkillAimQueries.hasLineOfSight(e.level, e.body.getEyePosition(), e.owner.getEyePosition())) continue;
                e.actions++;
                e.body.swing(InteractionHand.MAIN_HAND);
                e.owner.heal((float)e.config.amount());
                e.level.sendParticles(ParticleTypes.HAPPY_VILLAGER, e.owner.getX(), e.owner.getEyeY(), e.owner.getZ(), 4, .2, .2, .2, 0);
            } else {
                UUID pending = e.pendingTarget;
                if (pending == null) continue;
                e.pendingTarget = null;
                if (!(e.level.getEntity(pending) instanceof LivingEntity target) || !canStrike(e, target)) continue;
                e.actions++;
                e.body.swing(InteractionHand.MAIN_HAND);
                // The source is the mannequin, not the owner. No player attack pipeline or skill dispatch.
                target.hurtServer(e.level, e.level.damageSources().mobAttack(e.body), (float)e.config.amount());
            }
            if (e.actions >= e.config.maxActions() && byOwner.get(id) == e) remove(id);
        }
    }

    void remove(UUID owner) {
        Echo e = byOwner.remove(owner);
        if (e != null && !e.body.isRemoved()) e.body.discard();
    }

    void clear() {
        while (!byOwner.isEmpty()) remove(byOwner.keySet().iterator().next());
    }

    CasterEchoBody bodyFor(UUID owner) {
        var e = byOwner.get(owner);
        return e == null ? null : e.body;
    }
}
