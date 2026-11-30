package com.kltyton.bedrockruntime.api.server.pose;

import com.kltyton.bedrockruntime.animation.graph.GraphDefinition;
import com.kltyton.bedrockruntime.animation.graph.GraphRuntime;
import com.kltyton.bedrockruntime.model.bedrock.BedrockKeyframeEvent;
import com.kltyton.bedrockruntime.model.bedrock.BedrockMolangContext;
import com.kltyton.bedrockruntime.server.pose.ServerSkeletonRuntime;

import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

/**
 * Opt-in contract for entities that evaluate their Bedrock skeleton pose, OBBs, sockets, and
 * authoritative animation keyframes directly on the server.
 */
public interface ServerAnimatedEntity {
    /** Resource ID of the entity's Bedrock {@code .geo.json} model (e.g. {@code "examplemod:geo/boss.geo.json"}). */
    String kltyton_bedrock_runtime$serverModelId();

    /** Optional resource ID of the entity's Bedrock {@code .animation.json} file. */
    default @Nullable String kltyton_bedrock_runtime$serverAnimationId() {
        return null;
    }

    /** Optional animation graph evaluated on the server instead of direct single-clip controllers. */
    default @Nullable GraphDefinition kltyton_bedrock_runtime$serverAnimationGraph() {
        return null;
    }

    /** Authority mode for this entity; defaults to {@link ServerPoseAuthorityMode#AUTO}. */
    default ServerPoseAuthorityMode kltyton_bedrock_runtime$serverPoseAuthorityMode() {
        return ServerPoseAuthorityMode.AUTO;
    }

    /** Uniform visual model scale applied to server FK evaluation. */
    default float kltyton_bedrock_runtime$serverModelScale() {
        return 1.0F;
    }

    /** Called every evaluated server tick before pose evaluation to select clips/controllers and update graph parameters. */
    default void kltyton_bedrock_runtime$updateServerAnimations(ServerSkeletonRuntime runtime, long serverTick) {
    }

    /** Optional hook to populate custom Molang queries or variables before sampling. */
    default void kltyton_bedrock_runtime$populateServerMolang(BedrockMolangContext context, long serverTick) {
    }

    /** Optional hook to update graph parameters when {@link #kltyton_bedrock_runtime$serverAnimationGraph()} is active. */
    default void kltyton_bedrock_runtime$captureServerGraphParameters(GraphRuntime runtime, long serverTick) {
    }

    /**
     * Called when an authoritative {@link BedrockKeyframeEvent.Kind#INSTRUCTION} keyframe fires on the server.
     * Skill markers registered via {@code GeoKeyframeSkillEntity} are already dispatched automatically.
     */
    default void kltyton_bedrock_runtime$onAuthoritativeInstruction(ServerLevel level, String controllerName,
                                                                    String animationName, BedrockKeyframeEvent event) {
    }
}
