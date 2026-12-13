package dev.runrender.runtime.server;

import dev.runrender.engine.definition.SkillJsonReader;
import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.SkillSpec;
import dev.runrender.engine.model.StageContext;
import dev.runrender.engine.rules.TelegraphMath;
import dev.runrender.runtime.client.EngineClientState;
import dev.runrender.runtime.network.EnginePayloads;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class AimPreviewSyncTest {
    private final EngineServerState state = new EngineServerState();
    private final UUID id = UUID.randomUUID();
    private static final String CIRCLE = """
            {"schema_version":2,"id":"test:zone",
             "stage":{"motion":{"mode":"STATIONARY","cast_range":8},
                      "detector":{"shape":"POINT_SPHERE","radius":"1 + 4 * charge_ratio"}},
             "vfx":{"asset":"test:sample"}}
            """;
    private static final String COMBO = """
            {"schema_version":2,"id":"test:combo",
             "stages":[{"id":"bolt","motion":{"mode":"STRAIGHT","max_range":16,"hit_radius":0.4},
                       "detector":{"shape":"POINT_SPHERE","radius":"3 + combo_step"}},
                       {"id":"circle","motion":{"mode":"STATIONARY","cast_range":8},
                       "detector":{"shape":"POINT_SPHERE","radius":2}}],
             "combo_chain":{"window_ticks":7,"steps":[{"stage":"circle"},{"stage":"bolt"}]},
             "vfx":{"asset":"test:sample"}}
            """;

    private EnginePayloads.SkillPreviewSync update(SkillSpec spec, long now) {
        return EngineHudSync.previewUpdate(state, id, null, spec, now);
    }

    @Test
    void instantRadiusSurvivesCodecAndReachesSelectedCircleOutline() throws ReflectiveOperationException {
        var skill = SkillJsonReader.parseSkill(CIRCLE);
        var packet = update(skill, 8);
        assertNull(update(skill, 12));
        double actual = EngineExprSupport.evalDetectorRadius(state, skill, skill.entryStage(), null, 0,
                StageContext.root(id, 1, 8), 8);
        assertEquals(5, actual);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        EngineClientState.clear();
        try {
            EnginePayloads.SkillPreviewSync.STREAM_CODEC.encode(buf, packet);
            var decoded = EnginePayloads.SkillPreviewSync.STREAM_CODEC.decode(buf);
            EngineClientState.applyPreview(decoded.preview());
            // EngineTelegraphRenderer.tick reads activePreview and draws CIRCLE via TelegraphMath.
            var active = EngineClientState.class.getDeclaredMethod("activePreview");
            active.setAccessible(true);
            assertNull(active.invoke(null));
            EngineClientState.applySync(new EnginePayloads.HudSync(skill.id(), "", 0, 0, 0, 0, 0, false, 100, 100, ""));
            var preview = (AimPreviewSpec) active.invoke(null);
            assertEquals(AimPreviewSpec.PreviewTrajectory.CIRCLE, preview.trajectory());
            double[] outline = new double[50];
            TelegraphMath.sampleHorizontalCircle(0, 0, preview.areaRadius(), 24, outline);
            assertEquals(actual, Math.hypot(outline[0], outline[1]), 1e-9);
        } finally {
            buf.release();
            EngineClientState.clear();
        }
    }

    @Test
    void heldChargeUsesReleaseRatioWithoutConsumingHoldAndResetsAfterRelease() {
        var skill = SkillJsonReader.parseSkill(CIRCLE.replace("\"stage\":",
                "\"charge\":{\"min_ticks\":2,\"max_ticks\":10},\"stage\":"));
        state.charges.press(id, skill.id(), skill, -1, 10, 42);
        assertEquals(1, update(skill, 10).preview().areaRadius());
        assertNull(update(skill, 12));
        var preview = update(skill, 16).preview();
        assertNull(update(skill, 16));
        var released = state.charges.release(id, skill.id(), skill, 16, 42);
        assertTrue(released.accepted());
        assertEquals(3, preview.areaRadius());
        assertEquals(EngineExprSupport.evalDetectorRadius(state, skill, skill.entryStage(), null, 0,
                StageContext.root(id, released.chargeRatio(), 16), 16), preview.areaRadius());
        assertEquals(1, update(skill, 17).preview().areaRadius());
    }

    @Test
    void comboUsesActualMotionAndRadiusOfNextStepIncludingExpiry() {
        var skill = SkillJsonReader.parseSkill(COMBO);
        var initial = update(skill, 4).preview();
        assertEquals(AimPreviewSpec.PreviewTrajectory.CIRCLE, initial.trajectory());
        assertEquals(2, initial.areaRadius());
        assertFalse(state.combos.recordStepCast(id, skill, 0, 5));
        var next = update(skill, 6).preview();
        assertEquals(AimPreviewSpec.PreviewTrajectory.STRAIGHT, next.trajectory());
        assertEquals(16, next.range());
        assertEquals(0.4, next.hitRadius());
        assertEquals(4, next.areaRadius());
        assertNull(update(skill, 11));
        assertEquals(1, state.combos.resolvePress(id, skill, 11).stepIndex());
        assertEquals(initial, update(skill, 12).preview());
    }

    @Test
    void reparseIdenticalGeometryDoesNotResendAndRemovalClearsExactlyOnce() {
        var skill = SkillJsonReader.parseSkill(CIRCLE.replace("\"1 + 4 * charge_ratio\"", "3"));
        assertEquals(3, update(skill, 0).preview().areaRadius());
        assertNull(update(skill, 1));
        var same = SkillJsonReader.parseSkill(CIRCLE.replace("\"1 + 4 * charge_ratio\"", "3"));
        assertNull(update(same, 2));
        assertEquals(6, update(SkillJsonReader.parseSkill(CIRCLE.replace("\"1 + 4 * charge_ratio\"", "6")), 3)
                .preview().areaRadius());
        assertNull(update(null, 4).preview());
        assertNull(update(null, 5));
    }
}
