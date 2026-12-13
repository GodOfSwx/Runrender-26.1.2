package dev.runrender.runtime.server;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.gametest.framework.GameTestBatch;
import net.minecraft.gametest.framework.GameTestBatchFactory;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartingEvent;

/** Keep each repetition in a separate round. Identical fixtures share arena offsets and server quotas. */
@EventBusSubscriber(modid = "runrender")
public final class RepeatTestBatches {
    private RepeatTestBatches() {}

    @SubscribeEvent
    @SuppressWarnings("unchecked")
    public static void arrange(ServerStartingEvent event) throws ReflectiveOperationException {
        if (!(event.getServer() instanceof GameTestServer server)) return;
        // NeoForge fires this event after selection, before the runner starts. There is no batch setter.
        // This class is compiled only by immunity.gradle, never into the shipped mod.
        var field = GameTestServer.class.getDeclaredField("testBatches");
        field.setAccessible(true);
        var selected = (List<GameTestBatch>) field.get(server);
        Map<Identifier, Integer> occurrences = new LinkedHashMap<>();
        List<List<GameTestInfo>> rounds = new ArrayList<>();
        for (var batch : selected) {
            for (var info : batch.gameTestInfos()) {
                int round = occurrences.merge(info.id(), 1, Integer::sum) - 1;
                if (round == rounds.size()) rounds.add(new ArrayList<>());
                rounds.get(round).add(info);
            }
        }
        if (rounds.size() < 2) return;
        List<GameTestBatch> batches = new ArrayList<>();
        var batcher = GameTestBatchFactory.fromGameTestInfo();
        for (var round : rounds) batches.addAll(batcher.batch(round));
        field.set(server, batches);
    }
}
