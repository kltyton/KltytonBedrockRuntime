package com.kltyton.bedrockruntime.mixin.client.geckolib;

import java.util.Optional;

import com.geckolib.renderer.base.GeoRenderState;
import com.geckolib.renderer.base.GeoRendererInternals;
import com.geckolib.renderer.base.RenderPassInfo;
import com.kltyton.bedrockruntime.client.compat.geckolib.model.EnhancedBakedGeoModel;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveResolver;
import com.kltyton.bedrockruntime.model.resource.EnhancedModelData;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Automatically submits an optional fullbright emissive overlay pass ({@code _e.png} sibling or
 * explicit {@code kltyton_bedrock_runtime.emissive_texture}) for GeckoLib 5 {@code poly_mesh}
 * items, entities, blocks, and armor.
 */
@Mixin(value = GeoRendererInternals.class, remap = false)
public interface GeckoPolyMeshEmissiveMixin {
    @Inject(method = "applyRenderLayers", at = @At("TAIL"))
    private <R extends GeoRenderState> void kltyton_bedrock_runtime$submitPolyMeshEmissive(
            RenderPassInfo<R> renderPassInfo, SubmitNodeCollector renderTasks, CallbackInfo callback) {
        if (renderPassInfo == null || renderTasks == null || !renderPassInfo.willRender()) {
            return;
        }
        if (!(renderPassInfo.model() instanceof EnhancedBakedGeoModel enhanced)) {
            return;
        }
        EnhancedModelData data = enhanced.extension();
        if (data.meshes().isEmpty()) {
            return;
        }
        Identifier baseTexture = renderPassInfo.renderer().getTextureLocation(renderPassInfo.renderState());
        if (baseTexture == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ResourceManager resourceManager = mc == null ? null : mc.getResourceManager();
        if (resourceManager == null) {
            return;
        }
        Optional<String> emissiveStr = PolyMeshEmissiveResolver.resolve(
                baseTexture.toString(),
                data.emissive(),
                candidate -> {
                    Identifier parsed = Identifier.tryParse(candidate);
                    return parsed != null && resourceManager.getResource(parsed).isPresent();
                });
        if (emissiveStr.isEmpty()) {
            return;
        }
        Identifier emissiveId = Identifier.tryParse(emissiveStr.get());
        if (emissiveId == null) {
            return;
        }
        RenderType emissiveType = data.emissive().blend() == EnhancedModelData.EmissiveBlend.TRANSLUCENT
                ? RenderTypes.entityTranslucentEmissive(emissiveId)
                : RenderTypes.eyes(emissiveId);
        int renderColor = renderPassInfo.renderColor();
        int fullBrightLight = 0x00F000F0;
        renderTasks.submitCustomGeometry(renderPassInfo.poseStack(), emissiveType, (pose, consumer) -> {
            PoseStack poseStack = renderPassInfo.poseStack();
            poseStack.pushPose();
            poseStack.last().set(pose);
            try {
                renderPassInfo.renderPosed(() -> enhanced.renderEmissivePolyMeshes(
                        renderPassInfo, consumer, fullBrightLight, OverlayTexture.NO_OVERLAY, renderColor));
            } finally {
                poseStack.popPose();
            }
        });
    }
}
