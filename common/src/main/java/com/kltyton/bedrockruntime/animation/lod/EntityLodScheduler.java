package com.kltyton.bedrockruntime.animation.lod;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/**
 * Runtime scheduler mapping entities to {@link EvaluationLodTier} on both server and client,
 * with per-entity overrides and combat-critical protection against hit-precision degradation.
 */
public final class EntityLodScheduler {
    private static volatile EvaluationLodPolicy globalPolicy = EvaluationLodPolicy.DEFAULT;
    private static final Map<UUID, EvaluationLodTier> OVERRIDES = new ConcurrentHashMap<>();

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

    public static void clearOverrides() {
        OVERRIDES.clear();
    }

    public static EvaluationLodTier serverTier(ServerLevel level, Entity entity) {
        EvaluationLodTier override = OVERRIDES.get(entity.getUUID());
        if (override != null) {
            return override;
        }
        double nearestSq = Double.POSITIVE_INFINITY;
        for (ServerPlayer player : level.players()) {
            double d = player.distanceToSqr(entity);
            if (d < nearestSq) {
                nearestSq = d;
            }
        }
        if (!Double.isFinite(nearestSq)) {
            return isCombatCritical(entity) ? EvaluationLodTier.L1_INTERPOLATED : EvaluationLodTier.L3_DORMANT;
        }
        return globalPolicy.classify(nearestSq, true, isCombatCritical(entity));
    }

    public static EvaluationLodTier clientTier(Entity entity, double cameraX, double cameraY, double cameraZ, boolean visible) {
        EvaluationLodTier override = OVERRIDES.get(entity.getUUID());
        if (override != null) {
            return override;
        }
        double distSq = entity.distanceToSqr(cameraX, cameraY, cameraZ);
        return globalPolicy.classify(distSq, visible, isCombatCritical(entity));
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
