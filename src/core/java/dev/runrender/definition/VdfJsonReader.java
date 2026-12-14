package dev.runrender.definition;

import com.google.gson.*;
import dev.runrender.model.*;
import dev.runrender.model.SkillDefinition.*;

import java.util.*;

import static dev.runrender.definition.VdfValidator.*;

/** Clean VDF v2 loader and strict schema validator outputting immutable SkillDefinition specs. */
public final class VdfJsonReader {
    private static final double DEG_TO_RAD = Math.PI / 180.0;
    private static final Set<String> ROOT_KEYS = Set.of(
            "$schema", "vdf_version", "id", "initial_phase", "params", "paths", "materials", "phases");
    private static final Set<String> PARAM_SPEC_KEYS = Set.of("default", "min", "max");
    private static final Set<String> PHASE_KEYS = Set.of("duration", "elements", "next", "transitions");
    private static final Set<String> TRANSITION_KEYS = Set.of("on", "at", "signal", "to", "anchor");
    private static final Set<String> GROUND_KEYS = Set.of(
            "enabled", "offsetY", "stepUp", "maxDrop", "alignNormal", "tintFromBlock", "whenMissing");
    private static final Set<String> PATH_POINT_KEYS = Set.of("kind", "space", "offset", "at");
    private static final Set<String> PATH_LINEAR_KEYS = Set.of("kind", "space", "from", "to");
    private static final Set<String> PATH_BEZIER_KEYS = Set.of("kind", "space", "segments", "parameterization", "orientationMode");
    private static final Set<String> PATH_BEZIER_SEG_KEYS = Set.of("p0", "p1", "p2", "p3");
    private static final Set<String> PATH_HELIX_KEYS = Set.of(
            "kind", "space", "center", "axis", "startRadius", "radius", "endRadius", "height", "turns", "startAngle");
    private static final Set<String> MATERIAL_KEYS = Set.of("color", "texture", "blend");
    private static final Set<String> MATERIAL_COLOR_KEYS = Set.of("rgb", "alpha");
    private static final Set<String> ELEMENT_BASE_KEYS = Set.of(
            "id", "delay", "duration", "lifetime", "path", "material", "offset",
            "baseRotation", "baseRotationDeg", "scale", "rotation", "rotationDeg",
            "orientationSpace", "emit", "ground", "kind",
            "volume", "distortion", "mesh", "shape", "arc", "ribbon", "beam", "plane", "radial", "billboard");
    private static final Set<String> PLANE_KEYS = Set.of("width", "height");
    private static final Set<String> RADIAL_KEYS = Set.of("facing", "diameter", "innerDiameter");
    private static final Set<String> VOLUME_KEYS = Set.of(
            "shape", "radius", "height", "noiseScale", "density", "absorption", "emission",
            "slices", "grid", "drift", "turbulence", "densityOverLife", "scaleOverLife",
            "coreColor", "smokeColor", "swirl");
    private static final Set<String> MESH_KEYS = Set.of(
            "shape", "resource", "facets", "radius", "tubeRadius", "segments", "tubeSegments",
            "width", "thickness", "arcAngleDeg", "arcAngle", "taperStart", "taperEnd",
            "profileSegments", "closedBottom", "shading", "rimStrength", "flipV",
            "uvScrollU", "uvScrollV", "uvScroll",
            "dissolveOverLife", "dissolveEdgeWidth", "dissolveEdgeColor", "dissolveScale", "followPathBetweenTicks");
    private static final Set<String> ARC_KEYS = Set.of(
            "distribution", "arcCount", "segments", "minRadius", "maxRadius", "width", "glowWidth",
            "coreRatio", "jitter", "forkChance", "pulseFrequency", "seed",
            "surfaceFollow", "surfaceSpan", "surfaceColor",
            "branchDepth", "roughness", "leaderFraction", "restrikeCount", "taper");
    private static final Set<String> DISTORTION_KEYS = Set.of(
            "minRadius", "maxRadius", "thicknessRatio", "strength", "facets", "facing");
    private static final Set<String> RIBBON_KEYS = Set.of(
            "maxPoints", "spacing", "sampling", "lifetime", "widthOverLife", "colorOverLife",
            "facing", "tileLength", "uvTileLength", "tubeSides", "sides", "style", "subdivisions", "edgeSoftness", "uvScroll", "twistRate");
    private static final Set<String> BEAM_BILLBOARD_KEYS = Set.of("width", "length", "height", "spin", "beam");
    private static final Set<String> EMIT_KEYS = Set.of("burst", "rate", "ratePlacement", "motion", "particle");
    private static final Set<String> MOTION_KEYS = Set.of(
            "shape", "spread", "vel", "velJitter", "accel", "drag", "radialSpeed", "spinSpeed",
            "turbulence", "terrainTint", "sizeJitter", "seed", "vortex", "bounce");
    private static final Set<String> VORTEX_KEYS = Set.of(
            "swirlSpeed", "pullIn", "lift", "baseRadius", "topRadius", "height");
    private static final Set<String> BOUNCE_KEYS = Set.of(
            "enabled", "groundY", "groundOffsetY", "restitution", "friction",
            "followTerrain", "stepUp", "maxDrop", "blockFaces");
    private static final Set<String> PARTICLE_KEYS = Set.of(
            "capacity", "lifetime", "tiles", "sizeJitter", "space",
            "sizeOverLife", "alphaOverLife", "colorOverLife", "mesh", "trail");
    private static final Set<String> PARTICLE_MESH_KEYS = Set.of(
            "shape", "resource", "facets", "radius", "tubeRadius", "segments", "tubeSegments",
            "width", "thickness", "arcAngleDeg", "arcAngle", "taperStart", "taperEnd",
            "profileSegments", "closedBottom", "orientation", "forwardAxis",
            "shading", "rimStrength", "flipV", "terrainTexture");
    private static final Set<String> PARTICLE_TRAIL_KEYS = Set.of(
            "lifetime", "spacing", "maxPoints", "widthOverLife", "colorOverLife");

    private static final PathSpec DEFAULT_POINT = new PathSpec.Point(CoordSpace.LOCAL, Vec3.ZERO);

    private VdfJsonReader() {}

    public static SkillDefinition load(String json) {
        return load(json, Map.of());
    }

    public static SkillDefinition load(String json, Map<String, Double> overrides) {
        JsonObject root = parseObject(json);
        onlyKeys(root, ROOT_KEYS, "$");
        int version = optInt(root, "vdf_version", -1, "vdf_version");
        require(version == 2, "vdf_version", "Expected vdf_version 2 for core-next VDF, got " + version);

        String id = str(root, "id", "id");
        requireAssetId(id, "id");

        Map<String, ParamSpec> params = parseParams(optObj(root, "params", "params"));
        Map<String, PathSpec> sharedPaths = parseNamedPaths(optObj(root, "paths", "paths"));
        Map<String, VisualSpec.MaterialSpec> sharedMaterials = parseNamedMaterials(optObj(root, "materials", "materials"));

        JsonObject phasesObj = obj(root, "phases", "phases");
        require(!phasesObj.isEmpty(), "phases", "phases must not be empty");
        Map<String, PhaseSpec> phases = new LinkedHashMap<>();
        String firstPhase = null;
        for (var entry : phasesObj.entrySet()) {
            String pid = entry.getKey();
            if (firstPhase == null) firstPhase = pid;
            require(entry.getValue().isJsonObject(), "phases." + pid, "Phase must be an object");
            phases.put(pid, parsePhase(pid, entry.getValue().getAsJsonObject(), sharedPaths, sharedMaterials, "phases." + pid));
        }
        VdfLimits.particlePool(phases.values());
        VdfLimits.ribbonPool(phases.values());
        String initialPhase = optStr(root, "initial_phase", firstPhase, "initial_phase");
        require(phases.containsKey(initialPhase), "initial_phase", "Unknown initial_phase: " + initialPhase);

        // Cross-phase reference and expression parameter checks after all phases and params exist
        for (PhaseSpec phase : phases.values()) {
            String pp = "phases." + phase.id();
            Set<String> elementIds = new HashSet<>();
            for (ElementSpec el : phase.elements()) {
                elementIds.add(el.id());
                String ep = pp + "." + el.id();
                validateVectorParams(el.offset(), params, ep + ".offset");
                validateVectorParams(el.scale(), params, ep + ".scale");
                validateVectorParams(el.rotationExpr(), params, ep + ".rotation");
                validateVectorParams(el.material().colorRgb(), params, ep + ".material.color");
                validateScalarParams(el.material().alpha(), params, ep + ".material.alpha");
                if (el.visual() instanceof VisualSpec.Billboard b) {
                    validateScalarParams(b.spin(), params, ep + ".billboard.spin");
                }
                if (el.emitter() != null) {
                    validateScalarParams(el.emitter().rate(), params, ep + ".emit.rate");
                }
            }
            for (TransitionSpec tr : phase.transitions()) {
                require(phases.containsKey(tr.targetPhase()),
                        pp, "Transition references unknown phase: " + tr.targetPhase());
                if (tr.anchorElement() != null) {
                    require(elementIds.contains(tr.anchorElement()),
                            pp, "Transition references unknown anchor element: " + tr.anchorElement());
                }
            }
        }

        Map<String, Double> bound = new LinkedHashMap<>();
        for (ParamSpec p : params.values()) bound.put(p.name(), p.defaultValue());
        SkillDefinition def = new SkillDefinition(id, initialPhase, params, phases, bound);
        return def.withBoundParameters(overrides);
    }

    private static void validateVectorParams(VectorExpr expr, Map<String, ParamSpec> params, String path) {
        if (expr == null) return;
        validateScalarParams(expr.x(), params, path + "[0]");
        validateScalarParams(expr.y(), params, path + "[1]");
        validateScalarParams(expr.z(), params, path + "[2]");
    }

    private static void validateScalarParams(ScalarExpr expr, Map<String, ParamSpec> params, String path) {
        switch (expr) {
            case ScalarExpr.Param p -> require(params.containsKey(p.name()),
                    path, "Unknown parameter in expression: " + p.name());
            case ScalarExpr.Unary u -> validateScalarParams(u.inner(), params, path);
            case ScalarExpr.Binary b -> {
                validateScalarParams(b.left(), params, path);
                validateScalarParams(b.right(), params, path);
            }
            case ScalarExpr.Clamp c -> {
                validateScalarParams(c.value(), params, path);
                validateScalarParams(c.min(), params, path);
                validateScalarParams(c.max(), params, path);
            }
            case ScalarExpr.CurveSample cs -> validateScalarParams(cs.clockExpr(), params, path);
            case ScalarExpr.Const ignored -> {}
            case ScalarExpr.Time ignored -> {}
        }
    }

    private static Map<String, ParamSpec> parseParams(JsonObject obj) {
        if (obj == null) return Map.of();
        Map<String, ParamSpec> out = new LinkedHashMap<>();
        for (var entry : obj.entrySet()) {
            String name = entry.getKey(), p = "params." + name;
            JsonElement v = entry.getValue();
            if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) {
                double d = num(v, p);
                out.put(name, new ParamSpec(name, d, Math.min(0.0, d), Math.max(1e6, Math.abs(d) * 10 + 1)));
            } else {
                require(v.isJsonObject(), p, "Expected default number or {default, min, max}");
                JsonObject spec = v.getAsJsonObject();
                onlyKeys(spec, PARAM_SPEC_KEYS, p);
                double def = num(spec, "default", p + ".default");
                double min = optNum(spec, "min", def, p + ".min");
                double max = optNum(spec, "max", def, p + ".max");
                out.put(name, new ParamSpec(name, def, min, max));
            }
        }
        return out;
    }

    private static Map<String, PathSpec> parseNamedPaths(JsonObject obj) {
        if (obj == null) return Map.of();
        Map<String, PathSpec> out = new LinkedHashMap<>();
        for (var entry : obj.entrySet()) {
            require(entry.getValue().isJsonObject(), "paths." + entry.getKey(), "Path must be an object");
            out.put(entry.getKey(), parsePath(entry.getValue().getAsJsonObject(), "paths." + entry.getKey()));
        }
        return out;
    }

    private static Map<String, VisualSpec.MaterialSpec> parseNamedMaterials(JsonObject obj) {
        if (obj == null) return Map.of();
        Map<String, VisualSpec.MaterialSpec> out = new LinkedHashMap<>();
        for (var entry : obj.entrySet()) {
            require(entry.getValue().isJsonObject(), "materials." + entry.getKey(), "Material must be an object");
            out.put(entry.getKey(), parseMaterial(entry.getValue().getAsJsonObject(), "materials." + entry.getKey()));
        }
        return out;
    }

    private static PhaseSpec parsePhase(String id, JsonObject obj, Map<String, PathSpec> sharedPaths,
                                        Map<String, VisualSpec.MaterialSpec> sharedMats, String path) {
        onlyKeys(obj, PHASE_KEYS, path);
        double duration = optNum(obj, "duration", 0.0, path + ".duration");
        require(duration >= 0.0, path + ".duration", "Phase duration must be non-negative (0 = automatic)");
        JsonArray els = arr(obj, "elements", path + ".elements");
        require(!els.isEmpty(), path + ".elements", "Phase requires at least one element");
        List<ElementSpec> elements = new ArrayList<>(els.size());
        Set<String> seenIds = new HashSet<>();
        int emitterCount = 0;
        for (int i = 0; i < els.size(); i++) {
            String ep = path + ".elements[" + i + "]";
            require(els.get(i).isJsonObject(), ep, "Expected element object");
            ElementSpec parsed = parseElement(els.get(i).getAsJsonObject(), sharedPaths, sharedMats, ep);
            require(seenIds.add(parsed.id()), ep + ".id", "Duplicate element id in phase: " + parsed.id());
            if (parsed.emitter() != null) {
                emitterCount++;
                require(emitterCount <= VdfLimits.MAX_EMITTERS_PER_PHASE, ep + ".emit",
                        "Phase exceeds maximum of " + VdfLimits.MAX_EMITTERS_PER_PHASE + " emitters");
            }
            elements.add(parsed);
        }

        List<TransitionSpec> transitions = new ArrayList<>();
        JsonObject singleNext = optObj(obj, "next", path + ".next");
        if (singleNext != null) transitions.add(parseTransition(singleNext, path + ".next"));
        JsonArray trList = optArr(obj, "transitions", path + ".transitions");
        if (trList != null) {
            for (int i = 0; i < trList.size(); i++) {
                String tp = path + ".transitions[" + i + "]";
                require(trList.get(i).isJsonObject(), tp, "Expected transition object");
                transitions.add(parseTransition(trList.get(i).getAsJsonObject(), tp));
            }
        }
        return new PhaseSpec(id, duration, elements, transitions);
    }

    private static TransitionSpec parseTransition(JsonObject o, String path) {
        onlyKeys(o, TRANSITION_KEYS, path);
        String on = str(o, "on", path + ".on").toUpperCase(Locale.ROOT);
        TransitionTrigger trigger = switch (on) {
            case "TIME" -> TransitionTrigger.TIME;
            case "COMPLETE" -> TransitionTrigger.COMPLETE;
            case "SIGNAL" -> TransitionTrigger.SIGNAL;
            default -> throw new VdfException("DEF_TRANSITION", path + ".on", "Unknown transition trigger: " + on);
        };
        double at = trigger == TransitionTrigger.TIME ? num(o, "at", path + ".at") : 0.0;
        String sig = trigger == TransitionTrigger.SIGNAL ? str(o, "signal", path + ".signal") : null;
        String to = str(o, "to", path + ".to");
        String anchor = optStr(o, "anchor", null, path + ".anchor");
        return new TransitionSpec(trigger, at, sig, to, anchor);
    }

    private static ElementSpec parseElement(JsonObject o, Map<String, PathSpec> sharedPaths,
                                            Map<String, VisualSpec.MaterialSpec> sharedMats, String path) {
        String id = str(o, "id", path + ".id");
        double delay = optNum(o, "delay", 0.0, path + ".delay");
        double duration = optNum(o, "duration", optNum(o, "lifetime", 1.5, path + ".lifetime"), path + ".duration");

        PathSpec elementPath = resolvePath(o.get("path"), sharedPaths, path + ".path");
        VisualSpec.MaterialSpec mat = resolveMaterial(o.get("material"), sharedMats, path + ".material");
        VectorExpr offset = VdfExprParser.parseVector(o.get("offset"), VectorExpr.ZERO, path + ".offset");
        if (o.has("baseRotation") && o.has("baseRotationDeg")) {
            throw new VdfException("DEF_ROT", path, "Specify either baseRotation or baseRotationDeg, not both");
        }
        Vec3 baseRot = o.has("baseRotationDeg")
                ? toRadians(optVec3(o, "baseRotationDeg", Vec3.ZERO, path + ".baseRotationDeg"))
                : optVec3(o, "baseRotation", Vec3.ZERO, path + ".baseRotation");
        VectorExpr scale = VdfExprParser.parseVector(o.get("scale"), VectorExpr.ONE, path + ".scale");
        if (o.has("rotation") && o.has("rotationDeg")) {
            throw new VdfException("DEF_ROT", path, "Specify either rotation or rotationDeg, not both");
        }
        VectorExpr rotExpr = o.has("rotationDeg")
                ? toRadiansExpr(VdfExprParser.parseVector(o.get("rotationDeg"), VectorExpr.ZERO, path + ".rotationDeg"))
                : VdfExprParser.parseVector(o.get("rotation"), VectorExpr.ZERO, path + ".rotation");
        String oriSpaceStr = optStr(o, "orientationSpace", "LOCAL", path + ".orientationSpace").toUpperCase(Locale.ROOT);
        CoordSpace oriSpace = switch (oriSpaceStr) {
            case "WORLD" -> CoordSpace.WORLD;
            case "LOCAL" -> CoordSpace.LOCAL;
            default -> throw new VdfException("DEF_SPACE", path + ".orientationSpace", "Expected WORLD or LOCAL");
        };

        EmitterSpec.Spec emitter = o.has("emit") ? parseEmitter(obj(o, "emit", path + ".emit"), path + ".emit") : null;
        VisualSpec.ElementVisual visual = parseVisual(o, emitter != null, path);
        GroundFollowSpec ground = o.has("ground") ? parseGroundFollow(o.get("ground"), path + ".ground") : GroundFollowSpec.NONE;
        validateElementKeys(o, path);
        if (visual instanceof VisualSpec.Mesh mesh && mesh.followPathBetweenTicks()) {
            require(elementPath instanceof PathSpec.Bezier || elementPath instanceof ArcLengthBezier
                    || elementPath instanceof TransportedBezier, path + ".mesh.followPathBetweenTicks",
                    "Exact mesh interpolation requires a BEZIER path");
            require(!ground.enabled(), path + ".mesh.followPathBetweenTicks",
                    "Exact mesh interpolation does not support ground following");
        }
        return new ElementSpec(id, elementPath, offset, baseRot, scale, rotExpr, oriSpace, mat, visual, emitter, delay, duration, ground);
    }

    private static void validateElementKeys(JsonObject o, String path) {
        String explicit = optStr(o, "kind", null, path + ".kind");
        Set<String> flatKeys = Set.of();
        if (explicit != null) {
            String k = explicit.toUpperCase(Locale.ROOT);
            if (!hasNestedVisualObject(o, k)) {
                flatKeys = visualKeysForKind(k);
            }
        } else if (o.has("shape") && !o.has("mesh")) {
            flatKeys = MESH_KEYS;
        }
        onlyKeys(o, ELEMENT_BASE_KEYS, flatKeys, path);
    }

    private static boolean hasNestedVisualObject(JsonObject o, String kind) {
        return switch (kind) {
            case "PLANE" -> o.has("plane");
            case "RADIAL" -> o.has("radial");
            case "VOLUME" -> o.has("volume");
            case "MESH" -> o.has("mesh");
            case "ARC" -> o.has("arc");
            case "DISTORTION" -> o.has("distortion");
            case "RIBBON" -> o.has("ribbon");
            case "BEAM", "BILLBOARD", "PARTICLE" -> o.has("beam") || o.has("billboard");
            default -> true;
        };
    }

    private static Set<String> visualKeysForKind(String kind) {
        return switch (kind) {
            case "PLANE" -> PLANE_KEYS;
            case "RADIAL" -> RADIAL_KEYS;
            case "VOLUME" -> VOLUME_KEYS;
            case "MESH" -> MESH_KEYS;
            case "ARC" -> ARC_KEYS;
            case "DISTORTION" -> DISTORTION_KEYS;
            case "RIBBON" -> RIBBON_KEYS;
            case "BEAM", "BILLBOARD", "PARTICLE" -> BEAM_BILLBOARD_KEYS;
            default -> Set.of();
        };
    }

    private static Vec3 toRadians(Vec3 deg) {
        return new Vec3(deg.x() * DEG_TO_RAD, deg.y() * DEG_TO_RAD, deg.z() * DEG_TO_RAD);
    }

    private static VectorExpr toRadiansExpr(VectorExpr deg) {
        return new VectorExpr(toRadiansScalar(deg.x()), toRadiansScalar(deg.y()), toRadiansScalar(deg.z()));
    }

    private static ScalarExpr toRadiansScalar(ScalarExpr deg) {
        if (deg instanceof ScalarExpr.Const c) {
            return ScalarExpr.constant(c.value() * DEG_TO_RAD);
        }
        return new ScalarExpr.Binary(ScalarExpr.BinaryOp.MUL, deg, ScalarExpr.constant(DEG_TO_RAD));
    }

    private static GroundFollowSpec parseGroundFollow(JsonElement el, String path) {
        if (el == null || el.isJsonNull()) return GroundFollowSpec.NONE;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()) {
            return el.getAsBoolean() ? GroundFollowSpec.DEFAULT_ENABLED : GroundFollowSpec.NONE;
        }
        require(el.isJsonObject(), path, "Expected boolean or ground object");
        JsonObject go = el.getAsJsonObject();
        onlyKeys(go, GROUND_KEYS, path);
        boolean enabled = optBool(go, "enabled", true, path + ".enabled");
        if (!enabled) return GroundFollowSpec.NONE;
        double offsetY = optNum(go, "offsetY", 0.02, path + ".offsetY");
        double stepUp = optNum(go, "stepUp", 3.0, path + ".stepUp");
        double maxDrop = optNum(go, "maxDrop", 12.0, path + ".maxDrop");
        boolean alignNormal = optBool(go, "alignNormal", true, path + ".alignNormal");
        double tintFromBlock = optNum(go, "tintFromBlock", 0.0, path + ".tintFromBlock");
        String missStr = optStr(go, "whenMissing", "ORIGINAL", path + ".whenMissing").toUpperCase(Locale.ROOT);
        GroundFollowSpec.MissingBehavior missing = switch (missStr) {
            case "ORIGINAL" -> GroundFollowSpec.MissingBehavior.ORIGINAL;
            case "HIDE" -> GroundFollowSpec.MissingBehavior.HIDE;
            default -> throw new VdfException("DEF_GROUND", path + ".whenMissing", "Expected ORIGINAL or HIDE");
        };
        return new GroundFollowSpec(true, offsetY, stepUp, maxDrop, alignNormal, tintFromBlock, missing);
    }

    private static PathSpec resolvePath(JsonElement el, Map<String, PathSpec> shared, String path) {
        if (el == null || el.isJsonNull()) return DEFAULT_POINT;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String key = el.getAsString();
            PathSpec found = shared.get(key);
            require(found != null, path, "Unknown path reference: " + key);
            return found;
        }
        require(el.isJsonObject(), path, "Expected path name or path object");
        return parsePath(el.getAsJsonObject(), path);
    }

    private static PathSpec parsePath(JsonObject o, String path) {
        String kind = optStr(o, "kind", "POINT", path + ".kind").toUpperCase(Locale.ROOT);
        CoordSpace space = switch (optStr(o, "space", "LOCAL", path + ".space").toUpperCase(Locale.ROOT)) {
            case "WORLD" -> CoordSpace.WORLD;
            case "LOCAL" -> CoordSpace.LOCAL;
            default -> throw new VdfException("DEF_SPACE", path + ".space", "Expected WORLD or LOCAL");
        };
        return switch (kind) {
            case "POINT" -> {
                onlyKeys(o, PATH_POINT_KEYS, path);
                yield new PathSpec.Point(space, optVec3(o, "offset", optVec3(o, "at", Vec3.ZERO, path + ".at"), path + ".offset"));
            }
            case "LINEAR" -> {
                onlyKeys(o, PATH_LINEAR_KEYS, path);
                yield new PathSpec.Linear(space, optVec3(o, "from", Vec3.ZERO, path + ".from"), optVec3(o, "to", Vec3.ZERO, path + ".to"));
            }
            case "BEZIER" -> {
                onlyKeys(o, PATH_BEZIER_KEYS, path);
                String parameterization = optStr(o, "parameterization", "PARAMETRIC", path + ".parameterization")
                        .toUpperCase(Locale.ROOT);
                require(parameterization.equals("PARAMETRIC") || parameterization.equals("ARC_LENGTH"),
                        path + ".parameterization", "Expected PARAMETRIC or ARC_LENGTH");
                JsonArray segs = arr(o, "segments", path + ".segments");
                boolean byDistance = parameterization.equals("ARC_LENGTH");
                String orientation = optStr(o, "orientationMode", "REFERENCE_UP", path + ".orientationMode");
                String orientationMode = orientation.toUpperCase(Locale.ROOT); // Preserve legacy case handling.
                boolean closed = orientation.equals("TRANSPORT_CLOSED");
                boolean transport = closed || orientationMode.equals("TRANSPORT");
                require(orientationMode.equals("REFERENCE_UP") || transport, path + ".orientationMode",
                        "Expected REFERENCE_UP, TRANSPORT or TRANSPORT_CLOSED");
                require(!(byDistance || transport) || segs.size() <= ArcLengthBezier.MAX_SEGMENTS, path + ".segments",
                        "ARC_LENGTH and transport modes support at most " + ArcLengthBezier.MAX_SEGMENTS + " segments");
                List<PathSpec.BezierSegment> list = new ArrayList<>(segs.size());
                for (int i = 0; i < segs.size(); i++) {
                    String sp = path + ".segments[" + i + "]";
                    require(segs.get(i).isJsonObject(), sp, "Expected {p0,p1,p2,p3}");
                    JsonObject so = segs.get(i).getAsJsonObject();
                    onlyKeys(so, PATH_BEZIER_SEG_KEYS, sp);
                    list.add(new PathSpec.BezierSegment(
                            requiredVec3(so, "p0", sp + ".p0"),
                            requiredVec3(so, "p1", sp + ".p1"),
                            requiredVec3(so, "p2", sp + ".p2"),
                            requiredVec3(so, "p3", sp + ".p3")));
                }
                var bezier = new PathSpec.Bezier(space, list);
                if (!byDistance && !transport) yield bezier;
                try {
                    if (transport) yield new TransportedBezier(bezier, byDistance, closed);
                    yield new ArcLengthBezier(bezier);
                } catch (VdfException ex) {
                    throw new VdfException("DEF_PATH", path + "." + ex.path(), ex.getMessage());
                }
            }
            case "HELIX" -> {
                onlyKeys(o, PATH_HELIX_KEYS, path);
                Vec3 center = optVec3(o, "center", Vec3.ZERO, path + ".center");
                String axStr = optStr(o, "axis", "Y", path + ".axis").toUpperCase(Locale.ROOT);
                PathSpec.Axis axis = switch (axStr) {
                    case "X" -> PathSpec.Axis.X;
                    case "Y" -> PathSpec.Axis.Y;
                    case "Z" -> PathSpec.Axis.Z;
                    default -> throw new VdfException("DEF_PATH", path + ".axis", "Expected X, Y, or Z");
                };
                double rStart = optNum(o, "startRadius", optNum(o, "radius", 0.5, path + ".radius"), path + ".startRadius");
                double rEnd = optNum(o, "endRadius", rStart, path + ".endRadius");
                double height = optNum(o, "height", 1.0, path + ".height");
                double turns = optNum(o, "turns", 1.0, path + ".turns");
                double startAngle = optNum(o, "startAngle", 0.0, path + ".startAngle");
                yield new PathSpec.Helix(space, center, axis, rStart, rEnd, height, turns, startAngle);
            }
            default -> throw new VdfException("DEF_PATH", path + ".kind", "Unknown path kind: " + kind);
        };
    }

    private static VisualSpec.MaterialSpec resolveMaterial(JsonElement el, Map<String, VisualSpec.MaterialSpec> shared, String path) {
        if (el == null || el.isJsonNull()) return VisualSpec.MaterialSpec.WHITE;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String key = el.getAsString();
            VisualSpec.MaterialSpec found = shared.get(key);
            require(found != null, path, "Unknown material reference: " + key);
            return found;
        }
        require(el.isJsonObject(), path, "Expected material name or object");
        return parseMaterial(el.getAsJsonObject(), path);
    }

    private static VisualSpec.MaterialSpec parseMaterial(JsonObject o, String path) {
        onlyKeys(o, MATERIAL_KEYS, path);
        VectorExpr rgb = VectorExpr.ONE;
        ScalarExpr alpha = ScalarExpr.constant(1.0);
        if (o.has("color")) {
            JsonElement ce = o.get("color");
            if (ce.isJsonArray()) {
                JsonArray a = ce.getAsJsonArray();
                require(a.size() == 3 || a.size() == 4, path + ".color", "Expected [r,g,b] or [r,g,b,a]");
                rgb = new VectorExpr(VdfExprParser.parseScalar(a.get(0), path + "[0]"),
                        VdfExprParser.parseScalar(a.get(1), path + "[1]"),
                        VdfExprParser.parseScalar(a.get(2), path + "[2]"));
                if (a.size() == 4) alpha = VdfExprParser.parseScalar(a.get(3), path + "[3]");
            } else {
                require(ce.isJsonObject(), path + ".color", "Expected color array or {rgb, alpha}");
                JsonObject co = ce.getAsJsonObject();
                onlyKeys(co, MATERIAL_COLOR_KEYS, path + ".color");
                rgb = VdfExprParser.parseVector(co.get("rgb"), VectorExpr.ONE, path + ".color.rgb");
                if (co.has("alpha")) alpha = VdfExprParser.parseScalar(co.get("alpha"), path + ".color.alpha");
            }
        }
        String tex = optStr(o, "texture", null, path + ".texture");
        if (tex != null) requireAssetId(tex, path + ".texture");
        String blendStr = optStr(o, "blend", "ALPHA", path + ".blend").toUpperCase(Locale.ROOT);
        BlendMode blend = switch (blendStr) {
            case "ALPHA" -> BlendMode.ALPHA;
            case "ADDITIVE" -> BlendMode.ADDITIVE;
            default -> throw new VdfException("DEF_MAT", path + ".blend", "Expected ALPHA or ADDITIVE");
        };
        return new VisualSpec.MaterialSpec(rgb, alpha, tex, blend);
    }

    private static VisualSpec.ElementVisual parseVisual(JsonObject o, boolean hasEmitter, String path) {
        String explicitKind = optStr(o, "kind", null, path + ".kind");
        String inferred = explicitKind != null ? explicitKind.toUpperCase(Locale.ROOT)
                : o.has("volume") ? "VOLUME"
                : o.has("distortion") ? "DISTORTION"
                : o.has("mesh") || o.has("shape") ? "MESH"
                : o.has("arc") ? "ARC"
                : o.has("ribbon") ? "RIBBON"
                : o.has("beam") ? "BEAM"
                : o.has("plane") ? "PLANE"
                : o.has("radial") ? "RADIAL"
                : o.has("billboard") ? "BILLBOARD"
                : o.has("cyclone") ? "CYCLONE"
                : o.has("tunnel") ? "TUNNEL"
                : hasEmitter ? "NONE"
                : "BILLBOARD";
        return switch (inferred) {
            case "NONE", "EMITTER" -> null;
            case "PLANE" -> {
                String pp = path + ".plane";
                JsonObject plane = o.has("plane") ? obj(o, "plane", pp) : o;
                if (plane != o) onlyKeys(plane, PLANE_KEYS, pp);
                yield new VisualSpec.Plane(optNum(plane, "width", 1.0, pp + ".width"),
                        optNum(plane, "height", 1.0, pp + ".height"));
            }
            case "RADIAL" -> {
                String rp = path + ".radial";
                JsonObject radial = o.has("radial") ? obj(o, "radial", rp) : o;
                if (radial != o) onlyKeys(radial, RADIAL_KEYS, rp);
                String face = optStr(radial, "facing", "CAMERA", rp + ".facing").toUpperCase(Locale.ROOT);
                var facing = switch (face) {
                    case "CAMERA" -> VisualSpec.Radial.Facing.CAMERA;
                    case "ELEMENT" -> VisualSpec.Radial.Facing.ELEMENT;
                    default -> throw new VdfException("DEF_RADIAL", rp + ".facing", "Expected CAMERA or ELEMENT");
                };
                yield new VisualSpec.Radial(optNum(radial, "diameter", 1.0, rp + ".diameter"),
                        optNum(radial, "innerDiameter", 0.0, rp + ".innerDiameter"), facing);
            }
            case "VOLUME" -> {
                JsonObject vo = o.has("volume") ? obj(o, "volume", path + ".volume") : o;
                String vp = o.has("volume") ? path + ".volume" : path;
                if (vo != o) onlyKeys(vo, VOLUME_KEYS, vp);
                String shStr = optStr(vo, "shape", "SPHERE", vp + ".shape").toUpperCase(Locale.ROOT);
                VisualSpec.VolumeSmoke.Shape shape = switch (shStr) {
                    case "SPHERE" -> VisualSpec.VolumeSmoke.Shape.SPHERE;
                    case "CYLINDER" -> VisualSpec.VolumeSmoke.Shape.CYLINDER;
                    case "BOX" -> VisualSpec.VolumeSmoke.Shape.BOX;
                    case "PLUME" -> VisualSpec.VolumeSmoke.Shape.PLUME;
                    case "FUNNEL" -> VisualSpec.VolumeSmoke.Shape.FUNNEL;
                    case "TORUS" -> VisualSpec.VolumeSmoke.Shape.TORUS;
                    case "GALAXY" -> VisualSpec.VolumeSmoke.Shape.GALAXY;
                    case "SHOCK_SHELL" -> VisualSpec.VolumeSmoke.Shape.SHOCK_SHELL;
                    case "AURA" -> VisualSpec.VolumeSmoke.Shape.AURA;
                    default -> throw new VdfException("DEF_VOLUME", vp + ".shape", "Unknown volume shape: " + shStr);
                };
                double radius = optNum(vo, "radius", 1.1, vp + ".radius");
                double height = optNum(vo, "height", radius * 2.0, vp + ".height");
                double noiseScale = optNum(vo, "noiseScale", 1.8, vp + ".noiseScale");
                double density = optNum(vo, "density", 0.85, vp + ".density");
                double absorption = optNum(vo, "absorption", 0.45, vp + ".absorption");
                double emission = optNum(vo, "emission", 0.15, vp + ".emission");
                int slices = optInt(vo, "slices", 10, vp + ".slices");
                int grid = optInt(vo, "grid", 8, vp + ".grid");
                Vec3 drift = optVec3(vo, "drift", new Vec3(0.0, 0.55, 0.0), vp + ".drift");
                double turb = optNum(vo, "turbulence", 0.45, vp + ".turbulence");
                Curve dOverLife = VdfExprParser.parseCurve(
                        vo.get("densityOverLife"), Curve.ALPHA_RAMP, vp + ".densityOverLife");
                Curve sOverLife = VdfExprParser.parseCurve(vo.get("scaleOverLife"), vp + ".scaleOverLife");
                Vec3 coreCol = optVec3(vo, "coreColor", new Vec3(0.95, 0.88, 0.80), vp + ".coreColor");
                Vec3 smokeCol = optVec3(vo, "smokeColor", new Vec3(0.45, 0.48, 0.54), vp + ".smokeColor");
                double defaultSwirl = switch (shape) {
                    case FUNNEL -> 4.5;
                    case TORUS -> 3.6;
                    case GALAXY -> 1.8;
                    case SHOCK_SHELL -> 1.2;
                    case AURA -> 1.6;
                    default -> 0.0;
                };
                double swirl = optNum(vo, "swirl", defaultSwirl, vp + ".swirl");
                yield new VisualSpec.VolumeSmoke(shape, radius, height, noiseScale, density, absorption, emission,
                        slices, grid, drift, turb, dOverLife, sOverLife, coreCol, smokeCol, swirl);
            }
            case "MESH" -> {
                JsonObject mo = o.has("mesh") ? obj(o, "mesh", path + ".mesh") : o;
                String mp = o.has("mesh") ? path + ".mesh" : path;
                if (mo != o) onlyKeys(mo, MESH_KEYS, mp);
                String resource = parseMeshResourceId(mo, mp, "DEF_MESH");
                double shading = optNum(mo, "shading", 0.72, mp + ".shading");
                double rimStrength = optNum(mo, "rimStrength", 0.48, mp + ".rimStrength");
                boolean flipV = optBool(mo, "flipV", false, mp + ".flipV");
                double scrollU = optNum(mo, "uvScrollU", 0.0, mp + ".uvScrollU");
                double scrollV = optNum(mo, "uvScrollV", 0.0, mp + ".uvScrollV");
                JsonArray scrollArr = optArr(mo, "uvScroll", mp + ".uvScroll");
                if (scrollArr != null) {
                    require(scrollArr.size() == 2, mp + ".uvScroll", "uvScroll requires [uSpeed, vSpeed]");
                    scrollU = num(scrollArr.get(0), mp + ".uvScroll[0]");
                    scrollV = num(scrollArr.get(1), mp + ".uvScroll[1]");
                }
                Curve dissolve = VdfExprParser.parseCurve(mo.get("dissolveOverLife"), Curve.ZERO, mp + ".dissolveOverLife");
                double edgeWidth = optNum(mo, "dissolveEdgeWidth", VisualSpec.Mesh.DEFAULT_DISSOLVE_EDGE_WIDTH,
                        mp + ".dissolveEdgeWidth");
                Vec3 edgeColor = optVec3(mo, "dissolveEdgeColor", VisualSpec.Mesh.DEFAULT_DISSOLVE_EDGE_COLOR,
                        mp + ".dissolveEdgeColor");
                double noiseScale = optNum(mo, "dissolveScale", VisualSpec.Mesh.DEFAULT_DISSOLVE_SCALE, mp + ".dissolveScale");
                yield new VisualSpec.Mesh(resource, shading, rimStrength, flipV, scrollU, scrollV,
                        dissolve, edgeWidth, edgeColor, noiseScale,
                        optBool(mo, "followPathBetweenTicks", false, mp + ".followPathBetweenTicks"));
            }
            case "ARC" -> {
                JsonObject ao = o.has("arc") ? obj(o, "arc", path + ".arc") : o;
                String ap = o.has("arc") ? path + ".arc" : path;
                if (ao != o) onlyKeys(ao, ARC_KEYS, ap);
                String distStr = optStr(ao, "distribution", "SPHERE", ap + ".distribution").toUpperCase(Locale.ROOT);
                VisualSpec.Arc.Distribution distribution = switch (distStr) {
                    case "SPHERE" -> VisualSpec.Arc.Distribution.SPHERE;
                    case "CYLINDER" -> VisualSpec.Arc.Distribution.CYLINDER;
                    case "CONE" -> VisualSpec.Arc.Distribution.CONE;
                    case "AXIAL" -> VisualSpec.Arc.Distribution.AXIAL;
                    case "RADIAL" -> VisualSpec.Arc.Distribution.RADIAL;
                    case "GROUND" -> VisualSpec.Arc.Distribution.GROUND;
                    default -> throw new VdfException("DEF_ARC", ap + ".distribution", "Unknown arc distribution: " + distStr);
                };
                int arcCount = optInt(ao, "arcCount", 14, ap + ".arcCount");
                int segments = optInt(ao, "segments", 8, ap + ".segments");
                double minRadius = optNum(ao, "minRadius", 0.15, ap + ".minRadius");
                double maxRadius = optNum(ao, "maxRadius", 0.95, ap + ".maxRadius");
                double width = optNum(ao, "width", 0.018, ap + ".width");
                double glowWidth = optNum(ao, "glowWidth", 3.4, ap + ".glowWidth");
                double coreRatio = optNum(ao, "coreRatio", 0.30, ap + ".coreRatio");
                double jitter = optNum(ao, "jitter", 0.18, ap + ".jitter");
                double forkChance = optNum(ao, "forkChance", 0.35, ap + ".forkChance");
                double pulseFreq = optNum(ao, "pulseFrequency", 16.0, ap + ".pulseFrequency");
                long seed = exactInteger(ao, "seed", 1L, Long.MIN_VALUE, Long.MAX_VALUE, ap, "DEF_ARC");
                boolean surfaceFollow = optBool(ao, "surfaceFollow", false, ap + ".surfaceFollow");
                double surfaceSpan = optNum(ao, "surfaceSpan", 1.35, ap + ".surfaceSpan");
                Vec3 surfaceColor = optVec3(ao, "surfaceColor", null, ap + ".surfaceColor");
                int branchDepth = optInt(ao, "branchDepth", VisualSpec.Arc.DEFAULT_BRANCH_DEPTH, ap + ".branchDepth");
                double roughness = optNum(ao, "roughness", VisualSpec.Arc.DEFAULT_ROUGHNESS, ap + ".roughness");
                double leaderFraction = optNum(ao, "leaderFraction", VisualSpec.Arc.DEFAULT_LEADER_FRACTION, ap + ".leaderFraction");
                int restrikeCount = optInt(ao, "restrikeCount", VisualSpec.Arc.DEFAULT_RESTRIKE_COUNT, ap + ".restrikeCount");
                double taper = optNum(ao, "taper", VisualSpec.Arc.DEFAULT_TAPER, ap + ".taper");
                yield new VisualSpec.Arc(distribution, arcCount, segments, minRadius, maxRadius,
                        width, glowWidth, coreRatio, jitter, forkChance, pulseFreq, seed, surfaceFollow, surfaceSpan,
                        surfaceColor, branchDepth, roughness, leaderFraction, restrikeCount, taper);
            }
            case "DISTORTION" -> {
                JsonObject doObj = o.has("distortion") ? obj(o, "distortion", path + ".distortion") : o;
                String dp = o.has("distortion") ? path + ".distortion" : path;
                if (doObj != o) onlyKeys(doObj, DISTORTION_KEYS, dp);
                double minRadius = optNum(doObj, "minRadius", 0.30, dp + ".minRadius");
                double maxRadius = optNum(doObj, "maxRadius", 3.40, dp + ".maxRadius");
                double thicknessRatio = optNum(doObj, "thicknessRatio", 0.24, dp + ".thicknessRatio");
                double strength = optNum(doObj, "strength", 0.65, dp + ".strength");
                int facets = optInt(doObj, "facets", 36, dp + ".facets");
                String face = optStr(doObj, "facing", "ELEMENT", dp + ".facing").toUpperCase(Locale.ROOT);
                boolean cameraFacing = switch (face) {
                    case "ELEMENT" -> false;
                    case "CAMERA" -> true;
                    default -> throw new VdfException("DEF_DISTORTION", dp + ".facing", "Expected ELEMENT or CAMERA");
                };
                yield new VisualSpec.Distortion(minRadius, maxRadius, thicknessRatio, strength, facets, cameraFacing);
            }
            case "RIBBON" -> {
                JsonObject ro = obj(o, "ribbon", path + ".ribbon");
                String rp = path + ".ribbon";
                onlyKeys(ro, RIBBON_KEYS, rp);
                int maxPts = (int) exactInteger(ro, "maxPoints", 64, 2, VdfLimits.MAX_RIBBON_POINTS,
                        rp, "DEF_RIBBON");
                String mode = ro.has("sampling") ? str(ro, "sampling", rp + ".sampling") : "THRESHOLD";
                VisualSpec.Ribbon.Sampling sampling = switch (mode) {
                    case "THRESHOLD" -> VisualSpec.Ribbon.Sampling.THRESHOLD;
                    case "DISTANCE" -> VisualSpec.Ribbon.Sampling.DISTANCE;
                    default -> throw new VdfException("DEF_RIBBON", rp + ".sampling", "Expected THRESHOLD or DISTANCE");
                };
                double spacing = optNum(ro, "spacing", 0.025, rp + ".spacing");
                double life = optNum(ro, "lifetime", 1.0, rp + ".lifetime");
                Curve wOverLife = VdfExprParser.parseCurve(ro.get("widthOverLife"), rp + ".widthOverLife");
                Curve.ColorCurve cOverLife = VdfExprParser.parseColorCurve(ro.get("colorOverLife"), rp + ".colorOverLife");
                String faceStr = optStr(ro, "facing", "CAMERA", rp + ".facing").toUpperCase(Locale.ROOT);
                VisualSpec.Ribbon.Facing facing = switch (faceStr) {
                    case "CAMERA" -> VisualSpec.Ribbon.Facing.CAMERA;
                    case "SURFACE" -> VisualSpec.Ribbon.Facing.SURFACE;
                    case "TUBE" -> VisualSpec.Ribbon.Facing.TUBE;
                    case "CROSS" -> VisualSpec.Ribbon.Facing.CROSS;
                    default -> throw new VdfException("DEF_RIBBON", rp + ".facing", "Expected CAMERA, SURFACE, TUBE, or CROSS");
                };
                double tileLength = optNum(ro, "tileLength", optNum(ro, "uvTileLength", 0.0, rp + ".uvTileLength"), rp + ".tileLength");
                int tubeSides = optInt(ro, "tubeSides", optInt(ro, "sides", 8, rp + ".sides"), rp + ".tubeSides");
                String styleName = optStr(ro, "style", "AUTO", rp + ".style").toUpperCase(Locale.ROOT);
                VisualSpec.Ribbon.Style style = switch (styleName) {
                    case "AUTO" -> VisualSpec.Ribbon.Style.AUTO;
                    case "SLASH" -> VisualSpec.Ribbon.Style.SLASH;
                    case "FLOW" -> VisualSpec.Ribbon.Style.FLOW;
                    case "WIND" -> VisualSpec.Ribbon.Style.WIND;
                    case "BEAM" -> VisualSpec.Ribbon.Style.BEAM;
                    default -> throw new VdfException("DEF_RIBBON", rp + ".style", "Expected AUTO, SLASH, FLOW, WIND, or BEAM");
                };
                int subdivisions = optInt(ro, "subdivisions", 1, rp + ".subdivisions");
                double softness = optNum(ro, "edgeSoftness", VisualSpec.Ribbon.DEFAULT_EDGE_SOFTNESS, rp + ".edgeSoftness");
                yield new VisualSpec.Ribbon(maxPts, spacing, life, wOverLife, cOverLife, facing, tileLength, tubeSides,
                        style, subdivisions, softness,
                        optNum(ro, "uvScroll", 0.0, rp + ".uvScroll"),
                        optNum(ro, "twistRate", 0.0, rp + ".twistRate"), sampling);
            }
            case "BEAM", "BILLBOARD", "PARTICLE" -> {
                JsonObject bo = o.has("beam") ? obj(o, "beam", path + ".beam")
                        : (o.has("billboard") ? obj(o, "billboard", path + ".billboard") : o);
                String bp = bo == o ? path : path + (o.has("beam") ? ".beam" : ".billboard");
                if (bo != o) onlyKeys(bo, BEAM_BILLBOARD_KEYS, bp);
                boolean axialBeam = "BEAM".equals(inferred) || o.has("beam") || optBool(bo, "beam", false, bp + ".beam");
                double defW = hasEmitter ? 0.16 : 0.4;
                double defH = axialBeam ? 2.2 : defW;
                double w = optNum(bo, "width", defW, bp + ".width");
                double h = optNum(bo, "length", optNum(bo, "height", defH, bp + ".height"), bp + ".length");
                ScalarExpr spin = bo.has("spin")
                        ? VdfExprParser.parseScalar(bo.get("spin"), bp + ".spin")
                        : ScalarExpr.constant(0.0);
                yield new VisualSpec.Billboard(w, h, spin, axialBeam);
            }
            default -> throw new VdfException("DEF_KIND", path + ".kind", "Unknown element kind: " + inferred);
        };
    }

    private static int emitterInt(JsonObject o, String key, int fallback, int min, int max, String parentPath) {
        return (int) emitterInteger(o, key, fallback, min, max, parentPath);
    }

    private static long emitterInteger(JsonObject o, String key, long fallback, long min, long max, String parentPath) {
        return exactInteger(o, key, fallback, min, max, parentPath, "DEF_EMIT");
    }

    /** Read exact JSON integers before narrowing; seeds need all 64 bits, not a rounded double. */
    private static long exactInteger(JsonObject o, String key, long fallback, long min, long max,
                                     String parentPath, String errorCode) {
        JsonElement value = o.get(key);
        if (value == null || value.isJsonNull()) return fallback;
        String path = parentPath + "." + key;
        require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber(), path, "Expected integer");
        try {
            long result = value.getAsBigDecimal().longValueExact();
            if (result >= min && result <= max) return result;
        } catch (ArithmeticException | NumberFormatException ignored) {
            // Report the same field and supported range for fractions and out-of-range integers.
        }
        throw new VdfException(errorCode, path, "Expected integer in " + min + ".." + max);
    }

    private static EmitterSpec.Spec parseEmitter(JsonObject o, String path) {
        onlyKeys(o, EMIT_KEYS, path);
        int burst = emitterInt(o, "burst", 0, 0, VdfLimits.MAX_BURST_PER_PHASE, path);
        ScalarExpr rate = o.has("rate") ? VdfExprParser.parseScalar(o.get("rate"), path + ".rate") : ScalarExpr.constant(0.0);
        String placement = o.has("ratePlacement") ? str(o, "ratePlacement", path + ".ratePlacement") : "ENDPOINT";
        EmitterSpec.RatePlacement ratePlacement = switch (placement) {
            case "ENDPOINT" -> EmitterSpec.RatePlacement.ENDPOINT;
            case "BIRTH_TIME" -> EmitterSpec.RatePlacement.BIRTH_TIME;
            default -> throw new VdfException("DEF_EMIT", path + ".ratePlacement", "Expected ENDPOINT or BIRTH_TIME");
        };
        JsonObject mo = optObj(o, "motion", path + ".motion");
        if (mo != null) onlyKeys(mo, MOTION_KEYS, path + ".motion");
        String mp = path + ".motion";
        EmitterSpec.SpawnShape spShape = EmitterSpec.SpawnShape.POINT;
        Vec3 spread = Vec3.ZERO, vel = Vec3.ZERO, jitter = Vec3.ZERO, accel = Vec3.ZERO;
        double drag = 0.0;
        double radialSpeed = 0.0;
        boolean hasSpinSpeed = false;
        double spinSpeed = 0.0;
        double turbulence = 0.0;
        long seed = 1L;
        EmitterSpec.Vortex vortex = EmitterSpec.Vortex.NONE;
        EmitterSpec.Bounce bounce = EmitterSpec.Bounce.NONE;
        double terrainTint = 0.0;
        double sizeJitter = 0.0;
        if (mo != null) {
            String sh = optStr(mo, "shape", "POINT", mp + ".shape").toUpperCase(Locale.ROOT);
            spShape = switch (sh) {
                case "POINT" -> EmitterSpec.SpawnShape.POINT;
                case "SPHERE" -> EmitterSpec.SpawnShape.SPHERE;
                case "BOX" -> EmitterSpec.SpawnShape.BOX;
                case "RING" -> EmitterSpec.SpawnShape.RING;
                case "RING_STRATIFIED" -> EmitterSpec.SpawnShape.RING_STRATIFIED;
                default -> throw new VdfException("DEF_EMIT", mp + ".shape", "Unknown spawn shape: " + sh);
            };
            spread = optVec3(mo, "spread", Vec3.ZERO, mp + ".spread");
            vel = optVec3(mo, "vel", Vec3.ZERO, mp + ".vel");
            jitter = optVec3(mo, "velJitter", Vec3.ZERO, mp + ".velJitter");
            accel = optVec3(mo, "accel", Vec3.ZERO, mp + ".accel");
            drag = optNum(mo, "drag", 0.0, mp + ".drag");
            radialSpeed = optNum(mo, "radialSpeed", 0.0, mp + ".radialSpeed");
            if (mo.has("spinSpeed")) {
                hasSpinSpeed = true;
                spinSpeed = optNum(mo, "spinSpeed", 0.0, mp + ".spinSpeed");
            }
            turbulence = optNum(mo, "turbulence", 0.0, mp + ".turbulence");
            terrainTint = optNum(mo, "terrainTint", 0.0, mp + ".terrainTint");
            sizeJitter = optNum(mo, "sizeJitter", 0.0, mp + ".sizeJitter");
            seed = emitterInteger(mo, "seed", 1L, Long.MIN_VALUE, Long.MAX_VALUE, mp);
            JsonObject vo = optObj(mo, "vortex", mp + ".vortex");
            if (vo != null) {
                String vp = mp + ".vortex";
                onlyKeys(vo, VORTEX_KEYS, vp);
                vortex = new EmitterSpec.Vortex(
                        optNum(vo, "swirlSpeed", 6.0, vp + ".swirlSpeed"),
                        optNum(vo, "pullIn", 4.5, vp + ".pullIn"),
                        optNum(vo, "lift", 3.5, vp + ".lift"),
                        optNum(vo, "baseRadius", 0.35, vp + ".baseRadius"),
                        optNum(vo, "topRadius", 1.35, vp + ".topRadius"),
                        optNum(vo, "height", 4.8, vp + ".height"));
            }
            JsonObject bo = optObj(mo, "bounce", mp + ".bounce");
            if (bo != null) {
                String bp = mp + ".bounce";
                onlyKeys(bo, BOUNCE_KEYS, bp);
                bounce = new EmitterSpec.Bounce(
                        optBool(bo, "enabled", true, bp + ".enabled"),
                        optNum(bo, "groundY", optNum(bo, "groundOffsetY", 0.0, bp + ".groundOffsetY"), bp + ".groundY"),
                        optNum(bo, "restitution", 0.45, bp + ".restitution"),
                        optNum(bo, "friction", 0.72, bp + ".friction"),
                        optBool(bo, "followTerrain", false, bp + ".followTerrain"),
                        optNum(bo, "stepUp", 2.0, bp + ".stepUp"),
                        optNum(bo, "maxDrop", 12.0, bp + ".maxDrop"),
                        optBool(bo, "blockFaces", false, bp + ".blockFaces"));
            }
        }
        JsonObject po = obj(o, "particle", path + ".particle");
        String pp = path + ".particle";
        onlyKeys(po, PARTICLE_KEYS, pp);
        int cap = emitterInt(po, "capacity", 64, 1, VdfLimits.MAX_POOL_CAPACITY, pp);
        double pLife = num(po, "lifetime", pp + ".lifetime");
        int tiles = optInt(po, "tiles", 1, pp + ".tiles");
        sizeJitter = optNum(po, "sizeJitter", sizeJitter, pp + ".sizeJitter");
        String spStr = optStr(po, "space", "WORLD", pp + ".space").toUpperCase(Locale.ROOT);
        CoordSpace simSpace = switch (spStr) {
            case "WORLD" -> CoordSpace.WORLD;
            case "LOCAL" -> CoordSpace.LOCAL;
            default -> throw new VdfException("DEF_EMIT", pp + ".space", "Expected WORLD or LOCAL");
        };
        Curve sz = VdfExprParser.parseCurve(po.get("sizeOverLife"), pp + ".sizeOverLife");
        Curve al = VdfExprParser.parseCurve(po.get("alphaOverLife"), Curve.LINEAR_FALLOFF, pp + ".alphaOverLife");
        Curve.ColorCurve col = VdfExprParser.parseColorCurve(po.get("colorOverLife"), pp + ".colorOverLife");

        EmitterSpec.ParticleMesh pMesh = null;
        JsonObject pmo = optObj(po, "mesh", pp + ".mesh");
        if (pmo != null) {
            String pmp = pp + ".mesh";
            onlyKeys(pmo, PARTICLE_MESH_KEYS, pmp);
            String meshRes = parseMeshResourceId(pmo, pmp, "DEF_EMIT");
            String orientationValue = optStr(pmo, "orientation", "EULER", pmp + ".orientation")
                    .toUpperCase(Locale.ROOT);
            EmitterSpec.MeshOrientation orientation = switch (orientationValue) {
                case "EULER" -> EmitterSpec.MeshOrientation.EULER;
                case "VELOCITY" -> EmitterSpec.MeshOrientation.VELOCITY;
                default -> throw new VdfException("DEF_EMIT", pmp + ".orientation",
                        "Expected EULER or VELOCITY");
            };
            EmitterSpec.MeshForwardAxis defaultAxis = meshRes.startsWith("runrender:procedural/cone")
                    || meshRes.startsWith("runrender:procedural/pyramid")
                    || meshRes.startsWith("runrender:procedural/cylinder")
                    ? EmitterSpec.MeshForwardAxis.POS_Y : EmitterSpec.MeshForwardAxis.POS_Z;
            String axisValue = optStr(pmo, "forwardAxis", null, pmp + ".forwardAxis");
            EmitterSpec.MeshForwardAxis forwardAxis = defaultAxis;
            if (axisValue != null) {
                forwardAxis = switch (axisValue.toUpperCase(Locale.ROOT)) {
                    case "X", "+X" -> EmitterSpec.MeshForwardAxis.POS_X;
                    case "Y", "+Y" -> EmitterSpec.MeshForwardAxis.POS_Y;
                    case "Z", "+Z" -> EmitterSpec.MeshForwardAxis.POS_Z;
                    default -> throw new VdfException("DEF_EMIT", pmp + ".forwardAxis",
                            "Expected X, Y, or Z (optionally prefixed by +)");
                };
            }
            pMesh = new EmitterSpec.ParticleMesh(
                    meshRes,
                    optNum(pmo, "shading", 0.80, pmp + ".shading"),
                    optNum(pmo, "rimStrength", 0.40, pmp + ".rimStrength"),
                    optBool(pmo, "flipV", false, pmp + ".flipV"),
                    optBool(pmo, "terrainTexture", false, pmp + ".terrainTexture"), orientation, forwardAxis);
            if (!hasSpinSpeed && orientation == EmitterSpec.MeshOrientation.EULER) spinSpeed = 5.5;
        }

        EmitterSpec.ParticleTrail trail = null;
        JsonObject to = optObj(po, "trail", pp + ".trail");
        if (to != null) {
            String tp = pp + ".trail";
            onlyKeys(to, PARTICLE_TRAIL_KEYS, tp);
            trail = new EmitterSpec.ParticleTrail(
                    optNum(to, "lifetime", 0.5, tp + ".lifetime"),
                    optNum(to, "spacing", 0.033, tp + ".spacing"),
                    emitterInt(to, "maxPoints", 20, 2, VdfLimits.MAX_PARTICLE_TRAIL_POINTS, tp),
                    VdfExprParser.parseCurve(to.get("widthOverLife"), tp + ".widthOverLife"),
                    VdfExprParser.parseColorCurve(to.get("colorOverLife"), tp + ".colorOverLife"));
        }
        return new EmitterSpec.Spec(burst, rate, spShape, spread, vel, jitter, accel, drag, seed, cap, pLife,
                simSpace, sz, al, col, trail, vortex, radialSpeed, spinSpeed, turbulence, bounce, pMesh,
                terrainTint, tiles, sizeJitter, ratePlacement);
    }

    private static String parseMeshResourceId(JsonObject mo, String mp, String errorCode) {
        String shape = optStr(mo, "shape", null, mp + ".shape");
        if (shape != null) {
            String key = shape.toUpperCase(Locale.ROOT);
            String procId = switch (key) {
                case "CUBE" -> "runrender:procedural/cube";
                case "PYRAMID" -> "runrender:procedural/pyramid";
                case "SPHERE" -> {
                    int facets = optInt(mo, "facets", 16, mp + ".facets");
                    require(facets >= 6 && facets <= 48, mp + ".facets", "Sphere facets must be in [6, 48]");
                    yield "runrender:procedural/sphere/f" + facets;
                }
                case "CONE", "CYLINDER" -> {
                    int facets = optInt(mo, "facets", 16, mp + ".facets");
                    require(facets >= 3 && facets <= 64, mp + ".facets", key + " facets must be in [3, 64]");
                    yield "runrender:procedural/" + key.toLowerCase(Locale.ROOT) + "/f" + facets;
                }
                case "TORUS" -> {
                    double radius = optNum(mo, "radius", 0.75, mp + ".radius");
                    double tubeRadius = optNum(mo, "tubeRadius", 0.22, mp + ".tubeRadius");
                    int segments = optInt(mo, "segments", 24, mp + ".segments");
                    int tubeSegments = optInt(mo, "tubeSegments", 12, mp + ".tubeSegments");
                    require(Double.isFinite(radius) && radius >= 0.05 && radius <= 16.0, mp + ".radius", "Torus radius out of range");
                    require(Double.isFinite(tubeRadius) && tubeRadius >= 0.01 && tubeRadius < radius * 0.98, mp + ".tubeRadius", "Torus tubeRadius invalid");
                    require(segments >= 6 && segments <= 64 && tubeSegments >= 4 && tubeSegments <= 24, mp + ".segments", "Torus segment counts out of range");
                    yield "runrender:procedural/torus/r" + mm(radius) + "_t" + mm(tubeRadius) + "_s" + segments + "_p" + tubeSegments;
                }
                case "ARC_BLADE" -> {
                    double radius = optNum(mo, "radius", 1.1, mp + ".radius");
                    double width = optNum(mo, "width", 0.45, mp + ".width");
                    double thickness = optNum(mo, "thickness", 0.12, mp + ".thickness");
                    double arcAngle = optNum(mo, "arcAngleDeg", optNum(mo, "arcAngle", 135.0, mp + ".arcAngle"), mp + ".arcAngleDeg");
                    int segments = optInt(mo, "segments", 16, mp + ".segments");
                    double taperStart = optNum(mo, "taperStart", 0.08, mp + ".taperStart");
                    double taperEnd = optNum(mo, "taperEnd", 0.08, mp + ".taperEnd");
                    require(Double.isFinite(radius) && radius >= 0.05 && radius <= 16.0, mp + ".radius", "Arc blade radius out of range");
                    require(Double.isFinite(width) && width >= 0.01 && width <= radius * 1.9, mp + ".width", "Arc blade width out of range");
                    require(Double.isFinite(thickness) && thickness >= 0.01 && thickness <= 2.0, mp + ".thickness", "Arc blade thickness out of range");
                    require(Double.isFinite(arcAngle) && arcAngle >= 5.0 && arcAngle <= 360.0, mp + ".arcAngleDeg", "Arc blade angle must be in [5, 360]");
                    require(segments >= 4 && segments <= 64, mp + ".segments", "Arc blade segments must be in [4, 64]");
                    require(taperStart >= 0.0 && taperStart <= 1.0 && taperEnd >= 0.0 && taperEnd <= 1.0, mp + ".taperStart", "Arc blade tapers must be in [0, 1]");
                    yield "runrender:procedural/arc_blade/r" + mm(radius) + "_w" + mm(width) + "_k" + mm(thickness)
                            + "_a" + mm(arcAngle) + "_s" + segments + "_ts" + mm(taperStart) + "_te" + mm(taperEnd);
                }
                case "RING_SHELL" -> {
                    double radius = optNum(mo, "radius", 1.0, mp + ".radius");
                    double width = optNum(mo, "width", 0.36, mp + ".width");
                    double thickness = optNum(mo, "thickness", 0.14, mp + ".thickness");
                    int segments = optInt(mo, "segments", 24, mp + ".segments");
                    int profileSegments = optInt(mo, "profileSegments", 10, mp + ".profileSegments");
                    boolean closedBottom = optBool(mo, "closedBottom", true, mp + ".closedBottom");
                    require(Double.isFinite(radius) && radius >= 0.05 && radius <= 16.0, mp + ".radius", "Ring shell radius out of range");
                    require(Double.isFinite(width) && width >= 0.01 && width <= radius * 1.9, mp + ".width", "Ring shell width out of range");
                    require(Double.isFinite(thickness) && thickness >= 0.01 && thickness <= 4.0, mp + ".thickness", "Ring shell thickness out of range");
                    require(segments >= 6 && segments <= 64 && profileSegments >= 4 && profileSegments <= 24, mp + ".segments", "Ring shell segments out of range");
                    yield "runrender:procedural/ring_shell/r" + mm(radius) + "_w" + mm(width) + "_k" + mm(thickness)
                            + "_s" + segments + "_p" + profileSegments + "_c" + (closedBottom ? 1 : 0);
                }
                default -> throw new VdfException(errorCode, mp + ".shape", "Unknown procedural mesh shape: " + shape);
            };
            requireAssetId(procId, mp + ".shape");
            return procId;
        }
        String resource = optStr(mo, "resource", null, mp + ".resource");
        if (resource == null) {
            throw new VdfException(errorCode, mp + ".resource", "Missing mesh resource or shape");
        }
        requireAssetId(resource, mp + ".resource");
        return resource;
    }

    private static long mm(double v) {
        return Math.round(v * 1000.0);
    }
}
