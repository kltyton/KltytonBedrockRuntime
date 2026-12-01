package com.kltyton.bedrockruntime.server.pose;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.api.bone.key.ObbBoneKey;
import com.kltyton.bedrockruntime.api.entity.BoneHitboxEntity;
import com.kltyton.bedrockruntime.api.state.runtime.ObbBoneState;
import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;
import com.kltyton.bedrockruntime.model.bedrock.BedrockCube;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.definition.ModelBone;
import com.kltyton.bedrockruntime.model.definition.ModelLocator;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Computes Forward Kinematics (FK) bone world matrices, locator world matrices, bone world
 * velocities, and {@link ObbGeometry} parts from a {@link BedrockModelAsset} and {@link PoseBuffer}.
 */
public final class ServerWorldPoseBuilder {
    public static final String GECKO_SOURCE = "gecko";
    private static final float PIXEL_TO_BLOCK = 1.0F / 16.0F;

    private ServerWorldPoseBuilder() {
    }

    public static Matrix4f entityRootTransform(Entity entity, float scale) {
        Vec3 pos = entity.position();
        float bodyYaw = entity instanceof LivingEntity living ? living.yBodyRot : entity.getYRot();
        float safeScale = Float.isFinite(scale) && scale > 0.0F ? scale : 1.0F;
        Matrix4f root = new Matrix4f()
                .translate((float) pos.x, (float) pos.y, (float) pos.z)
                .rotateY((float) Math.toRadians(180.0F - bodyYaw));
        if (safeScale != 1.0F) {
            root.scale(safeScale);
        }
        return root;
    }

    public static Result evaluate(Entity entity, BedrockModelAsset asset, PoseBuffer pose,
                                  Matrix4f rootWorldTransform, Map<String, Vec3> previousBonePositions,
                                  double deltaSeconds) {
        return evaluateIncremental(entity, asset, pose, rootWorldTransform, previousBonePositions,
                deltaSeconds, null, null);
    }

    /**
     * Evaluates world-space bone matrices, locators, velocities, and OBB parts with optional
     * {@link DirtyBoneTracker} (K11) and {@link BoneDependencyMask} (K15) pruning.
     */
    public static Result evaluateIncremental(Entity entity, BedrockModelAsset asset, PoseBuffer pose,
                                             Matrix4f rootWorldTransform, Map<String, Vec3> previousBonePositions,
                                             double deltaSeconds, DirtyBoneTracker dirtyTracker,
                                             BoneDependencyMask dependencyMask) {
        SkeletonBinding skeleton = asset.skeleton();
        int boneCount = skeleton.size();
        Matrix4f[] worldByIndex = new Matrix4f[boneCount];
        Map<String, Matrix4f> boneWorlds = new LinkedHashMap<>(boneCount);
        Map<String, Matrix4f> locatorWorlds = new LinkedHashMap<>();
        Map<String, Vec3> velocities = new LinkedHashMap<>(boneCount);
        List<ServerObbStore.ServerObbPart> obbParts = new ArrayList<>();

        Vector3f tmpTranslation = new Vector3f();
        Vector3f tmpRotation = new Vector3f();
        Vector3f tmpScale = new Vector3f();
        Vector3f tmpPos = new Vector3f();
        double invDt = deltaSeconds > 1.0E-6 ? (1.0 / deltaSeconds) : 20.0;

        BoneHitboxEntity hitboxEntity = entity instanceof BoneHitboxEntity bhe ? bhe : null;

        if (dirtyTracker != null && dirtyTracker.boneCount() == boneCount) {
            dirtyTracker.updateWorldMatrices(skeleton, pose, rootWorldTransform, dependencyMask);
        }

        for (int i = 0; i < boneCount; i++) {
            if (dependencyMask != null && !dependencyMask.isRequired(i)) {
                continue;
            }
            SkeletonBinding.Bone bone = skeleton.bone(i);
            Matrix4f boneWorld;
            if (dirtyTracker != null && dirtyTracker.boneCount() == boneCount) {
                boneWorld = new Matrix4f(dirtyTracker.worldMatrix(i));
            } else {
                int parentIndex = skeleton.parentIndex(i);
                Matrix4f parentMatrix = parentIndex < 0 ? rootWorldTransform : worldByIndex[parentIndex];
                Matrix4f local = localBoneMatrix(bone, pose, i, tmpTranslation, tmpRotation, tmpScale);
                boneWorld = new Matrix4f(parentMatrix).mul(local);
            }
            worldByIndex[i] = boneWorld;
            boneWorlds.put(bone.name(), boneWorld);

            // Track pivot world position for bone linear velocity.
            float px = bone.pivotX() * PIXEL_TO_BLOCK;
            float py = bone.pivotY() * PIXEL_TO_BLOCK;
            float pz = bone.pivotZ() * PIXEL_TO_BLOCK;
            boneWorld.transformPosition(px, py, pz, tmpPos);
            Vec3 currentWorldPos = new Vec3(tmpPos.x, tmpPos.y, tmpPos.z);
            Vec3 previousPos = previousBonePositions.put(bone.name(), currentWorldPos);
            if (previousPos != null) {
                velocities.put(bone.name(), currentWorldPos.subtract(previousPos).scale(invDt));
            } else {
                velocities.put(bone.name(), Vec3.ZERO);
            }

            // Compute locator world transforms.
            Optional<ModelBone> modelBone = asset.geometry().findBone(bone.name());
            if (modelBone.isPresent()) {
                for (ModelLocator locator : modelBone.get().locators()) {
                    Vector3f lpos = locator.localPosition();
                    Vector3f lrot = locator.rotationEuler();
                    Matrix4f locMat = new Matrix4f(boneWorld)
                            .translate(lpos.x, lpos.y, lpos.z);
                    if (lrot.lengthSquared() > 1.0E-12F) {
                        locMat.rotateZ(lrot.z).rotateY(lrot.y).rotateX(lrot.x);
                    }
                    locatorWorlds.put(locator.name(), locMat);
                }
            }

            // Emit registered OBB parts for cubes and poly_mesh on this bone.
            if (hitboxEntity != null) {
                List<BedrockCube> cubes = asset.cubes(bone.name());
                for (int c = 0; c < cubes.size(); c++) {
                    BedrockCube cube = cubes.get(c);
                    ObbBoneKey key = new ObbBoneKey(GECKO_SOURCE, bone.name(), cube.index());
                    if (!hitboxEntity.kltyton_bedrock_runtime$obbState().isRegistered(key)) {
                        continue;
                    }
                    Optional<ObbBoneState> state = hitboxEntity.kltyton_bedrock_runtime$obbState().resolve(key);
                    if (state.isEmpty()) {
                        continue;
                    }
                    Matrix4f cubeWorld = new Matrix4f(boneWorld).mul(cube.localTransform());
                    ObbGeometry obb = ObbGeometry.fromLocalBounds(cube.localBounds(), cubeWorld);
                    obbParts.add(new ServerObbStore.ServerObbPart(state.get(), obb));
                }

                TriangleMesh polyMesh = asset.polyMesh(bone.name());
                if (polyMesh != null && polyMesh.triangleCount() > 0 && cubes.isEmpty()) {
                    ObbBoneKey key = new ObbBoneKey(GECKO_SOURCE, bone.name(), 0);
                    if (hitboxEntity.kltyton_bedrock_runtime$obbState().isRegistered(key)) {
                        Optional<ObbBoneState> state = hitboxEntity.kltyton_bedrock_runtime$obbState().resolve(key);
                        if (state.isPresent()) {
                            AABB meshBounds = meshBounds(polyMesh);
                            ObbGeometry obb = ObbGeometry.fromLocalBounds(meshBounds, boneWorld).withMesh(polyMesh);
                            obbParts.add(new ServerObbStore.ServerObbPart(state.get(), obb));
                        }
                    }
                }
            }
        }
        return new Result(boneWorlds, locatorWorlds, velocities, obbParts);
    }

    public static Matrix4f localBoneMatrix(SkeletonBinding.Bone bone, PoseBuffer pose, int boneIndex,
                                           Vector3f tmpTranslation, Vector3f tmpRotation, Vector3f tmpScale) {
        float tx = 0.0F, ty = 0.0F, tz = 0.0F;
        if (pose.hasTranslation(boneIndex)) {
            pose.translation(boneIndex, tmpTranslation);
            tx = tmpTranslation.x * PIXEL_TO_BLOCK;
            ty = tmpTranslation.y * PIXEL_TO_BLOCK;
            tz = tmpTranslation.z * PIXEL_TO_BLOCK;
        }
        float rx = bone.bindRotX();
        float ry = bone.bindRotY();
        float rz = bone.bindRotZ();
        if (pose.hasRotation(boneIndex)) {
            pose.rotation(boneIndex, tmpRotation);
            rx = tmpRotation.x;
            ry = tmpRotation.y;
            rz = tmpRotation.z;
        }
        float sx = 1.0F, sy = 1.0F, sz = 1.0F;
        if (pose.hasScale(boneIndex)) {
            pose.scale(boneIndex, tmpScale);
            sx = tmpScale.x;
            sy = tmpScale.y;
            sz = tmpScale.z;
        }
        float px = bone.pivotX() * PIXEL_TO_BLOCK;
        float py = bone.pivotY() * PIXEL_TO_BLOCK;
        float pz = bone.pivotZ() * PIXEL_TO_BLOCK;

        Matrix4f m = new Matrix4f();
        if (tx != 0.0F || ty != 0.0F || tz != 0.0F) {
            m.translate(tx, ty, tz);
        }
        m.translate(px, py, pz);
        if (rz != 0.0F) m.rotateZ(rz);
        if (ry != 0.0F) m.rotateY(ry);
        if (rx != 0.0F) m.rotateX(rx);
        if (sx != 1.0F || sy != 1.0F || sz != 1.0F) {
            m.scale(sx, sy, sz);
        }
        m.translate(-px, -py, -pz);
        return m;
    }

    private static AABB meshBounds(TriangleMesh mesh) {
        return new AABB(mesh.minX(), mesh.minY(), mesh.minZ(), mesh.maxX(), mesh.maxY(), mesh.maxZ());
    }

    public record Result(
            Map<String, Matrix4f> boneWorldMatrices,
            Map<String, Matrix4f> locatorWorldMatrices,
            Map<String, Vec3> boneWorldVelocities,
            List<ServerObbStore.ServerObbPart> obbParts) {
    }
}
