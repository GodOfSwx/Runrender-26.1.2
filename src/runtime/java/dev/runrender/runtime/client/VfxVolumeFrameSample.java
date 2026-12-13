package dev.runrender.runtime.client;

import java.util.Arrays;

/** One reusable CPU sample; counters never extend or split the asynchronous GPU queries. */
final class VfxVolumeFrameSample {
    static final String HEADER =
            "volume_extract_cpu_ns,volume_slice_cpu_ns,volume_vanilla_quads,volume_soft_quads,volume_overflow_calls,"
            + "raymarch_prepare_cpu_ns,raymarch_encode_cpu_ns,raymarch_depth_copy_cpu_ns,raymarch_composite_cpu_ns,"
            + "raymarch_full_boxes,raymarch_half_boxes,raymarch_depth_copies";
    static final int COLUMNS = 12;

    private final long[] values = new long[COLUMNS];

    void recordExtract(long elapsed) {
        values[0] += elapsed;
    }

    void recordSlice(long elapsed, int vanillaQuads, int softQuads, boolean overflow) {
        values[1] += elapsed;
        values[2] += vanillaQuads;
        values[3] += softQuads;
        if (overflow) values[4]++;
    }

    void recordRaymarch(long prepare, long encode, long depthCopy, long composite,
                        int boxes, boolean half, boolean copiedDepth) {
        values[5] += prepare;
        values[6] += encode;
        values[7] += depthCopy;
        values[8] += composite;
        values[half ? 10 : 9] += boxes;
        if (copiedDepth) values[11]++;
    }

    void clear() {
        Arrays.fill(values, 0L);
    }

    void copyTo(long[] destination, int offset) {
        System.arraycopy(values, 0, destination, offset, COLUMNS);
    }
}
