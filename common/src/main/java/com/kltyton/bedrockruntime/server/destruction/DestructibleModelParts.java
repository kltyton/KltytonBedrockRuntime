package com.kltyton.bedrockruntime.server.destruction;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.api.bone.destruction.DestructiblePartState;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.world.phys.Vec3;

/**
 * Runtime registry managing destructible model parts and dynamic geometry removal (K30).
 *
 * <p>Supports destroying an individual bone or an entire child bone subtree, filtering destroyed
 * parts out of active OBB hitboxes and collision lists, restoring destroyed parts, and broadcasting
 * destruction events for debris/ragdoll/particle spawning.</p>
 */
public final class DestructibleModelParts {
    @FunctionalInterface
    public interface DestructionListener {
        void onPartDestroyed(UUID entityId, DestructiblePartState state);
    }

    private static final Map<UUID, Map<String, DestructiblePartState>> DESTROYED = new ConcurrentHashMap<>();
    private static final List<DestructionListener> LISTENERS = new CopyOnWriteArrayList<>();

    private DestructibleModelParts() {
    }

    public static void addListener(DestructionListener listener) {
        LISTENERS.add(Objects.requireNonNull(listener, "listener"));
    }

    public static void removeListener(DestructionListener listener) {
        LISTENERS.remove(listener);
    }

    /**
     * Marks {@code boneName} (and optionally all descendant bones in {@code skeleton}) as destroyed.
     */
    public static List<DestructiblePartState> destroyPart(UUID entityId,
                                                          String boneName,
                                                          SkeletonBinding optionalSkeleton,
                                                          boolean includeDescendants,
                                                          long gameTime,
                                                          Vec3 breakImpulse,
                                                          boolean spawnDebris) {
        Objects.requireNonNull(entityId, "entityId");
        if (boneName == null || boneName.isBlank()) {
            return List.of();
        }
        Set<String> targets = new LinkedHashSet<>();
        targets.add(boneName);
        if (includeDescendants && optionalSkeleton != null) {
            int rootIdx = optionalSkeleton.indexOf(boneName);
            if (rootIdx >= 0) {
                for (int i = 0; i < optionalSkeleton.size(); i++) {
                    if (isDescendantOf(optionalSkeleton, i, rootIdx)) {
                        targets.add(optionalSkeleton.bone(i).name());
                    }
                }
            }
        }
        Map<String, DestructiblePartState> entityMap =
                DESTROYED.computeIfAbsent(entityId, ignored -> new ConcurrentHashMap<>());
        List<DestructiblePartState> newlyDestroyed = new ArrayList<>(targets.size());
        for (String target : targets) {
            DestructiblePartState state = new DestructiblePartState(target, gameTime, breakImpulse, spawnDebris);
            if (entityMap.putIfAbsent(target, state) == null) {
                newlyDestroyed.add(state);
                for (DestructionListener listener : LISTENERS) {
                    listener.onPartDestroyed(entityId, state);
                }
            }
        }
        if (!newlyDestroyed.isEmpty()) {
            ServerObbStore.onDestructiblePartsChanged(entityId);
        }
        return List.copyOf(newlyDestroyed);
    }

    public static boolean isDestroyed(UUID entityId, String boneName) {
        if (entityId == null || boneName == null) {
            return false;
        }
        Map<String, DestructiblePartState> map = DESTROYED.get(entityId);
        return map != null && map.containsKey(boneName);
    }

    public static Map<String, DestructiblePartState> destroyedParts(UUID entityId) {
        Map<String, DestructiblePartState> map = entityId == null ? null : DESTROYED.get(entityId);
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }

    public static boolean restorePart(UUID entityId, String boneName) {
        Map<String, DestructiblePartState> map = entityId == null ? null : DESTROYED.get(entityId);
        if (map == null || boneName == null) {
            return false;
        }
        boolean removed = map.remove(boneName) != null;
        if (map.isEmpty()) {
            DESTROYED.remove(entityId);
        }
        if (removed) {
            ServerObbStore.onDestructiblePartsChanged(entityId);
        }
        return removed;
    }

    public static void restoreAll(UUID entityId) {
        if (entityId != null && DESTROYED.remove(entityId) != null) {
            ServerObbStore.onDestructiblePartsChanged(entityId);
        }
    }

    /** Filters out OBB parts belonging to destroyed bones on {@code entityId}. */
    public static List<ServerObbStore.ServerObbPart> filterActiveParts(
            UUID entityId, Collection<ServerObbStore.ServerObbPart> allParts) {
        if (allParts == null || allParts.isEmpty()) {
            return List.of();
        }
        Map<String, DestructiblePartState> map = entityId == null ? null : DESTROYED.get(entityId);
        if (map == null || map.isEmpty()) {
            return List.copyOf(allParts);
        }
        List<ServerObbStore.ServerObbPart> active = new ArrayList<>(allParts.size());
        for (ServerObbStore.ServerObbPart part : allParts) {
            if (!map.containsKey(part.bone().key().name())) {
                active.add(part);
            }
        }
        return List.copyOf(active);
    }

    public static void clear() {
        DESTROYED.clear();
        LISTENERS.clear();
        ServerObbStore.onAllDestructiblePartsCleared();
    }

    private static boolean isDescendantOf(SkeletonBinding skeleton, int boneIdx, int ancestorIdx) {
        int cur = skeleton.parentIndex(boneIdx);
        while (cur >= 0) {
            if (cur == ancestorIdx) {
                return true;
            }
            cur = skeleton.parentIndex(cur);
        }
        return false;
    }
}
