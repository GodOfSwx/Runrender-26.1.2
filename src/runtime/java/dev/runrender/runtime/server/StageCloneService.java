package dev.runrender.runtime.server;

import com.mojang.logging.LogUtils;
import dev.runrender.engine.model.StageContext;
import dev.runrender.runtime.api.VfxAnchor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.Map;

/** Commits snapshot births after sweeps, contact resolution and transitions, never during list traversal. */
final class StageCloneService {
    static final int MAX_BIRTHS_PER_TICK = 32;
    private static final Logger LOGGER = LogUtils.getLogger();
    private StageCloneService() {}

    static void emitDue(EngineServerState st, long now) {
        int births = 0;
        for (int i = 0; i < st.dueStageClones.size() && births < MAX_BIRTHS_PER_TICK; i++) {
            StageInstance source = st.dueStageClones.get(i);
            if (source.pendingCancel || source.stageStartTick >= now || !st.activeStages.contains(source)
                    || source.context.cloneDescendant() || source.context.spawnDepth() >= StageContext.DEFAULT_MAX_SPAWN_DEPTH
                    || source.emittedClones >= source.stage().cloneSelf().maxClones() || source.casterUuid == null
                    || (source.straightKinematics != null && source.straightKinematics.isTerminal())) continue;
            Entity owner = CombatResolver.resolveCasterEntity(source.level, source.casterUuid, source.casterRef);
            if (owner == null || !source.casterUuid.equals(owner.getUUID()) || owner.level() != source.level
                    || owner.isRemoved() || !owner.isAlive() || (owner instanceof ServerPlayer sp && !EngineHudSync.canCast(sp))
                    || !StageRunner.hasStageCapacityForStage(st, source.casterUuid, source.spec, source.stage(), 1)) continue;
            StageInstance child = new StageInstance(source, st.allocateInstanceId(), owner);
            try {
                child.vfxInstanceId = VfxServerRuntime.forkPlayback(child.level, source.vfxInstanceId);
            } catch (RuntimeException ex) {
                // A cosmetic failure must not cancel the parent or any other scheduled birth.
                LOGGER.warn("Cannot fork playback for stage {}", source.activeId, ex);
            }
            st.activeStages.add(child);
            source.emittedClones++;
            births++;
            var cue = EngineHudSync.resolveAssetId(st, LOGGER, source.stage().cloneSelf().splitVfxAsset());
            if (cue != null) {
                var dir = new Vec3(child.dirX, child.dirY, child.dirZ);
                try {
                    VfxServerRuntime.start(cue, VfxAnchor.world(child.level, child.posX, child.posY, child.posZ,
                            CombatResolver.yawDegFromAim(dir), CombatResolver.pitchDegFromAim(dir)), null, false, Map.of(), 2.0);
                } catch (RuntimeException ex) {
                    LOGGER.warn("Cannot play split cue {} for stage {}", cue, child.activeId, ex);
                }
            }
        }
    }
}
