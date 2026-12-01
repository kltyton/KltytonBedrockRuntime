package com.kltyton.bedrockruntime.api.block.shape.geometry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * Runtime-mutable composite collision shape managing named {@link ConvexPart} entries (K31).
 *
 * <p>Supports adding, updating, moving, and removing convex parts at runtime (e.g., opening doors,
 * moving pistons, destructible cover, or animated multi-part blocks), lazily rebuilding an immutable
 * {@link CompoundShape} / {@link VoxelShape} snapshot only when dirty and notifying registered
 * navigation/cache invalidation listeners.</p>
 */
public final class DynamicCompoundShape {
    @FunctionalInterface
    public interface InvalidationListener {
        void onShapeChanged(DynamicCompoundShape shape, long newGeneration);
    }

    private final Map<String, ConvexPart> namedParts = new LinkedHashMap<>();
    private final List<InvalidationListener> listeners = new CopyOnWriteArrayList<>();
    private long generation;
    private boolean dirty = true;
    private VoxelShape cachedShape = Shapes.empty();
    private AABB cachedBounds;

    public synchronized void putPart(String partId, ConvexPart part) {
        Objects.requireNonNull(partId, "partId");
        Objects.requireNonNull(part, "part");
        namedParts.put(partId, part);
        markDirty();
    }

    public synchronized boolean removePart(String partId) {
        if (partId == null || namedParts.remove(partId) == null) {
            return false;
        }
        markDirty();
        return true;
    }

    public synchronized boolean translatePart(String partId, Vec3 delta) {
        Objects.requireNonNull(delta, "delta");
        ConvexPart existing = namedParts.get(partId);
        if (existing == null) {
            return false;
        }
        namedParts.put(partId, existing.move(delta));
        markDirty();
        return true;
    }

    public synchronized void clear() {
        if (!namedParts.isEmpty()) {
            namedParts.clear();
            markDirty();
        }
    }

    public synchronized boolean hasPart(String partId) {
        return namedParts.containsKey(partId);
    }

    public synchronized int partCount() {
        return namedParts.size();
    }

    public synchronized long generation() {
        return generation;
    }

    public void addInvalidationListener(InvalidationListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeInvalidationListener(InvalidationListener listener) {
        listeners.remove(listener);
    }

    /** Returns an up-to-date immutable {@link VoxelShape} ({@link CompoundShape} or {@link Shapes#empty()}). */
    public synchronized VoxelShape snapshot() {
        rebuildIfDirty();
        return cachedShape;
    }

    public synchronized @Nullable AABB bounds() {
        rebuildIfDirty();
        return cachedBounds;
    }

    public synchronized List<ConvexPart> parts() {
        return List.copyOf(namedParts.values());
    }

    public synchronized boolean intersects(AABB box) {
        rebuildIfDirty();
        if (cachedBounds == null || !cachedBounds.intersects(box)) {
            return false;
        }
        for (ConvexPart part : namedParts.values()) {
            if (part.intersects(box)) {
                return true;
            }
        }
        return false;
    }

    public synchronized @Nullable ConvexPart.SweepHit sweep(AABB movingBox, Vec3 movement) {
        rebuildIfDirty();
        if (namedParts.isEmpty()) {
            return null;
        }
        ConvexPart.SweepHit earliest = null;
        for (ConvexPart part : namedParts.values()) {
            ConvexPart.SweepHit hit = part.sweep(movingBox, movement);
            if (hit != null && (earliest == null || hit.time() < earliest.time())) {
                earliest = hit;
            }
        }
        return earliest;
    }

    public synchronized @Nullable ConvexPart.RayHit raycast(Vec3 from, Vec3 to) {
        rebuildIfDirty();
        if (namedParts.isEmpty()) {
            return null;
        }
        ConvexPart.RayHit nearest = null;
        for (ConvexPart part : namedParts.values()) {
            ConvexPart.RayHit hit = part.clipRay(from, to);
            if (hit != null && (nearest == null || hit.time() < nearest.time())) {
                nearest = hit;
            }
        }
        return nearest;
    }

    public synchronized double supportHeight(AABB footprint) {
        rebuildIfDirty();
        if (cachedShape instanceof CompoundShape compound) {
            return compound.supportHeight(footprint);
        }
        return Double.NEGATIVE_INFINITY;
    }

    private void markDirty() {
        dirty = true;
        generation++;
        long gen = generation;
        for (InvalidationListener listener : listeners) {
            listener.onShapeChanged(this, gen);
        }
    }

    private void rebuildIfDirty() {
        if (!dirty) {
            return;
        }
        dirty = false;
        if (namedParts.isEmpty()) {
            cachedShape = Shapes.empty();
            cachedBounds = null;
            return;
        }
        List<ConvexPart> list = new ArrayList<>(namedParts.values());
        cachedShape = CompoundShape.ofObb(list);
        cachedBounds = cachedShape.isEmpty() ? null : cachedShape.bounds();
    }
}
