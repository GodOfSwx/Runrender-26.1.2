package dev.runrender.runtime.client;

import java.util.Arrays;

/** CPU geometry attribution for an explicit capture; no per-playback or per-frame objects. */
final class VfxGeometryFrameSample {
    static final int POSE = 0, ELEMENTS = 1, ELEMENT_MESH = 2, LOD = 3, RIBBON = 4,
            ARC = 5, PARTICLE = 6, TRAIL = 7, VOLUME = 8;
    static final int COLUMNS = 15;
    static final String HEADER = "geom_pose_cpu_ns,geom_elements_cpu_ns,geom_element_mesh_cpu_ns,geom_lod_cpu_ns,"
            + "geom_ribbon_cpu_ns,geom_arc_cpu_ns,geom_particle_cpu_ns,geom_trail_cpu_ns,geom_volume_cpu_ns,"
            + "geom_ribbon_points,geom_trail_points,geom_particle_inputs,geom_volume_inputs,"
            + "geom_ribbon_quads,geom_trail_quads";

    private final long[] values = new long[COLUMNS];

    void recordTime(int stage, long elapsed) { values[stage] += elapsed; }

    void recordCounts(int ribbonPoints, int trailPoints, int particles, int volumes, int ribbonQuads, int trailQuads) {
        values[9] += ribbonPoints;
        values[10] += trailPoints;
        values[11] += particles;
        values[12] += volumes;
        values[13] += ribbonQuads;
        values[14] += trailQuads;
    }

    void clear() { Arrays.fill(values, 0L); }

    void copyTo(long[] destination, int offset) {
        System.arraycopy(values, 0, destination, offset, COLUMNS);
    }
}
