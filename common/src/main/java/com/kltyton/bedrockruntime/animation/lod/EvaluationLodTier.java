package com.kltyton.bedrockruntime.animation.lod;

/**
 * Evaluation Level-of-Detail tiers controlling animation tick rate, secondary solver execution,
 * and OBB collision granularity.
 */
public enum EvaluationLodTier {
    /** Full-rate evaluation every tick/frame with IK, procedural motion, and per-bone OBBs. */
    L0_FULL(1, true, true, true),
    /** Half-rate animation/OBB updates with pose interpolation; keeps IK and per-bone OBBs. */
    L1_INTERPOLATED(2, true, false, true),
    /** Quarter-rate updates; skips secondary IK/procedural layers and uses coarse entity bounds. */
    L2_COARSE(4, false, false, false),
    /** Distant or unviewed entity: low-frequency heartbeat only until an observer approaches or combat activates. */
    L3_DORMANT(10, false, false, false);

    private final int tickInterval;
    private final boolean evaluateIk;
    private final boolean evaluateProcedural;
    private final boolean finePerBoneCollision;

    EvaluationLodTier(int tickInterval, boolean evaluateIk, boolean evaluateProcedural, boolean finePerBoneCollision) {
        this.tickInterval = tickInterval;
        this.evaluateIk = evaluateIk;
        this.evaluateProcedural = evaluateProcedural;
        this.finePerBoneCollision = finePerBoneCollision;
    }

    public int tickInterval() {
        return tickInterval;
    }

    public boolean evaluateIk() {
        return evaluateIk;
    }

    public boolean evaluateProcedural() {
        return evaluateProcedural;
    }

    public boolean finePerBoneCollision() {
        return finePerBoneCollision;
    }

    public EvaluationLodTier downgradeOne() {
        return switch (this) {
            case L0_FULL -> L1_INTERPOLATED;
            case L1_INTERPOLATED -> L2_COARSE;
            case L2_COARSE, L3_DORMANT -> L3_DORMANT;
        };
    }
}
