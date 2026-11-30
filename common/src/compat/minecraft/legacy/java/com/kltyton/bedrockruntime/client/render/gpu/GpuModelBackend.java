package com.kltyton.bedrockruntime.client.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;

/**
 * Legacy (1.20.1 / 1.21.1) OpenGL 3.3 Core GPU instancing & skinning installer.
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
                RenderSystem::getProjectionMatrix,
                textureId -> {
                    ResourceLocation id = ResourceLocation.tryParse(textureId);
                    if (id == null) return 0;
                    AbstractTexture tex = Minecraft.getInstance().getTextureManager().getTexture(id);
                    return tex == null ? 0 : tex.getId();
                });
    }
}
