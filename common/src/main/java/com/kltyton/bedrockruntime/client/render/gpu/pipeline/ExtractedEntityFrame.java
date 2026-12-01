package com.kltyton.bedrockruntime.client.render.gpu.pipeline;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.client.render.gpu.culling.HiZOcclusionCuller;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.lod.GpuGeometryLodChain;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Immutable Stage-1 (Extraction) frame snapshot decoupling game/entity state from GPU submission
 * and render-thread drawing (K10, C01, C02, C03).
 *
 * <p>All matrices, vectors, bone pose arrays, and instance lists are defensively copied at
 * construction so Stage-2 Submission may execute safely on worker threads without touching mutable
 * Minecraft entities, levels, or render state.</p>
 */
public final class ExtractedEntityFrame {
    private final long frameIndex;
    private final float partialTick;
    private final Matrix4f viewProjection;
    private final Vector3f cameraPosition;
    private final float fovYRadians;
    private final float viewportHeightPx;
    private final boolean zeroToOneDepth;
    private final HiZOcclusionCuller hiZPyramid;
    private final List<ExtractedEntityInstance> instances;

    public ExtractedEntityFrame(long frameIndex,
                                float partialTick,
                                Matrix4f viewProjection,
                                Vector3f cameraPosition,
                                float fovYRadians,
                                float viewportHeightPx,
                                boolean zeroToOneDepth,
                                HiZOcclusionCuller hiZPyramid,
                                List<ExtractedEntityInstance> instances) {
        this.frameIndex = frameIndex;
        this.partialTick = Math.max(0.0F, Math.min(1.0F, Float.isFinite(partialTick) ? partialTick : 0.0F));
        this.viewProjection = new Matrix4f(Objects.requireNonNull(viewProjection, "viewProjection"));
        this.cameraPosition = new Vector3f(Objects.requireNonNull(cameraPosition, "cameraPosition"));
        this.fovYRadians = Math.max(0.05F, fovYRadians);
        this.viewportHeightPx = Math.max(1.0F, viewportHeightPx);
        this.zeroToOneDepth = zeroToOneDepth;
        this.hiZPyramid = hiZPyramid;
        this.instances = instances == null ? List.of() : List.copyOf(instances);
    }

    public long frameIndex() {
        return frameIndex;
    }

    public float partialTick() {
        return partialTick;
    }

    public Matrix4f viewProjection() {
        return new Matrix4f(viewProjection);
    }

    public Vector3f cameraPosition() {
        return new Vector3f(cameraPosition);
    }

    public float fovYRadians() {
        return fovYRadians;
    }

    public float viewportHeightPx() {
        return viewportHeightPx;
    }

    public boolean zeroToOneDepth() {
        return zeroToOneDepth;
    }

    public HiZOcclusionCuller hiZPyramid() {
        return hiZPyramid;
    }

    public List<ExtractedEntityInstance> instances() {
        return instances;
    }

    /**
     * Immutable per-entity extracted render state snapshot.
     */
    public static final class ExtractedEntityInstance {
        private final int entityId;
        private final GpuGeometryLodChain lodChain;
        private final String textureId;
        private final String emissiveTextureId;
        private final GpuMaterialMode materialMode;
        private final boolean doubleSided;
        private final Matrix4f modelMatrix;
        private final float minX, minY, minZ, maxX, maxY, maxZ;
        private final float boundingRadius;
        private final int argbColor;
        private final int overlayPacked;
        private final int lightPacked;
        private final int previousLod;
        private final Matrix4f[] boneModelMatrices;

        public ExtractedEntityInstance(int entityId,
                                       GpuGeometryLodChain lodChain,
                                       String textureId,
                                       String emissiveTextureId,
                                       GpuMaterialMode materialMode,
                                       boolean doubleSided,
                                       Matrix4f modelMatrix,
                                       float minX, float minY, float minZ,
                                       float maxX, float maxY, float maxZ,
                                       int argbColor,
                                       int overlayPacked,
                                       int lightPacked,
                                       int previousLod,
                                       Matrix4f[] boneModelMatrices) {
            this.entityId = entityId;
            this.lodChain = Objects.requireNonNull(lodChain, "lodChain");
            this.textureId = Objects.requireNonNull(textureId, "textureId");
            this.emissiveTextureId = (emissiveTextureId == null || emissiveTextureId.isBlank()) ? null : emissiveTextureId;
            this.materialMode = materialMode == null ? GpuMaterialMode.CUTOUT : materialMode;
            this.doubleSided = doubleSided;
            this.modelMatrix = new Matrix4f(Objects.requireNonNull(modelMatrix, "modelMatrix"));
            this.minX = Math.min(minX, maxX);
            this.minY = Math.min(minY, maxY);
            this.minZ = Math.min(minZ, maxZ);
            this.maxX = Math.max(minX, maxX);
            this.maxY = Math.max(minY, maxY);
            this.maxZ = Math.max(minZ, maxZ);
            float dx = (this.maxX - this.minX) * 0.5F;
            float dy = (this.maxY - this.minY) * 0.5F;
            float dz = (this.maxZ - this.minZ) * 0.5F;
            this.boundingRadius = Math.max(0.05F, (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
            this.argbColor = argbColor;
            this.overlayPacked = overlayPacked;
            this.lightPacked = lightPacked;
            this.previousLod = Math.max(0, previousLod);
            if (boneModelMatrices == null || boneModelMatrices.length == 0) {
                this.boneModelMatrices = null;
            } else {
                Matrix4f[] copy = new Matrix4f[boneModelMatrices.length];
                for (int i = 0; i < boneModelMatrices.length; i++) {
                    copy[i] = boneModelMatrices[i] == null ? new Matrix4f() : new Matrix4f(boneModelMatrices[i]);
                }
                this.boneModelMatrices = copy;
            }
        }

        public int entityId() { return entityId; }
        public GpuGeometryLodChain lodChain() { return lodChain; }
        public String textureId() { return textureId; }
        public String emissiveTextureId() { return emissiveTextureId; }
        public GpuMaterialMode materialMode() { return materialMode; }
        public boolean doubleSided() { return doubleSided; }
        public Matrix4f modelMatrix() { return new Matrix4f(modelMatrix); }
        public float minX() { return minX; }
        public float minY() { return minY; }
        public float minZ() { return minZ; }
        public float maxX() { return maxX; }
        public float maxY() { return maxY; }
        public float maxZ() { return maxZ; }
        public float centerX() { return (minX + maxX) * 0.5F; }
        public float centerY() { return (minY + maxY) * 0.5F; }
        public float centerZ() { return (minZ + maxZ) * 0.5F; }
        public float boundingRadius() { return boundingRadius; }
        public int argbColor() { return argbColor; }
        public int overlayPacked() { return overlayPacked; }
        public int lightPacked() { return lightPacked; }
        public int previousLod() { return previousLod; }
        public boolean isSkinned() { return boneModelMatrices != null; }

        public Matrix4f[] boneModelMatricesCopy() {
            if (boneModelMatrices == null) {
                return null;
            }
            Matrix4f[] copy = new Matrix4f[boneModelMatrices.length];
            for (int i = 0; i < boneModelMatrices.length; i++) {
                copy[i] = new Matrix4f(boneModelMatrices[i]);
            }
            return copy;
        }
    }
}
