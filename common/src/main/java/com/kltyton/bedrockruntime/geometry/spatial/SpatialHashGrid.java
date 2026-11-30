package com.kltyton.bedrockruntime.geometry.spatial;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Uniform 3D spatial hash grid for fast broad-phase entity and volume queries.
 *
 * <p>Uses monotonic integer query stamps to deduplicate multi-cell entries without allocating
 * temporary sets during queries.</p>
 */
public final class SpatialHashGrid<T> {
    private static final int MAX_CELLS_PER_ENTITY_AXIS = 32;

    private final double cellSize;
    private final double invCellSize;
    private final Map<Long, List<Entry<T>>> buckets = new HashMap<>();
    private final Map<T, Entry<T>> entries = new HashMap<>();
    private final List<Entry<T>> oversized = new ArrayList<>();
    private int queryStamp = 0;

    public SpatialHashGrid(double cellSize) {
        if (!Double.isFinite(cellSize) || cellSize <= 0.0) {
            throw new IllegalArgumentException("cellSize must be positive and finite");
        }
        this.cellSize = cellSize;
        this.invCellSize = 1.0 / cellSize;
    }

    public double cellSize() {
        return cellSize;
    }

    public int size() {
        return entries.size();
    }

    public void upsert(T key, AABB bounds) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(bounds, "bounds");
        if (!isFinite(bounds)) {
            remove(key);
            return;
        }
        int minX = cellCoord(bounds.minX);
        int minY = cellCoord(bounds.minY);
        int minZ = cellCoord(bounds.minZ);
        int maxX = cellCoord(bounds.maxX);
        int maxY = cellCoord(bounds.maxY);
        int maxZ = cellCoord(bounds.maxZ);
        boolean isOversized = (long) (maxX - minX) > MAX_CELLS_PER_ENTITY_AXIS
                || (long) (maxY - minY) > MAX_CELLS_PER_ENTITY_AXIS
                || (long) (maxZ - minZ) > MAX_CELLS_PER_ENTITY_AXIS;

        Entry<T> existing = entries.get(key);
        if (existing != null) {
            if (existing.oversized == isOversized
                    && (isOversized || (existing.minX == minX && existing.minY == minY && existing.minZ == minZ
                    && existing.maxX == maxX && existing.maxY == maxY && existing.maxZ == maxZ))) {
                existing.bounds = bounds;
                return;
            }
            unlink(existing);
            existing.bounds = bounds;
            existing.minX = minX;
            existing.minY = minY;
            existing.minZ = minZ;
            existing.maxX = maxX;
            existing.maxY = maxY;
            existing.maxZ = maxZ;
            existing.oversized = isOversized;
            link(existing);
            return;
        }

        Entry<T> created = new Entry<>(key, bounds, minX, minY, minZ, maxX, maxY, maxZ, isOversized);
        entries.put(key, created);
        link(created);
    }

    public boolean remove(T key) {
        Entry<T> removed = entries.remove(key);
        if (removed == null) {
            return false;
        }
        unlink(removed);
        return true;
    }

    public void clear() {
        buckets.clear();
        entries.clear();
        oversized.clear();
    }

    public void queryAabb(AABB query, Consumer<T> consumer) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(consumer, "consumer");
        if (entries.isEmpty() || !isFinite(query)) {
            return;
        }
        int stamp = nextStamp();
        for (int i = 0; i < oversized.size(); i++) {
            Entry<T> entry = oversized.get(i);
            if (entry.lastStamp != stamp && entry.bounds.intersects(query)) {
                entry.lastStamp = stamp;
                consumer.accept(entry.key);
            }
        }
        int minX = cellCoord(query.minX);
        int minY = cellCoord(query.minY);
        int minZ = cellCoord(query.minZ);
        int maxX = cellCoord(query.maxX);
        int maxY = cellCoord(query.maxY);
        int maxZ = cellCoord(query.maxZ);
        long spanX = (long) maxX - minX + 1L;
        long spanY = (long) maxY - minY + 1L;
        long spanZ = (long) maxZ - minZ + 1L;
        if (spanX * spanY * spanZ > Math.max(64L, entries.size() * 2L)) {
            for (Entry<T> entry : entries.values()) {
                if (entry.lastStamp != stamp && entry.bounds.intersects(query)) {
                    entry.lastStamp = stamp;
                    consumer.accept(entry.key);
                }
            }
            return;
        }
        for (int cx = minX; cx <= maxX; cx++) {
            for (int cy = minY; cy <= maxY; cy++) {
                for (int cz = minZ; cz <= maxZ; cz++) {
                    List<Entry<T>> bucket = buckets.get(pack(cx, cy, cz));
                    if (bucket == null) {
                        continue;
                    }
                    for (int i = 0; i < bucket.size(); i++) {
                        Entry<T> entry = bucket.get(i);
                        if (entry.lastStamp != stamp && entry.bounds.intersects(query)) {
                            entry.lastStamp = stamp;
                            consumer.accept(entry.key);
                        }
                    }
                }
            }
        }
    }

    public List<T> queryAabb(AABB query) {
        List<T> result = new ArrayList<>();
        queryAabb(query, result::add);
        return result;
    }

    public void querySegment(Vec3 from, Vec3 to, Consumer<T> consumer) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(consumer, "consumer");
        if (entries.isEmpty()) {
            return;
        }
        AABB segmentBounds = new AABB(
                Math.min(from.x, to.x), Math.min(from.y, to.y), Math.min(from.z, to.z),
                Math.max(from.x, to.x), Math.max(from.y, to.y), Math.max(from.z, to.z));
        if (!isFinite(segmentBounds)) {
            return;
        }
        int stamp = nextStamp();
        for (int i = 0; i < oversized.size(); i++) {
            Entry<T> entry = oversized.get(i);
            if (entry.lastStamp != stamp && entry.bounds.intersects(segmentBounds)
                    && segmentIntersectsAabb(from, to, entry.bounds)) {
                entry.lastStamp = stamp;
                consumer.accept(entry.key);
            }
        }

        // 3D Amanatides-Woo grid traversal when segment is long; direct AABB cell loop when short.
        int x0 = cellCoord(from.x);
        int y0 = cellCoord(from.y);
        int z0 = cellCoord(from.z);
        int x1 = cellCoord(to.x);
        int y1 = cellCoord(to.y);
        int z1 = cellCoord(to.z);
        int manhattan = Math.abs(x1 - x0) + Math.abs(y1 - y0) + Math.abs(z1 - z0);
        if (manhattan <= 4) {
            int minX = Math.min(x0, x1);
            int minY = Math.min(y0, y1);
            int minZ = Math.min(z0, z1);
            int maxX = Math.max(x0, x1);
            int maxY = Math.max(y0, y1);
            int maxZ = Math.max(z0, z1);
            for (int cx = minX; cx <= maxX; cx++) {
                for (int cy = minY; cy <= maxY; cy++) {
                    for (int cz = minZ; cz <= maxZ; cz++) {
                        visitSegmentBucket(cx, cy, cz, from, to, stamp, consumer);
                    }
                }
            }
            return;
        }

        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        int stepX = dx > 0 ? 1 : (dx < 0 ? -1 : 0);
        int stepY = dy > 0 ? 1 : (dy < 0 ? -1 : 0);
        int stepZ = dz > 0 ? 1 : (dz < 0 ? -1 : 0);
        double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : cellSize / Math.abs(dx);
        double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : cellSize / Math.abs(dy);
        double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : cellSize / Math.abs(dz);
        double tMaxX = stepX == 0 ? Double.POSITIVE_INFINITY
                : (((stepX > 0 ? (x0 + 1) : x0) * cellSize) - from.x) / dx;
        double tMaxY = stepY == 0 ? Double.POSITIVE_INFINITY
                : (((stepY > 0 ? (y0 + 1) : y0) * cellSize) - from.y) / dy;
        double tMaxZ = stepZ == 0 ? Double.POSITIVE_INFINITY
                : (((stepZ > 0 ? (z0 + 1) : z0) * cellSize) - from.z) / dz;

        int cx = x0;
        int cy = y0;
        int cz = z0;
        int maxSteps = Math.min(manhattan + 4, 4096);
        for (int step = 0; step <= maxSteps; step++) {
            visitSegmentBucket(cx, cy, cz, from, to, stamp, consumer);
            if (cx == x1 && cy == y1 && cz == z1) {
                break;
            }
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                if (tMaxX > 1.0 + 1.0E-9) {
                    break;
                }
                cx += stepX;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                if (tMaxY > 1.0 + 1.0E-9) {
                    break;
                }
                cy += stepY;
                tMaxY += tDeltaY;
            } else {
                if (tMaxZ > 1.0 + 1.0E-9) {
                    break;
                }
                cz += stepZ;
                tMaxZ += tDeltaZ;
            }
        }
    }

    private void visitSegmentBucket(int cx, int cy, int cz, Vec3 from, Vec3 to, int stamp, Consumer<T> consumer) {
        List<Entry<T>> bucket = buckets.get(pack(cx, cy, cz));
        if (bucket == null) {
            return;
        }
        for (int i = 0; i < bucket.size(); i++) {
            Entry<T> entry = bucket.get(i);
            if (entry.lastStamp != stamp && segmentIntersectsAabb(from, to, entry.bounds)) {
                entry.lastStamp = stamp;
                consumer.accept(entry.key);
            }
        }
    }

    public static boolean segmentIntersectsAabb(Vec3 from, Vec3 to, AABB box) {
        double tMin = 0.0;
        double tMax = 1.0;
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;

        if (Math.abs(dx) < 1.0E-12) {
            if (from.x < box.minX || from.x > box.maxX) {
                return false;
            }
        } else {
            double inv = 1.0 / dx;
            double t1 = (box.minX - from.x) * inv;
            double t2 = (box.maxX - from.x) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return false;
            }
        }

        if (Math.abs(dy) < 1.0E-12) {
            if (from.y < box.minY || from.y > box.maxY) {
                return false;
            }
        } else {
            double inv = 1.0 / dy;
            double t1 = (box.minY - from.y) * inv;
            double t2 = (box.maxY - from.y) * inv;
            if (t1 > t2) {
                double tmp = t1;
                t1 = t2;
                t2 = tmp;
            }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) {
                return false;
            }
        }

        if (Math.abs(dz) < 1.0E-12) {
            return from.z >= box.minZ && from.z <= box.maxZ;
        }
        double inv = 1.0 / dz;
        double t1 = (box.minZ - from.z) * inv;
        double t2 = (box.maxZ - from.z) * inv;
        if (t1 > t2) {
            double tmp = t1;
            t1 = t2;
            t2 = tmp;
        }
        tMin = Math.max(tMin, t1);
        tMax = Math.min(tMax, t2);
        return tMin <= tMax;
    }

    private void link(Entry<T> entry) {
        if (entry.oversized) {
            oversized.add(entry);
            return;
        }
        for (int cx = entry.minX; cx <= entry.maxX; cx++) {
            for (int cy = entry.minY; cy <= entry.maxY; cy++) {
                for (int cz = entry.minZ; cz <= entry.maxZ; cz++) {
                    buckets.computeIfAbsent(pack(cx, cy, cz), ignored -> new ArrayList<>(4)).add(entry);
                }
            }
        }
    }

    private void unlink(Entry<T> entry) {
        if (entry.oversized) {
            oversized.remove(entry);
            return;
        }
        for (int cx = entry.minX; cx <= entry.maxX; cx++) {
            for (int cy = entry.minY; cy <= entry.maxY; cy++) {
                for (int cz = entry.minZ; cz <= entry.maxZ; cz++) {
                    long cellKey = pack(cx, cy, cz);
                    List<Entry<T>> bucket = buckets.get(cellKey);
                    if (bucket != null) {
                        bucket.remove(entry);
                        if (bucket.isEmpty()) {
                            buckets.remove(cellKey);
                        }
                    }
                }
            }
        }
    }

    private int cellCoord(double value) {
        return (int) Math.floor(value * invCellSize);
    }

    private int nextStamp() {
        queryStamp++;
        if (queryStamp == Integer.MAX_VALUE) {
            queryStamp = 1;
            for (Entry<T> entry : entries.values()) {
                entry.lastStamp = 0;
            }
        }
        return queryStamp;
    }

    private static long pack(int x, int y, int z) {
        long lx = ((long) x) & 0x1FFFFFL;
        long ly = ((long) y) & 0x1FFFFFL;
        long lz = ((long) z) & 0x1FFFFFL;
        return (lx << 42) | (ly << 21) | lz;
    }

    private static boolean isFinite(AABB box) {
        return Double.isFinite(box.minX) && Double.isFinite(box.minY) && Double.isFinite(box.minZ)
                && Double.isFinite(box.maxX) && Double.isFinite(box.maxY) && Double.isFinite(box.maxZ);
    }

    private static final class Entry<T> {
        final T key;
        AABB bounds;
        int minX;
        int minY;
        int minZ;
        int maxX;
        int maxY;
        int maxZ;
        boolean oversized;
        int lastStamp;

        Entry(T key, AABB bounds, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, boolean oversized) {
            this.key = key;
            this.bounds = bounds;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.oversized = oversized;
        }
    }
}
