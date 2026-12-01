package com.kltyton.bedrockruntime.server.pose;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.animation.graph.AnimationGraphAssetRegistry;
import com.kltyton.bedrockruntime.client.particle.runtime.MolangParticleOption;
import com.kltyton.bedrockruntime.model.registry.ServerBedrockAssetRegistry;

import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Legacy (1.20.1 / 1.21.1) server backend using {@link ResourceLocation} for authoritative
 * keyframe sound/particle dispatch and datapack Bedrock asset reloading.
 */
public final class ServerKeyframeEffectCompat implements ServerKeyframeEffectBridge.Backend {
    public static final ServerKeyframeEffectCompat INSTANCE = new ServerKeyframeEffectCompat();

    private ServerKeyframeEffectCompat() {
    }

    public static void install() {
        ServerKeyframeEffectBridge.install(INSTANCE);
    }

    @Override
    public void playSound(ServerLevel level, Entity source, String soundId, Vec3 position) {
        ResourceLocation id = ResourceLocation.tryParse(soundId);
        if (id == null) {
            return;
        }
        SoundEvent sound = BuiltInRegistries.SOUND_EVENT.getOptional(id)
                .orElseGet(() -> SoundEvent.createVariableRangeEvent(id));
        level.playSound(null, position.x, position.y, position.z, sound, SoundSource.HOSTILE, 1.0F, 1.0F);
    }

    @Override
    public void spawnParticle(ServerLevel level, Entity source, String particleId, Vec3 position) {
        ResourceLocation id = ResourceLocation.tryParse(particleId);
        if (id == null) {
            return;
        }
        ParticleType<?> registered = BuiltInRegistries.PARTICLE_TYPE.getOptional(id).orElse(null);
        if (registered instanceof SimpleParticleType simple) {
            level.sendParticles(simple, position.x, position.y, position.z, 1, 0.0, 0.0, 0.0, 0.0);
            return;
        }
        level.sendParticles(new MolangParticleOption(id), position.x, position.y, position.z, 1, 0.0, 0.0, 0.0, 0.0);
    }

    @Override
    public void reloadDatapackAssets(ResourceManager resourceManager) {
        Map<String, String> geoJson = new LinkedHashMap<>();
        Map<String, String> animJson = new LinkedHashMap<>();
        Map<String, String> graphJson = new LinkedHashMap<>();
        loadDirectory(resourceManager, "geo", ".json", geoJson);
        loadDirectory(resourceManager, "animations", ".json", animJson);
        loadDirectory(resourceManager, "animation_graphs", ".json", graphJson);
        ServerBedrockAssetRegistry.replaceDatapackAssets(geoJson, animJson);
        AnimationGraphAssetRegistry.replaceServerGraphs(graphJson);
        SharedPoseCache.global().clear();
    }

    private static void loadDirectory(ResourceManager resourceManager, String dir, String suffix, Map<String, String> out) {
        Map<ResourceLocation, Resource> resources = resourceManager.listResources(dir, id -> id.getPath().endsWith(suffix));
        for (Map.Entry<ResourceLocation, Resource> entry : resources.entrySet()) {
            try (var stream = entry.getValue().open()) {
                out.put(entry.getKey().toString(), new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException exception) {
                Constants.LOG.error("Failed to read datapack Bedrock asset {}: {}", entry.getKey(), exception.getMessage());
            }
        }
    }
}
