package com.kltyton.bedrockruntime.animation.procedural;

import java.util.Objects;
import java.util.Optional;

import com.kltyton.bedrockruntime.animation.ik.SkeletonPoseSpace;
import com.kltyton.bedrockruntime.animation.ik.TwoBoneIkSolver;
import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Procedural foot-locking and slope-alignment processor combining world ground queries with
 * {@link TwoBoneIkSolver} to prevent foot sliding and slope clipping.
 */
public final class FootLockProcessor {
    @FunctionalInterface
    public interface GroundProbe {
        Optional<GroundHit> probeDown(Vector3f worldOrigin, float maxDistance);
    }

    public record GroundHit(Vector3f point, Vector3f normal) {
    }

    public record LegConfig(
            String upperBone,
            String lowerBone,
            String footBone,
            Vector3f poleOffsetModel,
            float footHeightOffset,
            float maxProbeDistance,
            float lockHeightThreshold,
            float blendWeight) {
        public LegConfig {
            Objects.requireNonNull(upperBone, "upperBone");
            Objects.requireNonNull(lowerBone, "lowerBone");
            Objects.requireNonNull(footBone, "footBone");
            poleOffsetModel = new Vector3f(poleOffsetModel == null ? new Vector3f(0.0F, 0.0F, 0.5F) : poleOffsetModel);
            maxProbeDistance = Math.max(0.25F, maxProbeDistance);
            lockHeightThreshold = Math.max(0.01F, lockHeightThreshold);
            blendWeight = Math.max(0.0F, Math.min(1.0F, blendWeight));
        }
    }

    private final LegConfig config;
    private final TwoBoneIkSolver.Config ikConfig;
    private boolean locked;
    private final Vector3f lockedWorldPos = new Vector3f();

    public FootLockProcessor(LegConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.ikConfig = new TwoBoneIkSolver.Config(config.upperBone(), config.lowerBone(), config.footBone(),
                0.995F, config.blendWeight());
    }

    public LegConfig config() {
        return config;
    }

    public boolean isLocked() {
        return locked;
    }

    public void unlock() {
        locked = false;
    }

    public boolean solve(PoseBuffer pose, SkeletonPoseSpace space,
                         Matrix4f rootWorldTransform, GroundProbe groundProbe) {
        Objects.requireNonNull(groundProbe, "groundProbe");
        int footIdx = pose.binding().indexOf(config.footBone());
        int upperIdx = pose.binding().indexOf(config.upperBone());
        if (footIdx < 0 || upperIdx < 0 || config.blendWeight() <= 1.0E-6F) {
            return false;
        }

        Vector3f footModel = space.pivotModelPosition(footIdx, new Vector3f());
        Vector3f footWorld = rootWorldTransform.transformPosition(new Vector3f(footModel));
        Vector3f probeStart = new Vector3f(footWorld.x, footWorld.y + 0.5F, footWorld.z);
        Optional<GroundHit> hitOpt = groundProbe.probeDown(probeStart, config.maxProbeDistance() + 0.5F);
        if (hitOpt.isEmpty()) {
            locked = false;
            return false;
        }
        GroundHit hit = hitOpt.get();
        float targetY = hit.point().y + config.footHeightOffset();
        float clearance = footWorld.y - targetY;

        Vector3f desiredWorld;
        if (clearance <= config.lockHeightThreshold()) {
            if (!locked) {
                lockedWorldPos.set(footWorld.x, targetY, footWorld.z);
                locked = true;
            } else {
                lockedWorldPos.y = targetY;
                // Release lock if hip drifted too far from planted foot.
                if (lockedWorldPos.distanceSquared(footWorld) > 1.25F) {
                    lockedWorldPos.set(footWorld.x, targetY, footWorld.z);
                }
            }
            desiredWorld = new Vector3f(lockedWorldPos);
        } else {
            locked = false;
            desiredWorld = new Vector3f(footWorld.x, Math.max(footWorld.y, targetY), footWorld.z);
        }

        Matrix4f invRoot = new Matrix4f(rootWorldTransform).invert();
        Vector3f targetModel = invRoot.transformPosition(desiredWorld, new Vector3f());
        Vector3f poleModel = space.pivotModelPosition(upperIdx, new Vector3f()).add(config.poleOffsetModel());
        boolean solved = TwoBoneIkSolver.solve(pose, space, ikConfig, targetModel, poleModel);

        // Align ankle/foot to ground surface normal when planted.
        if (solved && locked && hit.normal().lengthSquared() > 1.0E-6F) {
            Vector3f localNormal = invRoot.transformDirection(new Vector3f(hit.normal())).normalize();
            Quaternionf tilt = new Quaternionf().rotationTo(new Vector3f(0.0F, 1.0F, 0.0F), localNormal);
            space.applyModelDeltaRotation(pose, footIdx, tilt, config.blendWeight());
        }
        return solved;
    }
}
