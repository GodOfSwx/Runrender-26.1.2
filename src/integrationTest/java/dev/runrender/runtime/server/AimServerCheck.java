package dev.runrender.runtime.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import com.mojang.logging.LogUtils;
import dev.runrender.runtime.SkillAimQueries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = "runrender")
public final class AimServerCheck {
    private static final Path SHARED = Path.of("..").toAbsolutePath().normalize();
    private static final String[] SKILLS = { "projectile", "wall", "sweep", "pull", "beam" };
    private static final Field STAGES = field(EngineServerState.class, "activeStages");
    private static int joinedTicks, phaseAt;
    private static int phase;
    private static boolean wallCast;
    private static float wallHealth;
    private static LivingEntity victim;
    private static boolean sweepCast;
    private static float sweepHealth;
    private static boolean pullSelected;
    private static boolean pullCast;
    private static boolean dimensionRequested;
    private static List<LivingEntity> pierceTargets;
    private static LivingEntity reentryTarget;
    private static float healthAfterFirstPierce;

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) throws Exception {
        var server = event.getServer();
        if (!server.isDedicatedServer()) return;
        var caster = server.getPlayerList().getPlayerByName("AimCaster");
        if (caster == null) return;
        if (++joinedTicks > 1800) {
            LogUtils.getLogger().error("AIM_SERVER_FAIL timeout phase={}", phase);
            server.halt(false);
            return;
        }
        if (joinedTicks == 1) {
            command(server, "fill -16 100 -12 16 100 28 minecraft:smooth_stone");
            command(server, "tp AimCaster 0.5 101 0.5 0 0");
            command(server, "time set noon");
            command(server, "weather clear");
            command(server, "fill -2 101 1 2 103 1 minecraft:stone");
            command(server, "summon minecraft:husk 0.5 101 2.45 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:[\"aimcheck\"]}");
            victim = caster.level().getEntitiesOfClass(LivingEntity.class,
                    new AABB(-3, 99, -3, 5, 106, 12), entity -> entity.getType() == net.minecraft.world.entity.EntityType.HUSK).getFirst();
            phaseAt = joinedTicks + 68;
        }
        // The earlier projectile-preview check requires an empty client playback list.
        if (phase == 3 && joinedTicks == phaseAt - 28) {
            command(server, "tp AimCaster 8.5 101 0.5 0 0");
            command(server, "fill 8 101 6 8 104 6 minecraft:stone");
            for (double z : new double[]{1.5, 3.5, 8.5}) {
                command(server, "summon minecraft:husk 8.5 101 " + z + " {NoAI:1b,Silent:1b,PersistenceRequired:1b}");
            }
            pierceTargets = caster.level().getEntitiesOfClass(LivingEntity.class, new AABB(8, 100, 1, 9, 105, 10),
                    entity -> entity.getType() == net.minecraft.world.entity.EntityType.HUSK);
            var skill = SkillCatalog.get("aimcheck:piercing");
            var previewHit = new dev.runrender.engine.rules.ProjectileKinematics.ProbeHit();
            SkillAimQueries.previewProjectile(caster.level(), caster, caster.getEyePosition(), caster.getLookAngle(),
                    skill.toAimPreviewSpec(), previewHit);
            if (!previewHit.isBlock || Math.abs(previewHit.z - 6) > 1e-6 || pierceTargets.size() != 3
                    || !EngineServerRuntime.castDirect(caster, skill, 0)) {
                throw new IllegalStateException("Piercing preview or launch failed");
            }
            reentryTarget = pierceTargets.stream().filter(target -> target.getZ() < 2).findFirst().orElseThrow();
            healthAfterFirstPierce = reentryTarget.getHealth();
            if (healthAfterFirstPierce >= reentryTarget.getMaxHealth() || reentryTarget.invulnerableTime <= 10) {
                throw new IllegalStateException("Expected the muzzle hit to start the normal hurt cooldown");
            }
            // Move the same target into the path ahead before the first flight tick.
            reentryTarget.setPos(8.5, 101, 4.5);
            command(server, "tp AimCaster 0.5 101 0.5 0 0");
        }
        if (phase == 3 && joinedTicks == phaseAt - 20) {
            if (reentryTarget.getHealth() >= healthAfterFirstPierce) {
                throw new IllegalStateException("Same projectile did not damage the re-entered target during hurt cooldown");
            }
            LogUtils.getLogger().info("AIM_REENTRY pass=true firstHealth={} returnHealth={}",
                    healthAfterFirstPierce, reentryTarget.getHealth());
            for (var target : pierceTargets) {
                boolean damaged = target.getHealth() < target.getMaxHealth();
                if (damaged != (target.getZ() < 6)) throw new IllegalStateException("Piercing contact mismatch at " + target.position());
                target.discard();
            }
            LogUtils.getLogger().info("AIM_PIERCING pass=true muzzle=true flight=true blockedBehindWall=true");
        }
        if (phase < SKILLS.length - 1 && joinedTicks >= phaseAt) {
            if (!EngineServerRuntime.selectSkill(caster, "aimcheck:" + SKILLS[phase])) {
                throw new IllegalStateException("Missing aim fixture " + SKILLS[phase]);
            }
            phaseAt = joinedTicks + 32;
            phase++;
        }
        if (phase == 2 && !wallCast && joinedTicks >= phaseAt - 12) {
            command(server, "tp AimCaster 0.5 101 0.5 0 0");
            EngineServerRuntime.setLockTarget(caster, victim.getId());
            if (locked(caster)) throw new IllegalStateException("Accepted a lock through a wall");
            LogUtils.getLogger().info("AIM_OCCLUDED_LOCK_REJECTED pass=true");
            wallHealth = victim.getHealth();
            var wall = SkillCatalog.get("aimcheck:wall");
            var eyes = caster.getEyePosition();
            var beam = (dev.runrender.engine.model.SkillMotionSpec.CasterAttached) wall.entryStage().motion();
            var hit = SkillAimQueries.traceBeam(caster.level(), eyes, caster.getLookAngle(), beam.launchForwardOffset(), beam.range());
            if (SkillAimQueries.beamLength(eyes, hit, beam.launchForwardOffset(), beam.range()) != 0) {
                throw new IllegalStateException("Expected beam to be blocked before its muzzle: eyes=" + eyes
                        + ", look=" + caster.getLookAngle() + ", impact=" + hit.getLocation() + ", offset=" + beam.launchForwardOffset());
            }
            if (!EngineServerRuntime.castDirect(caster, wall, 0)) {
                throw new IllegalStateException("Blocked beam fixture cannot cast");
            }
            wallCast = true;
        }
        if (phase == 3 && joinedTicks == phaseAt - 31) {
            if (wallHealth != victim.getHealth()) throw new IllegalStateException("Beam hit through wall before its muzzle");
            LogUtils.getLogger().info("AIM_BLOCKED_BEAM pass=true hp={}", wallHealth);
            command(server, "fill -2 101 1 2 103 1 minecraft:air");
            command(server, "tp @e[type=minecraft:husk,sort=nearest,limit=1] 2.2 101 7.5");
            if (!SkillAimQueries.hasLineOfSight(caster.level(), caster.getEyePosition(), victim.getBoundingBox().getCenter())) {
                throw new IllegalStateException("Outside-cone target must be visible");
            }
            caster.setYRot(20);
            EngineServerRuntime.setLockTarget(caster, victim.getId());
            caster.setYRot(0);
            if (locked(caster)) throw new IllegalStateException("Accepted an unobstructed target outside the selection cone");
            LogUtils.getLogger().info("AIM_OUTSIDE_CONE_REJECTED pass=true");
        }
        if (phase == 4 && joinedTicks >= phaseAt && !Files.exists(SHARED.resolve("ready-lock"))) {
            EngineServerRuntime.selectSkill(caster, "aimcheck:beam");
            Files.writeString(SHARED.resolve("ready-lock"), Integer.toString(victim.getId()));
        }
        if (EngineServerRuntime.activeBeamCount() > 0 && Files.exists(SHARED.resolve("ready-lock"))
                && !Files.exists(SHARED.resolve("late-beam"))) {
            Files.writeString(SHARED.resolve("late-beam"), "go");
        }
        if (Files.exists(SHARED.resolve("observer-pass")) && Files.exists(SHARED.resolve("caster-pass")) && !pullSelected) {
            EngineServerRuntime.selectSkill(caster, "aimcheck:pull");
            Files.writeString(SHARED.resolve("check-pull"), "go");
            pullSelected = true;
        }
        if (Files.exists(SHARED.resolve("pull-client")) && !pullCast) {
            if (!EngineServerRuntime.castDirect(caster, SkillCatalog.get("aimcheck:pull"), 0)) {
                throw new IllegalStateException("Pull fixture cannot cast");
            }
            var pull = ((List<?>) STAGES.get(EngineServerRuntime.state(server))).getLast();
            var type = pull.getClass();
            var impact = new Vec3(field(type, "posX").getDouble(pull), field(type, "posY").getDouble(pull),
                    field(type, "posZ").getDouble(pull));
            var point = Files.readString(SHARED.resolve("pull-client")).split(" ");
            var preview = new Vec3(Double.parseDouble(point[0]), Double.parseDouble(point[1]), Double.parseDouble(point[2]));
            var feet = victim.position();
            var expectedGround = new Vec3(feet.x, 101, feet.z);
            if (expectedGround.distanceTo(impact) > 1.0e-6 || preview.distanceTo(impact) > 1.0e-6) {
                throw new IllegalStateException("Pull mismatch: floor=" + expectedGround + ", server=" + impact + ", preview=" + preview);
            }
            LogUtils.getLogger().info("AIM_PULL_PARITY pass=true center={}", impact);
            EngineServerRuntime.setLockTarget(caster, -1);
            command(server, "tp AimCaster 0.5 101 0.5 -90 0");
            Files.writeString(SHARED.resolve("check-free"), "go");
            pullCast = true;
        }
        if (Files.exists(SHARED.resolve("free-client")) && !sweepCast) {
            command(server, "tp AimCaster 0.5 101 0.5 0 0");
            sweepHealth = victim.getHealth();
            EngineServerRuntime.selectSkill(caster, "aimcheck:sweep");
            EngineServerRuntime.setLockTarget(caster, victim.getId());
            if (!locked(caster)) throw new IllegalStateException("Could not reacquire target for the sweep");
            if (!EngineServerRuntime.castDirect(caster, SkillCatalog.get("aimcheck:sweep"), 0)) {
                throw new IllegalStateException("Sweep fixture cannot cast");
            }
            command(server, "tp AimCaster 0.5 101 0.5 180 0");
            sweepCast = true;
            phaseAt = joinedTicks + 14;
        }
        if (sweepCast && !dimensionRequested && joinedTicks >= phaseAt) {
            if (!(victim.getHealth() < sweepHealth)) throw new IllegalStateException("Sweep direction was not retained");
            LogUtils.getLogger().info("AIM_DELAYED_SWEEP pass=true before={} after={}", sweepHealth, victim.getHealth());
            if (!locked(caster)) throw new IllegalStateException("Expected to have a lock before changing dimension");
            command(server, "execute in minecraft:the_nether run tp AimCaster 0.5 80 0.5");
            dimensionRequested = true;
        }
        if (dimensionRequested && caster.level().dimension().equals(Level.NETHER)) {
            if (locked(caster)) throw new IllegalStateException("Lock survived the dimension change");
            LogUtils.getLogger().info("AIM_DIMENSION_CLEARS_LOCK pass=true");
            Files.writeString(SHARED.resolve("server-pass"), "ok");
            server.halt(false);
        }
    }

    private static Field field(Class<?> type, String name) {
        try {
            var field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static boolean locked(ServerPlayer player) {
        return EngineServerRuntime.state(player.level().getServer()).lockedTargets.containsKey(player.getUUID());
    }

    private static void command(MinecraftServer server, String value) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), value);
    }
}



