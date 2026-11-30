package com.kltyton.bedrockruntime.client.render.gpu;

import java.util.function.Consumer;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.oit.OitPipelineSet;

/**
 * MC 26.3 override shadowing the 26.2 Blaze3D {@code GpuModelBackend} and delegating to
 * {@link RenderpearlGpuModelBackend}.
 */
public final class GpuModelBackend {
    private GpuModelBackend() {
    }

    public static void registerPipelines(Consumer<RenderPipeline> registerPipeline,
                                         Consumer<OitPipelineSet> registerOitSet) {
        RenderpearlGpuModelBackend.registerPipelines(registerPipeline, registerOitSet);
    }
}
