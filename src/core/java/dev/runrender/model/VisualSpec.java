package dev.runrender.model;

/** Visual appearance specifications rendered via presentation views. */
public final class VisualSpec {
    private VisualSpec() {}

    public record MaterialSpec(VectorExpr colorRgb, ScalarExpr alpha, String texture, BlendMode blend) {
        public static final MaterialSpec WHITE = new MaterialSpec(
                VectorExpr.ONE, ScalarExpr.constant(1.0), null, BlendMode.ALPHA);
    }

    public sealed interface ElementVisual permits Billboard, Plane, Radial, Ribbon, VolumeSmoke, Arc, Distortion, Mesh {}

    public record Billboard(double width, double height, ScalarExpr spin, boolean axialBeam) implements ElementVisual {
        public Billboard {
            if (!Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0) {
                throw new VdfException("MODEL_VISUAL", "billboard", "Billboard width and height must be positive");
            }
        }
    }

    /** A quad in the element's right/up plane. */
    public record Plane(double width, double height) implements ElementVisual {
        public Plane {
            if (!Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0) {
                throw new VdfException("MODEL_VISUAL", "plane", "Plane width and height must be positive");
            }
        }
    }

    /** A vertex-colored disc or ring, facing the camera or the element's plane. */
    public record Radial(double diameter, double innerDiameter, Facing facing) implements ElementVisual {
        public enum Facing { CAMERA, ELEMENT }

        public Radial {
            if (!Double.isFinite(diameter) || !Double.isFinite(innerDiameter)
                    || diameter <= 0 || innerDiameter < 0 || innerDiameter >= diameter) {
                throw new VdfException("MODEL_VISUAL", "radial", "Expected 0 <= innerDiameter < diameter");
            }
        }
    }

    public record Ribbon(int maxPoints, double pointSpacing, double lifetime,
                         Curve widthOverLife, Curve.ColorCurve colorOverLife,
                         Facing facing, double tileLength, int tubeSides) implements ElementVisual {
        public enum Facing { CAMERA, SURFACE, TUBE }

        public Ribbon(int maxPoints, double pointSpacing, double lifetime,
                      Curve widthOverLife, Curve.ColorCurve colorOverLife) {
            this(maxPoints, pointSpacing, lifetime, widthOverLife, colorOverLife, Facing.CAMERA, 0.0, 8);
        }

        public Ribbon(int maxPoints, double pointSpacing, double lifetime,
                      Curve widthOverLife, Curve.ColorCurve colorOverLife, Facing facing) {
            this(maxPoints, pointSpacing, lifetime, widthOverLife, colorOverLife, facing, 0.0, 8);
        }

        public Ribbon(int maxPoints, double pointSpacing, double lifetime,
                      Curve widthOverLife, Curve.ColorCurve colorOverLife, Facing facing, double tileLength) {
            this(maxPoints, pointSpacing, lifetime, widthOverLife, colorOverLife, facing, tileLength, 8);
        }

        public Ribbon {
            if (maxPoints < 2 || !Double.isFinite(pointSpacing) || pointSpacing <= 0
                    || !Double.isFinite(lifetime) || lifetime <= 0 || facing == null
                    || !Double.isFinite(tileLength) || tileLength < 0.0
                    || tubeSides < 3 || tubeSides > 24) {
                throw new VdfException("MODEL_VISUAL", "ribbon", "Ribbon requires maxPoints >= 2, spacing > 0, lifetime > 0, tubeSides in [3,24]");
            }
        }
    }

    /** 3D volumetric smoke cloud sliced back-to-front along camera view direction. */
    public record VolumeSmoke(
            Shape shape,
            double radius,
            double height,
            double noiseScale,
            double density,
            double absorption,
            double emission,
            int slices,
            int gridResolution,
            Vec3 drift,
            double turbulence,
            Curve densityOverLife,
            Curve scaleOverLife,
            Vec3 coreColor,
            Vec3 smokeColor,
            double swirl
    ) implements ElementVisual {
        public enum Shape { SPHERE, CYLINDER, BOX, PLUME, FUNNEL }

        public VolumeSmoke(
                Shape shape, double radius, double height, double noiseScale,
                double density, double absorption, double emission, int slices, int gridResolution,
                Vec3 drift, double turbulence, Curve densityOverLife, Curve scaleOverLife,
                Vec3 coreColor, Vec3 smokeColor
        ) {
            this(shape, radius, height, noiseScale, density, absorption, emission, slices, gridResolution,
                    drift, turbulence, densityOverLife, scaleOverLife, coreColor, smokeColor, 0.0);
        }

        public VolumeSmoke {
            if (!Double.isFinite(radius) || radius <= 0 || !Double.isFinite(height) || height <= 0
                    || !Double.isFinite(noiseScale) || noiseScale <= 0
                    || !Double.isFinite(density) || density <= 0
                    || !Double.isFinite(swirl)
                    || slices < 2 || slices > 32
                    || gridResolution < 3 || gridResolution > 17) {
                throw new VdfException("MODEL_VISUAL", "volume", "Invalid volume smoke geometry or resolution");
            }
        }
    }

    /** Segmented electric arcs. RADIAL joins concentric surfaces and can continue along the outer surface. */
    public record Arc(
            Distribution distribution,
            int arcCount,
            int segments,
            double minRadius,
            double maxRadius,
            double width,
            double glowWidth,
            double coreRatio,
            double jitter,
            double forkChance,
            double pulseFrequency,
            long seed,
            boolean surfaceFollow,
            double surfaceSpan,
            Vec3 surfaceColor
    ) implements ElementVisual {
        public enum Distribution { SPHERE, CYLINDER, CONE, AXIAL, RADIAL }

        public Arc(Distribution distribution, int arcCount, int segments, double minRadius, double maxRadius,
                   double width, double glowWidth, double coreRatio, double jitter, double forkChance,
                   double pulseFrequency, long seed, boolean surfaceFollow, double surfaceSpan) {
            this(distribution, arcCount, segments, minRadius, maxRadius, width, glowWidth, coreRatio, jitter,
                    forkChance, pulseFrequency, seed, surfaceFollow, surfaceSpan, null);
        }

        public Arc {
            if (distribution == null
                    || arcCount < 1 || arcCount > 256
                    || segments < 1 || segments > 64
                    || !Double.isFinite(minRadius) || minRadius < 0.0
                    || !Double.isFinite(maxRadius) || maxRadius <= minRadius
                    || !Double.isFinite(width) || width <= 0.0 || width > 2.0
                    || !Double.isFinite(glowWidth) || glowWidth < 1.0 || glowWidth > 16.0
                    || !Double.isFinite(coreRatio) || coreRatio <= 0.0 || coreRatio > 1.0
                    || !Double.isFinite(jitter) || jitter < 0.0 || jitter > 4.0
                    || !Double.isFinite(forkChance) || forkChance < 0.0 || forkChance > 1.0
                    || !Double.isFinite(pulseFrequency) || pulseFrequency < 0.0 || pulseFrequency > 120.0
                    || !Double.isFinite(surfaceSpan) || surfaceSpan <= 0.0 || surfaceSpan > Math.PI * 2.0) {
                throw new VdfException("MODEL_VISUAL", "arc", "Invalid electric arc geometry parameters");
            }
            if (surfaceColor != null && (distribution != Distribution.RADIAL || !surfaceFollow)) {
                throw new VdfException("MODEL_VISUAL", "arc.surfaceColor", "Surface color requires a RADIAL surface continuation");
            }
        }
    }

    /** External Wavefront .obj 3D mesh visual with configurable facet shading, Fresnel rim highlight, and UV scroll. */
    public record Mesh(
            String resource,
            double shading,
            double rimStrength,
            boolean flipV,
            double uvScrollU,
            double uvScrollV
    ) implements ElementVisual {
        public Mesh(String resource, double shading, double rimStrength, boolean flipV) {
            this(resource, shading, rimStrength, flipV, 0.0, 0.0);
        }

        public Mesh {
            if (resource == null || resource.isBlank()
                    || !Double.isFinite(shading) || shading < 0.0 || shading > 1.0
                    || !Double.isFinite(rimStrength) || rimStrength < 0.0 || rimStrength > 2.0
                    || !Double.isFinite(uvScrollU) || Math.abs(uvScrollU) > 50.0
                    || !Double.isFinite(uvScrollV) || Math.abs(uvScrollV) > 50.0) {
                throw new VdfException("MODEL_VISUAL", "mesh", "Invalid mesh parameters");
            }
        }
    }

    /** Screen-space refractive shockwave ring with configurable radius sweep, thickness, optical strength, and facing. */
    public record Distortion(
            double minRadius,
            double maxRadius,
            double thicknessRatio,
            double strength,
            int facets,
            boolean cameraFacing
    ) implements ElementVisual {
        public Distortion {
            if (!Double.isFinite(minRadius) || minRadius < 0.0 || minRadius > 16.0
                    || !Double.isFinite(maxRadius) || maxRadius <= minRadius || maxRadius > 32.0
                    || !Double.isFinite(thicknessRatio) || thicknessRatio <= 0.01 || thicknessRatio > 0.9
                    || !Double.isFinite(strength) || strength <= 0.0 || strength > 4.0
                    || facets < 8 || facets > 64) {
                throw new VdfException("MODEL_VISUAL", "distortion", "Invalid distortion shockwave parameters");
            }
        }
    }
}
