package dev.runrender.runtime.server;

import dev.runrender.runtime.network.EnginePayloads;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Locale;

/**
 * Server-side S2C cue dispatcher for real-terrain VFX (Ground Decals &amp; 3D Block Debris),
 * articulated weapon swing trails, and dynamic 2-endpoint 3D tethers.
 */
final class WorldVfxCues {
    private static final double BROADCAST_RADIUS = 76.0;

    private WorldVfxCues() {}

    static void sendTerrainImpact(
            ServerLevel level, double x, double y, double z,
            float radius, int debrisCount, byte decalStyle, int tintArgb, float durationSec,
            float dirX, float dirY, float dirZ
    ) {
        if (level == null) return;
        PacketDistributor.sendToPlayersNear(level, null, x, y, z, BROADCAST_RADIUS,
                new EnginePayloads.TerrainImpact(
                        x, y, z, radius, debrisCount, decalStyle, tintArgb, durationSec, dirX, dirY, dirZ));
    }

    static void sendWeaponTrail(
            Entity caster, boolean offHand, int primaryArgb, int edgeArgb,
            float length, float durationSec, byte style
    ) {
        if (caster == null || !(caster.level() instanceof ServerLevel)) return;
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(caster,
                new EnginePayloads.WeaponTrailCue(
                        caster.getId(), offHand, primaryArgb, edgeArgb, length, durationSec, style));
    }

    static void sendDynamicTether(
            ServerLevel level, long tetherId,
            int sourceEntityId, int targetEntityId,
            Vec3 srcPos, Vec3 dstPos,
            int primaryArgb, int coreArgb,
            float radius, float sag, float durationSec, byte style
    ) {
        if (level == null || srcPos == null || dstPos == null) return;
        double mx = (srcPos.x + dstPos.x) * 0.5;
        double my = (srcPos.y + dstPos.y) * 0.5;
        double mz = (srcPos.z + dstPos.z) * 0.5;
        PacketDistributor.sendToPlayersNear(level, null, mx, my, mz, BROADCAST_RADIUS,
                new EnginePayloads.DynamicTetherCue(
                        tetherId, sourceEntityId, targetEntityId,
                        srcPos.x, srcPos.y, srcPos.z,
                        dstPos.x, dstPos.y, dstPos.z,
                        primaryArgb, coreArgb, radius, sag, durationSec, style));
    }

    static void stopDynamicTether(ServerLevel level, long tetherId, double x, double y, double z) {
        if (level == null || tetherId <= 0L) return;
        PacketDistributor.sendToPlayersNear(level, null, x, y, z, BROADCAST_RADIUS,
                EnginePayloads.DynamicTetherCue.stop(tetherId));
    }

    static int accentColorForSkill(String skillId) {
        String id = skillId == null ? "" : skillId.toLowerCase(Locale.ROOT);
        if (id.contains("frost") || id.contains("ice") || id.contains("astral")) return 0xFF7BE8FF;
        if (id.contains("storm") || id.contains("tempest") || id.contains("lightning") || id.contains("chain")) return 0xFF8CD6FF;
        if (id.contains("earth") || id.contains("shaker") || id.contains("slam")) return 0xFFFFA84D;
        if (id.contains("chrono") || id.contains("time")) return 0xFF5EE8DF;
        if (id.contains("void") || id.contains("singularity")) return 0xFFB86BFF;
        if (id.contains("solar") || id.contains("fire") || id.contains("flame")) return 0xFFFF8A33;
        return 0xFF64E8FF;
    }

    static byte decalStyleForSkill(String skillId, boolean isZoneField) {
        String id = skillId == null ? "" : skillId.toLowerCase(Locale.ROOT);
        if (id.contains("frost") || id.contains("ice") || id.contains("astral")) {
            return EnginePayloads.DECAL_FROST_CRACK;
        }
        if (isZoneField || id.contains("chrono") || id.contains("void") || id.contains("rune")) {
            return EnginePayloads.DECAL_ARCANE_RUNE;
        }
        return EnginePayloads.DECAL_CRATER;
    }
}
