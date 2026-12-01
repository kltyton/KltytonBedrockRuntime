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
import com.kltyton.bedrockruntime.client.render.gpu.indirect.GpuInstanceCompactor;
import com.kltyton.bedrockruntime.client.render.gpu.indirect.IndirectDrawCommandBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuInstanceBatcher;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuMaterialMode;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.GpuModelRenderBackend;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstanceData;
import com.kltyton.bedrockruntime.client.render.gpu.instancing.InstancedBatchKey;
import com.kltyton.bedrockruntime.client.render.gpu.memory.GpuResourceLifecycle;
import com.kltyton.bedrockruntime.client.render.gpu.memory.PersistentGeometryBuffer;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;
import com.kltyton.bedrockruntime.particle.BedrockParticles;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.oit.OitPipelineSet;
import net.minecraft.client.renderer.oit.OitRenderPassProvider;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * MC 26.3 Renderpearl (Vulkan + OpenGL) hardware-instanced & GPU-skinned model rendering backend
 * with full 4-stage Wavelet OIT ({@link OitPipelineSet} + {@link OitRenderPassProvider} +
 * {@link RenderPipelines#OIT_COMPOSITE}) execution and device-aligned texel buffer uploads.
 */
public final class RenderpearlGpuModelBackend implements GpuModelRenderBackend {
    public static final RenderpearlGpuModelBackend INSTANCE = new RenderpearlGpuModelBackend();

    private static final Vector4fc OIT_DEPTH_BOUNDS_CLEAR = new Vector4f(-Float.MAX_VALUE, 0.0F, 0.0F, 0.0F);
    private static final Vector4fc OIT_ZERO_CLEAR = new Vector4f(0.0F, 0.0F, 0.0F, 0.0F);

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

    private final Map<GpuMaterialMode, RenderPipeline> culledPipelines = new EnumMap<>(GpuMaterialMode.class);
    private final Map<GpuMaterialMode, RenderPipeline> doubleSidedPipelines = new EnumMap<>(GpuMaterialMode.class);
    private volatile OitPipelineSet oitCulled;
    private volatile OitPipelineSet oitDoubleSided;
    private volatile boolean pipelinesRegistered;

    private static final int PALETTE_RING_SIZE = 4;
    private static final long MIN_PALETTE_BUFFER_BYTES = 4096L;

    private final Map<MeshCacheKey, UploadedMesh> uploadedMeshes = new ConcurrentHashMap<>();
    private final GpuBuffer[] bonePaletteRing = new GpuBuffer[PALETTE_RING_SIZE];
    private int bonePaletteRingCursor;
    private final GpuBuffer[] indirectCommandRing = new GpuBuffer[PALETTE_RING_SIZE];
    private int indirectCommandRingCursor;
    private UploadedMergedGeometry uploadedMergedGeometry;
    private OitTargetBundle oitTargets;

    private RenderpearlGpuModelBackend() {
    }

    public static synchronized void registerPipelines(Consumer<RenderPipeline> registerPipeline,
                                                      Consumer<OitPipelineSet> registerOitSet) {
        if (INSTANCE.pipelinesRegistered) {
            return;
        }
        INSTANCE.buildAndRegister(registerPipeline, registerOitSet);
        INSTANCE.pipelinesRegistered = true;
        GpuInstanceBatcher.installBackend(INSTANCE);
    }

    private void buildAndRegister(Consumer<RenderPipeline> registerPipeline,
                                  Consumer<OitPipelineSet> registerOitSet) {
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

        OitPipelineSet oitCull = buildOitSet("gpu_model_oit_cull", RenderPipelines.OIT_ENTITY_CULL, true);
        OitPipelineSet oitNoCull = buildOitSet("gpu_model_oit_nocull", RenderPipelines.OIT_ENTITY, false);
        registerOitSet.accept(oitCull);
        registerOitSet.accept(oitNoCull);
        this.oitCulled = oitCull;
        this.oitDoubleSided = oitNoCull;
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

    private OitPipelineSet buildOitSet(String prefix, OitPipelineSet templateSet, boolean cull) {
        RenderPipeline depthBounds = buildOitStage(prefix + "_depth_bounds",
                templateSet.depthBoundsPipeline(), RenderPipelines.OIT_DEPTH_BOUNDS_SNIPPET, cull);
        RenderPipeline transmittance = buildOitStage(prefix + "_transmittance",
                templateSet.transmittancePipeline(), RenderPipelines.OIT_TRANSMITTANCE_SNIPPET, cull);
        RenderPipeline accumulate = buildOitStage(prefix + "_accumulate",
                templateSet.accumulatePipeline(), RenderPipelines.OIT_ACCUMULATE_SNIPPET, cull);
        return new OitPipelineSet(depthBounds, transmittance, accumulate);
    }

    private RenderPipeline buildOitStage(String name, RenderPipeline templateStage,
                                         RenderPipeline.Snippet stageSnippet, boolean cull) {
        RenderPipeline.Builder builder = RenderPipeline.builder(stageSnippet)
                .withLocation(BedrockParticles.asResource("pipeline/" + name))
                .withVertexShader(VERTEX_SHADER)
                .withFragmentShader(ENTITY_FRAG_SHADER)
                .withVertexBinding(0, VERTEX_FORMAT)
                .withVertexBinding(1, INSTANCE_FORMAT)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(cull);
        for (BindGroupLayout layout : templateStage.getBindGroupLayouts()) {
            builder.withBindGroupLayout(layout);
        }
        builder.withBindGroupLayout(BONE_PALETTE_LAYOUT);
        if (!cull) {
            builder.withShaderDefine("PER_FACE_LIGHTING");
        }
        return builder.build();
    }

    public OitPipelineSet oitPipelineSet(boolean doubleSided) {
        return doubleSided ? oitDoubleSided : oitCulled;
    }

    public RenderPipeline oitPipeline(boolean doubleSided, OitStage stage) {
        OitPipelineSet set = oitPipelineSet(doubleSided);
        return set == null ? null : set.getPipeline(stage);
    }

    @Override
    public String backendName() {
        return "Renderpearl-26.3";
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
        return oitCulled != null && oitDoubleSided != null;
    }

    @Override
    public boolean supportsIndirectMultiDraw() {
        return isAvailable();
    }

    @Override
    public boolean drawIndirectMultiBatch(PersistentGeometryBuffer.MergedBuffers mergedGeometry,
                                          GpuInstanceCompactor.CompactedDrawPayload payload,
                                          GpuInstanceCompactor.PipelineDrawGroup drawGroup,
                                          ByteBuffer bonePaletteBuffer) {
        if (!isAvailable() || mergedGeometry == null || payload == null || drawGroup == null
                || drawGroup.commandCount() <= 0 || drawGroup.instanceCount() <= 0) {
            return false;
        }
        GpuMaterialMode mode = drawGroup.pipelineGroup().materialMode();
        if (mode == GpuMaterialMode.OIT_TRANSLUCENT) {
            return false; // Let caller route OIT batches through dedicated 4-stage Wavelet OIT path
        }
        RenderPipeline pipeline = (drawGroup.pipelineGroup().doubleSided() ? doubleSidedPipelines : culledPipelines).get(mode);
        if (pipeline == null) {
            return false;
        }
        CompiledRenderPipeline compiled = RenderSystem.getCompiledPipelineNullable(pipeline);
        if (compiled == null) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        RenderTarget target = mc.gameRenderer.mainRenderTarget();
        if (target == null || target.getColorTextureView() == null || target.getDepthTextureView() == null) {
            return false;
        }
        Identifier texId = Identifier.tryParse(drawGroup.pipelineGroup().textureId());
        if (texId == null) {
            return false;
        }
        AbstractTexture texture = mc.getTextureManager().getTexture(texId);
        if (texture == null || texture.getTextureView() == null) {
            return false;
        }

        GpuDevice device = RenderSystem.getDevice();
        UploadedMergedGeometry uploaded = getOrUploadMergedGeometry(device, mergedGeometry);
        if (uploaded == null || uploaded.vertexBuffer.isClosed() || uploaded.indexBuffer.isClosed()) {
            return false;
        }

        ByteBuffer instanceSliceBytes = payload.instanceByteBuffer().duplicate();
        int cmdOffsetBytes = drawGroup.commandOffset() * IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES;
        int cmdSizeBytes = drawGroup.commandCount() * IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES;
        ByteBuffer indirectAll = payload.indirectCommandBytes().duplicate();
        if (cmdOffsetBytes + cmdSizeBytes > indirectAll.limit()) {
            return false;
        }
        indirectAll.position(cmdOffsetBytes);
        indirectAll.limit(cmdOffsetBytes + cmdSizeBytes);
        ByteBuffer indirectBytes = ByteBuffer.allocateDirect(cmdSizeBytes).order(ByteOrder.nativeOrder());
        indirectBytes.put(indirectAll);
        indirectBytes.flip();

        ByteBuffer paletteSlice = bonePaletteBuffer != null ? bonePaletteBuffer.duplicate() : identityPalette();

        try {
            CommandEncoder encoder = device.createCommandEncoder();
            GpuBufferSlice instanceGpu = encoder.transientMemory()
                    .uploadGpu(instanceSliceBytes, 16L, GpuBuffer.USAGE_VERTEX);
            GpuBufferSlice indirectGpu = uploadIndirectCommands(device, encoder, indirectBytes);
            GpuBufferSlice paletteGpu = uploadBonePalette(device, encoder, paletteSlice);
            GpuBufferSlice dynamicTransform = RenderSystem.getDynamicUniforms()
                    .writeTransform(RenderSystem.getModelViewMatrixCopy());

            GpuTextureView overlayView = mc.gameRenderer.overlayTexture().getTextureView();
            GpuTextureView lightmapView = mc.gameRenderer.lightmap();
            GpuSampler linearClamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            GpuSampler nearestClamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

            try (RenderPass pass = encoder.createRenderPass(
                    () -> "kbr_gpu_indirect_" + mode.name().toLowerCase(java.util.Locale.ROOT),
                    target.getColorTextureView(), Optional.empty(),
                    target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(compiled);
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", dynamicTransform);
                pass.setUniform("Sampler0", texture.getTextureView(), texture.getSampler());
                if (mode != GpuMaterialMode.EMISSIVE) {
                    if (overlayView != null) {
                        pass.setUniform("Sampler1", overlayView, nearestClamp);
                    }
                    if (lightmapView != null) {
                        pass.setUniform("Sampler2", lightmapView, linearClamp);
                    }
                }
                pass.setUniform("BonePalette", paletteGpu);
                pass.setVertexBuffer(0, uploaded.vertexBuffer.slice());
                pass.setVertexBuffer(1, instanceGpu);
                pass.setIndexBuffer(uploaded.indexBuffer, IndexType.INT);
                pass.drawIndexedIndirect(indirectGpu, drawGroup.commandCount());
            }
            return true;
        } catch (RuntimeException exception) {
            Constants.LOG.warn("Renderpearl Indirect Multi-Draw fell back to per-batch instancing: {}", exception.getMessage());
            return false;
        }
    }

    @Override
    public boolean drawInstancedBatch(InstancedBatchKey key, SkinnedMeshData mesh,
                                      List<InstanceData> instances, ByteBuffer bonePaletteBuffer) {
        if (!isAvailable() || instances.isEmpty() || mesh.indexCount() == 0) {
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
            GpuBufferSlice instanceGpu = encoder.transientMemory()
                    .uploadGpu(instanceBytes, 16L, GpuBuffer.USAGE_VERTEX);
            GpuBufferSlice paletteGpu = uploadBonePalette(device, encoder, paletteSlice);
            GpuBufferSlice dynamicTransform = RenderSystem.getDynamicUniforms()
                    .writeTransform(RenderSystem.getModelViewMatrixCopy());

            GpuTextureView overlayView = mc.gameRenderer.overlayTexture().getTextureView();
            GpuTextureView lightmapView = mc.gameRenderer.lightmap();
            GpuSampler linearClamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            GpuSampler nearestClamp = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

            if (key.materialMode() == GpuMaterialMode.OIT_TRANSLUCENT) {
                return drawWaveletOitBatch(
                        key, device, encoder, target, texture, uploaded, instances.size(),
                        instanceGpu, paletteGpu, dynamicTransform,
                        overlayView, lightmapView, linearClamp, nearestClamp);
            }

            RenderPipeline pipeline = (key.doubleSided() ? doubleSidedPipelines : culledPipelines).get(key.materialMode());
            if (pipeline == null) {
                return false;
            }
            CompiledRenderPipeline compiled = RenderSystem.getCompiledPipelineNullable(pipeline);
            if (compiled == null) {
                return false;
            }

            try (RenderPass pass = encoder.createRenderPass(
                    () -> "kbr_gpu_instanced_" + key.meshId(),
                    target.getColorTextureView(), Optional.empty(),
                    target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(compiled);
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", dynamicTransform);
                pass.setUniform("Sampler0", texture.getTextureView(), texture.getSampler());
                if (key.materialMode() != GpuMaterialMode.EMISSIVE) {
                    if (overlayView != null) {
                        pass.setUniform("Sampler1", overlayView, nearestClamp);
                    }
                    if (lightmapView != null) {
                        pass.setUniform("Sampler2", lightmapView, linearClamp);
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
            Constants.LOG.warn("Renderpearl GPU instanced batch '{}' fell back to CPU: {}", key.meshId(), exception.getMessage());
            return false;
        }
    }

    private boolean drawWaveletOitBatch(InstancedBatchKey key, GpuDevice device, CommandEncoder encoder,
                                        RenderTarget mainTarget, AbstractTexture texture, UploadedMesh uploaded,
                                        int instanceCount, GpuBufferSlice instanceGpu, GpuBufferSlice paletteGpu,
                                        GpuBufferSlice dynamicTransform, GpuTextureView overlayView,
                                        GpuTextureView lightmapView, GpuSampler linearClamp, GpuSampler nearestClamp) {
        OitPipelineSet oitSet = oitPipelineSet(key.doubleSided());
        if (oitSet == null) {
            return false;
        }
        CompiledRenderPipeline depthBoundsCompiled = RenderSystem.getCompiledPipelineNullable(oitSet.depthBoundsPipeline());
        CompiledRenderPipeline transmittanceCompiled = RenderSystem.getCompiledPipelineNullable(oitSet.transmittancePipeline());
        CompiledRenderPipeline accumulateCompiled = RenderSystem.getCompiledPipelineNullable(oitSet.accumulatePipeline());
        CompiledRenderPipeline compositeCompiled = RenderSystem.getCompiledPipelineNullable(RenderPipelines.OIT_COMPOSITE);
        if (depthBoundsCompiled == null || transmittanceCompiled == null
                || accumulateCompiled == null || compositeCompiled == null) {
            return false;
        }

        int width = mainTarget.width;
        int height = mainTarget.height;
        if (width <= 0 || height <= 0) {
            return false;
        }
        OitTargetBundle bundle = ensureOitTargets(device, width, height);

        encoder.clearColorTexture(bundle.depthBoundsTexture, OIT_DEPTH_BOUNDS_CLEAR);
        for (GpuTexture transTex : bundle.transmittanceTextures) {
            encoder.clearColorTexture(transTex, OIT_ZERO_CLEAR);
        }
        encoder.clearColorTexture(bundle.accumulateTexture, OIT_ZERO_CLEAR);

        OitRenderPassProvider.Parameters params = new OitRenderPassProvider.Parameters(
                bundle.depthBoundsView,
                bundle.transmittanceViews,
                bundle.accumulateView,
                mainTarget.getDepthTextureView());

        executeOitStage(OitStage.DEPTH_BOUNDS, key, params, depthBoundsCompiled,
                texture, uploaded, instanceCount, instanceGpu, paletteGpu, dynamicTransform,
                null, null, linearClamp, nearestClamp);

        executeOitStage(OitStage.TRANSMITTANCE, key, params, transmittanceCompiled,
                texture, uploaded, instanceCount, instanceGpu, paletteGpu, dynamicTransform,
                null, null, linearClamp, nearestClamp);

        executeOitStage(OitStage.ACCUMULATE, key, params, accumulateCompiled,
                texture, uploaded, instanceCount, instanceGpu, paletteGpu, dynamicTransform,
                overlayView, lightmapView, linearClamp, nearestClamp);

        try (RenderPass compositePass = encoder.createRenderPass(
                () -> "kbr_gpu_oit_composite_" + key.meshId(),
                mainTarget.getColorTextureView(), Optional.empty(),
                mainTarget.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(compositePass);
            compositePass.setUniform("Sampler0", bundle.accumulateView, nearestClamp);
            for (int i = 0; i < bundle.transmittanceViews.length; i++) {
                compositePass.setUniform("Coeff" + i, bundle.transmittanceViews[i], nearestClamp);
            }
            compositePass.setUniform("DepthBoundsSampler", bundle.depthBoundsView, nearestClamp);
            compositePass.setPipeline(compositeCompiled);
            compositePass.draw(3, 1, 0, 0);
        }
        return true;
    }

    private static void executeOitStage(OitStage stage, InstancedBatchKey key, OitRenderPassProvider.Parameters params,
                                        CompiledRenderPipeline compiledStage, AbstractTexture texture,
                                        UploadedMesh uploaded, int instanceCount, GpuBufferSlice instanceGpu,
                                        GpuBufferSlice paletteGpu, GpuBufferSlice dynamicTransform,
                                        GpuTextureView overlayView, GpuTextureView lightmapView,
                                        GpuSampler linearClamp, GpuSampler nearestClamp) {
        try (RenderPass pass = OitRenderPassProvider.createRenderPass(
                stage, () -> "kbr_gpu_oit_" + stage.name().toLowerCase(java.util.Locale.ROOT) + "_" + key.meshId(),
                params)) {
            pass.setPipeline(compiledStage);
            pass.setUniform("DynamicTransforms", dynamicTransform);
            pass.setUniform("Sampler0", texture.getTextureView(), texture.getSampler());
            if (stage == OitStage.ACCUMULATE) {
                if (overlayView != null) {
                    pass.setUniform("Sampler1", overlayView, nearestClamp);
                }
                if (lightmapView != null) {
                    pass.setUniform("Sampler2", lightmapView, linearClamp);
                }
            }
            pass.setUniform("BonePalette", paletteGpu);
            pass.setVertexBuffer(0, uploaded.vertexBuffer.slice());
            pass.setVertexBuffer(1, instanceGpu);
            pass.setIndexBuffer(uploaded.indexBuffer, IndexType.INT);
            pass.drawIndexed(uploaded.indexCount, instanceCount, 0, 0, 0);
        }
    }

    private OitTargetBundle ensureOitTargets(GpuDevice device, int width, int height) {
        OitTargetBundle current = this.oitTargets;
        if (current != null && current.matches(width, height)) {
            return current;
        }
        if (current != null) {
            OitTargetBundle stale = current;
            GpuResourceLifecycle.global().deferRelease("renderpearl_oit_targets", stale.gpuBytes, stale::close);
        }
        int usage = GpuTexture.USAGE_RENDER_ATTACHMENT
                | GpuTexture.USAGE_TEXTURE_BINDING
                | GpuTexture.USAGE_COPY_DST
                | GpuTexture.USAGE_COPY_SRC;
        GpuTexture depthBounds = device.createTexture("kbr_gpu_oit_depth_bounds", usage, GpuFormat.RGBA32_FLOAT, width, height, 1, 1);
        GpuTextureView depthBoundsView = device.createTextureView(depthBounds);

        int coeffTargets = LevelRenderer.OIT_TRANSMITTANCE_TARGET_COUNT;
        GpuTexture[] transTex = new GpuTexture[coeffTargets];
        GpuTextureView[] transViews = new GpuTextureView[coeffTargets];
        for (int i = 0; i < coeffTargets; i++) {
            transTex[i] = device.createTexture("kbr_gpu_oit_transmittance_" + i, usage, GpuFormat.RGBA16_FLOAT, width, height, 1, 1);
            transViews[i] = device.createTextureView(transTex[i]);
        }

        GpuTexture accumulate = device.createTexture("kbr_gpu_oit_accumulate", usage, GpuFormat.RGBA16_FLOAT, width, height, 1, 1);
        GpuTextureView accumulateView = device.createTextureView(accumulate);

        long gpuBytes = (long) width * height * (16L + (long) coeffTargets * 8L + 8L);
        OitTargetBundle created = new OitTargetBundle(width, height, gpuBytes, depthBounds, depthBoundsView,
                transTex, transViews, accumulate, accumulateView);
        GpuResourceLifecycle.global().recordAllocation(gpuBytes);
        this.oitTargets = created;
        return created;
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
            GpuResourceLifecycle.global().deferRelease("renderpearl_mesh_" + mesh.meshId(),
                    previous.gpuBytes, previous::close);
        }
        return created;
    }

    private UploadedMergedGeometry getOrUploadMergedGeometry(GpuDevice device,
                                                             PersistentGeometryBuffer.MergedBuffers merged) {
        UploadedMergedGeometry current = this.uploadedMergedGeometry;
        if (current != null && current.generation == merged.generation()
                && !current.vertexBuffer.isClosed() && !current.indexBuffer.isClosed()) {
            return current;
        }
        GpuBuffer vb = device.createBuffer(() -> "kbr_merged_vb_g" + merged.generation(),
                GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, merged.vertexBuffer().duplicate());
        GpuBuffer ib = device.createBuffer(() -> "kbr_merged_ib_g" + merged.generation(),
                GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, merged.indexBuffer().duplicate());
        long gpuBytes = vb.size() + ib.size();
        UploadedMergedGeometry created = new UploadedMergedGeometry(merged.generation(), vb, ib, gpuBytes);
        GpuResourceLifecycle.global().recordAllocation(gpuBytes);
        this.uploadedMergedGeometry = created;
        if (current != null) {
            UploadedMergedGeometry stale = current;
            GpuResourceLifecycle.global().deferRelease("renderpearl_merged_geo_g" + stale.generation,
                    stale.gpuBytes, stale::close);
        }
        return created;
    }

    private GpuBufferSlice uploadIndirectCommands(GpuDevice device, CommandEncoder encoder, ByteBuffer commands) {
        int requiredBytes = Math.max(IndirectDrawCommandBuffer.COMMAND_STRIDE_BYTES, commands.remaining());
        int slot = indirectCommandRingCursor;
        indirectCommandRingCursor = (indirectCommandRingCursor + 1) % PALETTE_RING_SIZE;

        GpuBuffer target = indirectCommandRing[slot];
        if (target == null || target.isClosed() || target.size() < requiredBytes) {
            if (target != null && !target.isClosed()) {
                GpuBuffer stale = target;
                GpuResourceLifecycle.global().deferRelease("renderpearl_indirect_cmd_" + slot, stale.size(), stale::close);
            }
            long capacity = 1024L;
            while (capacity < requiredBytes) {
                capacity <<= 1;
            }
            final int labelSlot = slot;
            target = device.createBuffer(
                    () -> "kbr_gpu_indirect_cmd_" + labelSlot,
                    GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_COPY_DST,
                    capacity);
            GpuResourceLifecycle.global().recordAllocation(target.size());
            indirectCommandRing[slot] = target;
        }
        GpuBufferSlice slice = target.slice(0L, requiredBytes);
        encoder.writeToBuffer(slice, commands);
        return slice;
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
        for (int i = 0; i < indirectCommandRing.length; i++) {
            GpuBuffer buf = indirectCommandRing[i];
            if (buf != null) {
                if (!buf.isClosed()) {
                    long bytes = buf.size();
                    buf.close();
                    GpuResourceLifecycle.global().recordImmediateRelease(bytes);
                }
                indirectCommandRing[i] = null;
            }
        }
        indirectCommandRingCursor = 0;
        if (uploadedMergedGeometry != null) {
            uploadedMergedGeometry.close();
            GpuResourceLifecycle.global().recordImmediateRelease(uploadedMergedGeometry.gpuBytes);
            uploadedMergedGeometry = null;
        }
        if (oitTargets != null) {
            oitTargets.close();
            GpuResourceLifecycle.global().recordImmediateRelease(oitTargets.gpuBytes);
            oitTargets = null;
        }
    }

    private static ByteBuffer identityPalette() {
        ByteBuffer buf = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder());
        buf.putFloat(1).putFloat(0).putFloat(0).putFloat(0);
        buf.putFloat(0).putFloat(1).putFloat(0).putFloat(0);
        buf.putFloat(0).putFloat(0).putFloat(1).putFloat(0);
        buf.flip();
        return buf;
    }

    private record MeshCacheKey(String meshId, long generation) {
    }

    private record UploadedMesh(GpuBuffer vertexBuffer, GpuBuffer indexBuffer, int indexCount, long gpuBytes) {
        void close() {
            if (!vertexBuffer.isClosed()) vertexBuffer.close();
            if (!indexBuffer.isClosed()) indexBuffer.close();
        }
    }

    private record UploadedMergedGeometry(long generation, GpuBuffer vertexBuffer, GpuBuffer indexBuffer, long gpuBytes) {
        void close() {
            if (!vertexBuffer.isClosed()) vertexBuffer.close();
            if (!indexBuffer.isClosed()) indexBuffer.close();
        }
    }

    private static final class OitTargetBundle {
        final int width;
        final int height;
        final long gpuBytes;
        final GpuTexture depthBoundsTexture;
        final GpuTextureView depthBoundsView;
        final GpuTexture[] transmittanceTextures;
        final GpuTextureView[] transmittanceViews;
        final GpuTexture accumulateTexture;
        final GpuTextureView accumulateView;

        OitTargetBundle(int width, int height, long gpuBytes,
                        GpuTexture depthBoundsTexture, GpuTextureView depthBoundsView,
                        GpuTexture[] transmittanceTextures, GpuTextureView[] transmittanceViews,
                        GpuTexture accumulateTexture, GpuTextureView accumulateView) {
            this.width = width;
            this.height = height;
            this.gpuBytes = gpuBytes;
            this.depthBoundsTexture = depthBoundsTexture;
            this.depthBoundsView = depthBoundsView;
            this.transmittanceTextures = transmittanceTextures;
            this.transmittanceViews = transmittanceViews;
            this.accumulateTexture = accumulateTexture;
            this.accumulateView = accumulateView;
        }

        boolean matches(int w, int h) {
            if (width != w || height != h
                    || depthBoundsTexture.isClosed() || depthBoundsView.isClosed()
                    || accumulateTexture.isClosed() || accumulateView.isClosed()) {
                return false;
            }
            for (int i = 0; i < transmittanceTextures.length; i++) {
                if (transmittanceTextures[i].isClosed() || transmittanceViews[i].isClosed()) {
                    return false;
                }
            }
            return true;
        }

        void close() {
            if (!depthBoundsView.isClosed()) depthBoundsView.close();
            if (!depthBoundsTexture.isClosed()) depthBoundsTexture.close();
            for (int i = 0; i < transmittanceTextures.length; i++) {
                if (!transmittanceViews[i].isClosed()) transmittanceViews[i].close();
                if (!transmittanceTextures[i].isClosed()) transmittanceTextures[i].close();
            }
            if (!accumulateView.isClosed()) accumulateView.close();
            if (!accumulateTexture.isClosed()) accumulateTexture.close();
        }
    }
}
