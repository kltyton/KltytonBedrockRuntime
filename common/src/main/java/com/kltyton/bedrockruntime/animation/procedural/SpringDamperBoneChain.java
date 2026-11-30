package com.kltyton.bedrockruntime.animation.procedural;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Semi-implicit Euler spring-damper secondary motion chain for capes, tails, hair, ears, and
 * hanging props. Responds to entity velocity, gravity, and wind with angular clamping for stability.
 */
public final class SpringDamperBoneChain {
    public record Config(
            List<String> chainBones,
            float stiffness,
            float damping,
            float gravityScale,
            float inertiaScale,
            float maxDeflectionRad) {
        public Config {
            chainBones = List.copyOf(Objects.requireNonNull(chainBones, "chainBones"));
            if (chainBones.isEmpty()) {
                throw new IllegalArgumentException("SpringDamperBoneChain requires at least 1 bone");
            }
            stiffness = Math.max(1.0F, stiffness);
            damping = Math.max(0.1F, damping);
            maxDeflectionRad = Math.max(0.05F, Math.min((float) Math.PI * 0.85F, maxDeflectionRad));
        }

        public static Config defaultChain(List<String> bones) {
            return new Config(bones, 45.0F, 8.0F, 0.35F, 0.65F, 1.05F);
        }
    }

    private final Config config;
    private final Vector3f[] angleOffset;
    private final Vector3f[] angularVelocity;
    private final Vector3f previousEntityVelocity = new Vector3f();
    private boolean initialized;

    public SpringDamperBoneChain(Config config) {
        this.config = Objects.requireNonNull(config, "config");
        int n = config.chainBones().size();
        this.angleOffset = new Vector3f[n];
        this.angularVelocity = new Vector3f[n];
        for (int i = 0; i < n; i++) {
            angleOffset[i] = new Vector3f();
            angularVelocity[i] = new Vector3f();
        }
    }

    public Config config() {
        return config;
    }

    public void reset() {
        for (int i = 0; i < angleOffset.length; i++) {
            angleOffset[i].zero();
            angularVelocity[i].zero();
        }
        previousEntityVelocity.zero();
        initialized = false;
    }

    public void stepAndApply(PoseBuffer pose, SkeletonPoseSpace space,
                             Vector3f modelSpaceVelocity, Vector3f modelSpaceWind,
                             double deltaSeconds) {
        double dtClamped = Math.max(0.0, Math.min(0.1, deltaSeconds));
        if (dtClamped <= 1.0E-5) {
            return;
        }
        float dt = (float) dtClamped;
        Vector3f vel = modelSpaceVelocity == null ? new Vector3f() : new Vector3f(modelSpaceVelocity);
        Vector3f wind = modelSpaceWind == null ? new Vector3f() : new Vector3f(modelSpaceWind);

        Vector3f accel = new Vector3f();
        if (initialized) {
            accel.set(vel).sub(previousEntityVelocity).div(dt);
            // Guard against teleport spikes.
            if (accel.lengthSquared() > 2500.0F) {
                accel.zero();
            }
        }
        previousEntityVelocity.set(vel);
        initialized = true;

        // Drive torque from horizontal motion drag, acceleration inertia, gravity sag, and wind.
        float drivePitch = (-vel.z * 0.45F - accel.z * 0.08F + wind.z * 0.35F) * config.inertiaScale()
                - config.gravityScale() * 0.25F;
        float driveRoll = (vel.x * 0.45F + accel.x * 0.08F - wind.x * 0.35F) * config.inertiaScale();

        SkeletonBinding binding = pose.binding();
        int count = config.chainBones().size();
        for (int i = 0; i < count; i++) {
            float chainFactor = (i + 1.0F) / count;
            Vector3f targetAngle = new Vector3f(
                    clamp(drivePitch * chainFactor, -config.maxDeflectionRad(), config.maxDeflectionRad()),
                    0.0F,
                    clamp(driveRoll * chainFactor, -config.maxDeflectionRad(), config.maxDeflectionRad()));

            // Semi-implicit Euler spring-damper integration
            Vector3f force = new Vector3f(targetAngle).sub(angleOffset[i]).mul(config.stiffness())
                    .sub(new Vector3f(angularVelocity[i]).mul(config.damping()));
            angularVelocity[i].fma(dt, force);
            angleOffset[i].fma(dt, angularVelocity[i]);
            angleOffset[i].x = clamp(angleOffset[i].x, -config.maxDeflectionRad(), config.maxDeflectionRad());
            angleOffset[i].y = clamp(angleOffset[i].y, -config.maxDeflectionRad(), config.maxDeflectionRad());
            angleOffset[i].z = clamp(angleOffset[i].z, -config.maxDeflectionRad(), config.maxDeflectionRad());

            int idx = binding.indexOf(config.chainBones().get(i));
            if (idx < 0) {
                continue;
            }
            Quaternionf currentLocal = SkeletonPoseSpace.localRotationQuaternion(pose, idx);
            Quaternionf springRot = new Quaternionf().rotateZYX(angleOffset[i].z, angleOffset[i].y, angleOffset[i].x);
            pose.setRotationQuaternion(idx, currentLocal.mul(springRot).normalize());
            space.recomputeSubtree(pose, idx);
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
