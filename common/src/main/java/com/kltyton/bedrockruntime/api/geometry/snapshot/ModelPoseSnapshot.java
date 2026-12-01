package com.kltyton.bedrockruntime.api.geometry.snapshot;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Immutable full-model pose snapshot containing bone world matrices, locator world matrices,
 * bone velocities, authority provenance, and the matching {@link ObbEntityGeometrySnapshot}.
 */
public final class ModelPoseSnapshot {
    private final Entity entity;
    private final String modelId;
    private final PoseAuthoritySource source;
    private final long snapshotGameTime;
    private final Map<String, Matrix4f> boneWorldMatrices;
    private final Map<String, Matrix4f> locatorWorldMatrices;
    private final Map<String, Vec3> boneWorldVelocities;
    private final ObbEntityGeometrySnapshot obbSnapshot;

    public ModelPoseSnapshot(Entity entity, String modelId, PoseAuthoritySource source, long snapshotGameTime,
                             Map<String, Matrix4f> boneWorldMatrices,
                             Map<String, Matrix4f> locatorWorldMatrices,
                             Map<String, Vec3> boneWorldVelocities,
                             ObbEntityGeometrySnapshot obbSnapshot) {
        this.entity = Objects.requireNonNull(entity, "entity");
        this.modelId = modelId == null ? "" : modelId;
        this.source = Objects.requireNonNull(source, "source");
        this.snapshotGameTime = snapshotGameTime;
        this.boneWorldMatrices = copyMatrices(boneWorldMatrices);
        this.locatorWorldMatrices = copyMatrices(locatorWorldMatrices);
        this.boneWorldVelocities = boneWorldVelocities == null ? Map.of() : Map.copyOf(boneWorldVelocities);
        this.obbSnapshot = obbSnapshot;
    }

    public Entity entity() {
        return entity;
    }

    public String modelId() {
        return modelId;
    }

    public PoseAuthoritySource source() {
        return source;
    }

    public long snapshotGameTime() {
        return snapshotGameTime;
    }

    public Optional<Matrix4f> boneWorldMatrix(String boneName) {
        Matrix4f value = boneWorldMatrices.get(boneName);
        return value == null ? Optional.empty() : Optional.of(new Matrix4f(value));
    }

    public Map<String, Matrix4f> boneWorldMatrices() {
        return copyMatrices(boneWorldMatrices);
    }

    public Optional<Matrix4f> locatorWorldMatrix(String locatorName) {
        Matrix4f value = locatorWorldMatrices.get(locatorName);
        return value == null ? Optional.empty() : Optional.of(new Matrix4f(value));
    }

    public Map<String, Matrix4f> locatorWorldMatrices() {
        return copyMatrices(locatorWorldMatrices);
    }

    public Optional<Vec3> locatorWorldPosition(String locatorName) {
        Matrix4f matrix = locatorWorldMatrices.get(locatorName);
        if (matrix == null) {
            return Optional.empty();
        }
        Vector3f p = matrix.transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
        return Optional.of(new Vec3(p.x, p.y, p.z));
    }

    public Optional<Vec3> boneWorldPosition(String boneName) {
        Matrix4f matrix = boneWorldMatrices.get(boneName);
        if (matrix == null) {
            return Optional.empty();
        }
        Vector3f p = matrix.transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
        return Optional.of(new Vec3(p.x, p.y, p.z));
    }

    public Vec3 boneWorldVelocity(String boneName) {
        return boneWorldVelocities.getOrDefault(boneName, Vec3.ZERO);
    }

    public Optional<ObbEntityGeometrySnapshot> obbSnapshot() {
        return Optional.ofNullable(obbSnapshot);
    }

    private static Map<String, Matrix4f> copyMatrices(Map<String, Matrix4f> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Matrix4f> copy = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, Matrix4f> entry : source.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), new Matrix4f(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
