package com.kltyton.bedrockruntime.server.pose;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.kltyton.bedrockruntime.api.geometry.snapshot.ModelPoseSnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ObbEntityGeometrySnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ObbPartGeometrySnapshot;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Per-entity fixed-capacity ring buffer of historical {@link ModelPoseSnapshot}s enabling
 * lag-compensated pose interpolation and historical raycast/OBB queries (K18).
 */
public final class PoseHistoryBuffer {
    public static final int DEFAULT_CAPACITY_TICKS = 40;

    private static final PoseHistoryBuffer GLOBAL = new PoseHistoryBuffer(DEFAULT_CAPACITY_TICKS);

    private final int capacity;
    private final Map<UUID, EntityRing> rings = new ConcurrentHashMap<>();

    public PoseHistoryBuffer(int capacity) {
        this.capacity = Math.max(2, capacity);
    }

    public static PoseHistoryBuffer global() {
        return GLOBAL;
    }

    public int capacity() {
        return capacity;
    }

    public void record(ModelPoseSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        UUID id = snapshot.entity().getUUID();
        EntityRing ring = rings.computeIfAbsent(id, ignored -> new EntityRing(capacity));
        ring.push(snapshot);
    }

    public void remove(UUID entityId) {
        if (entityId != null) {
            rings.remove(entityId);
        }
    }

    public void clear() {
        rings.clear();
    }

    public int sampleCount(UUID entityId) {
        EntityRing ring = entityId == null ? null : rings.get(entityId);
        return ring == null ? 0 : ring.size();
    }

    /**
     * Queries the entity's pose at {@code targetGameTime} (integer tick).
     * Returns an exact recorded snapshot if present, a linearly/SLERP-interpolated snapshot when
     * {@code targetGameTime} falls strictly between two recorded samples, or the nearest boundary
     * sample clamped within the recorded window.
     */
    public Optional<ModelPoseSnapshot> snapshotAt(UUID entityId, long targetGameTime) {
        return snapshotAt(entityId, (double) targetGameTime);
    }

    /**
     * Queries the entity's pose at fractional game time {@code targetGameTime} (e.g., {@code tick + partialTick}).
     */
    public Optional<ModelPoseSnapshot> snapshotAt(UUID entityId, double targetGameTime) {
        EntityRing ring = entityId == null ? null : rings.get(entityId);
        if (ring == null) {
            return Optional.empty();
        }
        return ring.sampleAt(targetGameTime);
    }

    /**
     * Performs a lag-compensated OBB raycast against the entity's historical pose at {@code targetGameTime}.
     */
    public Optional<HistoricalRayHit> raycastAt(UUID entityId, double targetGameTime, Vec3 from, Vec3 to) {
        Optional<ModelPoseSnapshot> snapOpt = snapshotAt(entityId, targetGameTime);
        if (snapOpt.isEmpty()) {
            return Optional.empty();
        }
        Optional<ObbEntityGeometrySnapshot> obbSnapOpt = snapOpt.get().obbSnapshot();
        if (obbSnapOpt.isEmpty()) {
            return Optional.empty();
        }
        HistoricalRayHit best = null;
        for (ObbPartGeometrySnapshot part : obbSnapOpt.get().parts()) {
            double distSqr = part.geometry().clipDistanceSqr(from, to);
            if (Double.isFinite(distSqr) && (best == null || distSqr < best.distanceSqr())) {
                best = new HistoricalRayHit(part, distSqr, snapOpt.get().snapshotGameTime());
            }
        }
        return Optional.ofNullable(best);
    }

    public record HistoricalRayHit(ObbPartGeometrySnapshot part, double distanceSqr, long resolvedGameTime) {
    }

    private static final class EntityRing {
        private final ModelPoseSnapshot[] buffer;
        private int head;
        private int count;

        EntityRing(int capacity) {
            this.buffer = new ModelPoseSnapshot[capacity];
        }

        synchronized int size() {
            return count;
        }

        synchronized void push(ModelPoseSnapshot snap) {
            // Overwrite if duplicate gameTime at newest slot
            if (count > 0) {
                int newestIdx = (head - 1 + buffer.length) % buffer.length;
                if (buffer[newestIdx].snapshotGameTime() == snap.snapshotGameTime()) {
                    buffer[newestIdx] = snap;
                    return;
                }
            }
            buffer[head] = snap;
            head = (head + 1) % buffer.length;
            if (count < buffer.length) {
                count++;
            }
        }

        synchronized Optional<ModelPoseSnapshot> sampleAt(double targetTime) {
            if (count == 0) {
                return Optional.empty();
            }
            int oldestIdx = (head - count + buffer.length) % buffer.length;
            ModelPoseSnapshot oldest = buffer[oldestIdx];
            if (count == 1 || targetTime <= oldest.snapshotGameTime()) {
                return Optional.of(oldest);
            }
            int newestIdx = (head - 1 + buffer.length) % buffer.length;
            ModelPoseSnapshot newest = buffer[newestIdx];
            if (targetTime >= newest.snapshotGameTime()) {
                return Optional.of(newest);
            }

            ModelPoseSnapshot before = oldest;
            ModelPoseSnapshot after = newest;
            for (int i = 0; i < count; i++) {
                ModelPoseSnapshot cur = buffer[(oldestIdx + i) % buffer.length];
                double t = cur.snapshotGameTime();
                if (Math.abs(t - targetTime) <= 1.0E-6) {
                    return Optional.of(cur);
                }
                if (t < targetTime) {
                    before = cur;
                } else {
                    after = cur;
                    break;
                }
            }
            double span = after.snapshotGameTime() - before.snapshotGameTime();
            if (span <= 1.0E-6) {
                return Optional.of(before);
            }
            float alpha = (float) Math.max(0.0, Math.min(1.0, (targetTime - before.snapshotGameTime()) / span));
            return Optional.of(interpolate(before, after, alpha, Math.round(targetTime)));
        }

        private static ModelPoseSnapshot interpolate(ModelPoseSnapshot a, ModelPoseSnapshot b,
                                                     float alpha, long resolvedTime) {
            Map<String, Matrix4f> aBones = a.boneWorldMatrices();
            Map<String, Matrix4f> bBones = b.boneWorldMatrices();
            Map<String, Matrix4f> interpBones = new LinkedHashMap<>(aBones.size());
            for (Map.Entry<String, Matrix4f> entry : aBones.entrySet()) {
                Matrix4f mb = bBones.get(entry.getKey());
                interpBones.put(entry.getKey(), mb == null
                        ? new Matrix4f(entry.getValue())
                        : interpolateMatrix(entry.getValue(), mb, alpha));
            }

            Map<String, Matrix4f> aLocs = a.locatorWorldMatrices();
            Map<String, Matrix4f> bLocs = b.locatorWorldMatrices();
            Map<String, Matrix4f> interpLocs = new LinkedHashMap<>(aLocs.size());
            for (Map.Entry<String, Matrix4f> entry : aLocs.entrySet()) {
                Matrix4f mb = bLocs.get(entry.getKey());
                interpLocs.put(entry.getKey(), mb == null
                        ? new Matrix4f(entry.getValue())
                        : interpolateMatrix(entry.getValue(), mb, alpha));
            }

            Map<String, Vec3> interpVel = new LinkedHashMap<>(aBones.size());
            for (String bone : aBones.keySet()) {
                Vec3 va = a.boneWorldVelocity(bone);
                Vec3 vb = b.boneWorldVelocity(bone);
                interpVel.put(bone, va.lerp(vb, alpha));
            }

            ObbEntityGeometrySnapshot interpObb = interpolateObbSnapshot(
                    a.obbSnapshot().orElse(null), b.obbSnapshot().orElse(null), alpha, resolvedTime);

            return new ModelPoseSnapshot(
                    a.entity(), a.modelId(), a.source(), resolvedTime,
                    interpBones, interpLocs, interpVel, interpObb);
        }

        private static ObbEntityGeometrySnapshot interpolateObbSnapshot(ObbEntityGeometrySnapshot a,
                                                                        ObbEntityGeometrySnapshot b,
                                                                        float alpha, long resolvedTime) {
            if (a == null) return b;
            if (b == null) return a;
            List<ObbPartGeometrySnapshot> partsA = a.parts();
            List<ObbPartGeometrySnapshot> result = new ArrayList<>(partsA.size());
            for (ObbPartGeometrySnapshot pa : partsA) {
                Optional<ObbPartGeometrySnapshot> pbOpt = b.part(pa.key());
                if (pbOpt.isEmpty()) {
                    result.add(pa);
                    continue;
                }
                ObbGeometry ga = pa.geometry();
                ObbGeometry gb = pbOpt.get().geometry();
                ObbGeometry blended = interpolateObb(ga, gb, alpha);
                result.add(new ObbPartGeometrySnapshot(pa.bone(), blended));
            }
            Vec3 rootPos = a.rootPosition().lerp(b.rootPosition(), alpha);
            float yawDelta = net.minecraft.util.Mth.wrapDegrees(b.rootYaw() - a.rootYaw());
            float rootYaw = a.rootYaw() + yawDelta * alpha;
            return new ObbEntityGeometrySnapshot(
                    a.entity(), resolvedTime, a.snapshotGameTime(),
                    a.animationState(), result, a.parts(),
                    rootPos, a.rootPosition(), rootYaw, a.rootYaw());
        }

        private static ObbGeometry interpolateObb(ObbGeometry a, ObbGeometry b, float alpha) {
            Vec3 center = a.worldCenter().lerp(b.worldCenter(), alpha);
            Vec3 half = a.worldHalfExtents().lerp(b.worldHalfExtents(), alpha);
            Quaternionf qa = matrixFromObbAxes(a).getUnnormalizedRotation(new Quaternionf()).normalize();
            Quaternionf qb = matrixFromObbAxes(b).getUnnormalizedRotation(new Quaternionf()).normalize();
            Quaternionf q = qa.slerp(qb, alpha, new Quaternionf()).normalize();
            Vector3f ax = q.transform(new Vector3f(1, 0, 0));
            Vector3f ay = q.transform(new Vector3f(0, 1, 0));
            Vector3f az = q.transform(new Vector3f(0, 0, 1));
            return ObbGeometry.fromCenterAxesHalfExtents(center,
                    new Vec3(ax.x, ax.y, ax.z),
                    new Vec3(ay.x, ay.y, ay.z),
                    new Vec3(az.x, az.y, az.z),
                    half);
        }

        private static Matrix4f matrixFromObbAxes(ObbGeometry g) {
            List<Vec3> axes = g.worldAxes();
            Vec3 x = axes.get(0);
            Vec3 y = axes.get(1);
            Vec3 z = axes.get(2);
            return new Matrix4f(
                    (float) x.x, (float) x.y, (float) x.z, 0.0F,
                    (float) y.x, (float) y.y, (float) y.z, 0.0F,
                    (float) z.x, (float) z.y, (float) z.z, 0.0F,
                    0.0F, 0.0F, 0.0F, 1.0F);
        }

        private static Matrix4f interpolateMatrix(Matrix4f a, Matrix4f b, float alpha) {
            Vector3f posA = a.getTranslation(new Vector3f());
            Vector3f posB = b.getTranslation(new Vector3f());
            Vector3f sclA = a.getScale(new Vector3f());
            Vector3f sclB = b.getScale(new Vector3f());
            Quaternionf rotA = a.getUnnormalizedRotation(new Quaternionf()).normalize();
            Quaternionf rotB = b.getUnnormalizedRotation(new Quaternionf()).normalize();
            posA.lerp(posB, alpha);
            sclA.lerp(sclB, alpha);
            rotA.slerp(rotB, alpha);
            return new Matrix4f().translationRotateScale(posA, rotA, sclA);
        }
    }
}
