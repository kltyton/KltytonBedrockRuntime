package com.kltyton.bedrockruntime.server.collision.manifold;

import java.util.Objects;

import net.minecraft.world.phys.Vec3;

/**
 * Single persistent contact point within a {@link PersistentContactManifold} holding cached
 * accumulated normal and 2-axis tangent impulses for warm starting (K23 & K24).
 */
public final class ContactPoint {
    private final long featureId;
    private Vec3 localAnchorA;
    private Vec3 localAnchorB;
    private Vec3 worldPointA;
    private Vec3 worldPointB;
    private Vec3 normal;
    private double penetration;
    private double accumulatedNormalImpulse;
    private double accumulatedTangent1Impulse;
    private double accumulatedTangent2Impulse;
    private int ageTicks;

    public ContactPoint(long featureId,
                        Vec3 localAnchorA,
                        Vec3 localAnchorB,
                        Vec3 worldPointA,
                        Vec3 worldPointB,
                        Vec3 normal,
                        double penetration) {
        this.featureId = featureId;
        this.localAnchorA = Objects.requireNonNull(localAnchorA, "localAnchorA");
        this.localAnchorB = Objects.requireNonNull(localAnchorB, "localAnchorB");
        this.worldPointA = Objects.requireNonNull(worldPointA, "worldPointA");
        this.worldPointB = Objects.requireNonNull(worldPointB, "worldPointB");
        this.normal = normal == null || normal.lengthSqr() <= 1.0E-12 ? new Vec3(0, 1, 0) : normal.normalize();
        this.penetration = Math.max(0.0, penetration);
    }

    public long featureId() { return featureId; }
    public Vec3 localAnchorA() { return localAnchorA; }
    public Vec3 localAnchorB() { return localAnchorB; }
    public Vec3 worldPointA() { return worldPointA; }
    public Vec3 worldPointB() { return worldPointB; }
    public Vec3 normal() { return normal; }
    public double penetration() { return penetration; }
    public double accumulatedNormalImpulse() { return accumulatedNormalImpulse; }
    public double accumulatedTangent1Impulse() { return accumulatedTangent1Impulse; }
    public double accumulatedTangent2Impulse() { return accumulatedTangent2Impulse; }
    public int ageTicks() { return ageTicks; }

    public void updateGeometry(Vec3 localA, Vec3 localB, Vec3 worldA, Vec3 worldB, Vec3 normal, double penetration) {
        this.localAnchorA = localA;
        this.localAnchorB = localB;
        this.worldPointA = worldA;
        this.worldPointB = worldB;
        if (normal != null && normal.lengthSqr() > 1.0E-12) {
            this.normal = normal.normalize();
        }
        this.penetration = Math.max(0.0, penetration);
        this.ageTicks++;
    }

    public void setWorldPositions(Vec3 worldA, Vec3 worldB, double penetration) {
        this.worldPointA = worldA;
        this.worldPointB = worldB;
        this.penetration = penetration;
        this.ageTicks++;
    }

    public void setAccumulatedImpulses(double normalImpulse, double tangent1, double tangent2) {
        this.accumulatedNormalImpulse = Math.max(0.0, Double.isFinite(normalImpulse) ? normalImpulse : 0.0);
        this.accumulatedTangent1Impulse = Double.isFinite(tangent1) ? tangent1 : 0.0;
        this.accumulatedTangent2Impulse = Double.isFinite(tangent2) ? tangent2 : 0.0;
    }

    public void scaleAccumulatedImpulses(double factor) {
        this.accumulatedNormalImpulse *= factor;
        this.accumulatedTangent1Impulse *= factor;
        this.accumulatedTangent2Impulse *= factor;
    }
}
