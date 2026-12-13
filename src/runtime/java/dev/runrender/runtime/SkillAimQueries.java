package dev.runrender.runtime;

import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.GroundAlignmentSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.SweptSphere;
import dev.runrender.engine.rules.TargetingRules;
import dev.runrender.engine.rules.TelegraphMath;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.UUID;

/** Minecraft collision queries shared by the authoritative cast and client prediction. */
public final class SkillAimQueries {
    public static final double DEFAULT_HOVER_HEIGHT = 1.0;
    public static final double DEFAULT_STEP_UP = 0.25;
    public static final double DEFAULT_MAX_DROP = 6.0;
    public static final double TERRAIN_STEP_SIZE = 0.25;
    private static final double SNAP_ORIGIN_LIFT = 0.01;

    private SkillAimQueries() {}

    public static boolean canTarget(Entity caster, Entity entity) {
        return canTarget(caster, caster == null ? null : caster.getUUID(), entity, TargetFilter.DEFAULT);
    }

    public static boolean canTarget(Entity caster, Entity entity, TargetFilter filter) {
        return canTarget(caster, caster == null ? null : caster.getUUID(), entity, filter);
    }

    public static boolean canTarget(Entity caster, UUID casterUuid, Entity entity, TargetFilter filter) {
        if (!(entity instanceof LivingEntity living) || entity instanceof dev.runrender.runtime.server.CasterEchoBody) return false;
        TargetFilter effective = filter == null ? TargetFilter.DEFAULT : filter;
        boolean isSelf = (caster != null && living == caster)
                || (casterUuid != null && casterUuid.equals(living.getUUID()));
        boolean isAliveTargetable = living.isAlive() && !living.isRemoved() && !living.isSpectator();
        boolean isArmorStand = living instanceof ArmorStand || !living.attackable();

        boolean isTamed = false;
        boolean ownedByCasterOrAlly = false;
        if (living instanceof OwnableEntity ownable) {
            EntityReference<LivingEntity> ownerRef = ownable.getOwnerReference();
            if (ownerRef != null) {
                isTamed = true;
                if (casterUuid != null && casterUuid.equals(ownerRef.getUUID())) {
                    ownedByCasterOrAlly = true;
                } else {
                    LivingEntity owner = ownable.getOwner();
                    ownedByCasterOrAlly = owner != null && caster != null && owner.isAlliedTo(caster);
                }
            }
        }
        if (!ownedByCasterOrAlly && isTamed && caster != null && living.isAlliedTo(caster)) {
            ownedByCasterOrAlly = true;
        }

        boolean isAllied = caster != null && living.isAlliedTo(caster);
        boolean isVillagerOrPlayerGolem = living instanceof AbstractVillager
                || (living instanceof IronGolem golem && golem.isPlayerCreated());
        boolean isHostile = isHostileTo(living, caster, casterUuid);
        boolean isPlayer = living instanceof Player;
        boolean canHarmPlayer = !isPlayer
                || !(living.level() instanceof ServerLevel sl)
                || sl.getGameRules().get(GameRules.PVP);

        return effective.allows(new TargetFilter.TargetFacts(
                isSelf, isAliveTargetable, isArmorStand, isTamed, ownedByCasterOrAlly,
                isAllied, isVillagerOrPlayerGolem, isHostile, isPlayer, canHarmPlayer));
    }

    private static boolean isHostileTo(LivingEntity living, Entity caster, UUID casterUuid) {
        if (living instanceof Enemy) return true;
        if (living instanceof Mob mob) {
            if (caster instanceof LivingEntity cl && mob.getTarget() == cl) return true;
            if (living instanceof NeutralMob neutral) {
                if (living.level() instanceof ServerLevel sl && caster instanceof LivingEntity cl && neutral.isAngryAt(cl, sl)) {
                    return true;
                }
                EntityReference<LivingEntity> angerTarget = neutral.getPersistentAngerTarget();
                if (angerTarget != null && casterUuid != null && casterUuid.equals(angerTarget.getUUID())) {
                    return true;
                }
            }
        }
        return false;
    }

    public static Vec3 resolveAim(Vec3 eyes, Vec3 look, LivingEntity target, double[] scratch) {
        if (target == null) return look;
        Vec3 center = target.getBoundingBox().getCenter();
        if (!TargetingRules.computeAimDirection(center.x - eyes.x, center.y - eyes.y, center.z - eyes.z, scratch)) {
            return look;
        }
        return new Vec3(scratch[0], scratch[1], scratch[2]);
    }

    public static Vec3 horizontalAim(Vec3 aim, double fallbackYaw) {
        double length = Math.hypot(aim.x, aim.z);
        return length > 1e-6 ? new Vec3(aim.x / length, 0, aim.z / length)
                : new Vec3(-Math.sin(fallbackYaw), 0, Math.cos(fallbackYaw));
    }

    public static BlockHitResult clipBlocks(Level level, Vec3 from, Vec3 to) {
        return level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, CollisionContext.empty()));
    }

    public static boolean hasLineOfSight(Level level, Vec3 from, Vec3 to) {
        return clipBlocks(level, from, to).getType() == HitResult.Type.MISS;
    }

    public static BlockHitResult traceBeam(Level level, Vec3 eyes, Vec3 aim, double offset, double range) {
        return clipBlocks(level, eyes, eyes.add(aim.scale(offset + range)));
    }

    public static double beamLength(Vec3 eyes, BlockHitResult hit, double offset, double range) {
        if (hit.getType() == HitResult.Type.MISS) return range;
        return TelegraphMath.clampBeamLength(eyes.distanceTo(hit.getLocation()), offset, range);
    }

    public static Vec3 pullCenter(Level level, Vec3 eyes, Vec3 aim, double range, double snapDown, LivingEntity target) {
        if (target != null) return snapDown(level, target.position(), snapDown);
        Vec3 end = eyes.add(aim.scale(range));
        BlockHitResult hit = clipBlocks(level, eyes, end);
        return hit.getType() == HitResult.Type.MISS
                ? snapDown(level, end, snapDown)
                : hit.getLocation().subtract(aim.scale(TelegraphMath.PULL_WALL_BACKOFF));
    }

    private static Vec3 snapDown(Level level, Vec3 point, double distance) {
        // Start clear of the shape when the entity's feet already touch the surface.
        BlockHitResult below = clipBlocks(level, point.add(0, SNAP_ORIGIN_LIFT, 0), point.add(0, -distance, 0));
        return below.getType() == HitResult.Type.MISS || below.getLocation().y > point.y
                ? point : below.getLocation();
    }

    public static void sweepMuzzle(Level level, Entity caster, Vec3 eyes, Vec3 muzzle,
                                   double radius, ProjectileKinematics.ProbeHit out) {
        sweepProjectile(level, caster, eyes, muzzle, radius * TelegraphMath.MUZZLE_CHECK_RADIUS_SCALE, out);
    }

    public static Vec3 previewProjectile(Level level, Entity caster, Vec3 eyes, Vec3 aim,
                                         AimPreviewSpec spec, ProjectileKinematics.ProbeHit out) {
        return previewProjectile(level, caster, eyes, aim, spec, out, null);
    }

    public static Vec3 previewProjectile(Level level, Entity caster, Vec3 eyes, Vec3 aim,
                                         AimPreviewSpec spec, ProjectileKinematics.ProbeHit out, OrbPath route) {
        Vec3 muzzle = eyes.add(aim.scale(spec.forwardOffset()));
        return previewProjectileFromMuzzle(level, caster, eyes, muzzle, aim, spec, out, route);
    }

    public static Vec3 previewProjectileFromMuzzle(Level level, Entity caster, Vec3 safeRoot, Vec3 muzzle, Vec3 aim,
                                                   AimPreviewSpec spec, ProjectileKinematics.ProbeHit out, OrbPath route) {
        sweepProjectile(level, caster, safeRoot, muzzle, spec.hitRadius() * TelegraphMath.MUZZLE_CHECK_RADIUS_SCALE,
                out, spec.pierceEntities(), spec.maxBounces() > 0, spec.targetFilter());
        Vec3 from = muzzle;
        int left = spec.maxBounces();
        double range = spec.range();
        if (route != null) {
            route.clear();
            Vec3 start = out.hit ? safeRoot : muzzle;
            route.add(start.x, start.y, start.z);
        }
        while (true) {
            if (out.hit) {
                from = new Vec3(out.x, out.y, out.z);
                if (route != null) route.add(from.x, from.y, from.z);
                double scale = ProjectileKinematics.reflectionScale(aim.x, aim.y, aim.z, out);
                if (left == 0 || scale == 0 || range <= 0) return from;
                aim = aim.add(out.nx * scale, out.ny * scale, out.nz * scale);
                left--;
            }
            Vec3 end = from.add(aim.scale(range));
            sweepProjectile(level, caster, from, end, spec.hitRadius(), out, spec.pierceEntities(), spec.maxBounces() > 0,
                    spec.targetFilter());
            if (!out.hit) {
                if (route != null) route.add(end.x, end.y, end.z);
                return end;
            }
            range *= 1.0 - out.t;
        }
    }

    public static void previewTerrainFollow(Level level, Vec3 casterPos, Vec3 aim, double fallbackYawRad,
                                            AimPreviewSpec spec, OrbSweep sweep, OrbPath path) {
        path.clear();
        Vec3 direction = horizontalAim(aim, fallbackYawRad);
        GroundAlignmentSpec ground = new GroundAlignmentSpec(
                spec.hoverHeight(), spec.stepUp(), spec.maxDrop(), false, true, spec.snapDownRange());
        double x = casterPos.x, z = casterPos.z;
        double y = terrainFollowLaunchY(level, x, casterPos.y, z, ground, sweep.block);
        path.add(x, y, z);
        double remaining = spec.forwardOffset() + spec.range();
        double segment = spec.forwardOffset();
        while (remaining > 1.0e-9 && path.steps < OrbPath.MAX_STEPS && spec.travelPerTick() > 0.0) {
            if (segment <= 1.0e-9) segment = Math.min(remaining, spec.travelPerTick());
            double step = Math.min(TERRAIN_STEP_SIZE, segment);
            if (!level.isLoaded(sweep.block.set(x + direction.x * step, y, z + direction.z * step))) break;
            boolean clear = advanceTerrainFollowStep(level, x, y, z, direction, step, spec.hitRadius(), ground, sweep);
            path.add(sweep.x, sweep.y, sweep.z);
            if (!clear) {
                path.blocked = true;
                break;
            }
            x = sweep.x;
            y = sweep.y;
            z = sweep.z;
            remaining -= step;
            segment -= step;
        }
    }

    private static double ballisticPreviewSpeed(AimPreviewSpec spec) {
        // A positive authored speed is part of the physics, not a drawing resolution.
        // Preserve the default for legacy previews with no speed.
        double speed = spec.travelPerTick();
        return speed > 0.0 && Double.isFinite(speed) ? speed : 0.05;
    }

    public static void previewGravityPath(
            Level level, Entity caster, Vec3 origin, Vec3 aim, AimPreviewSpec spec,
            BlockPos.MutableBlockPos groundScratch, ProjectileKinematics.ProbeHit hitScratch,
            BallisticMotionMath.StepResult stepOut, OrbPath path
    ) {
        path.clear();
        path.add(origin.x, origin.y, origin.z);
        GroundAlignmentSpec ground = new GroundAlignmentSpec(
                spec.hoverHeight(), spec.stepUp(), spec.maxDrop(), spec.stopAtHover(), false, spec.snapDownRange());
        double speed = ballisticPreviewSpeed(spec);
        double vx = aim.x * speed, vy = aim.y * speed, vz = aim.z * speed;
        double x = origin.x, y = origin.y, z = origin.z;
        double travelled = 0.0;
        BallisticMotionMath.GroundProbe gp = (wx, refY, wz, su, md) ->
                sampleTerrainSurfaceY(level, wx, refY, wz, su, md, groundScratch);
        BallisticMotionMath.SegmentSweepProbe sp = segmentProbe(level, caster, spec.maxBounces() > 0, spec.targetFilter());

        while (travelled < spec.range() && path.steps < OrbPath.MAX_STEPS) {
            BallisticMotionMath.stepGravity(x, y, z, vx, vy, vz, spec.gravityPerTick(), spec.hitRadius(),
                    spec.range() - travelled, ground, gp, sp, hitScratch, stepOut);
            path.add(stepOut.x, stepOut.y, stepOut.z);
            travelled += stepOut.segmentTravelled;
            if (stepOut.outcome != BallisticMotionMath.Outcome.CONTINUE) {
                path.blocked = stepOut.outcome != BallisticMotionMath.Outcome.EXPIRED;
                return;
            }
            x = stepOut.x; y = stepOut.y; z = stepOut.z;
            vx = stepOut.vx; vy = stepOut.vy; vz = stepOut.vz;
        }
        path.truncated = travelled < spec.range();
    }

    public static void previewArcPath(
            Level level, Entity caster, Vec3 origin, Vec3 targetPoint, AimPreviewSpec spec,
            BlockPos.MutableBlockPos groundScratch, ProjectileKinematics.ProbeHit hitScratch,
            BallisticMotionMath.StepResult stepOut, OrbPath path
    ) {
        path.clear();
        path.add(origin.x, origin.y, origin.z);
        GroundAlignmentSpec ground = new GroundAlignmentSpec(
                spec.hoverHeight(), spec.stepUp(), spec.maxDrop(), spec.stopAtHover(), false, spec.snapDownRange());
        double arcLen = BallisticMotionMath.approximateArcLength(
                origin.x, origin.y, origin.z, targetPoint.x, targetPoint.y, targetPoint.z, spec.arcHeight());
        double speed = ballisticPreviewSpeed(spec);
        double ds = speed / arcLen;
        double s = 0.0;
        double x = origin.x, y = origin.y, z = origin.z;
        double[] posScratch = new double[3];
        BallisticMotionMath.GroundProbe gp = (wx, refY, wz, su, md) ->
                sampleTerrainSurfaceY(level, wx, refY, wz, su, md, groundScratch);
        BallisticMotionMath.SegmentSweepProbe sp = segmentProbe(level, caster, false, spec.targetFilter());

        while (s < 1.0 - 1.0e-9 && path.steps < OrbPath.MAX_STEPS) {
            double nextS = Math.min(1.0, s + ds);
            BallisticMotionMath.stepArcSegment(x, y, z, origin.x, origin.y, origin.z,
                    targetPoint.x, targetPoint.y, targetPoint.z, spec.arcHeight(),
                    s, nextS, spec.hitRadius(), ground, gp, sp, hitScratch, posScratch, stepOut);
            path.add(stepOut.x, stepOut.y, stepOut.z);
            if (stepOut.outcome != BallisticMotionMath.Outcome.CONTINUE) {
                path.blocked = stepOut.outcome != BallisticMotionMath.Outcome.EXPIRED;
                return;
            }
            x = stepOut.x; y = stepOut.y; z = stepOut.z;
            s = nextS;
        }
        path.truncated = s < 1.0 - 1.0e-9;
    }

    public static BallisticMotionMath.SegmentSweepProbe segmentProbe(
            Level level, Entity caster, boolean exactFaces, TargetFilter filter
    ) {
        return segmentProbe(level, caster, caster != null ? caster.getUUID() : null, null, exactFaces, filter);
    }

    public static BallisticMotionMath.SegmentSweepProbe segmentProbe(
            Level level, Entity caster, UUID casterUuid, java.util.function.Predicate<UUID> excludeUuid,
            boolean exactFaces, TargetFilter filter
    ) {
        return new BallisticMotionMath.SegmentSweepProbe() {
            @Override
            public boolean isLoaded(double x, double y, double z) {
                return level.isLoaded(BlockPos.containing(x, y, z));
            }

            @Override
            public void sweep(double x0, double y0, double z0, double x1, double y1, double z1,
                              double hitRadius, ProjectileKinematics.ProbeHit out) {
                sweepProjectile(level, caster, casterUuid, excludeUuid, new Vec3(x0, y0, z0), new Vec3(x1, y1, z1),
                        hitRadius, out, false, exactFaces, filter);
            }
        };
    }

    public static double terrainFollowLaunchY(
            Level level, double x, double feetY, double z, GroundAlignmentSpec ground, BlockPos.MutableBlockPos scratch
    ) {
        double hover = ground != null ? ground.hoverHeight() : DEFAULT_HOVER_HEIGHT;
        double stepUp = ground != null ? ground.stepUp() : DEFAULT_STEP_UP;
        double maxDrop = ground != null ? ground.maxDrop() : DEFAULT_MAX_DROP;
        double y = feetY + hover;
        double surface = sampleTerrainSurfaceY(level, x, y, z, stepUp, maxDrop, scratch);
        return Double.isFinite(surface) ? surface + hover : y;
    }

    public static boolean advanceTerrainFollowStep(
            Level level, double x, double y, double z, Vec3 direction, double step,
            double radius, GroundAlignmentSpec ground, OrbSweep sweep
    ) {
        double hover = ground != null ? ground.hoverHeight() : DEFAULT_HOVER_HEIGHT;
        double stepUp = ground != null ? ground.stepUp() : DEFAULT_STEP_UP;
        double maxDrop = ground != null ? ground.maxDrop() : DEFAULT_MAX_DROP;
        double nextX = x + direction.x * step;
        double nextZ = z + direction.z * step;
        double surface = sampleTerrainSurfaceY(level, nextX, y, nextZ, stepUp, maxDrop, sweep.block);
        double nextY = Double.isFinite(surface) ? surface + hover : y;
        if (nextY > y + 1.0e-6) {
            return sweep.move(level, x, y, z, x, nextY, z, radius)
                    && sweep.move(level, x, nextY, z, nextX, nextY, nextZ, radius);
        }
        if (!sweep.move(level, x, y, z, nextX, y, nextZ, radius)) return false;
        if (nextY < y - 1.0e-6) {
            sweep.move(level, nextX, y, nextZ, nextX, nextY, nextZ, radius);
        }
        return true;
    }

    public static final class OrbPath {
        private static final int MAX_STEPS = 256;
        private final double[] coordinates = new double[(MAX_STEPS + 1) * 3];
        private int count;
        private int steps;
        private boolean blocked;
        private boolean truncated;

        public void clear() {
            count = 0;
            steps = 0;
            blocked = false;
            truncated = false;
        }

        public void copyFrom(OrbPath prior) {
            count = prior.count;
            steps = prior.steps;
            blocked = prior.blocked;
            truncated = prior.truncated;
            System.arraycopy(prior.coordinates, 0, coordinates, 0, count * 3);
        }

        private void add(double x, double y, double z) {
            int point = count;
            if (count >= 2) {
                double ax = x(count - 1) - x(count - 2);
                double ay = y(count - 1) - y(count - 2);
                double az = z(count - 1) - z(count - 2);
                double bx = x - x(count - 1);
                double by = y - y(count - 1);
                double bz = z - z(count - 1);
                double cross = Math.abs(ay * bz - az * by) + Math.abs(az * bx - ax * bz) + Math.abs(ax * by - ay * bx);
                if (cross < 1.0e-8 && ax * bx + ay * by + az * bz >= 0) point--;
            }
            int k = point * 3;
            coordinates[k] = x;
            coordinates[k + 1] = y;
            coordinates[k + 2] = z;
            count = point + 1;
            steps++;
        }

        public int count() { return count; }
        public boolean blocked() { return blocked; }
        /** A ballistic prefix used up 256 samples (including the origin) before a terminal outcome. */
        public boolean truncated() { return truncated; }
        public double x(int i) { return coordinates[i * 3]; }
        public double y(int i) { return coordinates[i * 3 + 1]; }
        public double z(int i) { return coordinates[i * 3 + 2]; }
    }

    public static final class OrbSweep implements Shapes.DoubleLineConsumer {
        private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
        private double originX, originY, originZ, dx, dy, dz, radius, hit;
        public double x, y, z;

        private boolean move(Level level, double x0, double y0, double z0, double x1, double y1, double z1, double r) {
            originX = x0;
            originY = y0;
            originZ = z0;
            dx = x1 - x0;
            dy = y1 - y0;
            dz = z1 - z0;
            radius = r;
            hit = Double.POSITIVE_INFINITY;
            int maxX = (int) Math.floor(Math.max(x0, x1) + r);
            int maxY = Math.min(level.getMaxY() - 1, (int) Math.floor(Math.max(y0, y1) + r));
            int maxZ = (int) Math.floor(Math.max(z0, z1) + r);
            for (int bx = (int) Math.floor(Math.min(x0, x1) - r); bx <= maxX && hit > 0; bx++) {
                for (int bz = (int) Math.floor(Math.min(z0, z1) - r); bz <= maxZ && hit > 0; bz++) {
                    if (!level.isLoaded(block.set(bx, (int) Math.floor(y0), bz))) continue;
                    // Some collision shapes, such as fences, extend above their own block.
                    for (int by = Math.max(level.getMinY(), (int) Math.floor(Math.min(y0, y1) - r) - 1); by <= maxY && hit > 0; by++) {
                        block.set(bx, by, bz);
                        level.getBlockState(block).getCollisionShape(level, block).forAllBoxes(this);
                    }
                }
            }
            double fraction = Math.min(1.0, hit);
            x = x0 + dx * fraction;
            y = y0 + dy * fraction;
            z = z0 + dz * fraction;
            return !Double.isFinite(hit);
        }

        @Override
        public void consume(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            hit = Math.min(hit, SweptSphere.firstHit(originX, originY, originZ, dx, dy, dz, radius,
                    minX + block.getX(), minY + block.getY(), minZ + block.getZ(),
                    maxX + block.getX(), maxY + block.getY(), maxZ + block.getZ()));
        }
    }
    private static final class LevelColumnProbe implements TerrainColumnSearch.ColumnProbe {
        Level level;
        BlockPos.MutableBlockPos scratchPos;
        int refBlockY;

        @Override public int minY() { return level.getMinY(); }
        @Override public int maxY() { return level.getMaxY(); }

        @Override
        public boolean isLoaded(int blockX, int blockZ) {
            return level.isLoaded(scratchPos.set(blockX, refBlockY, blockZ));
        }

        @Override
        public double collisionTopOffset(int bx, int by, int bz, double fx, double fz) {
            return TerrainColumnSearch.levelCollisionTopOffset(level, bx, by, bz, fx, fz, scratchPos);
        }
    }

    private static final ThreadLocal<LevelColumnProbe> COLUMN_PROBE = ThreadLocal.withInitial(LevelColumnProbe::new);

    public static double sampleTerrainSurfaceY(
            Level level, double worldX, double refY, double worldZ,
            double stepUp, double maxDrop, BlockPos.MutableBlockPos scratchPos
    ) {
        if (level == null || !Double.isFinite(worldX) || !Double.isFinite(refY) || !Double.isFinite(worldZ)) {
            return Double.NaN;
        }
        LevelColumnProbe probe = COLUMN_PROBE.get();
        probe.level = level;
        probe.scratchPos = scratchPos;
        probe.refBlockY = (int) Math.floor(refY);
        try {
            return TerrainColumnSearch.probeSurfaceY(probe, worldX, refY, worldZ, stepUp, maxDrop, null);
        } finally {
            probe.level = null;
            probe.scratchPos = null;
        }
    }

    public static void sweepProjectile(Level level, Entity caster, Vec3 from, Vec3 to,
                                       double radius, ProjectileKinematics.ProbeHit out) {
        sweepProjectile(level, caster, from, to, radius, out, false, false, TargetFilter.DEFAULT);
    }

    public static void sweepProjectile(Level level, Entity caster, Vec3 from, Vec3 to,
                                       double radius, ProjectileKinematics.ProbeHit out, boolean blocksOnly,
                                       boolean exactFaces) {
        sweepProjectile(level, caster, from, to, radius, out, blocksOnly, exactFaces, TargetFilter.DEFAULT);
    }

    public static void sweepProjectile(Level level, Entity caster, Vec3 from, Vec3 to,
                                       double radius, ProjectileKinematics.ProbeHit out, boolean blocksOnly,
                                       boolean exactFaces, TargetFilter filter) {
        sweepProjectile(level, caster, caster != null ? caster.getUUID() : null, null,
                from, to, radius, out, blocksOnly, exactFaces, filter);
    }

    public static void sweepProjectile(Level level, Entity caster, UUID casterUuid,
                                       java.util.function.Predicate<UUID> excludeUuid, Vec3 from, Vec3 to,
                                       double radius, ProjectileKinematics.ProbeHit out, boolean blocksOnly,
                                       boolean exactFaces, TargetFilter filter) {
        out.clear();
        double bestDistSq = Double.POSITIVE_INFINITY;
        double total = Math.max(1.0e-9, from.distanceTo(to));
        Vec3 sweepEnd = to;
        if (exactFaces) {
            var sweep = BlockSurfaceSweep.current();
            var h = sweep.contact;
            if (sweep.sweep(level, from.x, from.y, from.z, to.x, to.y, to.z, h)) {
                Vec3 p = from.lerp(to, h.fraction);
                // Exactly on the face, even if interpolation rounded into the block.
                sweepEnd = h.inside ? p : new Vec3(h.nx != 0 ? h.plane : p.x, h.ny != 0 ? h.plane : p.y,
                        h.nz != 0 ? h.plane : p.z);
                setHit(out, sweepEnd, from, total, true, -1);
                out.t = h.fraction;
                out.insideBlock = h.inside;
                out.nx = h.nx; out.ny = h.ny; out.nz = h.nz;
            }
        } else {
            BlockHitResult block = clipBlocks(level, from, to);
            if (block.getType() != HitResult.Type.MISS) {
                sweepEnd = block.getLocation();
                setHit(out, sweepEnd, from, total, true, -1);
                var face = block.getDirection();
                out.nx = face.getStepX(); out.ny = face.getStepY(); out.nz = face.getStepZ();
            }
        }
        if (out.hit) {
            bestDistSq = from.distanceToSqr(sweepEnd);
        }

        if (blocksOnly) return;
        boolean trackReentry = out.tracksReentry();
        TargetFilter effectiveFilter = filter != null ? filter : TargetFilter.DEFAULT;
        Entity boxExclude = effectiveFilter.allowsSelf() ? null : caster;
        UUID effectiveCasterUuid = casterUuid != null ? casterUuid : (caster != null ? caster.getUUID() : null);
        var candidates = level.getEntities(boxExclude, new AABB(from, sweepEnd).inflate(radius + 0.35),
                candidate -> (excludeUuid == null || !excludeUuid.test(candidate.getUUID()))
                        && canTarget(caster, effectiveCasterUuid, candidate, effectiveFilter));
        for (Entity candidate : candidates) {
            var bounds = candidate.getBoundingBox().inflate(radius);
            // Touching either face is still contact when two consecutive segments meet or reverse there.
            boolean startsInside = trackReentry ? bounds.distanceToSqr(from) == 0 : bounds.contains(from);
            boolean endsInside = trackReentry && bounds.distanceToSqr(sweepEnd) == 0;
            Vec3 point = startsInside ? from : bounds.clip(from, sweepEnd).orElse(endsInside ? sweepEnd : null);
            if (point == null) continue;
            double distSq = from.distanceToSqr(point);
            if (distSq >= bestDistSq) continue;
            if (out.pierceEntity(candidate.getId(), point.x, point.y, point.z, startsInside, endsInside)) continue;
            bestDistSq = distSq;
            setHit(out, point, from, total, false, candidate.getId());
            out.nx = out.nz = 0.0;
            out.ny = 1.0;
        }
    }

    private static void setHit(ProjectileKinematics.ProbeHit out, Vec3 point, Vec3 from,
                               double length, boolean block, int entityId) {
        out.hit = true;
        out.isBlock = block;
        out.entityId = entityId;
        out.x = point.x;
        out.y = point.y;
        out.z = point.z;
        out.t = Math.clamp(from.distanceTo(point) / length, 0.0, 1.0);
    }
}
