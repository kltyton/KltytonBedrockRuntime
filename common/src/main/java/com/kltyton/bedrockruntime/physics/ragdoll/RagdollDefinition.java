package com.kltyton.bedrockruntime.physics.ragdoll;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.model.bedrock.BedrockCube;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;

import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;

/**
 * Immutable physics rig specification describing rigid-body bone proxies and inter-bone joints
 * for optional XPBD ragdoll simulation.
 */
public final class RagdollDefinition {
    public enum JointType {
        BALL_SOCKET,
        HINGE
    }

    public record BodySpec(
            String boneName,
            float mass,
            float radius,
            float halfLength,
            float linearDamping,
            float angularDamping,
            boolean kinematic) {
        public BodySpec {
            Objects.requireNonNull(boneName, "boneName");
            mass = Math.max(0.05F, mass);
            radius = Math.max(0.04F, radius);
            halfLength = Math.max(0.0F, halfLength);
            linearDamping = Math.max(0.0F, Math.min(1.0F, linearDamping));
            angularDamping = Math.max(0.0F, Math.min(1.0F, angularDamping));
        }
    }

    public record JointSpec(
            String parentBone,
            String childBone,
            Vector3f localAnchorParent,
            Vector3f localAnchorChild,
            JointType jointType,
            Vector3f twistAxis,
            float maxSwingRad,
            float minTwistRad,
            float maxTwistRad,
            float compliance) {
        public JointSpec {
            Objects.requireNonNull(parentBone, "parentBone");
            Objects.requireNonNull(childBone, "childBone");
            localAnchorParent = new Vector3f(localAnchorParent == null ? new Vector3f() : localAnchorParent);
            localAnchorChild = new Vector3f(localAnchorChild == null ? new Vector3f() : localAnchorChild);
            jointType = jointType == null ? JointType.BALL_SOCKET : jointType;
            twistAxis = new Vector3f(twistAxis == null ? new Vector3f(0.0F, 1.0F, 0.0F) : twistAxis).normalize();
            maxSwingRad = Math.max(0.05F, Math.min((float) Math.PI, maxSwingRad));
            if (minTwistRad > maxTwistRad) {
                throw new IllegalArgumentException("minTwistRad must be <= maxTwistRad");
            }
            compliance = Math.max(0.0F, compliance);
        }
    }

    private final String id;
    private final Map<String, BodySpec> bodies;
    private final List<JointSpec> joints;
    private final int substeps;
    private final float gravity;

    private RagdollDefinition(String id, Map<String, BodySpec> bodies, List<JointSpec> joints,
                              int substeps, float gravity) {
        this.id = Objects.requireNonNull(id, "id");
        this.bodies = Collections.unmodifiableMap(new LinkedHashMap<>(bodies));
        this.joints = List.copyOf(joints);
        this.substeps = Math.max(1, Math.min(16, substeps));
        this.gravity = gravity;
    }

    public static Builder builder(String id) {
        return new Builder(id);
    }

    /** Automatically synthesizes a reasonable articulated ragdoll rig from a {@link BedrockModelAsset}. */
    public static RagdollDefinition fromModel(BedrockModelAsset asset) {
        Objects.requireNonNull(asset, "asset");
        Builder builder = builder(asset.resourceId());
        SkeletonBinding skel = asset.skeleton();
        for (int i = 0; i < skel.size(); i++) {
            SkeletonBinding.Bone bone = skel.bone(i);
            List<BedrockCube> cubes = asset.cubes(bone.name());
            float radius = 0.14F;
            float halfLen = 0.12F;
            if (!cubes.isEmpty()) {
                AABB combined = cubes.get(0).localBounds();
                for (int c = 1; c < cubes.size(); c++) {
                    combined = combined.minmax(cubes.get(c).localBounds());
                }
                double sx = combined.getXsize();
                double sy = combined.getYsize();
                double sz = combined.getZsize();
                radius = (float) Math.max(0.06, Math.min(0.45, Math.min(sx, Math.min(sy, sz)) * 0.5));
                halfLen = (float) Math.max(0.0, Math.max(sx, Math.max(sy, sz)) * 0.5 - radius);
            }
            float mass = Math.max(0.5F, radius * radius * (halfLen * 2.0F + radius) * 40.0F);
            builder.body(new BodySpec(bone.name(), mass, radius, halfLen, 0.04F, 0.08F, false));
            int parentIdx = skel.parentIndex(i);
            if (parentIdx >= 0) {
                SkeletonBinding.Bone parent = skel.bone(parentIdx);
                Vector3f anchorInParent = new Vector3f(
                        (bone.pivotX() - parent.pivotX()) / 16.0F,
                        (bone.pivotY() - parent.pivotY()) / 16.0F,
                        (bone.pivotZ() - parent.pivotZ()) / 16.0F);
                builder.joint(new JointSpec(parent.name(), bone.name(), anchorInParent, new Vector3f(),
                        JointType.BALL_SOCKET, new Vector3f(0.0F, 1.0F, 0.0F),
                        (float) Math.toRadians(65.0), (float) Math.toRadians(-35.0), (float) Math.toRadians(35.0),
                        0.0005F));
            }
        }
        return builder.build();
    }

    public String id() {
        return id;
    }

    public Map<String, BodySpec> bodies() {
        return bodies;
    }

    public List<JointSpec> joints() {
        return joints;
    }

    public int substeps() {
        return substeps;
    }

    public float gravity() {
        return gravity;
    }

    public static final class Builder {
        private final String id;
        private final Map<String, BodySpec> bodies = new LinkedHashMap<>();
        private final List<JointSpec> joints = new ArrayList<>();
        private int substeps = 6;
        private float gravity = -9.81F;

        private Builder(String id) {
            this.id = Objects.requireNonNull(id, "id");
        }

        public Builder body(BodySpec spec) {
            bodies.put(spec.boneName(), spec);
            return this;
        }

        public Builder joint(JointSpec spec) {
            joints.add(Objects.requireNonNull(spec, "spec"));
            return this;
        }

        public Builder substeps(int substeps) {
            this.substeps = substeps;
            return this;
        }

        public Builder gravity(float gravity) {
            this.gravity = gravity;
            return this;
        }

        public RagdollDefinition build() {
            return new RagdollDefinition(id, bodies, joints, substeps, gravity);
        }
    }
}
