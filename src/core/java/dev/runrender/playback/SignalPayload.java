package dev.runrender.playback;

import dev.runrender.model.Vec3;

import java.util.Map;

/** Named trigger carrying optional parameter overrides and a world-space handoff. */
public record SignalPayload(String name, Map<String, Double> params, Vec3 targetPoint, Vec3 worldForward) {
    public SignalPayload {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Signal name must not be blank");
        }
        params = params == null ? Map.of() : Map.copyOf(params);
    }

    public SignalPayload(String name, Map<String, Double> params, Vec3 targetPoint) {
        this(name, params, targetPoint, null);
    }

    public static SignalPayload of(String name) {
        return new SignalPayload(name, Map.of(), null);
    }

    public static SignalPayload of(String name, Vec3 targetPoint) {
        return new SignalPayload(name, Map.of(), targetPoint);
    }
}
