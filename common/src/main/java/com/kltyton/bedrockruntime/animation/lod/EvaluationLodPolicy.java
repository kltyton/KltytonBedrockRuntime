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
        if (forceFullInCombat && combatCritical && distanceSquared <= maxEvaluationDistance * maxEvaluationDistance) {
            return EvaluationLodTier.L0_FULL;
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
        if (downgradeWhenCulled && !visible && !combatCritical) {
            tier = tier.downgradeOne();
        }
        return tier;
    }
}
