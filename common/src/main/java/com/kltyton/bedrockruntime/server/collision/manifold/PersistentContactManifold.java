package com.kltyton.bedrockruntime.server.collision.manifold;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.api.data.builtin.material.ObbCollisionMaterial;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * Up-to-4-point persistent contact manifold with area-maximizing point reduction and impulse
 * warm starting (K23 & K24).
 *
 * <p>Stabilizes multi-tick resting contacts, stacks, and sloped OBB support by matching contacts
 * across frames via feature IDs / spatial proximity and warm-starting the sequential impulse solver
 * from the prior tick's accumulated normal and tangential friction impulses.</p>
 */
public final class PersistentContactManifold {
    public static final int MAX_POINTS = 4;
    private static final double MATCH_THRESHOLD_SQ = 0.03 * 0.03;
    private static final double BREAK_SEPARATION = 0.04;
    private static final double BREAK_DRIFT_SQ = 0.05 * 0.05;
    private static final double DEFAULT_WARM_START_FACTOR = 0.85;
    private static final double PENETRATION_SLOP = 0.004;
    private static final double BAUMGARTE_FACTOR = 0.18;

    private final List<ContactPoint> points = new ArrayList<>(MAX_POINTS + 1);
    private long lastUpdatedTick;

    public int pointCount() {
        return points.size();
    }

    public List<ContactPoint> points() {
        return List.copyOf(points);
    }

    public long lastUpdatedTick() {
        return lastUpdatedTick;
    }

    public void setLastUpdatedTick(long tick) {
        this.lastUpdatedTick = tick;
    }

    /**
     * Re-transforms stored local anchors into current world transforms and discards contacts that
     * have separated or drifted tangentially beyond persistence thresholds.
     */
    public void refresh(Matrix4fc worldA, Matrix4fc worldB) {
        Objects.requireNonNull(worldA, "worldA");
        Objects.requireNonNull(worldB, "worldB");
        Vector3f tmpA = new Vector3f();
        Vector3f tmpB = new Vector3f();
        for (int i = points.size() - 1; i >= 0; i--) {
            ContactPoint cp = points.get(i);
            worldA.transformPosition((float) cp.localAnchorA().x, (float) cp.localAnchorA().y, (float) cp.localAnchorA().z, tmpA);
            worldB.transformPosition((float) cp.localAnchorB().x, (float) cp.localAnchorB().y, (float) cp.localAnchorB().z, tmpB);
            Vec3 wA = new Vec3(tmpA.x, tmpA.y, tmpA.z);
            Vec3 wB = new Vec3(tmpB.x, tmpB.y, tmpB.z);
            Vec3 diff = wA.subtract(wB);
            double signedDist = diff.dot(cp.normal());
            if (signedDist > BREAK_SEPARATION) {
                points.remove(i);
                continue;
            }
            Vec3 projected = wA.subtract(cp.normal().scale(signedDist));
            if (projected.distanceToSqr(wB) > BREAK_DRIFT_SQ) {
                points.remove(i);
                continue;
            }
            cp.setWorldPositions(wA, wB, Math.max(0.0, -signedDist));
        }
    }

    /**
     * Inserts or updates a contact point. Matches existing points by feature ID or spatial proximity
     * to preserve warm-start accumulated impulses, and reduces to at most 4 maximally-spread points.
     */
    public void addOrUpdate(ContactPoint incoming) {
        Objects.requireNonNull(incoming, "incoming");
        int matchIdx = findMatchingIndex(incoming);
        if (matchIdx >= 0) {
            ContactPoint existing = points.get(matchIdx);
            existing.updateGeometry(
                    incoming.localAnchorA(), incoming.localAnchorB(),
                    incoming.worldPointA(), incoming.worldPointB(),
                    incoming.normal(), incoming.penetration());
            return;
        }
        points.add(incoming);
        if (points.size() > MAX_POINTS) {
            reduceToFourPoints();
        }
    }

    /**
     * Runs warm-started iterative sequential impulse solving across all points in this manifold.
     */
    public ManifoldSolution solve(Vec3 velocityA, Vec3 velocityB,
                                  double invMassA, double invMassB,
                                  ObbCollisionMaterial material,
                                  Vec3 surfaceTangentVelocity,
                                  int iterations,
                                  double warmStartFactor) {
        double invMassSum = Math.max(0.0, invMassA) + Math.max(0.0, invMassB);
        if (points.isEmpty() || invMassSum <= 1.0E-10) {
            return ManifoldSolution.ZERO;
        }
        ObbCollisionMaterial mat = material == null ? ObbCollisionMaterial.DEFAULT : material;
        Vec3 surfVel = surfaceTangentVelocity == null ? Vec3.ZERO : surfaceTangentVelocity.scale(mat.surfaceVelocityScale());
        double warm = Math.max(0.0, Math.min(1.0, warmStartFactor));
        int iters = Math.max(1, iterations);

        Vec3 velA = velocityA == null ? Vec3.ZERO : velocityA;
        Vec3 velB = velocityB == null ? Vec3.ZERO : velocityB;
        Vec3 deltaVelA = Vec3.ZERO;
        Vec3 deltaVelB = Vec3.ZERO;

        // Build stable orthonormal tangent basis per point and apply warm-start impulses (K24)
        Vec3[] tangents1 = new Vec3[points.size()];
        Vec3[] tangents2 = new Vec3[points.size()];
        for (int i = 0; i < points.size(); i++) {
            ContactPoint cp = points.get(i);
            Vec3 n = cp.normal();
            Vec3 t1 = orthogonalTangent(n);
            Vec3 t2 = n.cross(t1).normalize();
            tangents1[i] = t1;
            tangents2[i] = t2;

            if (warm > 0.0) {
                cp.scaleAccumulatedImpulses(warm);
                Vec3 warmImpulse = n.scale(cp.accumulatedNormalImpulse())
                        .add(t1.scale(cp.accumulatedTangent1Impulse()))
                        .add(t2.scale(cp.accumulatedTangent2Impulse()));
                deltaVelA = deltaVelA.add(warmImpulse.scale(invMassA));
                deltaVelB = deltaVelB.subtract(warmImpulse.scale(invMassB));
            } else {
                cp.setAccumulatedImpulses(0.0, 0.0, 0.0);
            }
        }

        // Sequential impulse Gauss-Seidel iterations with accumulated clamping
        for (int iter = 0; iter < iters; iter++) {
            for (int i = 0; i < points.size(); i++) {
                ContactPoint cp = points.get(i);
                Vec3 n = cp.normal();
                Vec3 t1 = tangents1[i];
                Vec3 t2 = tangents2[i];

                Vec3 curRelVel = velA.add(deltaVelA).subtract(velB.add(deltaVelB)).subtract(surfVel);
                double vn = curRelVel.dot(n);
                double bias = Math.max(0.0, cp.penetration() - PENETRATION_SLOP) * BAUMGARTE_FACTOR;
                double restitutionBias = (mat.restitution() > 0.0 && vn < -0.15) ? (-mat.restitution() * vn) : 0.0;
                double dLambdaN = (-vn + Math.max(bias, restitutionBias)) / invMassSum;

                double oldN = cp.accumulatedNormalImpulse();
                double newN = Math.max(0.0, oldN + dLambdaN);
                double appliedN = newN - oldN;

                Vec3 nImp = n.scale(appliedN);
                deltaVelA = deltaVelA.add(nImp.scale(invMassA));
                deltaVelB = deltaVelB.subtract(nImp.scale(invMassB));

                // 2-axis Coulomb friction cone using static/dynamic friction thresholds
                curRelVel = velA.add(deltaVelA).subtract(velB.add(deltaVelB)).subtract(surfVel);
                double vt1 = curRelVel.dot(t1);
                double vt2 = curRelVel.dot(t2);
                double dT1 = -vt1 / invMassSum;
                double dT2 = -vt2 / invMassSum;
                double candT1 = cp.accumulatedTangent1Impulse() + dT1;
                double candT2 = cp.accumulatedTangent2Impulse() + dT2;
                double tangMag = Math.hypot(candT1, candT2);
                double maxStatic = mat.staticFriction() * newN;
                double maxDynamic = mat.dynamicFriction() * newN;

                double newT1 = candT1;
                double newT2 = candT2;
                if (tangMag > maxStatic && tangMag > 1.0E-12) {
                    double scale = maxDynamic / tangMag;
                    newT1 = candT1 * scale;
                    newT2 = candT2 * scale;
                }
                double appliedT1 = newT1 - cp.accumulatedTangent1Impulse();
                double appliedT2 = newT2 - cp.accumulatedTangent2Impulse();

                Vec3 tImp = t1.scale(appliedT1).add(t2.scale(appliedT2));
                deltaVelA = deltaVelA.add(tImp.scale(invMassA));
                deltaVelB = deltaVelB.subtract(tImp.scale(invMassB));

                cp.setAccumulatedImpulses(newN, newT1, newT2);
            }
        }

        // Compute aggregate positional correction from deepest penetration
        ContactPoint deepest = points.get(0);
        double totalNormalImpulse = 0.0;
        for (ContactPoint cp : points) {
            totalNormalImpulse += cp.accumulatedNormalImpulse();
            if (cp.penetration() > deepest.penetration()) {
                deepest = cp;
            }
        }
        double corrMag = Math.min(0.06, Math.max(0.0, deepest.penetration() - PENETRATION_SLOP) * 0.25);
        Vec3 posCorrA = deepest.normal().scale(corrMag * invMassA / invMassSum);
        Vec3 posCorrB = deepest.normal().scale(-corrMag * invMassB / invMassSum);
        return new ManifoldSolution(deltaVelA, deltaVelB, posCorrA, posCorrB, totalNormalImpulse, points.size());
    }

    public ManifoldSolution solve(Vec3 velocityA, Vec3 velocityB, double invMassA, double invMassB,
                                  ObbCollisionMaterial material) {
        return solve(velocityA, velocityB, invMassA, invMassB, material, Vec3.ZERO, 4, DEFAULT_WARM_START_FACTOR);
    }

    public void clear() {
        points.clear();
    }

    private int findMatchingIndex(ContactPoint incoming) {
        for (int i = 0; i < points.size(); i++) {
            ContactPoint existing = points.get(i);
            if (incoming.featureId() != 0L && existing.featureId() == incoming.featureId()) {
                return i;
            }
            if (existing.localAnchorA().distanceToSqr(incoming.localAnchorA()) <= MATCH_THRESHOLD_SQ
                    && existing.localAnchorB().distanceToSqr(incoming.localAnchorB()) <= MATCH_THRESHOLD_SQ) {
                return i;
            }
        }
        return -1;
    }

    private void reduceToFourPoints() {
        // Keep deepest point + 3 points maximizing support polygon area
        int deepestIdx = 0;
        for (int i = 1; i < points.size(); i++) {
            if (points.get(i).penetration() > points.get(deepestIdx).penetration()) {
                deepestIdx = i;
            }
        }
        ContactPoint p0 = points.get(deepestIdx);
        int furthestIdx = -1;
        double maxDistSq = -1.0;
        for (int i = 0; i < points.size(); i++) {
            if (i == deepestIdx) continue;
            double d = points.get(i).worldPointA().distanceToSqr(p0.worldPointA());
            if (d > maxDistSq) {
                maxDistSq = d;
                furthestIdx = i;
            }
        }
        ContactPoint p1 = points.get(furthestIdx);
        int thirdIdx = -1;
        double maxTriAreaSq = -1.0;
        Vec3 e01 = p1.worldPointA().subtract(p0.worldPointA());
        for (int i = 0; i < points.size(); i++) {
            if (i == deepestIdx || i == furthestIdx) continue;
            Vec3 e02 = points.get(i).worldPointA().subtract(p0.worldPointA());
            double areaSq = e01.cross(e02).lengthSqr();
            if (areaSq > maxTriAreaSq) {
                maxTriAreaSq = areaSq;
                thirdIdx = i;
            }
        }
        ContactPoint p2 = points.get(thirdIdx);
        int fourthIdx = -1;
        double maxQuadScore = -1.0;
        for (int i = 0; i < points.size(); i++) {
            if (i == deepestIdx || i == furthestIdx || i == thirdIdx) continue;
            Vec3 c = points.get(i).worldPointA();
            double a1 = p1.worldPointA().subtract(p0.worldPointA()).cross(c.subtract(p0.worldPointA())).length();
            double a2 = p2.worldPointA().subtract(p1.worldPointA()).cross(c.subtract(p1.worldPointA())).length();
            double a3 = p0.worldPointA().subtract(p2.worldPointA()).cross(c.subtract(p2.worldPointA())).length();
            double score = a1 + a2 + a3;
            if (score > maxQuadScore) {
                maxQuadScore = score;
                fourthIdx = i;
            }
        }
        ContactPoint p3 = points.get(fourthIdx);
        points.clear();
        points.add(p0);
        points.add(p1);
        points.add(p2);
        points.add(p3);
    }

    private static Vec3 orthogonalTangent(Vec3 n) {
        Vec3 ref = Math.abs(n.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
        return n.cross(ref).normalize();
    }

    public record ManifoldSolution(
            Vec3 velocityDeltaA,
            Vec3 velocityDeltaB,
            Vec3 positionCorrectionA,
            Vec3 positionCorrectionB,
            double totalNormalImpulse,
            int activeContacts) {
        public static final ManifoldSolution ZERO = new ManifoldSolution(
                Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, 0.0, 0);
    }
}
