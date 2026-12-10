package dev.runrender.model;

import java.util.*;

/** Top-level immutable skill VFX definition produced by definition/ and read by all runtime layers. */
public record SkillDefinition(
        String id,
        String initialPhase,
        Map<String, ParamSpec> params,
        Map<String, PhaseSpec> phases,
        Map<String, Double> boundParams
) {
    public record ParamSpec(String name, double defaultValue, double min, double max) {
        public ParamSpec {
            if (!Double.isFinite(defaultValue) || !Double.isFinite(min) || !Double.isFinite(max) || min > max) {
                throw new VdfException("MODEL_PARAM", name, "Invalid parameter bounds");
            }
            defaultValue = Math.clamp(defaultValue, min, max);
        }

        public double clamp(double value) {
            if (Double.isNaN(value)) return defaultValue;
            return Math.clamp(value, min, max);
        }
    }

    public enum TransitionTrigger { TIME, COMPLETE, SIGNAL }

    public record TransitionSpec(
            TransitionTrigger trigger,
            double atSeconds,
            String signal,
            String targetPhase,
            String anchorElement
    ) {
        public TransitionSpec {
            if (trigger == TransitionTrigger.TIME && (!Double.isFinite(atSeconds) || atSeconds < 0)) {
                throw new VdfException("MODEL_TRANSITION", "atSeconds", "TIME transition requires finite non-negative seconds");
            }
            if (trigger == TransitionTrigger.SIGNAL && (signal == null || signal.isBlank())) {
                throw new VdfException("MODEL_TRANSITION", "signal", "SIGNAL transition requires non-blank signal name");
            }
            if (targetPhase == null || targetPhase.isBlank()) {
                throw new VdfException("MODEL_TRANSITION", "targetPhase", "Transition requires non-blank targetPhase");
            }
        }
    }

    public record ElementSpec(
            String id,
            PathSpec path,
            VectorExpr offset,
            Vec3 baseRotationRad,
            VectorExpr scale,
            VectorExpr rotationExpr,
            CoordSpace orientationSpace,
            VisualSpec.MaterialSpec material,
            VisualSpec.ElementVisual visual,
            EmitterSpec.Spec emitter,
            double startDelay,
            double duration,
            GroundFollowSpec ground
    ) {
        public ElementSpec(
                String id, PathSpec path, Vec3 offset, Vec3 baseRotationRad,
                VectorExpr scale, VectorExpr rotationExpr, CoordSpace orientationSpace,
                VisualSpec.MaterialSpec material, VisualSpec.ElementVisual visual,
                EmitterSpec.Spec emitter, double startDelay, double duration, GroundFollowSpec ground
        ) {
            this(id, path, offset == null ? VectorExpr.ZERO : VectorExpr.constant(offset.x(), offset.y(), offset.z()),
                    baseRotationRad, scale, rotationExpr, orientationSpace,
                    material, visual, emitter, startDelay, duration, ground);
        }

        public ElementSpec(
                String id, PathSpec path, Vec3 offset, Vec3 baseRotationRad,
                VectorExpr scale, VectorExpr rotationExpr, CoordSpace orientationSpace,
                VisualSpec.MaterialSpec material, VisualSpec.ElementVisual visual,
                EmitterSpec.Spec emitter, double startDelay, double duration
        ) {
            this(id, path, offset == null ? VectorExpr.ZERO : VectorExpr.constant(offset.x(), offset.y(), offset.z()),
                    baseRotationRad, scale, rotationExpr, orientationSpace,
                    material, visual, emitter, startDelay, duration, GroundFollowSpec.NONE);
        }

        public ElementSpec {
            if (id == null || id.isBlank()) {
                throw new VdfException("MODEL_ELEMENT", "id", "Element id is required");
            }
            if (offset == null) offset = VectorExpr.ZERO;
            if (!Double.isFinite(startDelay) || startDelay < 0 || !Double.isFinite(duration) || duration <= 0) {
                throw new VdfException("MODEL_ELEMENT", id, "Element delay >= 0 and duration > 0 required");
            }
            if (ground == null) ground = GroundFollowSpec.NONE;
        }
    }

    public record PhaseSpec(
            String id,
            double explicitDuration,
            List<ElementSpec> elements,
            List<TransitionSpec> transitions
    ) {
        public PhaseSpec {
            if (id == null || id.isBlank()) throw new VdfException("MODEL_PHASE", "id", "Phase id is required");
            elements = List.copyOf(elements);
            transitions = List.copyOf(transitions);
        }

        public double effectiveDuration() {
            if (explicitDuration > 0) return explicitDuration;
            double maxEnd = 0.0;
            for (ElementSpec e : elements) {
                maxEnd = Math.max(maxEnd, e.startDelay() + e.duration());
            }
            return Math.max(0.05, maxEnd);
        }
    }

    public SkillDefinition {
        if (id == null || id.isBlank()) throw new VdfException("MODEL_DEF", "id", "Definition id is required");
        if (phases == null || phases.isEmpty()) throw new VdfException("MODEL_DEF", "phases", "At least one phase is required");
        if (!phases.containsKey(initialPhase)) throw new VdfException("MODEL_DEF", "initialPhase", "Unknown initial phase: " + initialPhase);
        params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
        phases = Collections.unmodifiableMap(new LinkedHashMap<>(phases));
        boundParams = Collections.unmodifiableMap(new LinkedHashMap<>(boundParams));
    }

    public SkillDefinition withBoundParameters(Map<String, Double> overrides) {
        if (overrides == null || overrides.isEmpty()) return this;
        Map<String, Double> merged = new LinkedHashMap<>(boundParams);
        for (var entry : overrides.entrySet()) {
            ParamSpec spec = params.get(entry.getKey());
            if (spec == null) {
                throw new VdfException("MODEL_PARAM", entry.getKey(), "Unknown parameter: " + entry.getKey());
            }
            merged.put(entry.getKey(), spec.clamp(entry.getValue()));
        }
        return new SkillDefinition(id, initialPhase, params, phases, merged);
    }

    public List<String> phaseIds() { return List.copyOf(phases.keySet()); }
    public PhaseSpec phase(String phaseId) { return phases.get(phaseId); }
}
