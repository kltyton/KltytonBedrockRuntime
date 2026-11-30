package com.kltyton.bedrockruntime.server.pose;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Version-neutral trampoline for server-side authoritative sound/particle emission and datapack
 * Bedrock asset loading (isolating MC {@code Identifier} vs {@code ResourceLocation} differences).
 */
public final class ServerKeyframeEffectBridge {
    public interface Backend {
        void playSound(ServerLevel level, Entity source, String soundId, Vec3 position);

        void spawnParticle(ServerLevel level, Entity source, String particleId, Vec3 position);

        void reloadDatapackAssets(ResourceManager resourceManager);
    }

    private static volatile Backend backend;

    private ServerKeyframeEffectBridge() {
    }

    public static void install(Backend impl) {
        backend = impl;
    }

    public static void playSound(ServerLevel level, Entity source, String soundId, Vec3 position) {
        Backend impl = backend;
        if (impl != null && soundId != null && !soundId.isBlank()) {
            impl.playSound(level, source, soundId, position);
        }
    }

    public static void spawnParticle(ServerLevel level, Entity source, String particleId, Vec3 position) {
        Backend impl = backend;
        if (impl != null && particleId != null && !particleId.isBlank()) {
            impl.spawnParticle(level, source, particleId, position);
        }
    }

    public static void reloadDatapackAssets(ResourceManager resourceManager) {
        Backend impl = backend;
        if (impl != null && resourceManager != null) {
            impl.reloadDatapackAssets(resourceManager);
        }
    }
}
