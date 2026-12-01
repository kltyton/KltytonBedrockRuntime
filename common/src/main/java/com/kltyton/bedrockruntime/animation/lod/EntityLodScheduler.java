package com.kltyton.bedrockruntime.animation.lod;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/**
 * Runtime scheduler mapping entities to {@link EvaluationLodTier} on both server and client,
 * with per-entity overrides, active consumer tracking (K21), and combat-critical protection.
 */
public final class EntityLodScheduler {
    public enum ActiveConsumer {
        COMBAT_SKILL,
        MOVING_PLATFORM,
        BONE_SOCKET,
        RAGDOLL,
        EXTERNAL_QUERY
    }

    private static volatile EvaluationLodPolicy globalPolicy = EvaluationLodPolicy.DEFAULT;
    private static final Map<UUID, EvaluationLodTier> OVERRIDES = new ConcurrentHashMap<>();
    private static final Map<UUID, Set<ActiveConsumer>> ACTIVE_CONSUMERS = new ConcurrentHashMap<>();

    private EntityLodScheduler() {
    }

    public static EvaluationLodPolicy policy() {
        return globalPolicy;
    }

    public static void setPolicy(EvaluationLodPolicy policy) {
        globalPolicy = Objects.requireNonNull(policy, "policy");
    }

    public static void setOverride(Entity entity, EvaluationLodTier tier) {
        if (entity == null) return;
        if (tier == null) {
            OVERRIDES.remove(entity.getUUID());
        } else {
            OVERRIDES.put(entity.getUUID(), tier);
        }
    }

    public static void registerConsumer(UUID entityId, ActiveConsumer consumer) {
        if (entityId == null || consumer == null) return;
        ACTIVE_CONSUMERS.computeIfAbsent(entityId, ignored -> ConcurrentHashMap.newKeySet()).add(consumer);
    }

    public static void unregisterConsumer(UUID entityId, ActiveConsumer consumer) {
        if (entityId == null || consumer == null) return;
        Set<ActiveConsumer> set = ACTIVE_CONSUMERS.get(entityId);
        if (set != null) {
            set.remove(consumer);
            if (set.isEmpty()) {
                ACTIVE_CONSUMERS.remove(entityId);
            }
        }
    }

    public static Set<ActiveConsumer> activeConsumers(UUID entityId) {
        Set<ActiveConsumer> set = entityId == null ? null : ACTIVE_CONSUMERS.get(entityId);
        return set == null || set.isEmpty() ? EnumSet.noneOf(ActiveConsumer.class) : EnumSet.copyOf(set);
    }

    public static boolean hasActiveConsumer(UUID entityId) {
        Set<ActiveConsumer> set = entityId == null ? null : ACTIVE_CONSUMERS.get(entityId);
        return set != null && !set.isEmpty();
    }

    public static void clearOverrides() {
        OVERRIDES.clear();
        ACTIVE_CONSUMERS.clear();
    }

    public static EvaluationLodTier serverTier(ServerLevel level, Entity entity) {
        EvaluationLodTier override = OVERRIDES.get(entity.getUUID());
        if (override != null) {
            return override;
        }
        double maxDistSq = globalPolicy.maxEvaluationDistance() * globalPolicy.maxEvaluationDistance();
        double nearestSq = Double.POSITIVE_INFINITY;
        int observers = 0;
        for (ServerPlayer player : level.players()) {
            double d = player.distanceToSqr(entity);
            if (d <= maxDistSq) {
                observers++;
            }
            if (d < nearestSq) {
                nearestSq = d;
            }
        }
        boolean activeConsumer = hasActiveConsumer(entity.getUUID());
        boolean combat = isCombatCritical(entity);
        if (!Double.isFinite(nearestSq)) {
            return (combat || activeConsumer) ? EvaluationLodTier.L1_INTERPOLATED : EvaluationLodTier.L3_DORMANT;
        }
        return globalPolicy.classify(nearestSq, observers > 0, combat, observers, activeConsumer);
    }

    public static EvaluationLodTier clientTier(Entity entity, double cameraX, double cameraY, double cameraZ, boolean visible) {
        EvaluationLodTier override = OVERRIDES.get(entity.getUUID());
        if (override != null) {
            return override;
        }
        double distSq = entity.distanceToSqr(cameraX, cameraY, cameraZ);
        return globalPolicy.classify(distSq, visible, isCombatCritical(entity),
                visible ? 1 : 0, hasActiveConsumer(entity.getUUID()));
    }

    /**
     * Staggers lower-tier evaluations across ticks using entity ID modulo to smooth CPU spikes.
     */
    public static int serverEvaluationStep(ServerLevel level, Entity entity, long serverTick) {
        EvaluationLodTier tier = serverTier(level, entity);
        int interval = tier.tickInterval();
        if (interval <= 1) {
            return 1;
        }
        return ((serverTick + Math.abs(entity.getId())) % interval) == 0 ? interval : 0;
    }

    public static boolean isCombatCritical(Entity entity) {
        if (entity instanceof LivingEntity living && living.hurtTime > 0) {
            return true;
        }
        if (entity instanceof Mob mob && mob.getTarget() != null) {
            return true;
        }
        return entity.isVehicle() || entity.isPassenger();
    }
}
