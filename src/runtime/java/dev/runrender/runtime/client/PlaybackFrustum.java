package dev.runrender.runtime.client;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

/** Render-thread scratch. Subtract the camera in double precision before testing the clip planes. */
final class PlaybackFrustum {
    private final Matrix4f clip = new Matrix4f();
    private final FrustumIntersection planes = new FrustumIntersection();
    private CameraRenderState camera;

    void prepare(CameraRenderState state) {
        camera = null;
        if (!state.initialized || state.isPanoramicMode || state.pos == null
                || state.viewRotationMatrix == null || state.projectionMatrix == null
                || state.projectionMatrix.m23() != -1.0f) return;
        state.projectionMatrix.mul(state.viewRotationMatrix, clip);
        if (!clip.isFinite()) return;
        planes.set(clip);
        camera = state;
    }

    boolean intersects(double x, double y, double z, double extent) {
        if (camera == null || !Double.isFinite(extent)) return true;
        x -= camera.pos.x;
        y -= camera.pos.y;
        z -= camera.pos.z;
        return planes.testAab((float) (x - extent), (float) (y - extent), (float) (z - extent),
                (float) (x + extent), (float) (y + extent), (float) (z + extent));
    }
}
