package com.kltyton.bedrockruntime.api.ragdoll;

import java.util.Optional;

import com.kltyton.bedrockruntime.physics.ragdoll.RagdollXpbdSolver;
import com.kltyton.bedrockruntime.server.physics.ragdoll.ServerRagdollWorld;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * Public entrypoint for controlling optional entity Ragdolls, impulses, and per-level simulation budgets.
 */
public final class Ragdolls {
    private Ragdolls() {
    }

    public static void setMaxActivePerLevel(int maxActive) {
        ServerRagdollWorld.setMaxActivePerLevel(maxActive);
    }

    public static int maxActivePerLevel() {
        return ServerRagdollWorld.maxActivePerLevel();
    }

    public static Optional<RagdollXpbdSolver> solver(Entity entity) {
        return ServerRagdollWorld.solver(entity);
    }

    public static void applyImpulse(Entity entity, String boneName, Vec3 impulse, Vec3 worldPoint) {
        ServerRagdollWorld.applyImpulse(entity, boneName,
                new Vector3f((float) impulse.x, (float) impulse.y, (float) impulse.z),
                worldPoint == null ? null : new Vector3f((float) worldPoint.x, (float) worldPoint.y, (float) worldPoint.z));
    }

    public static void reset(Entity entity) {
        ServerRagdollWorld.remove(entity);
    }
}
