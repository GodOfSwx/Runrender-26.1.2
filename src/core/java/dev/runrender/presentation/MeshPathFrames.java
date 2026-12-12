package dev.runrender.presentation;

import dev.runrender.model.PathSpec;

import java.util.Arrays;

/** Optional rigid transforms for meshes sampled directly on their path between ticks. */
final class MeshPathFrames {
    static final int POSITION_BASIS = 0;
    static final int ORIENTATION_BASIS = 9;
    static final int AUTHORED_ROTATION = 18;
    static final int ORIGIN = 27;
    private static final int STRIDE = 30;

    private PathSpec[] paths;
    private double[] transforms;

    MeshPathFrames(int capacity) {
        paths = new PathSpec[capacity];
        transforms = new double[capacity * STRIDE];
    }

    void ensureCapacity(int n) {
        if (n <= paths.length) return;
        paths = Arrays.copyOf(paths, n);
        transforms = Arrays.copyOf(transforms, n * STRIDE);
    }

    void clear(int i) { paths[i] = null; }
    void clearAll() { Arrays.fill(paths, null); }
    PathSpec path(int i) { return paths[i]; }
    double[] transforms() { return transforms; }
    int offset(int i) { return i * STRIDE; }

    void set(int i, PathSpec path, double[] transform) {
        paths[i] = path;
        System.arraycopy(transform, 0, transforms, offset(i), STRIDE);
    }

    void copyFrom(MeshPathFrames source, int count) {
        if (source == null) {
            clearAll();
            return;
        }
        System.arraycopy(source.paths, 0, paths, 0, count);
        System.arraycopy(source.transforms, 0, transforms, 0, count * STRIDE);
        Arrays.fill(paths, count, paths.length, null);
    }
}
