package com.kltyton.bedrockruntime.server.physics.ragdoll;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;
import com.kltyton.bedrockruntime.api.bone.attribute.ObbBoneAttribute;
import com.kltyton.bedrockruntime.api.bone.collision.ObbCollisionMode;
import com.kltyton.bedrockruntime.api.ragdoll.RagdollEntity;
import com.kltyton.bedrockruntime.api.ragdoll.RagdollMode;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollBody;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollCollisionProbe;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollDefinition;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollPoseBlender;
import com.kltyton.bedrockruntime.physics.ragdoll.RagdollXpbdSolver;
import com.kltyton.bedrockruntime.server.pose.ServerSkeletonRuntime;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Server-side ragdoll simulation host enforcing per-level active budgets and bridging XPBD
 * body contacts against Minecraft block {@link VoxelShape}s and hard-collision OBBs.
 */
public final class ServerRagdollWorld implements ServerSkeletonRuntime.PosePostProcessor {
    public static final ServerRagdollWorld INSTANCE = new ServerRagdollWorld();

    private static volatile int maxActivePerLevel = 32;
    private static final Map<UUID, Entry> ACTIVE = new ConcurrentHashMap<>();

    private ServerRagdollWorld() {
    }

    public static void setMaxActivePerLevel(int maxActive) {
        maxActivePerLevel = Math.max(1, maxActive);
    }

    public static int maxActivePerLevel() {
        return maxActivePerLevel;
    }

    public static Optional<RagdollXpbdSolver> solver(Entity entity) {
        if (entity == null) return Optional.empty();
        Entry entry = ACTIVE.get(entity.getUUID());
        return entry == null || entry.entity != entity ? Optional.empty() : Optional.of(entry.solver);
    }

    public static void applyImpulse(Entity entity, String boneName, Vector3f impulse, Vector3f worldPoint) {
        solver(entity).ifPresent(s -> s.applyImpulse(boneName, impulse, worldPoint));
    }

    public static void remove(Entity entity) {
        if (entity != null) {
            ACTIVE.remove(entity.getUUID());
        }
    }

    public static void clear() {
        ACTIVE.clear();
    }

    @Override
    public void apply(Entity entity, BedrockModelAsset asset, PoseBuffer pose,
                      Matrix4f rootWorldTransform, double deltaSeconds, long serverTick) {
        if (!(entity instanceof RagdollEntity ragdollEntity)) {
            return;
        }
        RagdollMode mode = ragdollEntity.kltyton_bedrock_runtime$ragdollMode();
        if (mode == RagdollMode.DISABLED) {
            ACTIVE.remove(entity.getUUID());
            return;
        }

        Entry entry = ACTIVE.get(entity.getUUID());
        if (entry == null || entry.entity != entity) {
            if (countActiveInDimension(entity.level().dimension().toString()) >= maxActivePerLevel) {
                return;
            }
            RagdollDefinition def = ragdollEntity.kltyton_bedrock_runtime$ragdollDefinition(asset);
            RagdollXpbdSolver solver = new RagdollXpbdSolver(def);
            Vec3 v = entity.getDeltaMovement();
            RagdollPoseBlender.seedFromPose(solver, pose, rootWorldTransform,
                    new Vector3f((float) (v.x * 20.0), (float) (v.y * 20.0), (float) (v.z * 20.0)));
            entry = new Entry(entity, entity.level().dimension().toString(), solver);
            ACTIVE.put(entity.getUUID(), entry);
        }

        Set<String> activeBones = ragdollEntity.kltyton_bedrock_runtime$ragdollActiveBones();
        if (mode == RagdollMode.PARTIAL_POWERED && !activeBones.isEmpty()) {
            // Pin non-active bones kinematically to the live animated pose so partial limbs hang naturally.
            Map<String, Quaternionf> animatedRots = RagdollPoseBlender.extractTargetWorldOrientations(pose, rootWorldTransform);
            for (RagdollBody body : entry.solver.bodies().values()) {
                boolean simulated = activeBones.contains(body.boneName());
                body.setKinematic(!simulated);
            }
            RagdollCollisionProbe probe = createWorldProbe(entity.level(), entity);
            entry.solver.step(deltaSeconds, probe, animatedRots, ragdollEntity.kltyton_bedrock_runtime$ragdollPoweredStiffness());
        } else {
            for (RagdollBody body : entry.solver.bodies().values()) {
                body.setKinematic(false);
            }
            RagdollCollisionProbe probe = createWorldProbe(entity.level(), entity);
            entry.solver.step(deltaSeconds, probe, null, 0.0F);
        }

        RagdollPoseBlender.applyToPose(entry.solver, pose, rootWorldTransform,
                mode == RagdollMode.PARTIAL_POWERED ? activeBones : Set.of(),
                ragdollEntity.kltyton_bedrock_runtime$ragdollBlendWeight());
    }

    private static int countActiveInDimension(String dimensionId) {
        int count = 0;
        for (Entry entry : ACTIVE.values()) {
            if (entry.dimensionId.equals(dimensionId) && !entry.entity.isRemoved() && !entry.solver.isAllSleeping()) {
                count++;
            }
        }
        return count;
    }

    public static RagdollCollisionProbe createWorldProbe(Level level, Entity self) {
        return (center, radius) -> {
            double r = radius;
            AABB box = new AABB(center.x - r, center.y - r, center.z - r,
                    center.x + r, center.y + r, center.z + r);
            int minX = (int) Math.floor(box.minX);
            int minY = (int) Math.floor(box.minY);
            int minZ = (int) Math.floor(box.minZ);
            int maxX = (int) Math.floor(box.maxX);
            int maxY = (int) Math.floor(box.maxY);
            int maxZ = (int) Math.floor(box.maxZ);

            float deepest = 0.0F;
            Vector3f bestPoint = null;
            Vector3f bestNormal = null;
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

            for (int bx = minX; bx <= maxX; bx++) {
                for (int by = minY; by <= maxY; by++) {
                    for (int bz = minZ; bz <= maxZ; bz++) {
                        cursor.set(bx, by, bz);
                        BlockState state = level.getBlockState(cursor);
                        if (state.isAir()) continue;
                        VoxelShape shape = state.getCollisionShape(level, cursor);
                        if (shape.isEmpty()) continue;
                        for (AABB part : shape.toAabbs()) {
                            AABB worldPart = part.move(bx, by, bz);
                            float cx = (float) Math.max(worldPart.minX, Math.min(center.x, worldPart.maxX));
                            float cy = (float) Math.max(worldPart.minY, Math.min(center.y, worldPart.maxY));
                            float cz = (float) Math.max(worldPart.minZ, Math.min(center.z, worldPart.maxZ));
                            float dx = center.x - cx;
                            float dy = center.y - cy;
                            float dz = center.z - cz;
                            float distSq = dx * dx + dy * dy + dz * dz;
                            if (distSq < radius * radius) {
                                float dist = (float) Math.sqrt(distSq);
                                float depth = radius - dist;
                                if (depth > deepest) {
                                    deepest = depth;
                                    bestPoint = new Vector3f(cx, cy, cz);
                                    bestNormal = dist > 1.0E-5F
                                            ? new Vector3f(dx / dist, dy / dist, dz / dist)
                                            : new Vector3f(0.0F, 1.0F, 0.0F);
                                }
                            }
                        }
                    }
                }
            }

            if (level instanceof ServerLevel serverLevel) {
                List<Integer> nearby = ServerObbStore.queryEntitiesAabb(serverLevel, box);
                for (int id : nearby) {
                    if (self != null && id == self.getId()) continue;
                    Entity other = serverLevel.getEntity(id);
                    if (other == null || other.isRemoved()) continue;
                    for (ServerObbStore.ServerObbPart part : ServerObbStore.parts(other)) {
                        if (!part.bone().hasAttribute(ObbBoneAttribute.COLLISION)
                                || part.bone().collisionMode() != ObbCollisionMode.HARD) continue;
                        AABB obbBounds = part.geometry().worldBounds();
                        if (!obbBounds.intersects(box)) continue;
                        Vec3 localCenter = part.geometry().toLocalPosition(new Vec3(center.x, center.y, center.z));
                        AABB lb = part.geometry().localBounds();
                        Vec3 clampedLocal = new Vec3(
                                Math.max(lb.minX, Math.min(localCenter.x, lb.maxX)),
                                Math.max(lb.minY, Math.min(localCenter.y, lb.maxY)),
                                Math.max(lb.minZ, Math.min(localCenter.z, lb.maxZ)));
                        Vec3 worldClosest = part.geometry().toWorldPosition(clampedLocal);
                        float dx = (float) (center.x - worldClosest.x);
                        float dy = (float) (center.y - worldClosest.y);
                        float dz = (float) (center.z - worldClosest.z);
                        float distSq = dx * dx + dy * dy + dz * dz;
                        if (distSq < radius * radius) {
                            float dist = (float) Math.sqrt(distSq);
                            float depth = radius - dist;
                            if (depth > deepest) {
                                deepest = depth;
                                bestPoint = new Vector3f((float) worldClosest.x, (float) worldClosest.y, (float) worldClosest.z);
                                bestNormal = dist > 1.0E-5F
                                        ? new Vector3f(dx / dist, dy / dist, dz / dist)
                                        : new Vector3f(0.0F, 1.0F, 0.0F);
                            }
                        }
                    }
                }
            }

            if (bestPoint == null || bestNormal == null) {
                return Optional.empty();
            }
            return Optional.of(new RagdollCollisionProbe.ContactPlane(bestPoint, bestNormal, deepest, 0.65F));
        };
    }

    private record Entry(Entity entity, String dimensionId, RagdollXpbdSolver solver) {
    }
}
