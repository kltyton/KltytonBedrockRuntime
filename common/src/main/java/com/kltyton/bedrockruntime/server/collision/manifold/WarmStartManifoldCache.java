package com.kltyton.bedrockruntime.server.collision.manifold;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Contact pair cache storing {@link PersistentContactManifold} instances across ticks for
 * collision warm starting (K23 & K24).
 */
public final class WarmStartManifoldCache {
    private static final WarmStartManifoldCache GLOBAL = new WarmStartManifoldCache();

    private final Map<PairKey, PersistentContactManifold> manifolds = new ConcurrentHashMap<>();

    public static WarmStartManifoldCache global() {
        return GLOBAL;
    }

    public PersistentContactManifold getOrCreate(PairKey key, long currentTick) {
        Objects.requireNonNull(key, "key");
        PersistentContactManifold manifold = manifolds.computeIfAbsent(key, ignored -> new PersistentContactManifold());
        manifold.setLastUpdatedTick(currentTick);
        return manifold;
    }

    public PersistentContactManifold get(PairKey key) {
        return key == null ? null : manifolds.get(key);
    }

    public void remove(PairKey key) {
        if (key != null) {
            manifolds.remove(key);
        }
    }

    public int pruneOlderThan(long minTick) {
        int before = manifolds.size();
        manifolds.entrySet().removeIf(e -> e.getValue().lastUpdatedTick() < minTick || e.getValue().pointCount() == 0);
        return Math.max(0, before - manifolds.size());
    }

    public int size() {
        return manifolds.size();
    }

    public void clear() {
        manifolds.clear();
    }

    public record PairKey(int entityA, String boneA, int entityB, String boneB) {
        public PairKey {
            boneA = boneA == null ? "" : boneA;
            boneB = boneB == null ? "" : boneB;
        }
    }
}
