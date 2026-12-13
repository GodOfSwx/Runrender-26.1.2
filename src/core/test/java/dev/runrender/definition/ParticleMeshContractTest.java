package dev.runrender.definition;

import com.google.gson.JsonParser;
import dev.runrender.model.VdfException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

final class ParticleMeshContractTest {
    @Test
    void loaderMatchesEmitterFixturesIncludingRuntimeOnlyDimensionRatios() throws IOException {
        // Each entry is an emit object, also usable against the VDF schema's elementSpec.
        // Draft 2020-12 cannot compare two independently authored numeric properties.
        try (var in = getClass().getResourceAsStream("/schema/particle-emit.json")) {
            assertNotNull(in);
            var cases = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            for (var group : cases.entrySet()) {
                for (var emit : group.getValue().getAsJsonArray()) {
                    String json = """
                            {"vdf_version":2,"id":"test:mesh","phases":{"p":{"elements":[{"id":"a","emit":%s}]}}}
                            """.formatted(emit);
                    if (group.getKey().equals("valid")) {
                        assertDoesNotThrow(() -> VdfJsonReader.load(json), json);
                    } else {
                        assertThrows(VdfException.class, () -> VdfJsonReader.load(json), json);
                    }
                }
            }
        }
    }
}
