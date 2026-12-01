package com.kltyton.bedrockruntime.client.render.gpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuInstanceBatcher;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuModelRenderBackend;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstancedBatchKey;
import com.kltyton.bedrockruntime.client.render.gpu.memory.GpuResourceLifecycle;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;
import com.kltyton.bedrockruntime.particle.BedrockParticles;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

/**
 * MC 26.2 Blaze3D hardware-instanced & GPU-skinned model rendering backend (overridden by
 * {@code RenderpearlGpuModelBackend} on 26.3).
 */
public final class GpuModelBackend implements GpuModelRenderBackend {
    public static final GpuModelBackend INSTANCE = new GpuModelBackend();

    private static final VertexFormat VERTEX_FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Normal", GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("BoneIndices", GpuFormat.RGBA16_UINT)
            .addAttribute("BoneWeights", GpuFormat.RGBA32_FLOAT)
            .build();

    private static final VertexFormat INSTANCE_FORMAT = VertexFormat.builder(1)
            .addAttribute("InstMatRow0", GpuFormat.RGBA32_FLOAT)
            .addAttribute("InstMatRow1", GpuFormat.RGBA32_FLOAT)
            .addAttribute("InstMatRow2", GpuFormat.RGBA32_FLOAT)
            .addAttribute("InstColor", GpuFormat.RGBA8_UNORM)
            .addAttribute("InstLightOverlay", GpuFormat.RGBA16_SINT)
            .addAttribute("InstSkinOffset", GpuFormat.R32_UINT)
            .build();

    private static final BindGroupLayout BONE_PALETTE_LAYOUT = BindGroupLayout.builder()
            .withUniform("BonePalette", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
            .build();

    private static final Identifier VERTEX_SHADER = BedrockParticles.asResource("core/gpu_instanced_skinned");
    private static final Identifier ENTITY_FRAG_SHADER = Identifier.withDefaultNamespace("core/entity");

    private static final int PALETTE_RING_SIZE = 4;
    private static final long MIN_PALETTE_BUFFER_BYTES = 4096L;

    private final Map<GpuMaterialMode, RenderPipeline> culledPipelines = new EnumMap<>(GpuMaterialMode.class);
    private final Map<GpuMaterialMode, RenderPipeline> doubleSidedPipelines = new EnumMap<>(GpuMaterialMode.class);
    private volatile boolean pipelinesRegistered;
    private final Map<MeshCacheKey, UploadedMesh> uploadedMeshes = new ConcurrentHashMap<>();
    private final GpuBuffer[] bonePaletteRing = new GpuBuffer[PALETTE_RING_SIZE];
    private int bonePaletteRingCursor;

    private GpuModelBackend() {
    }

    public static synchronized void registerPipelines(Consumer<RenderPipeline> registerPipeline) {
        if (INSTANCE.pipelinesRegistered) {
            return;
        }
        INSTANCE.buildAndRegister(registerPipeline);
        INSTANCE.pipelinesRegistered = true;
        GpuInstanceBatcher.installBackend(INSTANCE);
    }

    private void buildAndRegister(Consumer<RenderPipeline> registerPipeline) {
        RenderPipeline solidCulled = buildVariant("gpu_model_solid", RenderPipelines.ENTITY_SOLID, true, false, false, false);
        RenderPipeline solidDouble = buildVariant("gpu_model_solid_nocull", RenderPipelines.ENTITY_SOLID, false, false, false, false);
        RenderPipeline cutoutCulled = buildVariant("gpu_model_cutout", RenderPipelines.ENTITY_CUTOUT_CULL, true, true, false, false);
        RenderPipeline cutoutDouble = buildVariant("gpu_model_cutout_nocull", RenderPipelines.ENTITY_CUTOUT, false, true, false, false);
        RenderPipeline emissiveCulled = buildVariant("gpu_model_emissive", RenderPipelines.EYES, true, false, false, true);
        RenderPipeline emissiveDouble = buildVariant("gpu_model_emissive_nocull", RenderPipelines.EYES, false, false, false, true);
        RenderPipeline transCulled = buildVariant("gpu_model_translucent", RenderPipelines.ENTITY_TRANSLUCENT_CULL, true, false, true, false);
        RenderPipeline transDouble = buildVariant("gpu_model_translucent_nocull", RenderPipelines.ENTITY_TRANSLUCENT, false, false, true, false);

        registerPipeline.accept(solidCulled);
        registerPipeline.accept(solidDouble);
        registerPipeline.accept(cutoutCulled);
        registerPipeline.accept(cutoutDouble);
        registerPipeline.accept(emissiveCulled);
        registerPipeline.accept(emissiveDouble);
        registerPipeline.accept(transCulled);
        registerPipeline.accept(transDouble);

        culledPipelines.put(GpuMaterialMode.SOLID, solidCulled);
        doubleSidedPipelines.put(GpuMaterialMode.SOLID, solidDouble);
        culledPipelines.put(GpuMaterialMode.CUTOUT, cutoutCulled);
        doubleSidedPipelines.put(GpuMaterialMode.CUTOUT, cutoutDouble);
        culledPipelines.put(GpuMaterialMode.EMISSIVE, emissiveCulled);
        doubleSidedPipelines.put(GpuMaterialMode.EMISSIVE, emissiveDouble);
        culledPipelines.put(GpuMaterialMode.TRANSLUCENT, transCulled);
        doubleSidedPipelines.put(GpuMaterialMode.TRANSLUCENT, transDouble);
        culledPipelines.put(GpuMaterialMode.OIT_TRANSLUCENT, transCulled);
        doubleSidedPipelines.put(GpuMaterialMode.OIT_TRANSLUCENT, transDouble);
    }

    private RenderPipeline buildVariant(String name, RenderPipeline template, boolean cull,
                                        boolean cutout, boolean translucent, boolean emissive) {
        ColorTargetState colorState;
        if (emissive) {
            colorState = new ColorTargetState(BlendFunction.ADDITIVE);
        } else if (translucent) {
            colorState = new ColorTargetState(BlendFunction.TRANSLUCENT);
        } else {
            colorState = new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR);
        }
        RenderPipeline.Builder builder = RenderPipeline.builder()
                .withLocation(BedrockParticles.asResource("pipeline/" + name))
                .withVertexShader(VERTEX_SHADER)
                .withFragmentShader(ENTITY_FRAG_SHADER)
                .withVertexBinding(0, VERTEX_FORMAT)
                .withVertexBinding(1, INSTANCE_FORMAT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(cull)
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, !(translucent || emissive)))
                .withColorTargetState(colorState);
        for (BindGroupLayout layout : template.getBindGroupLayouts()) {
            builder.withBindGroupLayout(layout);
        }
        builder.withBindGroupLayout(BONE_PALETTE_LAYOUT);
        if (emissive) {
            builder.withShaderDefine("EMISSIVE");
            builder.withShaderDefine("NO_OVERLAY");
            builder.withShaderDefine("NO_CARDINAL_LIGHTING");
        } else {
            if (cutout) {
                builder.withShaderDefine("ALPHA_CUTOUT", 0.1F);
            }
            if (!cull) {
                builder.withShaderDefine("PER_FACE_LIGHTING");
            }
        }
        return builder.build();
    }

    @Override
    public String backendName() {
        return "Blaze3D-26.2";
    }

    @Override
    public boolean isAvailable() {
        return pipelinesRegistered && RenderSystem.tryGetDevice() != null;
    }

    @Override
    public boolean supportsHardwareInstancing() {
        return true;
    }

    @Override
    public boolean supportsGpuSkinning() {
        return true;
    }

    @Override
    public boolean supportsOit() {
        return false;
    }

    @Override
    public boolean drawInstancedBatch(InstancedBatchKey key, SkinnedMeshData mesh,
                                      List<InstanceData> instances, ByteBuffer bonePaletteBuffer) {
        if (!isAvailable() || instances.isEmpty() || mesh.indexCount() == 0) {
            return false;
        }
        RenderPipeline pipeline = (key.doubleSided() ? doubleSidedPipelines : culledPipelines).get(key.materialMode());
        if (pipeline == null) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget target = mc.gameRenderer.mainRenderTarget();
        if (target == null || target.getColorTextureView() == null || target.getDepthTextureView() == null) {
            return false;
        }
        Identifier texId = Identifier.tryParse(key.textureId());
        if (texId == null) {
            return false;
        }
        AbstractTexture texture = mc.getTextureManager().getTexture(texId);
        if (texture == null || texture.getTextureView() == null) {
            return false;
        }
        GpuDevice device = RenderSystem.getDevice();
        UploadedMesh uploaded = getOrUploadMesh(device, mesh);
        if (uploaded == null || uploaded.vertexBuffer.isClosed() || uploaded.indexBuffer.isClosed()) {
            return false;
        }

        ByteBuffer instanceBytes = ByteBuffer.allocateDirect(instances.size() * InstanceData.STRIDE_BYTES)
                .order(ByteOrder.nativeOrder());
        for (int i = 0; i < instances.size(); i++) {
            instances.get(i).writeTo(instanceBytes);
        }
        instanceBytes.flip();
        ByteBuffer paletteSlice = bonePaletteBuffer != null ? bonePaletteBuffer.duplicate() : identityPalette();

        try {
            CommandEncoder encoder = device.createCommandEncoder();
            GpuBufferSlice instanceGpu = encoder.transientMemory().uploadGpu(instanceBytes, 16L, GpuBuffer.USAGE_VERTEX);
            GpuBufferSlice paletteGpu = uploadBonePalette(device, encoder, paletteSlice);
            GpuBufferSlice dynamicTransform = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy());

            GpuTextureView overlayView = mc.gameRenderer.overlayTexture().getTextureView();
            GpuTextureView lightmapView = mc.gameRenderer.lightmap();
            GpuSampler linearClamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            GpuSampler nearestClamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

            try (RenderPass pass = encoder.createRenderPass(
                    () -> "kbr_gpu_instanced_" + key.meshId(),
                    target.getColorTextureView(), Optional.empty(),
                    target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(pipeline);
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", dynamicTransform);
                pass.bindTexture("Sampler0", texture.getTextureView(), texture.getSampler());
                if (key.materialMode() != GpuMaterialMode.EMISSIVE) {
                    if (overlayView != null) {
                        pass.bindTexture("Sampler1", overlayView, nearestClamp);
                    }
                    if (lightmapView != null) {
                        pass.bindTexture("Sampler2", lightmapView, linearClamp);
                    }
                }
                pass.setUniform("BonePalette", paletteGpu);
                pass.setVertexBuffer(0, uploaded.vertexBuffer.slice());
                pass.setVertexBuffer(1, instanceGpu);
                pass.setIndexBuffer(uploaded.indexBuffer, IndexType.INT);
                pass.drawIndexed(uploaded.indexCount, instances.size(), 0, 0, 0);
            }
            return true;
        } catch (RuntimeException exception) {
            Constants.LOG.warn("Blaze3D 26.2 GPU batch '{}' fell back to CPU: {}", key.meshId(), exception.getMessage());
            return false;
        }
    }

    private UploadedMesh getOrUploadMesh(GpuDevice device, SkinnedMeshData mesh) {
        MeshCacheKey cacheKey = new MeshCacheKey(mesh.meshId(), mesh.generation());
        UploadedMesh existing = uploadedMeshes.get(cacheKey);
        if (existing != null && !existing.vertexBuffer.isClosed() && !existing.indexBuffer.isClosed()) {
            return existing;
        }
        GpuBuffer vb = device.createBuffer(() -> "kbr_mesh_vb_" + mesh.meshId(),
                GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, mesh.createVertexBuffer());
        GpuBuffer ib = device.createBuffer(() -> "kbr_mesh_ib_" + mesh.meshId(),
                GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, mesh.createIndexBuffer());
        long gpuBytes = vb.size() + ib.size();
        UploadedMesh created = new UploadedMesh(vb, ib, mesh.indexCount(), gpuBytes);
        GpuResourceLifecycle.global().recordAllocation(gpuBytes);
        UploadedMesh previous = uploadedMeshes.put(cacheKey, created);
        if (previous != null) {
            GpuResourceLifecycle.global().deferRelease("blaze3d_mesh_" + mesh.meshId(),
                    previous.gpuBytes, previous::close);
        }
        return created;
    }

    private GpuBufferSlice uploadBonePalette(GpuDevice device, CommandEncoder encoder, ByteBuffer source) {
        ByteBuffer upload = source != null && source.remaining() > 0 ? source : identityPalette();
        if (!upload.isDirect()) {
            ByteBuffer direct = ByteBuffer.allocateDirect(upload.remaining()).order(ByteOrder.nativeOrder());
            direct.put(upload);
            direct.flip();
            upload = direct;
        }
        int requiredBytes = upload.remaining();
        int slot = bonePaletteRingCursor;
        bonePaletteRingCursor = (bonePaletteRingCursor + 1) % PALETTE_RING_SIZE;

        GpuBuffer target = bonePaletteRing[slot];
        if (target == null || target.isClosed() || target.size() < requiredBytes) {
            if (target != null && !target.isClosed()) {
                long staleBytes = target.size();
                target.close();
                GpuResourceLifecycle.global().recordImmediateRelease(staleBytes);
            }
            long capacity = MIN_PALETTE_BUFFER_BYTES;
            while (capacity < requiredBytes) {
                capacity <<= 1;
            }
            final int labelSlot = slot;
            target = device.createBuffer(
                    () -> "kbr_gpu_bone_palette_" + labelSlot,
                    GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | GpuBuffer.USAGE_COPY_DST,
                    capacity);
            GpuResourceLifecycle.global().recordAllocation(target.size());
            bonePaletteRing[slot] = target;
        }
        GpuBufferSlice zeroOffsetSlice = target.slice(0L, requiredBytes);
        encoder.writeToBuffer(zeroOffsetSlice, upload);
        return zeroOffsetSlice;
    }

    @Override
    public void releaseAll() {
        for (UploadedMesh mesh : uploadedMeshes.values()) {
            mesh.close();
            GpuResourceLifecycle.global().recordImmediateRelease(mesh.gpuBytes);
        }
        uploadedMeshes.clear();
        for (int i = 0; i < bonePaletteRing.length; i++) {
            GpuBuffer buf = bonePaletteRing[i];
            if (buf != null) {
                if (!buf.isClosed()) {
                    long bytes = buf.size();
                    buf.close();
                    GpuResourceLifecycle.global().recordImmediateRelease(bytes);
                }
                bonePaletteRing[i] = null;
            }
        }
        bonePaletteRingCursor = 0;
    }

    private static ByteBuffer identityPalette() {
        ByteBuffer buf = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder());
        buf.putFloat(1).putFloat(0).putFloat(0).putFloat(0);
        buf.putFloat(0).putFloat(1).putFloat(0).putFloat(0);
        buf.putFloat(0).putFloat(0).putFloat(1).putFloat(0);
        buf.flip();
        return buf;
    }

    private record MeshCacheKey(String meshId, long generation) { }

    private record UploadedMesh(GpuBuffer vertexBuffer, GpuBuffer indexBuffer, int indexCount, long gpuBytes) {
        void close() {
            if (!vertexBuffer.isClosed()) vertexBuffer.close();
            if (!indexBuffer.isClosed()) indexBuffer.close();
        }
    }
}
