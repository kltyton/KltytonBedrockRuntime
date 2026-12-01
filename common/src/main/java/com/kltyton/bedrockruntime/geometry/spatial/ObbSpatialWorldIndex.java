package com.kltyton.bedrockruntime.geometry.spatial;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Dimension-scoped spatial index combining a 3D broad-phase {@link SpatialHashGrid} with
 * per-entity {@link ObbBvhTree} narrow-phase pruning structures.
 */
public final class ObbSpatialWorldIndex {
    private static final double DEFAULT_CELL_SIZE = 4.0;

    private final double cellSize;
    private final double maxSahDegradation;
    private final Map<String, DimensionIndex> dimensions = new HashMap<>();
    private long refitCount;
    private long adaptiveRebuildCount;

    public ObbSpatialWorldIndex() {
        this(DEFAULT_CELL_SIZE, ObbBvhTree.DEFAULT_MAX_SAH_DEGRADATION);
    }

    public ObbSpatialWorldIndex(double cellSize) {
        this(cellSize, ObbBvhTree.DEFAULT_MAX_SAH_DEGRADATION);
    }

    public ObbSpatialWorldIndex(double cellSize, double maxSahDegradation) {
        this.cellSize = cellSize;
        this.maxSahDegradation = Math.max(1.05, maxSahDegradation);
    }

    public synchronized long refitCount() {
        return refitCount;
    }

    public synchronized long adaptiveRebuildCount() {
        return adaptiveRebuildCount;
    }

    public synchronized ObbBvhTree upsert(String dimensionId, int entityId, List<ObbGeometry> parts) {
        Objects.requireNonNull(dimensionId, "dimensionId");
        Objects.requireNonNull(parts, "parts");
        if (parts.isEmpty()) {
            remove(dimensionId, entityId);
            return null;
        }
        DimensionIndex dim = dimensions.computeIfAbsent(dimensionId, ignored -> new DimensionIndex(cellSize));
        ObbBvhTree bvh = dim.bvhs.get(entityId);
        if (bvh == null) {
            bvh = ObbBvhTree.build(parts);
            dim.bvhs.put(entityId, bvh);
        } else {
            ObbBvhTree.RefitStatus status = bvh.refitAdaptive(parts, maxSahDegradation);
            if (status == ObbBvhTree.RefitStatus.REFITTED) {
                refitCount++;
                com.kltyton.bedrockruntime.api.metrics.RuntimeMetrics.recordBvhUpdate(false);
            } else {
                if (status == ObbBvhTree.RefitStatus.REBUILD_SAH_DEGRADED) {
                    adaptiveRebuildCount++;
                    com.kltyton.bedrockruntime.api.metrics.RuntimeMetrics.recordBvhUpdate(true);
                }
                bvh = ObbBvhTree.build(parts);
                dim.bvhs.put(entityId, bvh);
            }
        }
        dim.grid.upsert(entityId, bvh.rootBounds());
        return bvh;
    }

    public synchronized void remove(String dimensionId, int entityId) {
        DimensionIndex dim = dimensions.get(dimensionId);
        if (dim == null) {
            return;
        }
        dim.bvhs.remove(entityId);
        dim.grid.remove(entityId);
        if (dim.bvhs.isEmpty()) {
            dimensions.remove(dimensionId);
        }
    }

    public synchronized ObbBvhTree bvh(String dimensionId, int entityId) {
        DimensionIndex dim = dimensions.get(dimensionId);
        return dim == null ? null : dim.bvhs.get(entityId);
    }

    public synchronized List<Integer> queryEntitiesAabb(String dimensionId, AABB query) {
        DimensionIndex dim = dimensions.get(dimensionId);
        if (dim == null) {
            return List.of();
        }
        return dim.grid.queryAabb(query);
    }

    public synchronized void queryEntitiesAabb(String dimensionId, AABB query, Consumer<Integer> consumer) {
        DimensionIndex dim = dimensions.get(dimensionId);
        if (dim == null) {
            return;
        }
        dim.grid.queryAabb(query, consumer);
    }

    public synchronized List<Integer> queryEntitiesSegment(String dimensionId, Vec3 from, Vec3 to) {
        DimensionIndex dim = dimensions.get(dimensionId);
        if (dim == null) {
            return List.of();
        }
        List<Integer> ids = new ArrayList<>();
        dim.grid.querySegment(from, to, ids::add);
        return ids;
    }

    public synchronized void clearDimension(String dimensionId) {
        dimensions.remove(dimensionId);
    }

    public synchronized void clear() {
        dimensions.clear();
    }

    private static final class DimensionIndex {
        final SpatialHashGrid<Integer> grid;
        final Map<Integer, ObbBvhTree> bvhs = new HashMap<>();

        DimensionIndex(double cellSize) {
            this.grid = new SpatialHashGrid<>(cellSize);
        }
    }
}
