package dev.runrender.runtime.client;

import dev.runrender.engine.model.AimPreviewSpec;
import dev.runrender.engine.model.CastPhaseSpec;
import dev.runrender.engine.model.TargetFilter;
import dev.runrender.runtime.network.EnginePayloads;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EngineClientStateTest {
    @Test
    void previewFollowsTheSyncedSkillAndClearsWhenTheCatalogRemovesIt() {
        EngineClientState.clear();
        try {
            var beam = new AimPreviewSpec("test:beam", AimPreviewSpec.PreviewTrajectory.BEAM_RAY,
                    16, 0, 0.25, 0, 0.5, 0, true, 0, 0, 0, 0, false, 0, 0, false, 0, TargetFilter.DEFAULT, 0, 0, null);
            var longerBeam = new AimPreviewSpec("test:beam", AimPreviewSpec.PreviewTrajectory.BEAM_RAY,
                    24, 0, 0.25, 0, 0.5, 0, true, 0, 0, 0, 0, false, 0, 0, false, 0, TargetFilter.DEFAULT, 0, 0, null);
            var pull = new AimPreviewSpec("test:pull", AimPreviewSpec.PreviewTrajectory.CIRCLE,
                    8, 2, 0, 0, 0, 3.5, true, 0, 0, 0, 0, false, 0, 0, false, 0, TargetFilter.DEFAULT, 0, 0, null);

            select(beam.skillId());
            EngineClientState.applyPreview(beam);
            assertSame(beam, EngineClientState.activePreview());

            EngineClientState.applyPreview(longerBeam);
            assertSame(longerBeam, EngineClientState.activePreview());

            select(pull.skillId());
            assertNull(EngineClientState.activePreview());
            EngineClientState.applyPreview(pull);
            assertSame(pull, EngineClientState.activePreview());

            EngineClientState.applyPreview(null);
            assertNull(EngineClientState.activePreview());

            var catalog = java.util.List.of(
                    new EnginePayloads.SkillOption("test:beam", "Beam", 20.0, 40, 1),
                    new EnginePayloads.SkillOption("test:pull", "Pull", 25.0, 80, 2));
            EngineClientState.applyCatalog(catalog);
            assertEquals(catalog, EngineClientState.catalog());
        } finally {
            EngineClientState.clear();
            assertTrue(EngineClientState.catalog().isEmpty());
        }
    }

    @Test
    void skillWheelUsesOnlyMatchingDockStatsAndMarksUnknownFields() {
        var slots = java.util.List.of(new EnginePayloads.ActiveSlotHud(
                "test:quoted", "Quoted", EnginePayloads.MODE_COMBO, 5.0, 0, 30, 1, 1, 0L, 2, 3, 30L, false));
        var quoted = new EnginePayloads.SkillOption("test:quoted", "Quoted", 0, 0, 1, false, true, true);
        assertEquals("5⚡ · 1.5s", SkillWheelScreen.formatStats(quoted, slots));
        var free = new EnginePayloads.SkillOption("test:free", "Free", 0, 0, 1);
        assertEquals("0⚡ · 0.0s", SkillWheelScreen.formatStats(free, slots));
        String varies = net.minecraft.network.chat.Component.translatable("screen.runrender.skill_wheel.varies").getString();
        var costExpr = new EnginePayloads.SkillOption("test:cost", "Cost", 0, 20, 1, false, true, false);
        var cdExpr = new EnginePayloads.SkillOption("test:cd", "CD", 4, 0, 1, false, false, true);
        assertEquals(varies + "⚡ · 1.0s", SkillWheelScreen.formatStats(costExpr, slots));
        assertEquals("4⚡ · " + varies, SkillWheelScreen.formatStats(cdExpr, slots));
    }

    @Test
    void workbenchListOffsetAlwaysClampsWithinDrawerBounds() {
        assertEquals(0, VdfWorkbenchScreen.clampListOffset(-2, 32, 12));
        assertEquals(0, VdfWorkbenchScreen.clampListOffset(-1, 32, 12));
        assertEquals(20, VdfWorkbenchScreen.clampListOffset(25, 32, 12));
        assertEquals(0, VdfWorkbenchScreen.clampListOffset(5, 8, 12));
        assertEquals(0, VdfWorkbenchScreen.clampListOffset(-1, 0, 12));
        assertEquals(32, VdfWorkbenchScreen.clampListOffset(99, 32, 0));
    }

    @Test
    void hudSyncCodecRoundTripsAndClientControlLockExpiresByTtl() {
        EngineClientState.clear();
        try {
            int mask = CastPhaseSpec.LOCK_MOVE_BIT | CastPhaseSpec.LOCK_AIM_BIT | CastPhaseSpec.LOCK_CAST_BIT;
            var sent = new EnginePayloads.HudSync(
                    "test:channel_beam", "Beam", 12, 40, 0, 0, 0,
                    false, 75.5, 100.0, "", 2, 5, 1, 2, 0, 8.0,
                    1, 250L, "test:channel_beam", true, mask, 110L, 4);

            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            EnginePayloads.HudSync.STREAM_CODEC.encode(buf, sent);
            EnginePayloads.HudSync decoded = EnginePayloads.HudSync.STREAM_CODEC.decode(buf);
            assertEquals(sent, decoded);

            EngineClientState.applyCatalog(java.util.List.of(
                    new EnginePayloads.SkillOption("test:channel_beam", "Beam", 10.0, 20, 1, true),
                    new EnginePayloads.SkillOption("test:instant", "Bolt", 10.0, 20, 1, false)));

            EngineClientState.applySync(decoded);
            assertTrue(EngineClientState.isMoveLocked());
            assertTrue(EngineClientState.isAimLocked());
            assertTrue(EngineClientState.isCastLocked());
            assertTrue(EngineClientState.shouldSendReleaseOnKeyUp());

            // Local tick TTL clears lock after 4 client ticks even if clear packet is absent.
            for (int t = 1; t <= 4; t++) {
                EngineClientState.tickClientState(105L + t);
            }
            assertFalse(EngineClientState.isMoveLocked());
            assertFalse(EngineClientState.isAimLocked());
            assertFalse(EngineClientState.isCastLocked());

            // Switching to an instant skill reports shouldSendReleaseOnKeyUp() == false.
            EngineClientState.applySync(new EnginePayloads.HudSync(
                    "test:instant", "Bolt", 0, 20, 0, 0, 0, false, 100.0, 100.0, ""));
            assertFalse(EngineClientState.shouldSendReleaseOnKeyUp());
        } finally {
            EngineClientState.clear();
        }
    }

    private static void select(String skillId) {
        EngineClientState.applySync(new EnginePayloads.HudSync(skillId, "", 0, 0, 0, 0, 0,
                true, 100, 100, ""));
    }
}
