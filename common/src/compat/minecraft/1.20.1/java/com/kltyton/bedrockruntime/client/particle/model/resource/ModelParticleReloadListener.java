package com.kltyton.bedrockruntime.client.particle.model.resource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.animation.graph.AnimationGraphAssetRegistry;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveResolver;
import com.kltyton.bedrockruntime.client.particle.model.internal.ModelParticlePrepared;
import com.kltyton.bedrockruntime.client.particle.model.runtime.ModelParticleTextures;
import com.kltyton.bedrockruntime.client.render.gpu.memory.GpuResourceLifecycle;
import com.kltyton.bedrockruntime.client.selection.service.BonePartSelectionClient;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;

/** 1.20.1 resource reload listener; JSON/texture/graph reads run off-thread, upload/publish on the game thread. */
public final class ModelParticleReloadListener implements PreparableReloadListener {
    public static final ModelParticleReloadListener INSTANCE = new ModelParticleReloadListener();

    private ModelParticleReloadListener() {
    }

    @Override
    public CompletableFuture<Void> reload(PreparationBarrier barrier, ResourceManager resources,
                                          ProfilerFiller preparationsProfiler, ProfilerFiller reloadProfiler,
                                          Executor backgroundExecutor, Executor gameExecutor) {
        TextureAtlas atlas = ModelParticleTextures.createAtlas();
        int maxMipLevel = ModelParticleTextures.maxMipLevel();
        CompletableFuture<Map<String, String>> graphsFuture = CompletableFuture
                .supplyAsync(() -> loadAnimationGraphs(resources), backgroundExecutor);
        CompletableFuture<ReloadData> data = CompletableFuture
                .supplyAsync(() -> ModelParticleLoader.prepare(resources), backgroundExecutor)
                .thenCompose(models -> ModelParticleTextures
                        .prepare(resources, models, atlas, maxMipLevel, backgroundExecutor)
                        .thenCombine(graphsFuture, (textures, graphs) -> new ReloadData(models, textures, graphs)));
        return data.thenCompose(barrier::wait)
                .thenAcceptAsync(reload -> {
                    ModelParticleTextures.apply(reload.textures());
                    ModelParticleLoader.apply(reload.models());
                    AnimationGraphAssetRegistry.replaceClientGraphs(reload.graphs());
                    BonePartSelectionClient.invalidateRenderCaptures();
                    PolyMeshEmissiveResolver.clearCache();
                    GpuResourceLifecycle.global().onResourceReload();
                }, gameExecutor);
    }

    private static Map<String, String> loadAnimationGraphs(ResourceManager resources) {
        Map<String, String> out = new LinkedHashMap<>();
        Map<ResourceLocation, Resource> found = resources.listResources("animation_graphs", id -> id.getPath().endsWith(".json"));
        for (Map.Entry<ResourceLocation, Resource> entry : found.entrySet()) {
            try (var stream = entry.getValue().open()) {
                out.put(entry.getKey().toString(), new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException exception) {
                Constants.LOG.error("Failed to read client animation graph {}: {}", entry.getKey(), exception.getMessage());
            }
        }
        return out;
    }

    private record ReloadData(ModelParticlePrepared models, ModelParticleTextures.Prepared textures,
                              Map<String, String> graphs) {
    }
}
