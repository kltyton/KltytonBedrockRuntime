package com.kltyton.bedrockruntime.geometry.obb;

import java.util.Objects;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Exact rigid-body surface point velocity calculator for animated/rotating bones (K28).
 *
 * <p>Computes linear velocity {@code v} and angular velocity {@code omega} from consecutive bone
 * world transforms over {@code deltaSeconds}, then evaluates
 * {@code v_surface(p) = v + omega x (p - center) + conveyorVelocity} at any world contact point.</p>
 */
public record BoneSurfaceVelocity(
        Vec3 center,
        Vec3 linearVelocity,
        Vec3 angularVelocityRadPerSec,
        Vec3 additionalSurfaceVelocity) {

    public static final BoneSurfaceVelocity ZERO = new BoneSurfaceVelocity(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO);

    public BoneSurfaceVelocity {
        center = center == null ? Vec3.ZERO : center;
        linearVelocity = linearVelocity == null ? Vec3.ZERO : linearVelocity;
        angularVelocityRadPerSec = angularVelocityRadPerSec == null ? Vec3.ZERO : angularVelocityRadPerSec;
        additionalSurfaceVelocity = additionalSurfaceVelocity == null ? Vec3.ZERO : additionalSurfaceVelocity;
    }

    /**
     * Derives linear and angular velocity from two consecutive world matrices separated by {@code deltaSeconds}.
     */
    public static BoneSurfaceVelocity fromTransforms(Matrix4fc previousWorld,
                                                     Matrix4fc currentWorld,
                                                     double deltaSeconds,
                                                     Vec3 additionalWorldSurfaceVelocity) {
        Objects.requireNonNull(previousWorld, "previousWorld");
        Objects.requireNonNull(currentWorld, "currentWorld");
        double invDt = deltaSeconds > 1.0E-6 ? (1.0 / deltaSeconds) : 20.0;

        Vector3f prevPos = previousWorld.getTranslation(new Vector3f());
        Vector3f currPos = currentWorld.getTranslation(new Vector3f());
        Vec3 linear = new Vec3(
                (currPos.x - prevPos.x) * invDt,
                (currPos.y - prevPos.y) * invDt,
                (currPos.z - prevPos.z) * invDt);

        Quaternionf qPrev = previousWorld.getUnnormalizedRotation(new Quaternionf()).normalize();
        Quaternionf qCurr = currentWorld.getUnnormalizedRotation(new Quaternionf()).normalize();
        Quaternionf qDelta = new Quaternionf(qCurr).mul(new Quaternionf(qPrev).conjugate()).normalize();
        if (qDelta.w < 0.0F) {
            qDelta.set(-qDelta.x, -qDelta.y, -qDelta.z, -qDelta.w);
        }
        double sinHalf = Math.sqrt(qDelta.x * qDelta.x + qDelta.y * qDelta.y + qDelta.z * qDelta.z);
        Vec3 omega;
        if (sinHalf > 1.0E-7) {
            double angle = 2.0 * Math.atan2(sinHalf, qDelta.w);
            double scale = (angle * invDt) / sinHalf;
            omega = new Vec3(qDelta.x * scale, qDelta.y * scale, qDelta.z * scale);
        } else {
            omega = Vec3.ZERO;
        }

        return new BoneSurfaceVelocity(
                new Vec3(currPos.x, currPos.y, currPos.z),
                linear,
                omega,
                additionalWorldSurfaceVelocity == null ? Vec3.ZERO : additionalWorldSurfaceVelocity);
    }

    /** Evaluates the instantaneous world velocity of the bone's surface at {@code worldContactPoint}. */
    public Vec3 velocityAt(Vec3 worldContactPoint) {
        Objects.requireNonNull(worldContactPoint, "worldContactPoint");
        Vec3 r = worldContactPoint.subtract(center);
        Vec3 rotational = angularVelocityRadPerSec.cross(r);
        return linearVelocity.add(rotational).add(additionalSurfaceVelocity);
    }
}
