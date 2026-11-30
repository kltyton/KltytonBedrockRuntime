package com.kltyton.bedrockruntime.model.bedrock;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;
import com.kltyton.bedrockruntime.model.definition.ModelGeometry;
import com.kltyton.bedrockruntime.model.resource.EnhancedModelData;

import org.joml.Vector3f;

/**
 * Immutable server- and client-safe Bedrock geometry asset parsed from {@code .geo.json}.
 */
public final class BedrockModelAsset {
    private final String resourceId;
    private final String geometryIdentifier;
    private final long generation;
    private final float textureWidth;
    private final float textureHeight;
    private final float visibleBoundsWidth;
    private final float visibleBoundsHeight;
    private final Vector3f visibleBoundsOffset;
    private final ModelGeometry geometry;
    private final SkeletonBinding skeleton;
    private final Map<String, List<BedrockCube>> cubesByBone;
    private final Map<String, TriangleMesh> polyMeshesByBone;
    private final EnhancedModelData enhancedData;

    public BedrockModelAsset(String resourceId, String geometryIdentifier, long generation,
                             float textureWidth, float textureHeight,
                             float visibleBoundsWidth, float visibleBoundsHeight, Vector3f visibleBoundsOffset,
                             ModelGeometry geometry, SkeletonBinding skeleton,
                             Map<String, List<BedrockCube>> cubesByBone,
                             Map<String, TriangleMesh> polyMeshesByBone,
                             EnhancedModelData enhancedData) {
        this.resourceId = Objects.requireNonNull(resourceId, "resourceId");
        this.geometryIdentifier = geometryIdentifier == null ? resourceId : geometryIdentifier;
        this.generation = generation;
        this.textureWidth = textureWidth;
        this.textureHeight = textureHeight;
        this.visibleBoundsWidth = visibleBoundsWidth;
        this.visibleBoundsHeight = visibleBoundsHeight;
        this.visibleBoundsOffset = new Vector3f(visibleBoundsOffset == null ? new Vector3f() : visibleBoundsOffset);
        this.geometry = Objects.requireNonNull(geometry, "geometry");
        this.skeleton = Objects.requireNonNull(skeleton, "skeleton");
        Map<String, List<BedrockCube>> cubeCopy = new LinkedHashMap<>();
        for (Map.Entry<String, List<BedrockCube>> entry : Objects.requireNonNull(cubesByBone, "cubesByBone").entrySet()) {
            cubeCopy.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.cubesByBone = Collections.unmodifiableMap(cubeCopy);
        this.polyMeshesByBone = polyMeshesByBone == null ? Map.of() : Map.copyOf(polyMeshesByBone);
        this.enhancedData = enhancedData;
    }

    public String resourceId() {
        return resourceId;
    }

    public String geometryIdentifier() {
        return geometryIdentifier;
    }

    public long generation() {
        return generation;
    }

    public float textureWidth() {
        return textureWidth;
    }

    public float textureHeight() {
        return textureHeight;
    }

    public float visibleBoundsWidth() {
        return visibleBoundsWidth;
    }

    public float visibleBoundsHeight() {
        return visibleBoundsHeight;
    }

    public Vector3f visibleBoundsOffset() {
        return new Vector3f(visibleBoundsOffset);
    }

    public ModelGeometry geometry() {
        return geometry;
    }

    public SkeletonBinding skeleton() {
        return skeleton;
    }

    public List<BedrockCube> cubes(String boneName) {
        return cubesByBone.getOrDefault(boneName, List.of());
    }

    public Map<String, List<BedrockCube>> cubesByBone() {
        return cubesByBone;
    }

    public TriangleMesh polyMesh(String boneName) {
        return polyMeshesByBone.get(boneName);
    }

    public Map<String, TriangleMesh> polyMeshesByBone() {
        return polyMeshesByBone;
    }

    public EnhancedModelData enhancedData() {
        return enhancedData;
    }
}
