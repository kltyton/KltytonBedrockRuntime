package com.kltyton.bedrockruntime.api.bone.destruction;

import java.util.Objects;

import net.minecraft.world.phys.Vec3;

/**
 * Immutable state record describing a runtime-destroyed model part/bone (K30).
 */
public record DestructiblePartState(
        String boneName,
        long destroyedGameTime,
        Vec3 breakImpulse,
        boolean spawnDebris) {

    public DestructiblePartState {
        if (boneName == null || boneName.isBlank()) {
            throw new IllegalArgumentException("boneName must not be blank");
        }
        breakImpulse = breakImpulse == null ? Vec3.ZERO : breakImpulse;
    }
}
