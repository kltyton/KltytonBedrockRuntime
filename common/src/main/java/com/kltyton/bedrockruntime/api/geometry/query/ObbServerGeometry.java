package com.kltyton.bedrockruntime.api.geometry.query;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import com.kltyton.bedrockruntime.api.bone.key.ObbBoneKey;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ModelPoseSnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ObbEntityGeometrySnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ObbPartGeometrySnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.PoseAuthoritySource;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;
import com.kltyton.bedrockruntime.geometry.spatial.CollisionQueryBatcher;
import com.kltyton.bedrockruntime.geometry.spatial.ObbBvhTree;
import com.kltyton.bedrockruntime.server.pose.PoseHistoryBuffer;
import com.kltyton.bedrockruntime.server.pose.ServerPoseEvaluator;
import com.kltyton.bedrockruntime.server.sync.snapshot.ServerObbStore;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * CN: 服务端 OBB 与模型姿态统一查询入口；优先读取服务端权威骨骼求值结果，并兼容可信客户端快照与 BVH/空间哈希加速。
 * EN: Unified server OBB and model-pose query entrypoint backed by server-evaluated skeletons (with trusted client fallback),
 * accelerated by dimension spatial hash grids and per-entity OBB BVHs.
 */
public final class ObbServerGeometry {
    private ObbServerGeometry() {
    }

    public static Optional<ObbEntityGeometrySnapshot> snapshot(Entity entity) {
        return ServerObbStore.snapshot(entity);
    }

    public static Optional<ModelPoseSnapshot> poseSnapshot(Entity entity) {
        Optional<ModelPoseSnapshot> evaluated = ServerPoseEvaluator.poseSnapshot(entity);
        if (evaluated.isPresent()) {
            return evaluated;
        }
        return ServerObbStore.poseSnapshotFallback(entity);
    }

    /** Lag-compensated historical pose snapshot query at {@code targetGameTime} (K18). */
    public static Optional<ModelPoseSnapshot> poseSnapshotAt(Entity entity, double targetGameTime) {
        if (entity == null) {
            return Optional.empty();
        }
        Optional<ModelPoseSnapshot> hist = PoseHistoryBuffer.global().snapshotAt(entity.getUUID(), targetGameTime);
        return hist.isPresent() ? hist : poseSnapshot(entity);
    }

    /** Lag-compensated OBB segment raycast against {@code entity}'s historical pose at {@code targetGameTime} (K18). */
    public static Optional<RayHit> raycastAt(Entity entity, double targetGameTime, Vec3 from, Vec3 to) {
        if (entity == null) {
            return Optional.empty();
        }
        Optional<PoseHistoryBuffer.HistoricalRayHit> hit =
                PoseHistoryBuffer.global().raycastAt(entity.getUUID(), targetGameTime, from, to);
        return hit.map(h -> new RayHit(h.part(), h.distanceSqr()));
    }

    /** Executes a batch of world-space OBB ray queries sharing broad-phase lookups (K17). */
    public static List<EntityRayHit> raycastBatch(ServerLevel level, List<CollisionQueryBatcher.RayQuery> queries) {
        if (level == null || queries == null || queries.isEmpty()) {
            return List.of();
        }
        List<EntityRayHit> hits = new ArrayList<>();
        for (CollisionQueryBatcher.RayQuery q : queries) {
            raycastWorld(level, q.from(), q.to(), null, null).ifPresent(hits::add);
        }
        return List.copyOf(hits);
    }

    public static Optional<PoseAuthoritySource> authoritySource(Entity entity) {
        return ServerObbStore.authoritySource(entity);
    }

    public static List<com.kltyton.bedrockruntime.api.geckolib.state.GeoObbAnimationState> animations(Entity entity) {
        return ServerObbStore.animations(entity);
    }

    public static List<ObbPartGeometrySnapshot> parts(Entity entity) {
        return snapshot(entity).map(ObbEntityGeometrySnapshot::parts).orElseGet(List::of);
    }

    public static Optional<ObbPartGeometrySnapshot> part(Entity entity, ObbBoneKey key) {
        return snapshot(entity).flatMap(value -> value.part(key));
    }

    public static List<ObbPartGeometrySnapshot> boneParts(Entity entity, String source, String boneName) {
        return snapshot(entity)
                .map(value -> value.boneParts(source, boneName))
                .orElseGet(List::of);
    }

    /** Broad-phase query returning indexed entities whose OBB bounds intersect {@code bounds}. */
    public static List<Entity> nearbyEntities(ServerLevel level, AABB bounds) {
        List<Integer> ids = ServerObbStore.queryEntitiesAabb(level, bounds);
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Entity> result = new ArrayList<>(ids.size());
        for (int id : ids) {
            Entity entity = level.getEntity(id);
            if (entity != null && !entity.isRemoved()) {
                result.add(entity);
            }
        }
        return List.copyOf(result);
    }

    /** World-wide OBB segment raycast accelerated by the dimension spatial hash grid and per-entity BVH. */
    public static Optional<EntityRayHit> raycastWorld(ServerLevel level, Vec3 from, Vec3 to,
                                                      Predicate<Entity> entityFilter,
                                                      Predicate<ObbPartGeometrySnapshot> partFilter) {
        List<Integer> candidates = ServerObbStore.queryEntitiesSegment(level, from, to);
        EntityRayHit best = null;
        for (int id : candidates) {
            Entity entity = level.getEntity(id);
            if (entity == null || entity.isRemoved() || (entityFilter != null && !entityFilter.test(entity))) {
                continue;
            }
            Optional<RayHit> hit = raycast(entity, from, to, partFilter == null ? part -> true : partFilter);
            if (hit.isPresent() && (best == null || hit.get().distanceSqr() < best.distanceSqr())) {
                best = new EntityRayHit(entity, hit.get().part(), hit.get().distanceSqr());
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * CN: 在服务端当前快照上执行两个实体全部 OBB 的精确窄相位测试（使用双树 BVH 剪枝）。
     * EN: Runs exact narrow-phase tests for overlapping OBB pairs between two entities using dual-BVH pruning.
     */
    public static List<PartOverlap> overlaps(Entity first, Entity second) {
        List<ObbPartGeometrySnapshot> firstParts = parts(first);
        List<ObbPartGeometrySnapshot> secondParts = parts(second);
        if (firstParts.isEmpty() || secondParts.isEmpty()) {
            return List.of();
        }

        ArrayList<PartOverlap> overlaps = new ArrayList<>();
        ObbBvhTree bvhA = ServerObbStore.bvh(first);
        ObbBvhTree bvhB = ServerObbStore.bvh(second);
        if (bvhA != null && bvhB != null
                && bvhA.leafCount() == firstParts.size() && bvhB.leafCount() == secondParts.size()) {
            bvhA.queryOverlap(bvhB, (idxA, idxB) -> {
                ObbPartGeometrySnapshot partA = firstParts.get(idxA);
                ObbPartGeometrySnapshot partB = secondParts.get(idxB);
                partA.geometry().overlap(partB.geometry())
                        .ifPresent(value -> overlaps.add(new PartOverlap(partA, partB, value)));
            });
            return List.copyOf(overlaps);
        }

        for (ObbPartGeometrySnapshot firstPart : firstParts) {
            for (ObbPartGeometrySnapshot secondPart : secondParts) {
                if (!firstPart.geometry().worldBounds().intersects(secondPart.geometry().worldBounds())) {
                    continue;
                }
                Optional<ObbGeometry.Overlap> overlap = firstPart.geometry().overlap(secondPart.geometry());
                overlap.ifPresent(value -> overlaps.add(new PartOverlap(firstPart, secondPart, value)));
            }
        }
        return List.copyOf(overlaps);
    }

    /** CN: 返回射线最先命中的 OBB 部位。EN: Returns the first OBB part hit by the ray segment. */
    public static Optional<RayHit> raycast(Entity entity, Vec3 from, Vec3 to) {
        return raycast(entity, from, to, part -> true);
    }

    /** Returns the nearest hit among the parts accepted by the caller, pruned with the entity BVH when available. */
    public static Optional<RayHit> raycast(Entity entity, Vec3 from, Vec3 to,
            Predicate<ObbPartGeometrySnapshot> filter) {
        List<ObbPartGeometrySnapshot> entityParts = parts(entity);
        if (entityParts.isEmpty()) {
            return Optional.empty();
        }
        ObbBvhTree bvh = ServerObbStore.bvh(entity);
        if (bvh != null && bvh.leafCount() == entityParts.size()) {
            RayHit[] best = new RayHit[1];
            bvh.querySegment(from, to, idx -> {
                ObbPartGeometrySnapshot part = entityParts.get(idx);
                if (!filter.test(part)) {
                    return;
                }
                double distSqr = part.geometry().clipDistanceSqr(from, to);
                if (Double.isFinite(distSqr) && (best[0] == null || distSqr < best[0].distanceSqr())) {
                    best[0] = new RayHit(part, distSqr);
                }
            });
            return Optional.ofNullable(best[0]);
        }
        return entityParts.stream()
                .filter(filter)
                .map(part -> new RayHit(part, part.geometry().clipDistanceSqr(from, to)))
                .filter(hit -> Double.isFinite(hit.distanceSqr()))
                .min(Comparator.comparingDouble(RayHit::distanceSqr));
    }

    public record RayHit(ObbPartGeometrySnapshot part, double distanceSqr) {
    }

    public record EntityRayHit(Entity entity, ObbPartGeometrySnapshot part, double distanceSqr) {
    }

    public record PartOverlap(
            ObbPartGeometrySnapshot firstPart,
            ObbPartGeometrySnapshot secondPart,
            ObbGeometry.Overlap overlap) {
    }
}
