package com.kltyton.bedrockruntime.mixin.client.geckolib;

import com.kltyton.bedrockruntime.client.compat.geckolib.optimization.GeometryRenderScope;
import com.kltyton.bedrockruntime.client.compat.geckolib.render.GeckoGeometryHooks;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveRecorder;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.core.animatable.GeoAnimatable;
import software.bernie.geckolib.renderer.GeoRenderer;

/**
 * Minimal bridge for GeckoLib 4: emit the optional authored poly_mesh immediately after the
 * renderer's normal cubes for the same bone, using the same pose, vertex consumer and material pass,
 * and flush optional {@code _e.png} fullbright emissive overlays after the primary pass.
 */
@Mixin(value = GeoRenderer.class, remap = false)
public interface GeckoMeshRenderMixin {
    @Inject(method = "actuallyRender", at = @At("HEAD"))
    private <T extends GeoAnimatable> void kltyton_bedrock_runtime$beginEmissivePass(
            PoseStack poseStack, T animatable, BakedGeoModel model, RenderType renderType,
            MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
            float partialTick, int packedLight, int packedOverlay,
            float red, float green, float blue, float alpha, CallbackInfo callback,
            @Share("emissiveFrame") LocalRef<PolyMeshEmissiveRecorder.Frame> frameRef) {
        frameRef.set(GeckoGeometryHooks.beginEmissivePass((GeoRenderer<?>) (Object) this, animatable, model, isReRender));
    }

    @Inject(method = "actuallyRender", at = @At("RETURN"))
    private <T extends GeoAnimatable> void kltyton_bedrock_runtime$finishEmissivePass(
            PoseStack poseStack, T animatable, BakedGeoModel model, RenderType renderType,
            MultiBufferSource bufferSource, VertexConsumer buffer, boolean isReRender,
            float partialTick, int packedLight, int packedOverlay,
            float red, float green, float blue, float alpha, CallbackInfo callback,
            @Share("emissiveFrame") LocalRef<PolyMeshEmissiveRecorder.Frame> frameRef) {
        GeckoGeometryHooks.finishEmissivePass(frameRef.get(), bufferSource);
    }
    @WrapOperation(method = "renderRecursively", at = @At(value = "INVOKE",
            target = "Lsoftware/bernie/geckolib/renderer/GeoRenderer;renderCubesOfBone"))
    private void kltyton_bedrock_runtime$scopeGeometry(GeoRenderer<?> renderer, PoseStack pose, GeoBone bone, VertexConsumer buffer,
                                            int light, int overlay, float red, float green, float blue, float alpha,
                                            Operation<Void> original, @Local(argsOnly = true) boolean isReRender) {
        boolean previous = GeometryRenderScope.enter(!isReRender);
        try {
            original.call(renderer, pose, bone, buffer, light, overlay, red, green, blue, alpha);
        } finally {
            GeometryRenderScope.exit(previous);
        }
    }

    @Inject(method = "renderCubesOfBone", at = @At("HEAD"), cancellable = true)
    private void kltyton_bedrock_runtime$renderCompiledGeometry(PoseStack poseStack, GeoBone bone, VertexConsumer buffer,
                                                     int light, int overlay, float red, float green, float blue,
                                                     float alpha, CallbackInfo callback) {
        if (GeckoGeometryHooks.intercept(poseStack, bone, buffer, light, overlay, red, green, blue, alpha)) {
            callback.cancel();
        }
    }

    @Inject(method = "renderCubesOfBone", at = @At("TAIL"))
    private void kltyton_bedrock_runtime$renderPolyMesh(PoseStack poseStack, GeoBone bone, VertexConsumer buffer,
                                              int packedLight, int packedOverlay,
                                              float red, float green, float blue, float alpha,
                                              CallbackInfo callback) {
        GeckoGeometryHooks.emit(poseStack, bone, buffer, packedLight, packedOverlay, red, green, blue, alpha);
    }
}
