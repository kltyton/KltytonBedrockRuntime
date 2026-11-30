package com.kltyton.bedrockruntime.mixin.client.render;

import com.kltyton.bedrockruntime.client.socket.BoneSocketClientRenderer;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderBuffers;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Renders active Bone Socket ITEM and SUB_MODEL attachments right after world entities on MC 1.21.1.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererBoneSocketMixin {
    @Shadow
    @Final
    private RenderBuffers renderBuffers;

    @Inject(method = "renderLevel", at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;endLastBatch()V",
            ordinal = 0))
    private void kltyton_bedrock_runtime$renderBoneSocketAttachments(
            DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer,
            LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix, CallbackInfo ci) {
        if (camera != null) {
            BoneSocketClientRenderer.renderAll(new PoseStack(), camera.getPosition(), this.renderBuffers.bufferSource());
        }
    }
}
