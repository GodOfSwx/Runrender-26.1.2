package dev.runrender.runtime.server;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.model.StatusSpec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = "runrender")
public final class DynamicSpawnCountGameTest {
    @SubscribeEvent
    public static void register(RegisterEvent event) {
        Consumer<GameTestHelper> fn = DynamicSpawnCountGameTest::testDynamicSalvo;
        event.register(Registries.TEST_FUNCTION, Identifier.parse("runrender:dynamic_spawn_count"), () -> fn);
    }

    private static void testDynamicSalvo(GameTestHelper test) {
        var level = test.getLevel();
        GameplayUpgradesGameTest.forceArenaChunks(test);
        var caster = test.spawnWithNoFreeWill(EntityType.HUSK, 3, 58, 3);
        test.spawnWithNoFreeWill(EntityType.COW, 4, 58, 3);
        test.spawnWithNoFreeWill(EntityType.COW, 12, 58, 3); // Outside the configured radius.
        Vec3 origin = Vec3.atCenterOf(test.absolutePos(new BlockPos(3, 58, 3)));
        var state = new EngineServerState();
        long now = level.getGameTime();
        var status = new StatusSpec.Entry("test:focus", StatusSpec.EffectKind.MARK,
                40, 20, 0.0, 3, StatusSpec.StackRule.STACK_INTENSITY, "");
        state.status.apply(caster.getUUID(), caster.getUUID(), status, now);
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:salvo","stage":{
                  "motion":{"mode":"STATIONARY"},"cadence":{"mode":"PERIODIC","duration_ticks":20,"interval_ticks":10},
                  "max_active_per_server":4,
                  "spawn_pattern":{"mode":"STAGGERED_SALVO","count":"1 + charge_ratio * 2 + caster.stacks('test:focus') + nearby_targets","nearby_radius":2}
                },"vfx":{"asset":"runrender:arcane_lance"}}
                """);
        var context = StageContext.root(UUID.randomUUID(), 0.5, now);
        Vec3 forward = new Vec3(0, 0, 1);
        test.assertTrue(StageRunner.spawnExternalStage(state, level, caster, caster.getUUID(), skill, 0, context,
                origin, forward, null, 0, now), "dynamic salvo should launch");
        test.assertTrue(state.activeStages.size() == 1 && state.pendingSalvos.size() == 3,
                "one active, three reserved: charge, one status stack and one nearby eligible target");
        test.assertTrue(!StageRunner.spawnExternalStage(state, level, caster, caster.getUUID(), skill, 0, context,
                origin, forward, null, 0, now), "pending salvos must reserve capacity");
        testCrowdedCount(test, caster, state, now);
        test.succeed();
    }

    private static void testCrowdedCount(GameTestHelper test, LivingEntity caster, EngineServerState state, long now) {
        var skill = SkillJsonReader.parseSkill("""
                {"schema_version":2,"id":"test:crowded_fan","target_filter":{"mode":"HOSTILE_ONLY"},"stage":{
                  "motion":{"mode":"STRAIGHT","speed_per_tick":0.7,"max_range":15,"hit_radius":0.25},
                  "spawn_pattern":{"mode":"FAN","count":"1 + nearby_targets","nearby_radius":2}
                },"vfx":{"asset":"runrender:arcane_lance"}}
                """);
        var context = StageContext.root(UUID.randomUUID(), 1, now);
        var origin = Vec3.atCenterOf(test.absolutePos(new BlockPos(3, 58, 12)));
        // Keep all entities in one section so changing insertion order changes the query order.
        for (boolean hostileFirst : new boolean[]{false, true}) {
            var spawned = new ArrayList<LivingEntity>(65);
            try {
                if (hostileFirst) {
                    spawned.add(test.spawnWithNoFreeWill(EntityType.HUSK, 3, 58, 12));
                }
                for (int i = 0; i < 64; i++) {
                    spawned.add(test.spawnWithNoFreeWill(EntityType.COW, 3, 58, 12));
                }
                if (!hostileFirst) {
                    spawned.add(test.spawnWithNoFreeWill(EntityType.HUSK, 3, 58, 12));
                }
                var hostile = hostileFirst ? spawned.getFirst() : spawned.getLast();
                var resolved = SpawnCountResolver.resolve(state, test.getLevel(), caster, caster.getUUID(),
                        skill, skill.entryStage(), context, origin, null, 0, now);
                test.assertValueEqual(resolved.effectiveCount(), 2,
                        "The only hostile counts despite 64 cows; hostileFirst=" + hostileFirst);
                var excluded = SpawnCountResolver.resolve(state, test.getLevel(), caster, caster.getUUID(),
                        skill, skill.entryStage(), context.advance(hostile.getUUID(), true), origin, null, 0, now);
                test.assertValueEqual(excluded.effectiveCount(), 1, "An excluded hostile must not count");
            } finally {
                for (var entity : spawned) entity.discard();
            }
        }
    }
}
