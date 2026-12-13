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
                         Facing facing, double tileLength, int tubeSides,
                         Style style, int subdivisions, double edgeSoftness, double uvScroll, double twistRate,
                         Sampling sampling) implements ElementVisual {
        public enum Sampling { THRESHOLD, DISTANCE }
        public enum Facing { CAMERA, SURFACE, TUBE, CROSS }
        public enum Style { AUTO, SLASH, FLOW, WIND, BEAM }
        public static final int MAX_STYLED_SOURCE_POINTS = 128;
        public static final double DEFAULT_EDGE_SOFTNESS = 0.35;

        public Ribbon(int maxPoints, double pointSpacing, double lifetime,
                      Curve widthOverLife, Curve.ColorCurve colorOverLife, Facing facing, double tileLength, int tubeSides) {
            this(maxPoints, pointSpacing, lifetime, widthOverLife, colorOverLife, facing, tileLength, tubeSides,
                    Style.AUTO, 1, DEFAULT_EDGE_SOFTNESS, 0.0, 0.0);
        }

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

        public Ribbon(int maxPoints, double pointSpacing, double lifetime, Curve widthOverLife,
                      Curve.ColorCurve colorOverLife, Facing facing, double tileLength, int tubeSides,
                      Style style, int subdivisions, double edgeSoftness) {
            this(maxPoints, pointSpacing, lifetime, widthOverLife, colorOverLife, facing, tileLength, tubeSides,
                    style, subdivisions, edgeSoftness, 0.0, 0.0);
        }

        public Ribbon(int maxPoints, double pointSpacing, double lifetime, Curve widthOverLife,
                      Curve.ColorCurve colorOverLife, Facing facing, double tileLength, int tubeSides,
                      Style style, int subdivisions, double edgeSoftness, double uvScroll, double twistRate) {
            this(maxPoints, pointSpacing, lifetime, widthOverLife, colorOverLife, facing, tileLength, tubeSides,
                    style, subdivisions, edgeSoftness, uvScroll, twistRate, Sampling.THRESHOLD);
        }

        public boolean usesEnhancedRender() {
            return style != Style.AUTO || facing == Facing.CROSS || uvScroll != 0.0 || twistRate != 0.0;
        }

        public Ribbon {
            if (sampling == null) {
                throw new VdfException("MODEL_RIBBON", "ribbon.sampling", "Expected THRESHOLD or DISTANCE");
            }
            if (maxPoints < 2 || maxPoints > VdfLimits.MAX_RIBBON_POINTS) {
                throw new VdfException("MODEL_RIBBON", "ribbon.maxPoints",
                        "Expected maxPoints in 2.." + VdfLimits.MAX_RIBBON_POINTS);
            }
            if (!Double.isFinite(pointSpacing) || pointSpacing <= 0
                    || !Double.isFinite(lifetime) || lifetime <= 0 || facing == null
                    || !Double.isFinite(tileLength) || tileLength < 0.0
                    || tubeSides < 3 || tubeSides > 24) {
                throw new VdfException("MODEL_VISUAL", "ribbon", "Ribbon requires spacing > 0, lifetime > 0, tubeSides in [3,24]");
            }
            if (style == null || subdivisions < 1 || subdivisions > 4
                    || !Double.isFinite(edgeSoftness) || edgeSoftness < 0.0 || edgeSoftness > 1.0) {
                throw new VdfException("MODEL_VISUAL", "ribbon", "Expected style, subdivisions in [1,4], edgeSoftness in [0,1]");
            }
            if (!Double.isFinite(uvScroll) || Math.abs(uvScroll) > 64.0
                    || !Double.isFinite(twistRate) || Math.abs(twistRate) > 1440.0) {
                throw new VdfException("MODEL_VISUAL", "ribbon", "Expected uvScroll in [-64,64] and twistRate in [-1440,1440]");
            }
            boolean enhanced = style != Style.AUTO || facing == Facing.CROSS || uvScroll != 0.0 || twistRate != 0.0;
            if (enhanced && (facing == Facing.CAMERA || maxPoints > MAX_STYLED_SOURCE_POINTS)) {
                throw new VdfException("MODEL_VISUAL", "ribbon", "Enhanced ribbon requires SURFACE, CROSS or TUBE and maxPoints <= "
                        + MAX_STYLED_SOURCE_POINTS);
            }
            if (style == Style.SLASH && facing != Facing.SURFACE) {
                throw new VdfException("MODEL_VISUAL", "ribbon", "SLASH requires SURFACE");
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
        public enum Shape { SPHERE, CYLINDER, BOX, PLUME, FUNNEL, TORUS, GALAXY, SHOCK_SHELL, AURA }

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
            Vec3 surfaceColor,
            int branchDepth,
            double roughness,
            double leaderFraction,
            int restrikeCount,
            double taper
    ) implements ElementVisual {
        public static final int DEFAULT_BRANCH_DEPTH = 2;
        public static final double DEFAULT_ROUGHNESS = 0.58;
        public static final double DEFAULT_LEADER_FRACTION = 0.18;
        public static final int DEFAULT_RESTRIKE_COUNT = 2;
        public static final double DEFAULT_TAPER = 0.45;

        public enum Distribution { SPHERE, CYLINDER, CONE, AXIAL, RADIAL, GROUND }

        public Arc(Distribution distribution, int arcCount, int segments, double minRadius, double maxRadius,
                   double width, double glowWidth, double coreRatio, double jitter, double forkChance,
                   double pulseFrequency, long seed, boolean surfaceFollow, double surfaceSpan) {
            this(distribution, arcCount, segments, minRadius, maxRadius, width, glowWidth, coreRatio, jitter,
                    forkChance, pulseFrequency, seed, surfaceFollow, surfaceSpan, null,
                    DEFAULT_BRANCH_DEPTH, DEFAULT_ROUGHNESS, DEFAULT_LEADER_FRACTION, DEFAULT_RESTRIKE_COUNT, DEFAULT_TAPER);
        }

        public Arc(Distribution distribution, int arcCount, int segments, double minRadius, double maxRadius,
                   double width, double glowWidth, double coreRatio, double jitter, double forkChance,
                   double pulseFrequency, long seed, boolean surfaceFollow, double surfaceSpan, Vec3 surfaceColor) {
            this(distribution, arcCount, segments, minRadius, maxRadius, width, glowWidth, coreRatio, jitter,
                    forkChance, pulseFrequency, seed, surfaceFollow, surfaceSpan, surfaceColor,
                    DEFAULT_BRANCH_DEPTH, DEFAULT_ROUGHNESS, DEFAULT_LEADER_FRACTION, DEFAULT_RESTRIKE_COUNT, DEFAULT_TAPER);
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
                    || !Double.isFinite(surfaceSpan) || surfaceSpan <= 0.0 || surfaceSpan > Math.PI * 2.0
                    || branchDepth < 0 || branchDepth > 3
                    || !Double.isFinite(roughness) || roughness < 0.2 || roughness > 0.95
                    || !Double.isFinite(leaderFraction) || leaderFraction < 0.0 || leaderFraction > 0.6
                    || restrikeCount < 0 || restrikeCount > 4
                    || !Double.isFinite(taper) || taper < 0.0 || taper > 1.0) {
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
            double uvScrollV,
            Curve dissolveOverLife,
            double dissolveEdgeWidth,
            Vec3 dissolveEdgeColor,
            double dissolveScale,
            boolean followPathBetweenTicks
    ) implements ElementVisual {
        public static final double DEFAULT_DISSOLVE_EDGE_WIDTH = 0.08;
        public static final Vec3 DEFAULT_DISSOLVE_EDGE_COLOR = new Vec3(1.0, 0.62, 0.24);
        public static final double DEFAULT_DISSOLVE_SCALE = 3.0;

        public Mesh(String resource, double shading, double rimStrength, boolean flipV) {
            this(resource, shading, rimStrength, flipV, 0.0, 0.0);
        }

        public Mesh(String resource, double shading, double rimStrength, boolean flipV, double uvScrollU, double uvScrollV) {
            this(resource, shading, rimStrength, flipV, uvScrollU, uvScrollV, Curve.ZERO,
                    DEFAULT_DISSOLVE_EDGE_WIDTH, DEFAULT_DISSOLVE_EDGE_COLOR, DEFAULT_DISSOLVE_SCALE);
        }

        public Mesh(String resource, double shading, double rimStrength, boolean flipV,
                    double uvScrollU, double uvScrollV, Curve dissolveOverLife,
                    double dissolveEdgeWidth, Vec3 dissolveEdgeColor, double dissolveScale) {
            this(resource, shading, rimStrength, flipV, uvScrollU, uvScrollV, dissolveOverLife,
                    dissolveEdgeWidth, dissolveEdgeColor, dissolveScale, false);
        }

        public Mesh {
            if (resource == null || resource.isBlank()
                    || !Double.isFinite(shading) || shading < 0.0 || shading > 1.0
                    || !Double.isFinite(rimStrength) || rimStrength < 0.0 || rimStrength > 2.0
                    || !Double.isFinite(uvScrollU) || Math.abs(uvScrollU) > 50.0
                    || !Double.isFinite(uvScrollV) || Math.abs(uvScrollV) > 50.0) {
                throw new VdfException("MODEL_VISUAL", "mesh", "Invalid mesh parameters");
            }
            if (dissolveOverLife == null || !dissolveOverLife.valuesInRange(0.0, 1.0)) {
                throw new VdfException("MODEL_VISUAL", "mesh.dissolveOverLife", "Dissolve progress must lie in [0, 1]");
            }
            if (!inRange(dissolveEdgeWidth, 0.0, 0.35)) {
                throw new VdfException("MODEL_VISUAL", "mesh.dissolveEdgeWidth", "Dissolve edge width must lie in [0, 0.35]");
            }
            if (dissolveEdgeColor == null || !inRange(dissolveEdgeColor.x(), 0.0, 1.0)
                    || !inRange(dissolveEdgeColor.y(), 0.0, 1.0) || !inRange(dissolveEdgeColor.z(), 0.0, 1.0)) {
                throw new VdfException("MODEL_VISUAL", "mesh.dissolveEdgeColor", "Dissolve edge RGB must lie in [0, 1]");
            }
            if (!inRange(dissolveScale, 0.05, 64.0)) {
                throw new VdfException("MODEL_VISUAL", "mesh.dissolveScale", "Dissolve noise scale must lie in [0.05, 64]");
            }
        }

        public boolean hasDissolve() {
            return !dissolveOverLife.isConstant() || dissolveOverLife.sample(0.0) > 0.0;
        }

        private static boolean inRange(double value, double min, double max) {
            return Double.isFinite(value) && value >= min && value <= max;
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
