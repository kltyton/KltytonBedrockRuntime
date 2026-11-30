package com.kltyton.bedrockruntime.mixin.client.render;

import com.kltyton.bedrockruntime.client.socket.BoneSocketClientRenderer;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Submits active Bone Socket ITEM and SUB_MODEL attachments alongside world entities on MC 26.x.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererBoneSocketMixin {
    @Inject(method = "submitEntities", at = @At("TAIL"))
    private void kltyton_bedrock_runtime$submitBoneSocketAttachments(
            PoseStack poseStack, LevelRenderState renderState, SubmitNodeCollector collector, CallbackInfo ci) {
        if (renderState != null && renderState.cameraRenderState != null) {
            BoneSocketClientRenderer.submitAll(poseStack, renderState.cameraRenderState.pos, collector);
        }
    }
}
