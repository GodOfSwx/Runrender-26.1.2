package dev.runrender.engine;

import dev.runrender.engine.rules.NormalWallFrame;
import dev.runrender.engine.rules.ThreeBeatEnvelope;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ThreeBeatAndWallTest {
    @Test
    void threeBeatEnvelopeTransitionsAndDrainsIntoGround() {
        ThreeBeatEnvelope env = ThreeBeatEnvelope.DEFAULT_WALL;
        assertEquals(ThreeBeatEnvelope.Phase.IDLE, env.phase(-1));
        assertEquals(ThreeBeatEnvelope.Phase.RISING, env.phase(0));
        assertEquals(ThreeBeatEnvelope.Phase.RISING, env.phase(env.riseTicks() - 1));
        assertEquals(ThreeBeatEnvelope.Phase.HOLDING, env.phase(env.riseTicks()));
        assertEquals(1.0, env.riseFraction(env.riseTicks(), 1.0), 1e-9);
        assertEquals(0.0, env.sinkOffsetBlocks(env.riseTicks() + env.holdTicks()), 1e-9);

        assertTrue(env.isGameplayActive(env.riseTicks() * 0.5));
        assertFalse(env.isGameplayActive(0.0));
        assertEquals(ThreeBeatEnvelope.Phase.FALLING, env.phase(env.riseTicks() + env.holdTicks() + 1));
        assertFalse(env.isGameplayActive(env.riseTicks() + env.holdTicks() + 1));
        assertTrue(env.sinkOffsetBlocks(env.riseTicks() + env.holdTicks() + env.fallTicks() * 0.5) < 0.0);
        assertEquals(ThreeBeatEnvelope.Phase.FINISHED, env.phase(env.totalTicks()));
        assertEquals(0.0, env.riseFraction(env.totalTicks(), 0.5), 1e-9);
    }

    @Test
    void normalWallFrameOrientsPerpendicularToAimAndBlocksCrossingSegments() {
        NormalWallFrame wall = NormalWallFrame.fromAim(0.0, 64.0, 0.0, 1.0, 0.0, 4.0, 6.0, 3.0);
        assertEquals(4.0, wall.centerX(), 1e-9);
        assertEquals(0.0, wall.centerZ(), 1e-9);
        assertEquals(1.0, wall.normalX(), 1e-9);
        assertEquals(0.0, wall.alongX(), 1e-9);
        assertEquals(1.0, wall.alongZ(), 1e-9);

        assertTrue(wall.contains(4.0, 65.5, 2.9, 0.5));
        assertFalse(wall.contains(4.0, 65.5, 3.5, 0.5));
        assertFalse(wall.contains(5.0, 65.5, 0.0, 0.5));

        assertTrue(wall.intersectsSegment(2.0, 65.0, 1.0, 6.0, 65.0, 1.0, 0.4, 0.1));
        assertFalse(wall.intersectsSegment(2.0, 65.0, 5.0, 6.0, 65.0, 5.0, 0.4, 0.1));
        assertFalse(wall.intersectsSegment(2.0, 69.0, 0.0, 6.0, 69.0, 0.0, 0.4, 0.1));
    }
}
