package dev.runrender.runtime.client;

import dev.runrender.model.VdfException;
import dev.runrender.playback.SkillSession;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class CommandPreviewStartupTest {
    private static final Identifier GOOD = Identifier.parse("test:preview_good");
    private static final Identifier BROKEN_START = Identifier.parse("test:preview_broken_start");

    private static final String SOURCE = """
            {"vdf_version":2,"id":"%s","initial_phase":"%s","phases":{
              "show":{"duration":2,"elements":[{"id":"p","duration":2,"plane":{}}]},
              "broken":{"duration":2,"elements":[{"id":"q","duration":2,"plane":{},
                "scale":[{"div":[1,{"time":"EFFECT"}]},1,1]}]}}}
            """;

    @AfterEach
    void reset() {
        ClientVfxManager.stopAllLocal();
        ClientVfxManager.setSelectedAsset(null);
        VdfAssetCatalog.applyPrepared(Map.of());
    }

    @Test
    void playStartFailureRollsBackTheBatchAndLeavesTheNextIdAvailable() throws Exception {
        var resources = resources();
        var previous = start(resources, null, new ClientVfxManager.Spawn(GOOD, 0));
        previous.setPaused(true);
        var failed = assertThrows(VdfException.class, () -> start(resources, null,
                new ClientVfxManager.Spawn(GOOD, -1), new ClientVfxManager.Spawn(BROKEN_START, 1)));
        assertEquals("EVAL_DIV_ZERO", failed.code());
        assertEquals(List.of(previous), ClientVfxManager.activeLocalList());
        assertSame(previous, ClientVfxManager.selectedPlayback());
        assertEquals(SkillSession.State.PAUSED, previous.state());

        var next = start(resources, null, new ClientVfxManager.Spawn(GOOD, 0));
        assertEquals(previous.id() + 1, next.id());
        assertSame(next, ClientVfxManager.selectedPlayback());
        assertEquals(List.of(previous, next), ClientVfxManager.activeLocalList());
    }

    @Test
    void phaseStartFailureDoesNotDisplaceAnOtherwisePlayablePreview() throws Exception {
        var resources = resources();
        var spawn = new ClientVfxManager.Spawn(GOOD, 0);
        var previous = start(resources, null, spawn);
        var failed = assertThrows(VdfException.class, () -> start(resources, "broken", spawn));
        assertEquals("EVAL_DIV_ZERO", failed.code());
        assertEquals(List.of(previous), ClientVfxManager.activeLocalList());
        assertSame(previous, ClientVfxManager.selectedPlayback());
        assertEquals(SkillSession.State.RUNNING, previous.state());

        var isolated = start(resources, "show", spawn);
        assertEquals(previous.id() + 1, isolated.id());
        assertEquals("show", isolated.currentPhase());
        assertEquals(0.0, isolated.phaseTime());
        assertTrue(isolated.isPhaseLocked());
        assertTrue(isolated.isLooping());
    }

    private static VfxPlayback start(ResourceManager resources, String phase, ClientVfxManager.Spawn... spawns)
            throws Exception {
        return ClientVfxManager.startCommandPreviews(resources, new Vec3(0, 65, 0),
                VfxPlayback.Placement.horizontal(0), List.of(spawns), phase, phase != null).lastEntry().getValue();
    }

    private static ResourceManager resources() {
        var byPath = Map.of(Identifier.parse("test:vdf/preview_good.vdf.json"), SOURCE.formatted(GOOD, "show"),
                Identifier.parse("test:vdf/preview_broken_start.vdf.json"), SOURCE.formatted(BROKEN_START, "broken"));
        return (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[]{ResourceManager.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getResourceOrThrow")) throw new AssertionError(method);
                    String json = byPath.get(args[0]);
                    if (json == null) throw new AssertionError("Unexpected fixture resource " + args[0]);
                    return new Resource(null, () -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
                });
    }
}
