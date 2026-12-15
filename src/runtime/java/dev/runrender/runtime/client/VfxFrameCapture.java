package dev.runrender.runtime.client;

import java.io.IOException;
import java.io.Writer;

/** Bounded diagnostic capture. Recording and joining GPU results allocate no per-frame objects. */
final class VfxFrameCapture {
    static final int CAPACITY = 65_536;
    private static final String HEADER =
            "frame_seq,epoch,frame_ns,vertex_timing_on,quadbatch_cpu_ns,quadbatch_calls,"
            + "plain_vertices,textured_vertices,interp_ns,geom_ns,submit_cpu_ns,extract_and_submit_cpu_ns,"
            + "terrain_extract_cpu_ns,custom_pass_cpu_ns,visible_playbacks,sampled_playbacks,budget_vertices,"
            + "dropped_quads,budget_limited,gpu_status,gpu_pass_mask,gpu_mesh_ns,gpu_distortion_ns,"
            + "gpu_raymarch_ns,gpu_soft_ns,trail_lod_on,particle_trail_points_skipped,ribbon_segments_skipped";
    private static final int LOD_FLAG = 25;
    private static final int COLUMNS = 28;
    private static final String TICK_HEADER = "client_tick_count,client_tick_elapsed_ns,vfx_playback_tick_ns";
    private static final int TICK_COLUMNS = 3;
    private static final int GPU_STATUS = 19;
    private static final int GPU_MESH = 21;
    static final int GPU_NONE = 0, GPU_PENDING = 1, GPU_COMPLETE = 2, GPU_DROPPED = 3, GPU_CANCELED = 4;
    private static final String[] GPU_STATUS_NAMES = {"none", "pending", "complete", "dropped", "canceled"};

    private final int capacity;
    private long[] rows;
    private long[] volumeRows;
    private long[] geometryRows;
    private long[] tickRows;
    private int size;
    private boolean recording;
    private long firstSeq, lastPostNs;

    VfxFrameCapture(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
    }

    boolean isRecording() { return recording; }
    boolean isRecordingVolume() { return recording && volumeRows != null; }
    boolean isRecordingGeometry() { return recording && geometryRows != null; }
    boolean isRecordingTicks() { return recording && tickRows != null; }
    int size() { return size; }
    boolean isFull() { return size == capacity; }

    void start() { start(false); }

    void start(boolean volume) { start(volume, false); }

    void start(boolean volume, boolean geometry) { start(volume, geometry, false); }

    void start(boolean volume, boolean geometry, boolean ticks) {
        if (size != 0 || recording) throw new IllegalStateException("Save or discard the previous capture first");
        if (rows == null) rows = new long[Math.multiplyExact(capacity, COLUMNS)];
        volumeRows = volume ? new long[Math.multiplyExact(capacity, VfxVolumeFrameSample.COLUMNS)] : null;
        geometryRows = geometry ? new long[Math.multiplyExact(capacity, VfxGeometryFrameSample.COLUMNS)] : null;
        tickRows = ticks ? new long[Math.multiplyExact(capacity, TICK_COLUMNS)] : null;
        firstSeq = lastPostNs = 0L;
        recording = true;
    }

    void stop() { recording = false; }

    void discard() {
        stop();
        size = 0;
        rows = null;
        volumeRows = null;
        geometryRows = null;
        tickRows = null;
    }

    void recordCpu(long seq, long epoch, long postNs, boolean vertexTiming, long vertexNs, int calls,
                   long plainVertices, long texturedVertices, long interpNs, long geomNs, long submitNs,
                   long extractAndSubmitNs, long terrainNs, long customPassNs, int visible, int sampled,
                   int budgetVertices, int droppedQuads, boolean limited, int gpuStatus, int gpuMask) {
        if (!recording) return;
        if (size == 0) firstSeq = seq;
        // Render frame sequence is monotonic; if frames are skipped, keep the gap rather than misjoin GPU data.
        int i = COLUMNS * size++;
        rows[i++] = seq;
        rows[i++] = epoch;
        rows[i++] = size == 1 ? -1 : Math.max(0L, postNs - lastPostNs);
        lastPostNs = postNs;
        rows[i++] = vertexTiming ? 1 : 0;
        rows[i++] = vertexTiming ? vertexNs : -1;
        rows[i++] = vertexTiming ? calls : -1;
        rows[i++] = vertexTiming ? plainVertices : -1;
        rows[i++] = vertexTiming ? texturedVertices : -1;
        rows[i++] = interpNs;
        rows[i++] = geomNs;
        rows[i++] = submitNs;
        rows[i++] = extractAndSubmitNs;
        rows[i++] = terrainNs;
        rows[i++] = customPassNs;
        rows[i++] = visible;
        rows[i++] = sampled;
        rows[i++] = budgetVertices;
        rows[i++] = droppedQuads;
        rows[i++] = limited ? 1 : 0;
        rows[i++] = gpuStatus;
        rows[i] = gpuMask;
        int lod = (size - 1) * COLUMNS + LOD_FLAG;
        rows[lod] = rows[lod + 1] = rows[lod + 2] = 0L;
        if (tickRows != null) {
            int tick = (size - 1) * TICK_COLUMNS;
            tickRows[tick] = tickRows[tick + 1] = tickRows[tick + 2] = -1L;
        }
        if (isFull()) stop();
    }

    void recordTrailLod(long seq, long epoch, boolean active, long trailPoints, long ribbonSegments) {
        if (size == 0) return;
        int i = (size - 1) * COLUMNS;
        if (rows[i] != seq || rows[i + 1] != epoch) return;
        rows[i + LOD_FLAG] = active ? 1 : 0;
        rows[i + LOD_FLAG + 1] = active ? trailPoints : 0;
        rows[i + LOD_FLAG + 2] = active ? ribbonSegments : 0;
    }

    void recordVolume(long seq, long epoch, VfxVolumeFrameSample sample) {
        if (volumeRows == null || size == 0) return;
        int i = (size - 1) * COLUMNS;
        if (rows[i] != seq || rows[i + 1] != epoch) return;
        // The last CPU row may have stopped recording by filling the capture.
        sample.copyTo(volumeRows, (size - 1) * VfxVolumeFrameSample.COLUMNS);
    }

    void recordGeometry(long seq, long epoch, VfxGeometryFrameSample sample) {
        if (geometryRows == null || size == 0) return;
        int i = (size - 1) * COLUMNS;
        if (rows[i] != seq || rows[i + 1] != epoch) return;
        sample.copyTo(geometryRows, (size - 1) * VfxGeometryFrameSample.COLUMNS);
    }

    void recordTimingDetail(long seq, long epoch, int ticks, long tickNs, long playbackNs) {
        if (tickRows == null || size == 0) return;
        int i = (size - 1) * COLUMNS;
        if (rows[i] != seq || rows[i + 1] != epoch) return;
        int offset = (size - 1) * TICK_COLUMNS;
        tickRows[offset] = ticks;
        tickRows[offset + 1] = tickNs;
        tickRows[offset + 2] = playbackNs;
    }

    void recordGpu(long seq, long epoch, long meshNs, long distortionNs, long raymarchNs, long softNs) {
        int i = pendingRow(seq, epoch);
        if (i < 0) return;
        rows[i + GPU_STATUS] = GPU_COMPLETE;
        rows[i + GPU_MESH] = meshNs;
        rows[i + GPU_MESH + 1] = distortionNs;
        rows[i + GPU_MESH + 2] = raymarchNs;
        rows[i + GPU_MESH + 3] = softNs;
    }

    void dropGpu(long seq, long epoch) {
        int i = pendingRow(seq, epoch);
        if (i >= 0) rows[i + GPU_STATUS] = GPU_DROPPED;
    }

    void cancelGpu(long seq, long epoch) {
        int i = pendingRow(seq, epoch);
        if (i >= 0) rows[i + GPU_STATUS] = GPU_CANCELED;
    }

    private int pendingRow(long seq, long epoch) {
        if (size == 0 || seq < firstSeq) return -1;
        long guess = seq - firstSeq;
        int row;
        if (guess < size && rows[(int) guess * COLUMNS] == seq) {
            row = (int) guess;
        } else {
            // Most frames are contiguous. Fall back to a bounded binary search if one was skipped.
            int lo = 0, hi = size - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                long candidate = rows[mid * COLUMNS];
                if (candidate < seq) lo = mid + 1;
                else if (candidate > seq) hi = mid - 1;
                else { lo = mid; break; }
            }
            if (lo >= size || rows[lo * COLUMNS] != seq) return -1;
            row = lo;
        }
        int i = row * COLUMNS;
        return rows[i + 1] == epoch && rows[i + GPU_STATUS] == GPU_PENDING ? i : -1;
    }

    void writeCsv(Writer out) throws IOException {
        out.write(HEADER);
        if (volumeRows != null) {
            out.write(',');
            out.write(VfxVolumeFrameSample.HEADER);
        }
        if (geometryRows != null) {
            out.write(',');
            out.write(VfxGeometryFrameSample.HEADER);
        }
        if (tickRows != null) {
            out.write(',');
            out.write(TICK_HEADER);
        }
        out.write('\n');
        for (int row = 0; row < size; row++) {
            int i = row * COLUMNS;
            int status = (int) rows[i + GPU_STATUS];
            int mask = (int) rows[i + GPU_STATUS + 1];
            for (int col = 0; col < COLUMNS; col++) {
                if (col != 0) out.write(',');
                if (col == GPU_STATUS) {
                    out.write(GPU_STATUS_NAMES[status]);
                } else if (col >= GPU_MESH && col < GPU_MESH + 4 && (status != GPU_COMPLETE || (mask & (1 << (col - GPU_MESH))) == 0)) {
                    // Not sampled, not available yet, or rejected: never report it as a zero-duration draw.
                    continue;
                } else {
                    long value = rows[i + col];
                    if (value >= 0) out.write(Long.toString(value));
                }
            }
            if (volumeRows != null) {
                int volumeOffset = row * VfxVolumeFrameSample.COLUMNS;
                for (int j = 0; j < VfxVolumeFrameSample.COLUMNS; j++) {
                    out.write(',');
                    out.write(Long.toString(volumeRows[volumeOffset + j]));
                }
            }
            if (geometryRows != null) {
                int geometryOffset = row * VfxGeometryFrameSample.COLUMNS;
                for (int j = 0; j < VfxGeometryFrameSample.COLUMNS; j++) {
                    out.write(',');
                    out.write(Long.toString(geometryRows[geometryOffset + j]));
                }
            }
            if (tickRows != null) {
                int tickOffset = row * TICK_COLUMNS;
                for (int j = 0; j < TICK_COLUMNS; j++) {
                    out.write(',');
                    long value = tickRows[tickOffset + j];
                    if (value >= 0) out.write(Long.toString(value));
                }
            }
            out.write('\n');
        }
    }
}
