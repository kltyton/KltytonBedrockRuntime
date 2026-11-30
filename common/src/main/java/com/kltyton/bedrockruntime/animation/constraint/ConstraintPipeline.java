package com.kltyton.bedrockruntime.animation.constraint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.server.pose.ServerSkeletonRuntime;

import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;

/**
 * Ordered post-pose constraint pipeline runnable standalone or attached directly to a
 * {@link ServerSkeletonRuntime} as a {@link ServerSkeletonRuntime.PosePostProcessor}.
 */
public final class ConstraintPipeline implements ServerSkeletonRuntime.PosePostProcessor {
    private final List<BoneConstraint> constraints = new ArrayList<>();

    public ConstraintPipeline add(BoneConstraint constraint) {
        constraints.add(Objects.requireNonNull(constraint, "constraint"));
        return this;
    }

    public boolean remove(BoneConstraint constraint) {
        return constraints.remove(constraint);
    }

    public List<BoneConstraint> constraints() {
        return Collections.unmodifiableList(constraints);
    }

    public void apply(PoseBuffer pose) {
        if (constraints.isEmpty()) {
            return;
        }
        SkeletonPoseSpace space = new SkeletonPoseSpace(pose.binding());
        space.computeFromPose(pose);
        apply(pose, space);
    }

    public void apply(PoseBuffer pose, SkeletonPoseSpace space) {
        for (int i = 0; i < constraints.size(); i++) {
            constraints.get(i).apply(pose, space);
        }
    }

    @Override
    public void apply(Entity entity, BedrockModelAsset asset, PoseBuffer pose,
                      Matrix4f rootWorldTransform, double deltaSeconds, long serverTick) {
        apply(pose);
    }
}
