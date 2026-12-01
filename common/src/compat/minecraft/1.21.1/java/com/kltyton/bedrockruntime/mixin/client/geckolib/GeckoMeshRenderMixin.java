package com.kltyton.bedrockruntime.mixin.client.geckolib;

import com.kltyton.bedrockruntime.client.compat.geckolib.model.MeshGeoBone;
import com.kltyton.bedrockruntime.client.model.mesh.MeshVertexEmitter;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveRecorder;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveResolver;
import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;
import com.kltyton.bedrockruntime.model.resource.EnhancedModelData;
import com.kltyton.bedrockruntime.client.compat.geckolib.optimization.GL4CompiledGeometry;
import com.kltyton.bedrockruntime.client.compat.geckolib.optimization.GeometryRenderScope;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import software.bernie.geckolib.animatable.GeoAnimatable;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.renderer.GeoRenderer;

import java.util.Optional;

/**
 * Minimal bridge for GeckoLib 4 (1.21.1): emit authored poly_mesh immediately after normal cubes
 * and flush optional {@code _e.png} fullbright emissive overlays after the primary pass.
 */
@Mixin(value = GeoRenderer.class, remap = false)
public interface GeckoMeshRenderMixin {
    @SuppressWarnings("unchecked")
    @Inject(method = "actuallyRender", at = @At("HEAD"))
    private <T extends GeoAnimatable> void kltyton_bedrock_runtime$beginEmissivePass(
            PoseStack poseStack, T animatable, BakedGeoModel model, RenderType renderType,
            MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
            float partialTick, int packedLight, int packedOverlay, int colour, CallbackInfo callback,
            @Share("emissiveFrame") LocalRef<PolyMeshEmissiveRecorder.Frame> frameRef) {
        if (isReRender || animatable == null || model == null) {
            frameRef.set(null);
            return;
        }
        EnhancedModelData data = MeshGeoBone.modelData(model);
        if (data == null || data.meshes().isEmpty()) {
            frameRef.set(null);
            return;
        }
        ResourceLocation baseTexture = ((GeoRenderer<T>) (Object) this).getTextureLocation(animatable);
        Minecraft mc = Minecraft.getInstance();
        ResourceManager resourceManager = mc == null ? null : mc.getResourceManager();
        if (baseTexture == null || resourceManager == null) {
            frameRef.set(null);
            return;
        }
        Optional<String> emissive = PolyMeshEmissiveResolver.resolve(
                baseTexture.toString(),
                data.emissive(),
                candidate -> {
                    ResourceLocation parsed = ResourceLocation.tryParse(candidate);
                    return parsed != null && resourceManager.getResource(parsed).isPresent();
                });
        if (emissive.isEmpty()) {
            frameRef.set(null);
            return;
        }
        boolean translucent = data.emissive().blend() == EnhancedModelData.EmissiveBlend.TRANSLUCENT;
        frameRef.set(PolyMeshEmissiveRecorder.push(emissive.get(), translucent));
    }

    @Inject(method = "actuallyRender", at = @At("RETURN"))
    private <T extends GeoAnimatable> void kltyton_bedrock_runtime$finishEmissivePass(
            PoseStack poseStack, T animatable, BakedGeoModel model, RenderType renderType,
            MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
            float partialTick, int packedLight, int packedOverlay, int colour, CallbackInfo callback,
            @Share("emissiveFrame") LocalRef<PolyMeshEmissiveRecorder.Frame> frameRef) {
        if (frameRef.get() == null) {
            return;
        }
        PolyMeshEmissiveRecorder.Frame frame = PolyMeshEmissiveRecorder.pop();
        if (frame == null || frame.isEmpty() || bufferSource == null) {
            return;
        }
        ResourceLocation emissiveId = ResourceLocation.tryParse(frame.emissiveTextureId());
        if (emissiveId == null) {
            return;
        }
        RenderType emissiveType = frame.translucentBlend()
                ? RenderType.entityTranslucentEmissive(emissiveId)
                : RenderType.eyes(emissiveId);
        VertexConsumer consumer = bufferSource.getBuffer(emissiveType);
        for (PolyMeshEmissiveRecorder.Entry entry : frame.entries()) {
            MeshVertexEmitter.emit(entry.mesh(), entry.pose(), entry.normal(), entry.color(),
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, entry.doubleSided(), consumer::addVertex);
        }
    }

    @WrapOperation(method = "renderRecursively", at = @At(value = "INVOKE",
            target = "Lsoftware/bernie/geckolib/renderer/GeoRenderer;renderCubesOfBone"))
    private void kltyton_bedrock_runtime$scopeGeometry(GeoRenderer<?> renderer, PoseStack pose, GeoBone bone, VertexConsumer buffer,
                                            int light, int overlay, int color, Operation<Void> original,
                                            @Local(argsOnly = true) boolean isReRender) {
        boolean previous = GeometryRenderScope.enter(!isReRender);
        try {
            original.call(renderer, pose, bone, buffer, light, overlay, color);
        } finally {
            GeometryRenderScope.exit(previous);
        }
    }

    @Inject(method = "renderCubesOfBone", at = @At("HEAD"), cancellable = true)
    private void kltyton_bedrock_runtime$renderCompiledGeometry(PoseStack poseStack, GeoBone bone, VertexConsumer buffer,
                                                     int light, int overlay, int color, CallbackInfo callback) {
        if (GeometryRenderScope.primary() && GL4CompiledGeometry.intercept(bone, poseStack, buffer, color, light, overlay)) {
            callback.cancel();
        }
    }

    @Inject(method = "renderCubesOfBone", at = @At("TAIL"))
    private void kltyton_bedrock_runtime$renderPolyMesh(PoseStack poseStack, GeoBone bone, VertexConsumer buffer,
                                              int packedLight, int packedOverlay, int colour,
                                              CallbackInfo callback) {
        TriangleMesh mesh = MeshGeoBone.mesh(bone);
        if (mesh == null || bone.isHidden()) {
            return;
        }
        boolean doubleSided = MeshGeoBone.doubleSided(bone);
        MeshVertexEmitter.emit(mesh, poseStack.last().pose(), poseStack.last().normal(), colour,
                packedLight, packedOverlay, doubleSided, buffer::addVertex);
        if (PolyMeshEmissiveRecorder.isRecording()) {
            PolyMeshEmissiveRecorder.record(poseStack.last().pose(), poseStack.last().normal(), mesh, doubleSided, colour);
        }
    }
}
