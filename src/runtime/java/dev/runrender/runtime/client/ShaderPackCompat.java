package dev.runrender.runtime.client;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Zero-allocation runtime compatibility gate for Iris / external shader packs.
 *
 * <p>When an Iris shader pack is active in {@link Mode#AUTO}, RunRender automatically routes 3D meshes
 * through the vanilla {@code SubmitCustomGeometryEvent} CPU fallback ({@link VfxGeometry}) and skips
 * the custom screen-space {@link DistortionPipeline} copy pass to avoid G-buffer / deferred pass conflicts.
 */
public final class ShaderPackCompat {
    public enum Mode {
        AUTO,
        FORCE_GPU,
        FORCE_VANILLA
    }

    private static final MethodHandle IRIS_IN_USE = resolveIrisInUseHandle();
    private static volatile Mode mode = Mode.AUTO;
    private static volatile BooleanSupplier testDetectorOverride;

    private ShaderPackCompat() {}

    private static MethodHandle resolveIrisInUseHandle() {
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Method getInstance = apiClass.getMethod("getInstance");
            Object instance = getInstance.invoke(null);
            if (instance == null) {
                return null;
            }
            Method inUse = apiClass.getMethod("isShaderPackInUse");
            return MethodHandles.publicLookup()
                    .unreflect(inUse)
                    .bindTo(instance)
                    .asType(MethodType.methodType(boolean.class));
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Mode mode() {
        return mode;
    }

    public static void setMode(Mode next) {
        mode = Objects.requireNonNull(next, "mode");
    }

    public static boolean isIrisPresent() {
        return IRIS_IN_USE != null;
    }

    /** Returns {@code true} when an Iris shader pack is currently enabled (zero heap allocation). */
    public static boolean isShaderPackActive() {
        BooleanSupplier override = testDetectorOverride;
        if (override != null) {
            return override.getAsBoolean();
        }
        if (IRIS_IN_USE == null) {
            return false;
        }
        try {
            return (boolean) IRIS_IN_USE.invokeExact();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns {@code true} when custom GLSL passes ({@link GpuMeshCache}, {@link DistortionPipeline})
     * should run. Returns {@code false} to fall back cleanly to vanilla {@code SubmitCustomGeometryEvent}.
     */
    public static boolean useCustomGpuPipelines() {
        if (VfxRenderToggle.MINIMAL.active()) return false;
        return switch (mode) {
            case FORCE_GPU -> true;
            case FORCE_VANILLA -> false;
            case AUTO -> !isShaderPackActive();
        };
    }

    static void setTestDetectorOverride(BooleanSupplier detector) {
        testDetectorOverride = detector;
    }

    static void resetForTest() {
        mode = Mode.AUTO;
        testDetectorOverride = null;
    }
}
