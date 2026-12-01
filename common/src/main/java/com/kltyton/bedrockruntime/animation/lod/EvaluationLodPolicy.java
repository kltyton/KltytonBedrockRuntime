package com.kltyton.bedrockruntime.animation.lod;

/**
 * Distance, visibility, and combat-protection thresholds governing {@link EvaluationLodTier} selection.
 */
public record EvaluationLodPolicy(
        double l0MaxDistance,
        double l1MaxDistance,
        double l2MaxDistance,
        double maxEvaluationDistance,
        boolean downgradeWhenCulled,
        boolean forceFullInCombat) {

    public static final EvaluationLodPolicy DEFAULT = new EvaluationLodPolicy(
            24.0, 48.0, 80.0, 128.0, true, true);

    public EvaluationLodPolicy {
        if (l0MaxDistance < 0 || l1MaxDistance < l0MaxDistance
                || l2MaxDistance < l1MaxDistance || maxEvaluationDistance < l2MaxDistance) {
            throw new IllegalArgumentException("LOD distances must be non-negative and monotonically non-decreasing");
        }
    }

    public EvaluationLodTier classify(double distanceSquared, boolean visible, boolean combatCritical) {
        return classify(distanceSquared, visible, combatCritical, 1, false);
    }

    /**
     * Deepened LOD classifier factoring observer/tracker presence and active gameplay consumers
     * (such as moving platforms, active combat skill windows, or active socket attachments) (K21).
     */
    public EvaluationLodTier classify(double distanceSquared, boolean visible, boolean combatCritical,
                                      int observerCount, boolean hasActiveConsumer) {
        if ((forceFullInCombat && combatCritical) || hasActiveConsumer) {
            if (distanceSquared <= maxEvaluationDistance * maxEvaluationDistance) {
                return EvaluationLodTier.L0_FULL;
            }
            return EvaluationLodTier.L1_INTERPOLATED;
        }
        if (observerCount <= 0 && !visible) {
            return EvaluationLodTier.L3_DORMANT;
        }
        EvaluationLodTier tier;
        if (distanceSquared <= l0MaxDistance * l0MaxDistance) {
            tier = EvaluationLodTier.L0_FULL;
        } else if (distanceSquared <= l1MaxDistance * l1MaxDistance) {
            tier = EvaluationLodTier.L1_INTERPOLATED;
        } else if (distanceSquared <= l2MaxDistance * l2MaxDistance) {
            tier = EvaluationLodTier.L2_COARSE;
        } else {
            tier = EvaluationLodTier.L3_DORMANT;
        }
        if (downgradeWhenCulled && !visible) {
            tier = tier.downgradeOne();
        }
        return tier;
    }
}
