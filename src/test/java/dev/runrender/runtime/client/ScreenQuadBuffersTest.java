package dev.runrender.runtime.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.GpuDeviceBackend;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Blaze3D device with an injected backend; no window, driver or retained native index pointer. */
final class ScreenQuadBuffersTest {
    private final ScreenQuadBuffers buffers = new ScreenQuadBuffers("test", "test_snapshot", 16, 8192);
    private final List<Buffer> allocated = new ArrayList<>();
    private final List<Texture> textures = new ArrayList<>();
    private final List<View> views = new ArrayList<>();
    private Throwable vertexFailure, indexFailure, viewFailure;
    private RuntimeException closeFailure;

    private final GpuDevice device = new GpuDevice((GpuDeviceBackend) Proxy.newProxyInstance(
            GpuDeviceBackend.class.getClassLoader(), new Class<?>[]{GpuDeviceBackend.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "createBuffer" -> {
                    int usage = (int) args[1];
                    long size;
                    if (args[2] instanceof ByteBuffer data) {
                        assertEquals(GpuBuffer.USAGE_INDEX, usage);
                        verifyIndices(data);
                        if (indexFailure != null) throw indexFailure;
                        size = data.remaining();
                    } else {
                        assertEquals(GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, usage);
                        if (vertexFailure != null) throw vertexFailure;
                        size = (long) args[2];
                    }
                    var buffer = new Buffer(usage, size, closeFailure);
                    allocated.add(buffer);
                    yield buffer;
                }
                case "createTexture" -> {
                    var texture = new Texture((int) args[1], (TextureFormat) args[2], (int) args[3], (int) args[4]);
                    textures.add(texture);
                    yield texture;
                }
                case "createTextureView" -> {
                    if (viewFailure != null) throw viewFailure;
                    var view = new View((Texture) args[0]);
                    views.add(view);
                    yield view;
                }
                default -> throw new AssertionError(method);
            }));

    private static void verifyIndices(ByteBuffer data) {
        assertTrue(data.isDirect());
        int[] corners = {0, 1, 2, 0, 2, 3};
        assertEquals(0, data.remaining() % (6 * Short.BYTES));
        for (int i = 0; i < data.remaining() / Short.BYTES; i++) {
            assertEquals(4 * (i / 6) + corners[i % 6], Short.toUnsignedInt(data.getShort(i * Short.BYTES)));
        }
    }

    @AfterEach
    void clear() {
        buffers.clear();
        buffers.clear();
        for (var resource : allocated) assertEquals(1, resource.closes);
        for (var resource : textures) assertEquals(1, resource.closes);
        for (var resource : views) assertEquals(1, resource.closes);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedGrowthKeepsCompletePreviousSetAndCanRetry(boolean failIndex) {
        var previous = buffers.ensureVertexBuffer(device, 4);
        var previousIndices = buffers.indices();
        var previousCpu = buffers.cpuVertices();
        var failure = new OutOfMemoryError("simulated allocation failure");
        if (failIndex) indexFailure = failure;
        else vertexFailure = failure;
        assertSame(failure, assertThrows(OutOfMemoryError.class, () -> buffers.ensureVertexBuffer(device, 513)));
        assertEquals(512, buffers.capacity());
        assertSame(previous, buffers.ensureVertexBuffer(device, 512));
        assertSame(previousIndices, buffers.indices());
        assertSame(previousCpu, buffers.cpuVertices());
        assertFalse(previous.isClosed());
        assertFalse(previousIndices.isClosed());
        if (failIndex) assertTrue(allocated.getLast().isClosed());

        indexFailure = vertexFailure = null;
        var replacement = buffers.ensureVertexBuffer(device, 513);
        assertEquals(1024, buffers.capacity());
        assertEquals(1024 * 4 * 16, buffers.cpuVertices().capacity());
        assertEquals(buffers.cpuVertices().capacity(), replacement.size());
        assertEquals(1024 * 6 * Short.BYTES, buffers.indices().size());
        assertTrue(previous.isClosed());
        assertTrue(previousIndices.isClosed());
        assertFalse(replacement.isClosed());
        assertFalse(buffers.indices().isClosed());
        assertSame(replacement, buffers.ensureVertexBuffer(device, 1024));
        assertEquals(failIndex ? 5 : 4, allocated.size());
    }

    @Test
    void failedFirstUploadPreservesOriginalFailureAndCanAllocateToTheCap() {
        indexFailure = new IllegalStateException("index failed");
        closeFailure = new IllegalArgumentException("release failed");
        var error = assertThrows(IllegalStateException.class, () -> buffers.ensureVertexBuffer(device, 1));
        assertSame(indexFailure, error);
        assertArrayEquals(new Throwable[]{closeFailure}, error.getSuppressed());
        assertEquals(0, buffers.capacity());
        assertNull(buffers.cpuVertices());
        assertNull(buffers.indices());
        closeFailure = null;
        indexFailure = null;
        buffers.ensureVertexBuffer(device, 9000);
        assertEquals(8192, buffers.capacity());
    }

    @Test
    void oldReleaseFailureLeavesReplacementUsableAndAttemptsBothCloses() {
        closeFailure = new IllegalStateException("release failed");
        buffers.ensureVertexBuffer(device, 10);
        closeFailure = null;
        assertSame(allocated.getFirst().failure,
                assertThrows(IllegalStateException.class, () -> buffers.ensureVertexBuffer(device, 1024)));
        assertEquals(1, allocated.get(0).closes);
        assertEquals(1, allocated.get(1).closes);
        assertSame(allocated.get(2), buffers.ensureVertexBuffer(device, 1024));
        assertSame(allocated.get(3), buffers.indices());
    }

    @Test
    void sameSizeFormatChangeCannotCacheTextureWithoutView() {
        var first = buffers.ensureSnapshot(device, TextureFormat.RGBA8, 1920, 1080);
        viewFailure = new IllegalStateException("view failed");
        assertSame(viewFailure, assertThrows(IllegalStateException.class,
                () -> buffers.ensureSnapshot(device, TextureFormat.RED8, 1920, 1080)));
        assertTrue(textures.get(1).isClosed());
        assertFalse(first.isClosed());
        assertFalse(first.texture().isClosed());
        assertSame(first, buffers.ensureSnapshot(device, TextureFormat.RGBA8, 1920, 1080));

        viewFailure = null;
        var retry = buffers.ensureSnapshot(device, TextureFormat.RED8, 1920, 1080);
        assertSame(retry, buffers.ensureSnapshot(device, TextureFormat.RED8, 1920, 1080));
        assertTrue(first.isClosed());
        assertTrue(first.texture().isClosed());
        assertEquals(3, textures.size());
        assertNotSame(retry, buffers.ensureSnapshot(device, TextureFormat.RED8, 960, 540));
        assertTrue(retry.isClosed());
    }

    private static final class Buffer extends GpuBuffer {
        private final RuntimeException failure;
        private int closes;

        Buffer(int usage, long size, RuntimeException failure) {
            super(usage, size);
            this.failure = failure;
        }

        @Override public boolean isClosed() { return closes > 0; }
        @Override public void close() {
            closes++;
            if (failure != null) throw failure;
        }
    }

    private static final class Texture extends GpuTexture {
        private int closes;

        Texture(int usage, TextureFormat format, int width, int height) {
            super(usage, "test", format, width, height, 1, 1);
        }

        @Override public boolean isClosed() { return closes > 0; }
        @Override public void close() { closes++; }
    }

    private static final class View extends GpuTextureView {
        private int closes;

        View(Texture texture) { super(texture, 0, 1); }
        @Override public boolean isClosed() { return closes > 0; }
        @Override public void close() {
            assertFalse(texture().isClosed());
            closes++;
        }
    }
}
