package com.kltyton.bedrockruntime.physics.ragdoll;

import java.util.Optional;

import org.joml.Vector3f;

/**
 * Pure-Java environment collision probe allowing {@link RagdollXpbdSolver} to resolve contacts
 * against analytical test planes, Minecraft block {@code VoxelShape}s, and OBB surfaces.
 */
@FunctionalInterface
public interface RagdollCollisionProbe {
    RagdollCollisionProbe NONE = (center, radius) -> Optional.empty();

    Optional<ContactPlane> collideSphere(Vector3f worldCenter, float radius);

    record ContactPlane(Vector3f contactPoint, Vector3f normal, float penetrationDepth, float friction) {
        public ContactPlane(Vector3f contactPoint, Vector3f normal, float penetrationDepth) {
            this(contactPoint, normal, penetrationDepth, 0.65F);
        }
    }

    /** Convenience flat horizontal plane at {@code y = planeY} for deterministic testing and simple arenas. */
    static RagdollCollisionProbe horizontalPlane(float planeY) {
        return (center, radius) -> {
            float depth = (planeY + radius) - center.y;
            if (depth <= 0.0F) {
                return Optional.empty();
            }
            return Optional.of(new ContactPlane(
                    new Vector3f(center.x, planeY, center.z),
                    new Vector3f(0.0F, 1.0F, 0.0F),
                    depth, 0.7F));
        };
    }
}
