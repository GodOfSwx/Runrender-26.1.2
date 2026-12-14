package dev.runrender.runtime.client;

import dev.runrender.definition.VdfJsonReader;
import dev.runrender.model.SkillDefinition;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "runrender.geometryFixture", matches = ".+")
final class GeometrySixFixtureTest {
    private static final long HASH_OFFSET = 0xcbf29ce484222325L;
    private static final long HASH_PRIME = 1099511628211L;
    private static final Path PACK = Path.of(System.getProperty("runrender.geometryFixture", "."));
    private static final Path OUT = Path.of(System.getProperty("runrender.geometryReports", "."));
    private static final String[] IDS = {"shattered_orrery", "lenticular_rift", "aurora_weave"};
    private static final int[] X = {-15, -9, -3, 3, 9, 15};
    private record Trace(List<Long> signatures, long vertices, Path file) {}

    enum View {
        FRONT(0, -34, 0), ANGLE(-28, -20, -54.4623f), STACK(-34, 0, -90);

        private final CameraRenderState camera;

        View(int x, int z, float yaw) {
            camera = new CameraRenderState();
            camera.pos = new Vec3(x, 5, z);
            camera.orientation = new Quaternionf().rotationY((float) Math.toRadians(-yaw));
        }

        Path csv(boolean detail) {
            return OUT.resolve(name().toLowerCase(Locale.ROOT) + (detail ? "-geometry.csv" : "-ordinary.csv"));
        }
    }

    @ParameterizedTest
    @EnumSource(View.class)
    void sixCanonicalEffectsHaveIdenticalFallbackGeometryWithDetailsOn(View view) throws Exception {
        Files.createDirectories(OUT);
        ObjMeshCache.clear();
        try {
            SkillDefinition[] skill = new SkillDefinition[3];
            int objs = 0;
            try (var zip = new ZipFile(PACK.toFile())) {
                for (var e : zip.stream().toList()) {
                    if (!e.getName().startsWith("assets/doma_trials/") || !e.getName().endsWith(".obj")) continue;
                    var filename = e.getName().substring("assets/doma_trials/".length());
                    try (var in = zip.getInputStream(e)) {
                        String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        for (boolean flip : new boolean[]{false, true}) {
                            var mesh = ObjMesh.parse(raw, null, flip);
                            assertTrue(mesh.quadCount() > 0, filename);
                            ObjMeshCache.putForTest(Identifier.fromNamespaceAndPath("doma_trials", filename), flip, mesh);
                        }
                        objs++;
                    }
                }
                for (int i = 0; i < IDS.length; i++) {
                    String path = "assets/doma_trials/vdf/" + IDS[i] + ".vdf.json";
                    var e = zip.getEntry(path);
                    assertNotNull(e, path);
                    try (var in=zip.getInputStream(e)) {
                        skill[i] = VdfJsonReader.load(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
            }
            assertEquals(7, objs);
            ShaderPackCompat.setMode(ShaderPackCompat.Mode.FORCE_VANILLA);
            VfxPerfMonitor.setEnabled(true);
            VfxPerfMonitor.setTrailLodEnabled(false);
            var regular = record(skill, view, false);
            var detail = record(skill, view, true);
            assertEquals(regular.signatures(), detail.signatures());
            assertEquals(regular.vertices(), detail.vertices());
            assertTrue(detail.vertices() > 0);
            var ordinaryRows = Files.readAllLines(regular.file());
            var detailRows = Files.readAllLines(detail.file());
            assertEquals(42, ordinaryRows.size());
            assertEquals(ordinaryRows.size(), detailRows.size());
            var ordinaryHeader = Arrays.asList(ordinaryRows.getFirst().split(",", -1));
            var header = Arrays.asList(detailRows.getFirst().split(",", -1));
            assertEquals(28, ordinaryHeader.size());
            assertEquals(55, header.size());
            assertEquals(ordinaryHeader, header.subList(0, ordinaryHeader.size()));

            long ribbonQuads = 0;
            long trailQuads = 0;
            long volumeQuads = 0;
            for (int k = 1; k < detailRows.size(); k++) {
                var r = detailRows.get(k).split(",", -1);
                var ordinary = ordinaryRows.get(k).split(",", -1);
                assertEquals(header.size(), r.length);
                assertEquals(ordinaryHeader.size(), ordinary.length);
                for (String column : List.of("sampled_playbacks", "budget_vertices", "dropped_quads",
                        "budget_limited", "gpu_status")) {
                    int index = header.indexOf(column);
                    assertEquals(ordinary[index], r[index], column);
                }
                assertEquals("6", r[header.indexOf("sampled_playbacks")]);
                assertEquals("none", r[header.indexOf("gpu_status")]);
                assertTrue(n(r, header, "geom_elements_cpu_ns") >= n(r, header, "geom_element_mesh_cpu_ns"));
                assertTrue(n(r, header, "geom_volume_cpu_ns") >= n(r, header, "volume_extract_cpu_ns"));
                assertTrue(n(r, header, "volume_extract_cpu_ns") >= n(r, header, "volume_slice_cpu_ns"));
                ribbonQuads += n(r, header, "geom_ribbon_quads");
                trailQuads += n(r, header, "geom_trail_quads");
                volumeQuads += n(r, header, "volume_vanilla_quads");
            }
            assertTrue(ribbonQuads > 0 && trailQuads > 0 && volumeQuads > 0);
            System.out.printf("%s: %,d vertices matched by checksum across %d six-effect samples%n",
                    view, detail.vertices(), detail.signatures().size());
        } finally {
            ObjMeshCache.clear();
            VfxPerfMonitor.discardCapture();
            VfxPerfMonitor.setEnabled(false);
            ShaderPackCompat.resetForTest();
        }
    }

    private static long n(String[] row, List<String> header, String column) {
        int index = header.indexOf(column);
        assertTrue(index >= 0, column);
        return Long.parseLong(row[index]);
    }

    private static Trace record(SkillDefinition[] skill, View view, boolean detail) throws Exception {
        VfxPlayback[] effects = new VfxPlayback[X.length];
        for (int i = 0; i < effects.length; i++) {
            var definition = skill[i % skill.length];
            effects[i] = new VfxPlayback(i + 1, Identifier.parse(definition.id()), definition, null, false, -1, false,
                    new Vec3(X[i], 5, 0), VfxPlayback.Placement.fromYawPitch(0, 0), Map.of());
        }
        var budget = new VfxFrameBudget();
        var out = new ArrayList<Long>();
        // Read raw batches without adding accessors or hooks to the runtime hot path.
        Method batches = VfxGeometry.class.getDeclaredMethod("drawBatches");
        batches.setAccessible(true);
        Field count = field("vertexCount");
        Field data = field("data");
        Field colors = field("colors");
        assertTrue(VfxPerfMonitor.startCapture(false, detail));
        long vertices = 0;
        for (int tick = 1; tick <= 110; tick++) {
            for (var playback : effects) assertTrue(playback.tick(null));
            if (tick < 30 || (tick & 1) != 0) continue;
            budget.reset();
            long h = HASH_OFFSET;
            for (var playback : effects) {
                VfxGeometry geometry = playback.extract(view.camera, .375f, false, budget);
                for (var batch : (VfxGeometry.QuadBatch[]) batches.invoke(geometry)) {
                    int n = count.getInt(batch);
                    h = (h ^ n) * HASH_PRIME;
                    if (n == 0) continue;
                    var values = (float[]) data.get(batch);
                    var argb = (int[]) colors.get(batch);
                    for (int i = 0; i < n * 5; i++) h = (h ^ Float.floatToRawIntBits(values[i])) * HASH_PRIME;
                    for (int i = 0; i < n; i++) h = (h ^ argb[i]) * HASH_PRIME;
                    vertices += n;
                }
            }
            out.add((h ^ budget.usedVertices()) * HASH_PRIME);
            VfxPerfMonitor.endBudget(budget);
            VfxPerfMonitor.beginFrameBucket();
            VfxPerfMonitor.onFramePost(null);
        }
        Path path = VfxPerfMonitor.saveCapture(OUT);
        Path target = Files.move(path, view.csv(detail), StandardCopyOption.REPLACE_EXISTING);
        return new Trace(out, vertices, target);
    }

    private static Field field(String name) throws Exception {
        var f = VfxGeometry.QuadBatch.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
