package dev.runrender.simulation;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.EmitterSpec;
import dev.runrender.model.VisualSpec;
import dev.runrender.presentation.ParticleBuffer;
import dev.runrender.presentation.TrailBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

final class ParticleExportStyleTest {
    private static EmitterSpec.Spec emitter(int n, String mesh, String orientation) {
        return emitter(n, mesh, orientation, 1);
    }

    private static EmitterSpec.Spec emitter(int n, String mesh, String orientation, int tiles) {
        return VdfJsonReader.load("""
                {"vdf_version":2,"id":"test:export_style","phases":{"p":{"duration":1,"elements":[{
                  "id":"e","emit":{"burst":%d,"motion":{"vel":[1,0,0]},
                  "particle":{"capacity":%d,"lifetime":1,"tiles":%d,
                    "mesh":{"shape":"%s","orientation":"%s"}}}}]}}}
                """.formatted(n, n, tiles, mesh, orientation)).phase("p").elements().getFirst().emitter();
    }

    private static void emit(ParticleSimulator pool, EmitterSpec.Spec spec, int emitter, int visit) {
        pool.beginTick(visit, 0);
        pool.emitForElement(emitter, visit, spec, VisualSpec.MaterialSpec.WHITE,
                0, 0, 0, 1, 0.4f, 0.6f, 0.7f, 1, 0, 0, SpaceTransform.IDENTITY);
    }

    private static ParticleBuffer twoEmitters(String secondResource, String secondTexture) {
        var pool = new ParticleSimulator(64, 8);
        pool.beginTick(1, 0);
        for (int i = 0; i < 2; i++) {
            var element = VdfJsonReader.load("""
                    {"vdf_version":2,"id":"test:export_style","phases":{"p":{"duration":1,"elements":[{
                      "id":"e","material":{"texture":"%s"},"emit":{"burst":4,"motion":{"vel":[1,0,0]},
                      "particle":{"capacity":4,"lifetime":1,
                        "mesh":{"resource":"%s","orientation":"VELOCITY"}}}}]}}}
                    """.formatted(i == 0 ? "test:a.png" : secondTexture, i == 0 ? "test:a.obj" : secondResource))
                    .phase("p").elements().getFirst();
            pool.emitForElement(i, 1, element.emitter(), element.material(),
                    0, 0, 0, 1, 1, 1, 1, 1, 0, 0, SpaceTransform.IDENTITY);
        }
        var buffer = new ParticleBuffer(16, 16);
        pool.exportTo(buffer, new TrailBuffer(4, 16), true);
        assertEquals(8, buffer.count());
        return buffer;
    }

    @Test
    void separatelyParsedEqualResourceNamesShareOneMaterializedStyle() {
        var buffer = twoEmitters("test:a.obj", "test:a.png");
        // Equal values alone would also pass if the entire pool fell back to per-row writes.
        assertEquals("test:a.obj", buffer.meshResource(0));
        assertEquals("test:a.png", buffer.texture(0));
        assertSame(buffer.meshResource(0), buffer.meshResource(7));
        assertSame(buffer.texture(0), buffer.texture(7));
    }

    @Test
    void differentResourceOrTextureKeepsBothStyles() {
        var mesh = twoEmitters("test:b.obj", "test:a.png");
        assertEquals("test:a.obj", mesh.meshResource(0));
        assertEquals("test:b.obj", mesh.meshResource(7));
        var texture = twoEmitters("test:a.obj", "test:b.png");
        assertEquals("test:a.png", texture.texture(0));
        assertEquals("test:b.png", texture.texture(7));
    }

    @Test
    void mixedEmittersAndBufferReuseMatchOrdinaryExport() {
        var a = emitter(8, "PYRAMID", "VELOCITY");
        var b = emitter(32, "CUBE", "EULER");
        var pool = new ParticleSimulator(64, 8);
        var regular = new ParticleBuffer(16, 16);
        var deferred = new ParticleBuffer(16, 16);
        var trails = new TrailBuffer(4, 16);
        for (int run = 0; run < 3; run++) {
            pool.resetAll();
            if (run != 2) emit(pool, a, 0, 1);
            if (run != 0) emit(pool, b, 1, 2);
            for (int step = 0; step < 5; step++) {
                pool.beginTick(3, 1.0 / 120);
                if (step == 3) deferred.copyFrom(regular);
                pool.exportTo(regular, trails, false);
                pool.exportTo(deferred, trails, true);
                assertEquals(run == 0 ? 8 : run == 1 ? 40 : 32, deferred.count());
                assertEquals(regular.count(), deferred.count());
                for (int i = 0; i < regular.count(); i++) {
                    assertEquals(i, deferred.findMatching(regular.poolIndex(i), regular.spawnEpoch(i), regular.phaseVisit(i)));
                    assertEquals(regular.additive(i), deferred.additive(i));
                    assertEquals(regular.texture(i), deferred.texture(i));
                    assertEquals(regular.meshResource(i), deferred.meshResource(i));
                    assertEquals(regular.meshFlipV(i), deferred.meshFlipV(i));
                    assertEquals(regular.orientMode(i), deferred.orientMode(i));
                    assertEquals(Double.doubleToRawLongBits(regular.x(i)), Double.doubleToRawLongBits(deferred.x(i)));
                    assertEquals(Double.doubleToRawLongBits(regular.y(i)), Double.doubleToRawLongBits(deferred.y(i)));
                    assertEquals(Double.doubleToRawLongBits(regular.z(i)), Double.doubleToRawLongBits(deferred.z(i)));
                    same(regular.size(i), deferred.size(i));
                    same(regular.r(i), deferred.r(i));
                    same(regular.g(i), deferred.g(i));
                    same(regular.b(i), deferred.b(i));
                    same(regular.a(i), deferred.a(i));
                    same(regular.rotX(i), deferred.rotX(i));
                    same(regular.rotY(i), deferred.rotY(i));
                    same(regular.rotZ(i), deferred.rotZ(i));
                    same(regular.meshShading(i), deferred.meshShading(i));
                    same(regular.meshRim(i), deferred.meshRim(i));
                    same(regular.u0(i), deferred.u0(i));
                    same(regular.v0(i), deferred.v0(i));
                    same(regular.u1(i), deferred.u1(i));
                    same(regular.v1(i), deferred.v1(i));
                    if (regular.orientMode(i) == ParticleBuffer.ORIENT_VELOCITY) {
                        for (int k = 0; k < 9; k++) same(regular.basisAt(i, k), deferred.basisAt(i, k));
                    }
                }
            }
        }
    }

    @Test
    void atlasVariationFallsBackEvenWithOneEmitter() {
        var pool = new ParticleSimulator(64, 8);
        var regular = new ParticleBuffer(16, 16);
        var deferred = new ParticleBuffer(16, 16);
        var trails = new TrailBuffer(4, 16);
        emit(pool, emitter(32, "PYRAMID", "VELOCITY", 4), 0, 1);
        pool.exportTo(regular, trails, false);
        pool.exportTo(deferred, trails, true);
        assertEquals(32, deferred.count());
        boolean different = false;
        for (int i = 0; i < deferred.count(); i++) {
            same(regular.u0(i), deferred.u0(i));
            same(regular.v0(i), deferred.v0(i));
            same(regular.u1(i), deferred.u1(i));
            same(regular.v1(i), deferred.v1(i));
            different |= deferred.u0(i) != deferred.u0(0);
        }
        assertEquals(true, different);
    }

    @Test
    void changesToTextureAndUvDoNotReuseStaleRowsAfterFallbackWrites() {
        var buffer = new ParticleBuffer(16, 16);
        int[] counts = {16, 27, 2, 21};
        for (int run = 0; run < counts.length; run++) {
            buffer.clear();
            int count = counts[run];
            for (int i = 0; i < count; i++) {
                buffer.appendDeferredStyle(i, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1,
                        0, 0, 0, ParticleBuffer.ORIENT_EULER, null, 0);
            }
            buffer.add(count, 0, 0, false, "tail", 0, 0, 0, 1, 1, 1, 1, 1);
            String texture = run < 2 ? "a" : "b";
            float uv = run < 2 ? -0f : 0.25f;
            buffer.finishDeferredStyle(count, true, texture, "mesh", ParticleBuffer.ORIENT_EULER,
                    0.1f, 0.2f, true, uv, 0f, 1f, 1f);
            for (int i = 0; i < count; i++) {
                assertEquals(texture, buffer.texture(i));
                same(uv, buffer.u0(i));
            }
            assertEquals("tail", buffer.texture(count));
            same(0f, buffer.u0(count));
        }
    }

    private static void same(float a, float b) {
        assertEquals(Float.floatToRawIntBits(a), Float.floatToRawIntBits(b));
    }
}
