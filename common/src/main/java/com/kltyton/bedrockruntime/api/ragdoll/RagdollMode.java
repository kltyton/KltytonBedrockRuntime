package com.kltyton.bedrockruntime.api.ragdoll;

/**
 * Operating mode for an entity's optional ragdoll physics simulation.
 */
public enum RagdollMode {
    /** Standard keyframe/graph animation; zero physics overhead. */
    DISABLED,
    /** Full articulated ragdoll simulation (typically on death or knock-out). */
    FULL_RAGDOLL,
    /** Partial limbs simulated with soft PD springs toward the live animation pose (hit reactions). */
    PARTIAL_POWERED,
    /** Blending smoothly back from ragdoll state to standard animation. */
    RECOVERING
}
