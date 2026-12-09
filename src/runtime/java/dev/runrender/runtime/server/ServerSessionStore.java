package dev.runrender.runtime.server;

import net.minecraft.server.MinecraftServer;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Per-{@link MinecraftServer} isolated state holder using identity-keyed server instances
 * cleared explicitly when servers stop.
 */
public final class ServerSessionStore<S> {
    private final Map<MinecraftServer, S> byServer = new IdentityHashMap<>();
    private final Supplier<S> factory;
    private S detachedFallback;

    public ServerSessionStore(Supplier<S> factory) {
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    public synchronized S get(MinecraftServer server) {
        if (server == null) {
            if (detachedFallback == null) {
                detachedFallback = factory.get();
            }
            return detachedFallback;
        }
        return byServer.computeIfAbsent(server, ignored -> factory.get());
    }

    public synchronized S peek(MinecraftServer server) {
        return server == null ? detachedFallback : byServer.get(server);
    }

    public synchronized void remove(MinecraftServer server) {
        if (server == null) {
            detachedFallback = null;
        } else {
            byServer.remove(server);
        }
    }

    public synchronized void clear() {
        byServer.clear();
        detachedFallback = null;
    }

    public synchronized int size() {
        return byServer.size();
    }

    public synchronized java.util.List<S> snapshotValues() {
        java.util.ArrayList<S> out = new java.util.ArrayList<>(byServer.size() + 1);
        out.addAll(byServer.values());
        if (detachedFallback != null) {
            out.add(detachedFallback);
        }
        return out;
    }
}
