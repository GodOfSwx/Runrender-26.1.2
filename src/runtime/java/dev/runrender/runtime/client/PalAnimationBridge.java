package dev.runrender.runtime.client;

import com.zigythebird.playeranim.animation.PlayerAnimResources;
import com.zigythebird.playeranim.animation.PlayerAnimationController;
import com.zigythebird.playeranim.api.PlayerAnimationAccess;
import com.zigythebird.playeranim.api.PlayerAnimationFactory;
import com.zigythebird.playeranimcore.animation.Animation;
import com.zigythebird.playeranimcore.enums.PlayState;
import com.zigythebird.playeranimcore.event.EventResult;
import dev.runrender.runtime.RunRenderMod;
import dev.runrender.runtime.network.SkillPosePayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Avatar;

/**
 * Isolated Player Animation Library (PAL) adapter. Loaded only when
 * {@code player_animation_library} is present on the client so RunRender runs cleanly without PAL.
 */
final class PalAnimationBridge {
    private static final Identifier LAYER = Identifier.fromNamespaceAndPath(RunRenderMod.ID, "skill_pose");
    private static final int LAYER_PRIORITY = 1500;

    private PalAnimationBridge() {}

    static void registerLayer() {
        PlayerAnimationFactory.ANIMATION_DATA_FACTORY.registerFactory(LAYER, LAYER_PRIORITY, SkillPoseController::new);
    }

    static void apply(SkillPosePayload msg) {
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(msg.playerId()) instanceof AbstractClientPlayer player)) return;
        if (!(PlayerAnimationAccess.getPlayerAnimationLayer(player, LAYER) instanceof PlayerAnimationController controller)) {
            return;
        }
        switch (msg.action()) {
            case PLAY -> {
                Identifier clipId = Identifier.tryParse(msg.clipId());
                if (clipId != null) {
                    controller.triggerAnimation(clipId);
                }
            }
            case STOP -> controller.stop();
        }
    }

    static void applyWindup(SkillPosePayload.Windup msg) {
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(msg.playerId()) instanceof AbstractClientPlayer player)
                || !player.getUUID().equals(msg.playerUuid())) return;
        if (!(PlayerAnimationAccess.getPlayerAnimationLayer(player, LAYER) instanceof SkillPoseController controller)) {
            return;
        }
        Identifier clipId = Identifier.tryParse(msg.clipId());
        Animation clip = clipId == null ? null : PlayerAnimResources.getAnimation(clipId);
        if (msg.phase() == SkillPosePayload.Windup.Phase.BEGIN) controller.beginWindup(clip, msg.token());
        else controller.activateWindup(clip, msg.token());
    }

    static void resume(SkillPosePayload.Resume msg) {
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(msg.playerId()) instanceof AbstractClientPlayer player)
                || !player.getUUID().equals(msg.playerUuid())) return;
        if (!(PlayerAnimationAccess.getPlayerAnimationLayer(player, LAYER) instanceof SkillPoseController controller)) {
            return;
        }
        Identifier clipId = Identifier.tryParse(msg.clipId());
        Animation clip = clipId == null ? null : PlayerAnimResources.getAnimation(clipId);
        if (clip == null) return;
        float startTick = resumeTick(clip, msg.elapsedTicks());
        if (startTick >= 0) controller.resume(clip, startTick);
    }

    static float resumeTick(Animation clip, long elapsedTicks) {
        float length = clip.length();
        if (!Float.isFinite(length) || length < 0) return -1;
        double age = Math.max(0L, elapsedTicks);
        if (age < length) return Math.min(Math.nextDown(length), (float) age);

        var loop = clip.loopType();
        // PAL pauses on the final pose when triggered at the end of a hold-on-last-frame clip.
        if (loop == Animation.LoopType.HOLD_ON_LAST_FRAME) return length;
        if (length == 0 || loop == Animation.LoopType.DEFAULT || !clip.isPlayingAt(length)) return -1;
        float restart = loop.restartFromTick(null, clip);
        if (!(restart >= 0 && restart < length)) return -1;
        double phase = restart + (age - length) % ((double) length - restart);
        return Math.min(Math.nextDown(length), (float) phase);
    }

    static final class SkillPoseController extends PlayerAnimationController {
        private float suppressBefore = Float.NEGATIVE_INFINITY;
        private long windupToken;

        SkillPoseController(Avatar player) {
            super(player, (controller, state, setter) -> PlayState.STOP);
            setSoundKeyframeHandler((time, controller, frame, data) -> replayResult(frame.getStartTick()));
            setParticleKeyframeHandler((time, controller, frame, data) -> replayResult(frame.getStartTick()));
            setCustomInstructionKeyframeHandler((time, controller, frame, data) -> replayResult(frame.getStartTick()));
        }

        void beginWindup(Animation clip, long token) {
            if (clip == null) return;
            triggerAnimation(clip);
            windupToken = token;
        }

        void activateWindup(Animation clip, long token) {
            if (clip != null) {
                // Play a present clip even when the viewer missed its windup, just like ordinary PLAY.
                triggerAnimation(clip);
            } else if (token > 0L && token == windupToken) {
                stop();
            }
        }

        void resume(Animation clip, float startTick) {
            triggerAnimation(clip, startTick);
            // The final frame of a held clip has already been reached; its pose remains without replaying its events.
            suppressBefore = startTick == clip.length() ? Math.nextUp(startTick) : startTick;
        }

        @Override
        public void stop() {
            // PAL also calls stop when triggering a new animation (including Resume).
            windupToken = 0L;
            suppressBefore = Float.NEGATIVE_INFINITY;
            // PAL's plain stop leaves the pending trigger intact, which can restart it on the first draw.
            stopTriggeredAnimation();
            super.stop();
        }

        private EventResult replayResult(float eventTick) {
            // SUCCESS consumes only this event without falling through to PAL's global listeners.
            // PAL marks the event visited and clears that history on the first actual wrap.
            return !isLoopStarted() && eventTick < suppressBefore ? EventResult.SUCCESS : EventResult.PASS;
        }
    }
}
