package com.kltyton.bedrockruntime.animation.procedural;

import java.util.Objects;

import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Exponential smoothing inertia/lag modifier that adds subtle weight and follow-through to a bone
 * in response to entity linear and yaw velocity.
 */
public final class InertiaLagModifier {
    private final String boneName;
    private final float responseRate;
    private final float pitchPerForwardSpeed;
    private final float rollPerSideSpeed;
    private final float yawLagFactor;
    private final float maxAngleRad;

    private final Vector3f smoothedAngles = new Vector3f();

    public InertiaLagModifier(String boneName, float responseRate,
                              float pitchPerForwardSpeed, float rollPerSideSpeed,
                              float yawLagFactor, float maxAngleRad) {
        this.boneName = Objects.requireNonNull(boneName, "boneName");
        this.responseRate = Math.max(0.5F, responseRate);
        this.pitchPerForwardSpeed = pitchPerForwardSpeed;
        this.rollPerSideSpeed = rollPerSideSpeed;
        this.yawLagFactor = yawLagFactor;
        this.maxAngleRad = Math.max(0.02F, Math.min(1.2F, maxAngleRad));
    }

    public String boneName() {
        return boneName;
    }

    public void stepAndApply(PoseBuffer pose, SkeletonPoseSpace space,
                             Vector3f modelSpaceVelocity, float yawVelocityRadPerSec,
                             double deltaSeconds) {
        int idx = pose.binding().indexOf(boneName);
        if (idx < 0 || deltaSeconds <= 0.0) {
            return;
        }
        float dt = (float) Math.min(0.1, deltaSeconds);
        float alpha = 1.0F - (float) Math.exp(-responseRate * dt);

        float targetPitch = clamp(modelSpaceVelocity.z * pitchPerForwardSpeed, -maxAngleRad, maxAngleRad);
        float targetYaw = clamp(-yawVelocityRadPerSec * yawLagFactor, -maxAngleRad, maxAngleRad);
        float targetRoll = clamp(-modelSpaceVelocity.x * rollPerSideSpeed, -maxAngleRad, maxAngleRad);

        smoothedAngles.lerp(new Vector3f(targetPitch, targetYaw, targetRoll), alpha);
        Quaternionf current = SkeletonPoseSpace.localRotationQuaternion(pose, idx);
        Quaternionf delta = new Quaternionf().rotateZYX(smoothedAngles.z, smoothedAngles.y, smoothedAngles.x);
        pose.setRotationQuaternion(idx, current.mul(delta).normalize());
        space.recomputeSubtree(pose, idx);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
