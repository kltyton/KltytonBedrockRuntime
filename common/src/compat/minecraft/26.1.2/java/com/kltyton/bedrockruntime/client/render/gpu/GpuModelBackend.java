package com.kltyton.bedrockruntime.client.render.gpu;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

/**
 * MC 26.1.2 OpenGL 3.3 Core GPU instancing & skinning installer.
 */
public final class GpuModelBackend {
    private static boolean installed;

    private GpuModelBackend() {
    }

    public static synchronized void install() {
        if (installed) {
            return;
        }
        installed = true;
        Gl33GpuModelBackend.install(
                RenderSystem::getModelViewMatrix,
                () -> Minecraft.getInstance().gameRenderer.getGameRenderState().levelRenderState.cameraRenderState.projectionMatrix,
                textureId -> {
                    Identifier id = Identifier.tryParse(textureId);
                    if (id == null) return 0;
                    AbstractTexture tex = Minecraft.getInstance().getTextureManager().getTexture(id);
                    if (tex == null || !(tex.getTexture() instanceof GlTexture glTex)) return 0;
                    return glTex.glId();
                });
    }
}
