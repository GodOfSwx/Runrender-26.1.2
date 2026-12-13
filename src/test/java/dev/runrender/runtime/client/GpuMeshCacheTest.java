package dev.runrender.runtime.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.GpuDeviceBackend;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Real indexed mesh packing and cache ownership, without a window or a graphics driver. */
final class GpuMeshCacheTest {
    private final ObjMesh mesh = ObjMesh.parse("""
            v 0 0 0
            v 1 0 0
            v 0 1 0
            f 1 2 3
            """, null, false);
    private final List<Buffer> acquired = new ArrayList<>();
    private Throwable indexFailure;
    private RuntimeException closeFailure;

    // Only the device backend is simulated. Never retain the temporary native ByteBuffers.
    private final GpuDevice device = new GpuDevice((GpuDeviceBackend) Proxy.newProxyInstance(
            GpuDeviceBackend.class.getClassLoader(), new Class<?>[]{GpuDeviceBackend.class},
            (proxy, method, args) -> {
                assertEquals("createBuffer", method.getName());
                int usage = (int) args[1];
                ByteBuffer data = (ByteBuffer) args[2];
                assertTrue(data.isDirect());
                if ((usage & GpuBuffer.USAGE_INDEX) != 0) {
                    assertEquals(GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, usage);
                    assertEquals(3 * Short.BYTES, data.remaining());
                    for (int i = 0; i < 3; i++) assertEquals(mesh.triIndices()[i], data.getShort(i * Short.BYTES));
                    if (indexFailure != null) throw indexFailure;
                } else {
                    assertEquals(GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, usage);
                    assertEquals(3 * DefaultVertexFormat.ENTITY.getVertexSize(), data.remaining());
                }
                var buffer = new Buffer(usage, data.remaining(), closeFailure);
                acquired.add(buffer);
                return buffer;
            }));

    private Object getOrUpload() throws Throwable {
        return getOrUpload(mesh);
    }

    private Object getOrUpload(ObjMesh source) throws Throwable {
        var method = GpuMeshCache.class.getDeclaredMethod("getOrUpload", GpuDevice.class, ObjMesh.class);
        method.setAccessible(true);
        try {
            return method.invoke(null, device, source);
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    @AfterEach
    void clear() {
        GpuMeshCache.clear();
    }

    @Test
    void emptyMeshDoesNotAllocateAnyBuffers() throws Throwable {
        assertNull(getOrUpload(ObjMesh.EMPTY));
        assertNull(getOrUpload(null));
        assertTrue(acquired.isEmpty());
    }

    @Test
    void indexAllocationErrorReleasesVertexAndAllowsACachedRetry() throws Throwable {
        indexFailure = new OutOfMemoryError("simulated index allocation failure");
        assertSame(indexFailure, assertThrows(OutOfMemoryError.class, this::getOrUpload));
        assertEquals(1, acquired.size());
        assertEquals(1, acquired.getFirst().closes);

        indexFailure = null;
        Object retry = getOrUpload();
        assertNotNull(retry);
        assertSame(retry, getOrUpload());
        assertEquals(3, acquired.size());
        assertFalse(acquired.get(1).isClosed());
        assertFalse(acquired.get(2).isClosed());
        GpuMeshCache.clear();
        GpuMeshCache.clear();
        for (Buffer buffer : acquired) assertEquals(1, buffer.closes);
    }

    @Test
    void closeFailureDoesNotHideTheUploadException() {
        indexFailure = new IllegalStateException("simulated index upload failure");
        closeFailure = new IllegalArgumentException("simulated vertex release failure");
        var failure = assertThrows(RuntimeException.class, this::getOrUpload);
        assertEquals(1, acquired.getFirst().closes);
        assertSame(indexFailure, failure);
        assertArrayEquals(new Throwable[]{closeFailure}, failure.getSuppressed());
    }

    @Test
    void sharedBackendFailureDoesNotSuppressItself() {
        indexFailure = closeFailure = new IllegalStateException("simulated device loss");
        assertSame(indexFailure, assertThrows(IllegalStateException.class, this::getOrUpload));
        assertEquals(1, acquired.getFirst().closes);
        assertEquals(0, indexFailure.getSuppressed().length);
    }

    private static final class Buffer extends GpuBuffer {
        private final RuntimeException closeFailure;
        int closes;

        Buffer(int usage, int size, RuntimeException closeFailure) {
            super(usage, size);
            this.closeFailure = closeFailure;
        }

        @Override
        public boolean isClosed() {
            return closes > 0;
        }

        @Override
        public void close() {
            closes++;
            if (closeFailure != null) throw closeFailure;
        }
    }
}
