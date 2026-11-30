package com.kltyton.bedrockruntime.api.ragdoll;

import java.util.Set;

import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollDefinition;

/**
 * Opt-in contract for entities enabling optional Ragdoll / articulated bone physics.
 */
public interface RagdollEntity {
    default RagdollMode kltyton_bedrock_runtime$ragdollMode() {
        return RagdollMode.DISABLED;
    }

    /** Optional explicit physics rig; when null, auto-synthesized from the entity's {@link BedrockModelAsset}. */
    default RagdollDefinition kltyton_bedrock_runtime$ragdollDefinition(BedrockModelAsset asset) {
        return RagdollDefinition.fromModel(asset);
    }

    /** Blend weight in [0, 1] applied between animated pose and ragdoll physics. */
    default float kltyton_bedrock_runtime$ragdollBlendWeight() {
        return 1.0F;
    }

    /** Spring stiffness in [0, 1] used in {@link RagdollMode#PARTIAL_POWERED}. */
    default float kltyton_bedrock_runtime$ragdollPoweredStiffness() {
        return 0.35F;
    }

    /** Active bone names for partial ragdoll mode; empty set applies to all bones. */
    default Set<String> kltyton_bedrock_runtime$ragdollActiveBones() {
        return Set.of();
    }
}
