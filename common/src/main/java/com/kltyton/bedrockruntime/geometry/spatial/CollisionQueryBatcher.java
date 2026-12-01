package com.kltyton.bedrockruntime.geometry.spatial;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;

import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Batched multi-ray and multi-AABB collision query engine sharing broad-phase spatial grid lookups
 * and per-entity BVH traversal across query batches (K17).
 */
public final class CollisionQueryBatcher {
    private CollisionQueryBatcher() {
    }

    public record RayQuery(int queryId, Vec3 from, Vec3 to) {
        public RayQuery {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
        }
    }

    public record RayHit(int queryId, int entityId, int partIndex, double distanceSqr) {
    }

    public record BoxQuery(int queryId, AABB bounds) {
        public BoxQuery {
            Objects.requireNonNull(bounds, "bounds");
        }
    }

    public record BoxOverlapHit(int queryId, int entityId, int partIndex, ObbGeometry.Overlap overlap) {
    }

    /**
     * Executes a batch of ray segments against all indexed entities in {@code dimensionId},
     * caching entity part lists across queries that hit the same broad-phase entities.
     */
    public static List<RayHit> executeRayBatch(ObbSpatialWorldIndex worldIndex,
                                               String dimensionId,
                                               List<RayQuery> queries,
                                               IntFunction<List<ObbGeometry>> partsLookup) {
        Objects.requireNonNull(worldIndex, "worldIndex");
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(queries, "queries");
        Objects.requireNonNull(partsLookup, "partsLookup");
        if (queries.isEmpty()) {
            return List.of();
        }

        // Compute aggregate broad-phase envelope for early exit if no entities exist in region.
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (RayQuery q : queries) {
            minX = Math.min(minX, Math.min(q.from.x, q.to.x));
            minY = Math.min(minY, Math.min(q.from.y, q.to.y));
            minZ = Math.min(minZ, Math.min(q.from.z, q.to.z));
            maxX = Math.max(maxX, Math.max(q.from.x, q.to.x));
            maxY = Math.max(maxY, Math.max(q.from.y, q.to.y));
            maxZ = Math.max(maxZ, Math.max(q.from.z, q.to.z));
        }
        List<Integer> batchCandidates = worldIndex.queryEntitiesAabb(
                dimensionId, new AABB(minX, minY, minZ, maxX, maxY, maxZ));
        if (batchCandidates.isEmpty()) {
            return List.of();
        }

        Map<Integer, List<ObbGeometry>> cachedParts = new HashMap<>(batchCandidates.size());
        Map<Integer, ObbBvhTree> cachedBvhs = new HashMap<>(batchCandidates.size());
        for (int entityId : batchCandidates) {
            List<ObbGeometry> parts = partsLookup.apply(entityId);
            if (parts != null && !parts.isEmpty()) {
                cachedParts.put(entityId, parts);
                ObbBvhTree bvh = worldIndex.bvh(dimensionId, entityId);
                if (bvh != null && bvh.leafCount() == parts.size()) {
                    cachedBvhs.put(entityId, bvh);
                }
            }
        }
        if (cachedParts.isEmpty()) {
            return List.of();
        }

        List<RayHit> results = new ArrayList<>(queries.size());
        for (RayQuery q : queries) {
            List<Integer> candidates = worldIndex.queryEntitiesSegment(dimensionId, q.from, q.to);
            RayHit best = null;
            for (int entityId : candidates) {
                List<ObbGeometry> parts = cachedParts.get(entityId);
                if (parts == null) {
                    continue;
                }
                ObbBvhTree bvh = cachedBvhs.get(entityId);
                if (bvh != null) {
                    RayHit[] localBest = new RayHit[] { best };
                    bvh.querySegment(q.from, q.to, partIdx -> {
                        double distSqr = parts.get(partIdx).clipDistanceSqr(q.from, q.to);
                        if (Double.isFinite(distSqr)
                                && (localBest[0] == null || distSqr < localBest[0].distanceSqr())) {
                            localBest[0] = new RayHit(q.queryId, entityId, partIdx, distSqr);
                        }
                    });
                    best = localBest[0];
                } else {
                    for (int partIdx = 0; partIdx < parts.size(); partIdx++) {
                        double distSqr = parts.get(partIdx).clipDistanceSqr(q.from, q.to);
                        if (Double.isFinite(distSqr)
                                && (best == null || distSqr < best.distanceSqr())) {
                            best = new RayHit(q.queryId, entityId, partIdx, distSqr);
                        }
                    }
                }
            }
            if (best != null) {
                results.add(best);
            }
        }
        results.sort(Comparator.comparingInt(RayHit::queryId));
        return List.copyOf(results);
    }

    /**
     * Executes a batch of AABB overlap queries against indexed OBBs in {@code dimensionId}.
     */
    public static List<BoxOverlapHit> executeBoxBatch(ObbSpatialWorldIndex worldIndex,
                                                      String dimensionId,
                                                      List<BoxQuery> queries,
                                                      IntFunction<List<ObbGeometry>> partsLookup) {
        Objects.requireNonNull(worldIndex, "worldIndex");
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(queries, "queries");
        Objects.requireNonNull(partsLookup, "partsLookup");
        if (queries.isEmpty()) {
            return List.of();
        }

        Map<Integer, List<ObbGeometry>> cachedParts = new HashMap<>();
        Map<Integer, ObbBvhTree> cachedBvhs = new HashMap<>();
        List<BoxOverlapHit> hits = new ArrayList<>();

        for (BoxQuery q : queries) {
            ObbGeometry queryObb = ObbGeometry.fromAabb(q.bounds);
            List<Integer> candidates = worldIndex.queryEntitiesAabb(dimensionId, q.bounds);
            for (int entityId : candidates) {
                List<ObbGeometry> parts = cachedParts.computeIfAbsent(entityId, id -> {
                    List<ObbGeometry> found = partsLookup.apply(id);
                    return found == null ? List.of() : found;
                });
                if (parts.isEmpty()) {
                    continue;
                }
                ObbBvhTree bvh = cachedBvhs.computeIfAbsent(entityId, id -> worldIndex.bvh(dimensionId, id));
                if (bvh != null && bvh.leafCount() == parts.size()) {
                    bvh.queryAabb(q.bounds, partIdx -> parts.get(partIdx).overlap(queryObb)
                            .ifPresent(ov -> hits.add(new BoxOverlapHit(q.queryId, entityId, partIdx, ov))));
                } else {
                    for (int partIdx = 0; partIdx < parts.size(); partIdx++) {
                        ObbGeometry part = parts.get(partIdx);
                        if (!part.worldBounds().intersects(q.bounds)) {
                            continue;
                        }
                        var overlap = part.overlap(queryObb);
                        if (overlap.isPresent()) {
                            hits.add(new BoxOverlapHit(q.queryId, entityId, partIdx, overlap.get()));
                        }
                    }
                }
            }
        }
        return List.copyOf(hits);
    }
}
