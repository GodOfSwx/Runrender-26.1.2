package dev.runrender.runtime.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** Render-thread owner of one pass's snapshot and indexed quad uploads. Allocate only on growth/resize. */
final class ScreenQuadBuffers {
    private static final int INITIAL_QUADS = 512;

    private final String label;
    private final String snapshotLabel;
    private final int stride;
    private final int maxQuads;
    private GpuTextureView snapshot;
    private GpuBuffer vertices;
    private GpuBuffer indices;
    private ByteBuffer cpuVertices;
    private int capacity;

    ScreenQuadBuffers(String label, String snapshotLabel, int stride, int maxQuads) {
        this.label = label;
        this.snapshotLabel = snapshotLabel;
        this.stride = stride;
        this.maxQuads = maxQuads;
    }

    ByteBuffer cpuVertices() { return cpuVertices; }
    GpuBuffer indices() { return indices; }
    int capacity() { return capacity; }

    GpuTextureView ensureSnapshot(GpuDevice device, TextureFormat format, int width, int height) {
        if (snapshot != null && snapshot.getWidth(0) == width && snapshot.getHeight(0) == height
                && snapshot.texture().getFormat() == format) {
            return snapshot;
        }
        GpuTexture texture = device.createTexture(() -> snapshotLabel,
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, format, width, height, 1, 1);
        GpuTextureView next;
        try {
            next = device.createTextureView(texture);
        } catch (RuntimeException | Error failure) {
            closeAfterFailure(texture, failure);
            throw failure;
        }
        GpuTextureView previous = snapshot;
        snapshot = next;
        releaseSnapshot(previous);
        return next;
    }

    GpuBuffer ensureVertexBuffer(GpuDevice device, int neededQuads) {
        int required = Math.clamp(neededQuads, INITIAL_QUADS, maxQuads);
        if (required <= capacity) return vertices;
        int nextCapacity = Math.min(maxQuads, Integer.highestOneBit(required - 1) << 1);
        ByteBuffer nextCpu = MemoryUtil.memAlloc(nextCapacity * 4 * stride);
        GpuBuffer nextVertices = null;
        GpuBuffer nextIndices;
        try {
            nextVertices = device.createBuffer(() -> label + "_vbo",
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, nextCpu.capacity());
            nextIndices = uploadIndices(device, nextCapacity);
        } catch (RuntimeException | Error failure) {
            MemoryUtil.memFree(nextCpu);
            if (nextVertices != null) closeAfterFailure(nextVertices, failure);
            throw failure;
        }
        // Publish all three handles and their matching capacity before retiring the old set.
        replace(nextVertices, nextIndices, nextCpu, nextCapacity);
        return nextVertices;
    }

    private GpuBuffer uploadIndices(GpuDevice device, int quads) {
        ByteBuffer data = MemoryUtil.memAlloc(quads * 6 * Short.BYTES);
        try {
            for (int q = 0; q < quads; q++) {
                int v = q * 4;
                data.putShort((short) v).putShort((short) (v + 1)).putShort((short) (v + 2));
                data.putShort((short) v).putShort((short) (v + 2)).putShort((short) (v + 3));
            }
            return device.createBuffer(() -> label + "_ibo", GpuBuffer.USAGE_INDEX, data.flip());
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void replace(GpuBuffer nextVertices, GpuBuffer nextIndices, ByteBuffer nextCpu, int nextCapacity) {
        GpuBuffer previousVertices = vertices;
        GpuBuffer previousIndices = indices;
        ByteBuffer previousCpu = cpuVertices;
        vertices = nextVertices;
        indices = nextIndices;
        cpuVertices = nextCpu;
        capacity = nextCapacity;
        if (previousCpu != null) MemoryUtil.memFree(previousCpu);
        try {
            if (previousVertices != null) previousVertices.close();
        } finally {
            if (previousIndices != null) previousIndices.close();
        }
    }

    void clear() {
        GpuTextureView previous = snapshot;
        snapshot = null;
        try {
            releaseSnapshot(previous);
        } finally {
            replace(null, null, null, 0);
        }
    }

    private static void releaseSnapshot(GpuTextureView view) {
        if (view == null) return;
        GpuTexture texture = view.texture();
        try {
            view.close();
        } finally {
            texture.close();
        }
    }

    private static void closeAfterFailure(AutoCloseable resource, Throwable failure) {
        try {
            resource.close();
        } catch (Exception | Error cleanup) {
            if (failure != cleanup) failure.addSuppressed(cleanup);
        }
    }
}
