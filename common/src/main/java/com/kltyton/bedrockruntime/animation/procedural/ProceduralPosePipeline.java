package com.kltyton.bedrockruntime.animation.procedural;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.ik.AimIkSolver;
import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.binding.ModelConsumer;
import com.kltyton.bedrockruntime.model.binding.ModelConsumers;
import com.kltyton.bedrockruntime.server.pose.ServerSkeletonRuntime;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Composable procedural animation layer combining spring-damper secondary chains, inertia lag,
 * foot locking, and procedural look-at, declaring all affected bones under {@link ModelConsumer#PROCEDURAL}.
 */
public final class ProceduralPosePipeline implements ServerSkeletonRuntime.PosePostProcessor {
    private final List<SpringDamperBoneChain> springChains = new ArrayList<>();
    private final List<InertiaLagModifier> inertiaModifiers = new ArrayList<>();
    private final List<FootLockProcessor> footLockers = new ArrayList<>();
    private AimIkSolver.Config lookAtConfig;
    private Vector3f lookAtWorldTarget;
    private FootLockProcessor.GroundProbe groundProbe;
    private Vector3f windWorld = new Vector3f();
    private float previousYawDeg;
    private boolean hasPreviousYaw;

    public ProceduralPosePipeline addSpringChain(SpringDamperBoneChain chain) {
        springChains.add(Objects.requireNonNull(chain, "chain"));
        return this;
    }

    public ProceduralPosePipeline addInertia(InertiaLagModifier modifier) {
        inertiaModifiers.add(Objects.requireNonNull(modifier, "modifier"));
        return this;
    }

    public ProceduralPosePipeline addFootLock(FootLockProcessor processor) {
        footLockers.add(Objects.requireNonNull(processor, "processor"));
        return this;
    }

    public ProceduralPosePipeline setLookAt(AimIkSolver.Config config) {
        this.lookAtConfig = config;
        return this;
    }

    public void setLookAtWorldTarget(Vector3f worldTarget) {
        this.lookAtWorldTarget = worldTarget == null ? null : new Vector3f(worldTarget);
    }

    public void setGroundProbe(FootLockProcessor.GroundProbe probe) {
        this.groundProbe = probe;
    }

    public void setWindWorld(Vector3f wind) {
        this.windWorld = wind == null ? new Vector3f() : new Vector3f(wind);
    }

    /**
     * Registers every procedurally animated bone under {@link ModelConsumer#PROCEDURAL} so
     * {@code BAKED} static mesh merging never collapses live secondary-motion bones.
     */
    public void declareConsumers(ModelConsumers.Builder builder) {
        Objects.requireNonNull(builder, "builder");
        for (SpringDamperBoneChain chain : springChains) {
            builder.addAll(ModelConsumer.PROCEDURAL, chain.config().chainBones());
        }
        for (InertiaLagModifier inertia : inertiaModifiers) {
            builder.add(ModelConsumer.PROCEDURAL, inertia.boneName());
        }
        for (FootLockProcessor foot : footLockers) {
            builder.add(ModelConsumer.PROCEDURAL, foot.config().upperBone());
            builder.add(ModelConsumer.PROCEDURAL, foot.config().lowerBone());
            builder.add(ModelConsumer.PROCEDURAL, foot.config().footBone());
        }
        if (lookAtConfig != null) {
            for (AimIkSolver.BoneWeight bw : lookAtConfig.bones()) {
                builder.add(ModelConsumer.PROCEDURAL, bw.boneName());
            }
        }
    }

    public void apply(PoseBuffer pose, Matrix4f rootWorldTransform,
                      Vector3f entityWorldVelocity, float entityYawDeg, double deltaSeconds) {
        SkeletonPoseSpace space = new SkeletonPoseSpace(pose.binding());
        space.computeFromPose(pose);

        Matrix4f invRoot = new Matrix4f(rootWorldTransform).invert();
        Vector3f modelVel = invRoot.transformDirection(
                entityWorldVelocity == null ? new Vector3f() : new Vector3f(entityWorldVelocity));
        Vector3f modelWind = invRoot.transformDirection(new Vector3f(windWorld));

        float yawVelRad = 0.0F;
        if (hasPreviousYaw && deltaSeconds > 1.0E-5) {
            float diffDeg = entityYawDeg - previousYawDeg;
            while (diffDeg > 180.0F) diffDeg -= 360.0F;
            while (diffDeg < -180.0F) diffDeg += 360.0F;
            yawVelRad = (float) (Math.toRadians(diffDeg) / deltaSeconds);
        }
        previousYawDeg = entityYawDeg;
        hasPreviousYaw = true;

        for (int i = 0; i < inertiaModifiers.size(); i++) {
            inertiaModifiers.get(i).stepAndApply(pose, space, modelVel, yawVelRad, deltaSeconds);
        }
        for (int i = 0; i < springChains.size(); i++) {
            springChains.get(i).stepAndApply(pose, space, modelVel, modelWind, deltaSeconds);
        }
        if (groundProbe != null) {
            for (int i = 0; i < footLockers.size(); i++) {
                footLockers.get(i).solve(pose, space, rootWorldTransform, groundProbe);
            }
        }
        if (lookAtConfig != null && lookAtWorldTarget != null) {
            Vector3f localTarget = invRoot.transformPosition(new Vector3f(lookAtWorldTarget));
            AimIkSolver.solve(pose, space, lookAtConfig, localTarget);
        }
    }

    @Override
    public void apply(Entity entity, BedrockModelAsset asset, PoseBuffer pose,
                      Matrix4f rootWorldTransform, double deltaSeconds, long serverTick) {
        Vec3 delta = entity.getDeltaMovement();
        Vector3f velPerSec = new Vector3f((float) (delta.x * 20.0), (float) (delta.y * 20.0), (float) (delta.z * 20.0));
        apply(pose, rootWorldTransform, velPerSec, entity.getYRot(), deltaSeconds);
    }
}
