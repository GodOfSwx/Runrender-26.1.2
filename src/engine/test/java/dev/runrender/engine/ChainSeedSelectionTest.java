package dev.runrender.engine;

import dev.runrender.engine.model.DetectorSpec;
import dev.runrender.engine.model.StageInteractionSpec;
import dev.runrender.engine.model.TargetConditionSpec;
import dev.runrender.engine.rules.ChainResolver;
import dev.runrender.engine.rules.TargetSelector;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ChainSeedSelectionTest {
    @Test
    void emptyDirectSelectionStillAllowsTheExistingRelayFallback() {
        var chain = new DetectorSpec.ChainSpec(1.2, 0.5, 1, "", "", Set.of("relay"), StageInteractionSpec.Relation.ANY);
        var outsidePulse = new TargetSelector.Candidate(7, 2.0, -0.2, -0.2, 2.4, 0.2, 0.2, 1, true, 0, false);
        var relay = new ChainResolver.StageRelayNode(42, 1.0, 0, 0, 0.3);
        var strikes = new ArrayList<ChainResolver.StrikeEvent>();

        ChainResolver.resolvePulseAndChainFromSeeds(0, 0, 0, 1, 6, chain, TargetConditionSpec.DEFAULT,
                List.of(outsidePulse), List.of(relay), (x0, y0, z0, x1, y1, z1) -> true, new int[0], 0, strikes);

        assertEquals(List.of(
                new ChainResolver.StrikeEvent(-1, -1, 0, false, 0, 42, 0, true),
                new ChainResolver.StrikeEvent(7, -1, 3, true, 1, 0, 42, false)), strikes);
    }
}
