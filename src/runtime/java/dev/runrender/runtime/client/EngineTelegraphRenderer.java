package dev.runrender.runtime.client;

import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.rules.BallisticMotionMath;
import dev.runrender.engine.rules.NormalWallFrame;
import dev.runrender.engine.rules.ProjectileKinematics;
import dev.runrender.engine.rules.TelegraphMath;
import dev.runrender.model.Orientation;
import dev.runrender.runtime.SkillAimQueries;
import dev.runrender.runtime.api.CastOriginResolver;
import dev.runrender.runtime.api.EntityVfxFit;
import dev.runrender.simulation.TerrainSample;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;

/** Predicts on client ticks and reuses the same world-space geometry on render frames. */
final class EngineTelegraphRenderer {
    private static final int SEGMENTS = 24;
    private static final int AIM_COLOR = 0xC45CF6DF;
    private static final int LOCK_COLOR = 0xF2FFCC73;
    private static final double SURFACE_LIFT = 0.025;

    private static final VfxGeometry GEOMETRY = new VfxGeometry(0L);
    private static final ProjectileKinematics.ProbeHit HIT = new ProjectileKinematics.ProbeHit();
    private static final ProjectileKinematics.ProbeHit CAST_ORIGIN_HIT = new ProjectileKinematics.ProbeHit();
    private static final LevelTerrainSampler TERRAIN = new LevelTerrainSampler();
    private static final TerrainSample TERRAIN_SAMPLE = new TerrainSample();
    private static final double[] AIM = new double[3];
    private static final SkillAimQueries.OrbSweep ORB_SWEEP = new SkillAimQueries.OrbSweep();
    private static final BallisticMotionMath.StepResult BALLISTIC_STEP = new BallisticMotionMath.StepResult();
    private static final BlockPos.MutableBlockPos GROUND_POS = new BlockPos.MutableBlockPos();
    private static final double[] OUTLINE_XZ = new double[(SEGMENTS + 1) * 2];
    private static final double[] RING_BASIS = new double[9];
    private static final double[] GROUND_BASIS = {1, 0, 0, 0, 0, 1, 0, -1, 0};
    private static final Vector4f CLIP_POINT = new Vector4f();

    private static AimFrame previous = new AimFrame();
    private static AimFrame current = new AimFrame();
    private static ClientLevel world;
    private static LivingEntity labelTarget;
    private static Component targetName;
    private static boolean reticleVisible;
    private static float reticleX, reticleY;
    private static AimPreviewSpec cachedOriginSpec;
    private static int cachedOrigTargetId = -2;
    private static double cachedOrigEyeX, cachedOrigEyeY, cachedOrigEyeZ;
    private static double cachedOrigAimX, cachedOrigAimY, cachedOrigAimZ;
    private static Vec3 cachedOrigMuzzle = Vec3.ZERO;
    private static Vec3 cachedOrigAimDir = Vec3.ZERO;

    private EngineTelegraphRenderer() {}

    static void clear() {
        world = null;
        previous.spec = current.spec = null;
        labelTarget = null;
        targetName = null;
        reticleVisible = false;
        cachedOriginSpec = null;
        cachedOrigTargetId = -2;
    }

    private static void resolveCachedOriginAndDir(
            Minecraft game, AimPreviewSpec spec, Vec3 eyes, Vec3 aim, LivingEntity target
    ) {
        int targetId = target == null ? -1 : target.getId();
        if (spec == cachedOriginSpec && targetId == cachedOrigTargetId
                && (game.level.getGameTime() & 3) != 0) {
            double de = (eyes.x - cachedOrigEyeX) * (eyes.x - cachedOrigEyeX)
                    + (eyes.y - cachedOrigEyeY) * (eyes.y - cachedOrigEyeY)
                    + (eyes.z - cachedOrigEyeZ) * (eyes.z - cachedOrigEyeZ);
            double da = (aim.x - cachedOrigAimX) * (aim.x - cachedOrigAimX)
                    + (aim.y - cachedOrigAimY) * (aim.y - cachedOrigAimY)
                    + (aim.z - cachedOrigAimZ) * (aim.z - cachedOrigAimZ);
            if (de <= 0.0025 && da <= 0.0004) {
                return;
            }
        }
        Vec3 muzzle = CastOriginResolver.resolveSafeWorldOrigin(game.level, game.player, spec.castOrigin(), aim);
        Vec3 aimPoint = CastOriginResolver.resolveAimTargetPoint(game.level, game.player, eyes, aim,
                spec.range() + spec.castOrigin().forwardOffset(), spec.targetFilter(), target, CAST_ORIGIN_HIT);
        Vec3 launchAim = CastOriginResolver.convergeDirection(muzzle, aimPoint, aim);
        cachedOriginSpec = spec;
        cachedOrigTargetId = targetId;
        cachedOrigEyeX = eyes.x; cachedOrigEyeY = eyes.y; cachedOrigEyeZ = eyes.z;
        cachedOrigAimX = aim.x; cachedOrigAimY = aim.y; cachedOrigAimZ = aim.z;
        cachedOrigMuzzle = muzzle;
        cachedOrigAimDir = launchAim;
    }

    private static boolean canDisplay(Minecraft game) {
        return game.player != null && game.level != null && game.player.isAlive() && !game.player.isSpectator()
                && !game.options.hideGui && game.screen == null;
    }

    static void tick(Minecraft game) {
        if (world != game.level) {
            clear();
            world = game.level;
        }
        if (!canDisplay(game)) {
            previous.spec = current.spec = null;
            return;
        }
        AimPreviewSpec spec = EngineClientState.activePreview();
        LivingEntity target = TargetLockController.updateAndGetActiveTarget(game, spec);
        if (target != labelTarget) {
            labelTarget = target;
            targetName = target == null ? null : target.getDisplayName();
        }

        var swap = previous;
        previous = current;
        current = swap;
        current.spec = null;
        if (spec == null || (!EngineClientState.alwaysPreview() && !EngineClientState.current().charging())) return;
        long sample = VfxPerfMonitor.beginSample();
        try {
            var player = game.player;
            Vec3 eyes = player.getEyePosition();
            Vec3 look = player.getLookAngle();
            target = TargetLockController.targetForPreview(game, spec, eyes, target);
            Vec3 aim = SkillAimQueries.resolveAim(eyes, look, target, AIM);
            current.spec = spec;
            current.target = target == null ? -1 : target.getId();
            current.blocked = false;
            current.hitEntity = -1;
            current.outlinePoints = 0;
            current.nx = current.nz = 0;
            current.ny = 1;
            switch (spec.trajectory()) {
                case STRAIGHT -> {
                    Vec3 muzzle;
                    Vec3 end;
                    boolean plain = spec.castOrigin().isPlainEyeForward();
                    if (plain) {
                        muzzle = eyes.add(aim.scale(spec.forwardOffset()));
                        end = SkillAimQueries.previewProjectile(game.level, player, eyes, aim, spec, HIT,
                                spec.maxBounces() > 0 ? current.orb : null);
                        boolean beforeMuzzle = HIT.hit && eyes.distanceToSqr(end) <= spec.forwardOffset() * spec.forwardOffset();
                        current.line(beforeMuzzle ? eyes : muzzle, end);
                    } else {
                        resolveCachedOriginAndDir(game, spec, eyes, aim, target);
                        end = SkillAimQueries.previewProjectileFromMuzzle(game.level, player, eyes,
                                cachedOrigMuzzle, cachedOrigAimDir, spec, HIT,
                                spec.maxBounces() > 0 ? current.orb : null);
                        current.line(cachedOrigMuzzle, end);
                    }
                    current.blocked = HIT.hit;
                    current.hitEntity = HIT.entityId;
                    current.nx = HIT.nx;
                    current.ny = HIT.ny;
                    current.nz = HIT.nz;
                }
                case GRAVITY -> {
                    Vec3 muzzle = spec.castOrigin().isPlainEyeForward()
                            ? eyes.add(aim.scale(spec.forwardOffset()))
                            : CastOriginResolver.resolveSafeWorldOrigin(game.level, player, spec.castOrigin(), aim);
                    SkillAimQueries.previewGravityPath(game.level, player, muzzle, aim, spec,
                            GROUND_POS, HIT, BALLISTIC_STEP, current.orb);
                    int n = current.orb.count();
                    Vec3 end = n > 0 ? new Vec3(current.orb.x(n - 1), current.orb.y(n - 1), current.orb.z(n - 1)) : muzzle;
                    current.line(muzzle, end);
                    current.blocked = current.orb.blocked();
                }
                case ARC -> {
                    Vec3 muzzle = spec.castOrigin().isPlainEyeForward()
                            ? eyes.add(aim.scale(spec.forwardOffset()))
                            : CastOriginResolver.resolveSafeWorldOrigin(game.level, player, spec.castOrigin(), aim);
                    Vec3 aimTarget = SkillAimQueries.pullCenter(game.level, eyes, aim, spec.range(),
                            spec.snapDownRange(), target).add(0.0, spec.hoverHeight(), 0.0);
                    SkillAimQueries.previewArcPath(game.level, player, muzzle, aimTarget, spec,
                            GROUND_POS, HIT, BALLISTIC_STEP, current.orb);
                    int n = current.orb.count();
                    Vec3 end = n > 0 ? new Vec3(current.orb.x(n - 1), current.orb.y(n - 1), current.orb.z(n - 1)) : muzzle;
                    current.line(muzzle, end);
                    current.blocked = current.orb.blocked();
                }
                case TERRAIN_FOLLOW -> {
                    current.caster = player.position();
                    current.direction = SkillAimQueries.horizontalAim(aim, Math.toRadians(player.getYRot()));
                    if (spec == previous.spec && current.caster.equals(previous.caster)
                            && current.direction.equals(previous.direction) && (game.level.getGameTime() & 3) != 0) {
                        current.orb.copyFrom(previous.orb);
                    } else {
                        SkillAimQueries.previewTerrainFollow(game.level, current.caster, current.direction, 0,
                                spec, ORB_SWEEP, current.orb);
                    }
                }
                case BEAM_RAY -> {
                    if (spec.castOrigin().isPlainEyeForward()) {
                        var hit = SkillAimQueries.traceBeam(game.level, eyes, aim, spec.forwardOffset(), spec.range());
                        double length = SkillAimQueries.beamLength(eyes, hit, spec.forwardOffset(), spec.range());
                        current.line(length == 0 ? eyes : eyes.add(aim.scale(spec.forwardOffset())), hit.getLocation());
                        current.blocked = hit.getType() != HitResult.Type.MISS;
                        current.nx = aim.x;
                        current.ny = aim.y;
                        current.nz = aim.z;
                    } else {
                        resolveCachedOriginAndDir(game, spec, eyes, aim, target);
                        Vec3 muzzle = cachedOrigMuzzle;
                        Vec3 beamDir = cachedOrigAimDir;
                        var hit = SkillAimQueries.clipBlocks(game.level, muzzle, muzzle.add(beamDir.scale(spec.range())));
                        Vec3 hitLoc = hit.getType() == HitResult.Type.MISS ? muzzle.add(beamDir.scale(spec.range())) : hit.getLocation();
                        current.line(muzzle, hitLoc);
                        current.blocked = hit.getType() != HitResult.Type.MISS;
                        current.nx = beamDir.x;
                        current.ny = beamDir.y;
                        current.nz = beamDir.z;
                    }
                }
                case CONE -> {
                    Vec3 forward = SkillAimQueries.horizontalAim(aim, Math.toRadians(player.getYRot()));
                    Vec3 center = player.position();
                    current.line(center, center);
                    TelegraphMath.sampleHorizontalArc(center.x, center.z, forward.x, forward.z,
                            spec.range(), spec.halfAngleDeg(), SEGMENTS, OUTLINE_XZ);
                    sampleGroundOutline(game.level, center.y);
                }
                case CIRCLE -> {
                    Vec3 center = SkillAimQueries.pullCenter(game.level, eyes, aim, spec.range(), spec.snapDownRange(), target);
                    current.line(center, center);
                    TelegraphMath.sampleHorizontalCircle(center.x, center.z, spec.areaRadius(), SEGMENTS, OUTLINE_XZ);
                    sampleGroundOutline(game.level, center.y);
                }
                case WALL -> {
                    Vec3 forward = SkillAimQueries.horizontalAim(aim, Math.toRadians(player.getYRot()));
                    Vec3 center = SkillAimQueries.pullCenter(game.level, eyes, forward, spec.range(), spec.snapDownRange(), null);
                    double wallX = player.getX() + forward.x * spec.range();
                    double wallZ = player.getZ() + forward.z * spec.range();
                    boolean ground = TERRAIN.sampleMinecraft(game.level, wallX, center.y, wallZ, 1.2, 2.5, TERRAIN_SAMPLE);
                    double baseY = ground ? TERRAIN_SAMPLE.surfaceY : player.getY();
                    double nx = NormalWallFrame.normalizeNormalX(forward.x, forward.z);
                    double nz = NormalWallFrame.normalizeNormalZ(forward.x, forward.z);
                    current.x = wallX;
                    current.y = baseY + SURFACE_LIFT;
                    current.z = wallZ;
                    current.endX = wallX;
                    current.endY = baseY + SURFACE_LIFT;
                    current.endZ = wallZ;
                    current.nx = nx;
                    current.ny = 0.0;
                    current.nz = nz;
                }
                case TETHER -> {
                    Vec3 muzzle = spec.castOrigin().isPlainEyeForward()
                            ? eyes.add(aim.scale(spec.forwardOffset()))
                            : CastOriginResolver.resolveSafeWorldOrigin(game.level, player, spec.castOrigin(), aim);
                    Vec3 end = target != null
                            ? EntityVfxFit.frontSurfaceContact(muzzle, target)
                            : SkillAimQueries.previewProjectileFromMuzzle(game.level, player, eyes, muzzle, aim, spec, HIT, null);
                    current.line(muzzle, end);
                    current.hitEntity = target != null ? target.getId() : HIT.entityId;
                    current.nx = aim.x;
                    current.ny = aim.y;
                    current.nz = aim.z;
                }
            }
        } finally {
            VfxPerfMonitor.endTargetTick(sample);
        }
    }

    private static void sampleGroundOutline(ClientLevel level, double y) {
        current.outlinePoints = SEGMENTS + 1;
        for (int i = 0; i < current.outlinePoints; i++) {
            double x = OUTLINE_XZ[i * 2];
            double z = OUTLINE_XZ[i * 2 + 1];
            boolean ground = TERRAIN.sampleMinecraft(level, x, y, z, 0.65, 0.85, TERRAIN_SAMPLE);
            int off = i * 3;
            current.outline[off] = x;
            current.outline[off + 1] = (ground ? TERRAIN_SAMPLE.surfaceY : y) + SURFACE_LIFT;
            current.outline[off + 2] = z;
        }
    }

    static VfxGeometry extract(Minecraft game, CameraRenderState camera, float fraction, VfxFrameBudget frame) {
        reticleVisible = false;
        if (world != game.level || !canDisplay(game) || camera.pos == null) return null;
        var spec = EngineClientState.activePreview();
        LivingEntity target = TargetLockController.activeTarget(game, spec);
        boolean showAim = spec != null && spec == current.spec
                && (EngineClientState.alwaysPreview() || EngineClientState.current().charging());
        if (target == null && !showAim) return null;

        GEOMETRY.begin(camera, frame);
        if (showAim) drawAim(fraction);
        if (target != null) drawLock(target, camera, fraction);
        return GEOMETRY.count() > 0 ? GEOMETRY : null;
    }

    private static void drawAim(float fraction) {
        int color = (current.target >= 0 || current.hitEntity >= 0) ? LOCK_COLOR : AIM_COLOR;
        if (current.spec.trajectory() == AimPreviewSpec.PreviewTrajectory.TERRAIN_FOLLOW) {
            drawOrbPath(fraction, color);
            return;
        }
        // Avoid sweeping a stale endpoint across a wall as a hit appears or disappears.
        double alpha = current.canInterpolate(previous) ? fraction : 1.0;
        double x = lerp(previous.x, current.x, alpha);
        double y = lerp(previous.y, current.y, alpha);
        double z = lerp(previous.z, current.z, alpha);

        if (current.spec.trajectory() == AimPreviewSpec.PreviewTrajectory.WALL) {
            double cx = lerp(previous.x, current.x, alpha);
            double by = lerp(previous.y, current.y, alpha);
            double cz = lerp(previous.z, current.z, alpha);
            double nx = current.nx, nz = current.nz;
            double ax = -nz, az = nx;
            double hw = current.spec.wallWidth() * 0.5;
            double ht = Math.max(0.15, current.spec.areaRadius());
            double wh = Math.max(0.5, current.spec.wallHeight());
            double x0 = cx - ax * hw - nx * ht, z0 = cz - az * hw - nz * ht;
            double x1 = cx + ax * hw - nx * ht, z1 = cz + az * hw - nz * ht;
            double x2 = cx + ax * hw + nx * ht, z2 = cz + az * hw + nz * ht;
            double x3 = cx - ax * hw + nx * ht, z3 = cz - az * hw + nz * ht;
            drawLine(x0, by, z0, x1, by, z1, color);
            drawLine(x1, by, z1, x2, by, z2, color);
            drawLine(x2, by, z2, x3, by, z3, color);
            drawLine(x3, by, z3, x0, by, z0, color);
            drawLine(cx - ax * hw, by, cz - az * hw, cx - ax * hw, by + wh, cz - az * hw, color);
            drawLine(cx + ax * hw, by, cz + az * hw, cx + ax * hw, by + wh, cz + az * hw, color);
            drawLine(cx - ax * hw, by + wh, cz - az * hw, cx + ax * hw, by + wh, cz + az * hw, color);
            drawLine(cx, by, cz, cx + nx * 0.9, by, cz + nz * 0.9, color);
            return;
        }

        if (current.outlinePoints > 0) {
            GEOMETRY.beginStrip();
            for (int i = 0; i < current.outlinePoints; i++) {
                int off = i * 3;
                GEOMETRY.stripPoint(
                        lerp(previous.outline[off], current.outline[off], alpha),
                        lerp(previous.outline[off + 1], current.outline[off + 1], alpha),
                        lerp(previous.outline[off + 2], current.outline[off + 2], alpha), 0.033, color);
            }
            finishLine();
            if (current.spec.trajectory() == AimPreviewSpec.PreviewTrajectory.CONE) {
                drawSweepSide(x, y + SURFACE_LIFT, z, 0, alpha, color);
                drawSweepSide(x, y + SURFACE_LIFT, z, (current.outlinePoints - 1) * 3, alpha, color);
            } else {
                ClientTerrainEffects.appendTerrainTelegraphFill(GEOMETRY, world, x, y, z,
                        current.spec.areaRadius(), color, (color & 0xFFFFFF) | 0x22000000);
                GEOMETRY.radial(x, y + SURFACE_LIFT, z, 0.26, 0.26, 0.65, GROUND_BASIS, 0, color, false);
            }
            return;
        }

        double endX = lerp(previous.endX, current.endX, alpha);
        double endY = lerp(previous.endY, current.endY, alpha);
        double endZ = lerp(previous.endZ, current.endZ, alpha);
        boolean curvedPath = (current.spec.trajectory() == AimPreviewSpec.PreviewTrajectory.GRAVITY
                || current.spec.trajectory() == AimPreviewSpec.PreviewTrajectory.ARC
                || current.spec.maxBounces() > 0) && current.orb.count() > 1;
        if (curvedPath) {
            var route = current.orb;
            var prior = current.canInterpolate(previous) && previous.orb.count() == route.count() ? previous.orb : route;
            GEOMETRY.beginStrip();
            for (int i = 0; i < route.count(); i++) {
                GEOMETRY.stripPoint(lerp(prior.x(i), route.x(i), fraction), lerp(prior.y(i), route.y(i), fraction),
                        lerp(prior.z(i), route.z(i), fraction), 0.026, color);
            }
            finishLine();
        } else {
            drawLine(x, y, z, endX, endY, endZ, color);
        }
        double radius = switch (current.spec.trajectory()) {
            case BEAM_RAY, TETHER -> current.spec.hitRadius();
            default -> current.spec.areaRadius();
        };
        if (radius > 0.0 && !current.truncatedCurve()) {
            Orientation.fromForward(current.nx, current.ny, current.nz, RING_BASIS, 0);
            double offset = current.spec.trajectory() == AimPreviewSpec.PreviewTrajectory.BEAM_RAY
                    ? -SURFACE_LIFT : SURFACE_LIFT;
            GEOMETRY.radial(endX + current.nx * offset, endY + current.ny * offset, endZ + current.nz * offset,
                    radius * 2, radius * 2, 0.96, RING_BASIS, 0, color, false);
        }
    }

    private static void drawOrbPath(float fraction, int color) {
        var route = current.orb;
        if (route.count() == 0) return;
        boolean smooth = current.spec == previous.spec && current.target == previous.target
                && !route.blocked() && !previous.orb.blocked() && route.count() == previous.orb.count();
        var from = smooth ? previous.orb : route;
        double x = 0, y = 0, z = 0;
        GEOMETRY.beginStrip();
        for (int i = 0; i < route.count(); i++) {
            x = lerp(from.x(i), route.x(i), fraction);
            y = lerp(from.y(i), route.y(i), fraction);
            z = lerp(from.z(i), route.z(i), fraction);
            GEOMETRY.stripPoint(x, y, z, 0.026, color);
        }
        finishLine();
        GEOMETRY.radial(x, y + SURFACE_LIFT, z, 0.28, 0.28, 0.68, GROUND_BASIS, 0,
                route.blocked() ? 0xF2F08E65 : color, false);
    }

    private static void drawSweepSide(double x, double y, double z, int off, double alpha, int color) {
        drawLine(x, y, z,
                lerp(previous.outline[off], current.outline[off], alpha),
                lerp(previous.outline[off + 1], current.outline[off + 1], alpha),
                lerp(previous.outline[off + 2], current.outline[off + 2], alpha), color);
    }

    private static void drawLine(double x, double y, double z, double ex, double ey, double ez, int color) {
        if (Math.abs(x - ex) + Math.abs(y - ey) + Math.abs(z - ez) < 1e-6) return;
        GEOMETRY.beginStrip();
        GEOMETRY.stripPoint(x, y, z, 0.028, color);
        GEOMETRY.stripPoint(ex, ey, ez, 0.028, color);
        finishLine();
    }

    private static void finishLine() {
        GEOMETRY.ribbonQuads += GEOMETRY.finishTubeStrip(GEOMETRY.batch(null, false), 4);
    }

    private static void drawLock(LivingEntity target, CameraRenderState camera, float fraction) {
        double x = lerp(target.xOld, target.getX(), fraction);
        double y = lerp(target.yOld, target.getY(), fraction);
        double z = lerp(target.zOld, target.getZ(), fraction);
        double diameter = Math.max(0.85, target.getBbWidth() * 1.5);
        GEOMETRY.radial(x, y + SURFACE_LIFT, z, diameter, diameter, 0.92, GROUND_BASIS, 0, LOCK_COLOR, false);

        if (camera.viewRotationMatrix == null || camera.projectionMatrix == null) return;
        CLIP_POINT.set((float) (x - camera.pos.x), (float) (y + target.getBbHeight() * 0.5 - camera.pos.y),
                (float) (z - camera.pos.z), 1f);
        camera.viewRotationMatrix.transform(CLIP_POINT);
        camera.projectionMatrix.transform(CLIP_POINT);
        if (!(CLIP_POINT.w > 0.0f)) return;
        reticleX = CLIP_POINT.x / CLIP_POINT.w;
        reticleY = CLIP_POINT.y / CLIP_POINT.w;
        reticleVisible = Math.abs(reticleX) < 0.96 && Math.abs(reticleY) < 0.96;
    }

    static void drawReticle(GuiGraphicsExtractor g, Font font) {
        if (!reticleVisible) return;
        int x = Math.round((reticleX + 1) * 0.5f * g.guiWidth());
        int y = Math.round((1 - reticleY) * 0.5f * g.guiHeight());
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                int cx = x + sx * 10, cy = y + sy * 10;
                g.fill(Math.min(cx, cx - 5 * sx), cy, Math.max(cx, cx - 5 * sx) + 1, cy + 1, LOCK_COLOR);
                g.fill(cx, Math.min(cy, cy - 5 * sy), cx + 1, Math.max(cy, cy - 5 * sy) + 1, LOCK_COLOR);
            }
        }
        if (targetName != null) g.text(font, targetName, x - font.width(targetName) / 2, y + 14, LOCK_COLOR);
    }

    private static double lerp(double a, double b, double fraction) {
        return a + (b - a) * fraction;
    }

    private static final class AimFrame {
        final double[] outline = new double[(SEGMENTS + 1) * 3];
        final SkillAimQueries.OrbPath orb = new SkillAimQueries.OrbPath();
        Vec3 caster, direction;
        AimPreviewSpec spec;
        int target, hitEntity, outlinePoints;
        boolean blocked;
        double x, y, z, endX, endY, endZ, nx, ny, nz;

        void line(Vec3 from, Vec3 to) {
            x = from.x; y = from.y; z = from.z;
            endX = to.x; endY = to.y; endZ = to.z;
        }

        boolean truncatedCurve() {
            // Frames are reused and unrelated trajectories need not write the orb scratch.
            return spec != null && orb.truncated() && (spec.trajectory() == AimPreviewSpec.PreviewTrajectory.GRAVITY
                    || spec.trajectory() == AimPreviewSpec.PreviewTrajectory.ARC);
        }

        boolean canInterpolate(AimFrame prior) {
            return spec == prior.spec && target == prior.target && blocked == prior.blocked
                    && truncatedCurve() == prior.truncatedCurve()
                    && hitEntity == prior.hitEntity && outlinePoints == prior.outlinePoints
                    && (!blocked || nx * prior.nx + ny * prior.ny + nz * prior.nz > 0.98);
        }
    }
}
