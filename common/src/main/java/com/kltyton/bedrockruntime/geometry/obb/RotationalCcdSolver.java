package com.kltyton.bedrockruntime.geometry.obb;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Conservative-advancement rotational + translational Continuous Collision Detection (CCD) solver
 * between two OBBs (K25).
 *
 * <p>Prevents fast-swinging weapons, spinning limbs, and projectiles from tunneling through thin
 * targets by bounding maximum swept point speed {@code |v| + r_max * |omega|} and narrowing the
 * earliest Time-of-Impact {@code t in [0, 1]} via conservative advancement plus bisection refinement.</p>
 */
public final class RotationalCcdSolver {
    private static final int MAX_CA_STEPS = 48;
    private static final int BISECTION_STEPS = 12;
    private static final double MIN_STEP_T = 1.0E-4;
    private static final double CONTACT_TOLERANCE = 1.0E-4;

    private RotationalCcdSolver() {
    }

    /**
     * Swept OBB state over a single interval {@code t in [0, 1]} with linear displacement and angular
     * rotation around an arbitrary world-space pivot (typically the joint pivot or OBB center).
     */
    public record SweptObb(
            ObbGeometry startObb,
            Vec3 pivotWorld,
            Vec3 linearDisplacement,
            Vec3 angularAxis,
            double angularDisplacementRad) {

        public SweptObb {
            Objects.requireNonNull(startObb, "startObb");
            pivotWorld = pivotWorld == null ? startObb.worldCenter() : pivotWorld;
            linearDisplacement = linearDisplacement == null ? Vec3.ZERO : linearDisplacement;
            if (angularAxis == null || angularAxis.lengthSqr() <= 1.0E-12 || Math.abs(angularDisplacementRad) <= 1.0E-10) {
                angularAxis = new Vec3(0.0, 1.0, 0.0);
                angularDisplacementRad = 0.0;
            } else {
                angularAxis = angularAxis.normalize();
            }
        }

        public static SweptObb stationary(ObbGeometry obb) {
            return new SweptObb(obb, obb.worldCenter(), Vec3.ZERO, new Vec3(0.0, 1.0, 0.0), 0.0);
        }

        /** Maximum distance from rotation pivot to any corner of the OBB. */
        public double maxLeverRadius() {
            return startObb.worldCenter().distanceTo(pivotWorld) + startObb.worldHalfExtents().length();
        }

        /** Upper bound on instantaneous point speed per unit parameter {@code t}. */
        public double maxPointDisplacement() {
            return linearDisplacement.length() + maxLeverRadius() * Math.abs(angularDisplacementRad);
        }

        /** Exact posed OBB at normalized sweep fraction {@code t in [0, 1]}. */
        public ObbGeometry at(double t) {
            double clamped = Math.max(0.0, Math.min(1.0, t));
            if (clamped <= 0.0) {
                return startObb;
            }
            Vec3 trans = linearDisplacement.scale(clamped);
            double angle = angularDisplacementRad * clamped;
            if (Math.abs(angle) <= 1.0E-10) {
                return startObb.translated(trans);
            }
            Quaterniond q = new Quaterniond().fromAxisAngleRad(angularAxis.x, angularAxis.y, angularAxis.z, angle);
            Vec3 relCenter = startObb.worldCenter().subtract(pivotWorld);
            Vec3 rotCenter = rotateVec(q, relCenter).add(pivotWorld).add(trans);
            List<Vec3> axes = startObb.worldAxes();
            Vec3 ax = rotateVec(q, axes.get(0)).normalize();
            Vec3 ay = rotateVec(q, axes.get(1)).normalize();
            Vec3 az = rotateVec(q, axes.get(2)).normalize();
            return ObbGeometry.fromCenterAxesHalfExtents(rotCenter, ax, ay, az, startObb.worldHalfExtents());
        }

        private static Vec3 rotateVec(Quaterniond q, Vec3 v) {
            Vector3d out = q.transform(new Vector3d(v.x, v.y, v.z));
            return new Vec3(out.x, out.y, out.z);
        }
    }

    public record Impact(double timeOfImpact, Vec3 contactPoint, Vec3 normal, double penetration) {
    }

    /**
     * Solves earliest rotational + translational Time-of-Impact between two swept OBBs over {@code t in [0, 1]}.
     */
    public static Optional<Impact> solve(SweptObb a, SweptObb b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");

        // Check t = 0 overlap immediately
        Optional<ObbGeometry.Overlap> initial = a.startObb().overlap(b.startObb());
        if (initial.isPresent()) {
            ObbGeometry.Overlap ov = initial.get();
            Vec3 contact = a.startObb().estimateContactPoint(b.startObb(), ov);
            return Optional.of(new Impact(0.0, contact, ov.normal(), ov.depth()));
        }

        double maxCombinedSpeed = a.maxPointDisplacement() + b.maxPointDisplacement();
        if (maxCombinedSpeed <= 1.0E-9) {
            return Optional.empty();
        }

        // Compute adaptive conservative stepping + swept-sphere distance bound
        double radiusA = a.startObb().worldHalfExtents().length();
        double radiusB = b.startObb().worldHalfExtents().length();
        double t = 0.0;
        double prevSafeT = 0.0;

        for (int step = 0; step < MAX_CA_STEPS && t <= 1.0; step++) {
            ObbGeometry obbA = a.at(t);
            ObbGeometry obbB = b.at(t);
            Optional<ObbGeometry.Overlap> overlap = obbA.overlap(obbB);
            if (overlap.isPresent()) {
                return Optional.of(refineImpact(a, b, prevSafeT, t, overlap.get()));
            }
            prevSafeT = t;
            double lowerBoundDist = lowerBoundSeparation(obbA, obbB, radiusA, radiusB);
            double dt;
            if (lowerBoundDist > CONTACT_TOLERANCE) {
                dt = Math.max(MIN_STEP_T, lowerBoundDist / maxCombinedSpeed);
            } else {
                // Close proximity: step finely based on remaining angular sweep
                double maxAngle = Math.max(Math.abs(a.angularDisplacementRad()), Math.abs(b.angularDisplacementRad()));
                int subSteps = Math.max(8, (int) Math.ceil(maxAngle / Math.toRadians(6.0)));
                dt = Math.max(MIN_STEP_T, 1.0 / subSteps);
            }
            if (t >= 1.0) {
                break;
            }
            t = Math.min(1.0, t + dt);
        }

        // Final endpoint check at t = 1.0
        Optional<ObbGeometry.Overlap> endOverlap = a.at(1.0).overlap(b.at(1.0));
        return endOverlap.isPresent()
                ? Optional.of(refineImpact(a, b, prevSafeT, 1.0, endOverlap.get()))
                : Optional.empty();
    }

    private static Impact refineImpact(SweptObb a, SweptObb b, double loSafe, double hiHit,
                                       ObbGeometry.Overlap hiOverlap) {
        double lo = loSafe;
        double hi = hiHit;
        ObbGeometry.Overlap bestOv = hiOverlap;
        for (int i = 0; i < BISECTION_STEPS && (hi - lo) > 1.0E-5; i++) {
            double mid = 0.5 * (lo + hi);
            Optional<ObbGeometry.Overlap> ov = a.at(mid).overlap(b.at(mid));
            if (ov.isPresent()) {
                hi = mid;
                bestOv = ov.get();
            } else {
                lo = mid;
            }
        }
        ObbGeometry hitA = a.at(hi);
        ObbGeometry hitB = b.at(hi);
        Vec3 contact = hitA.estimateContactPoint(hitB, bestOv);
        return new Impact(hi, contact, bestOv.normal(), bestOv.depth());
    }

    /**
     * Conservative lower bound on Euclidean distance between two non-overlapping OBBs using
     * maximum separating-axis gap across both boxes' face normals and bounding spheres.
     */
    private static double lowerBoundSeparation(ObbGeometry a, ObbGeometry b, double radiusA, double radiusB) {
        Vec3 centerA = a.worldCenter();
        Vec3 centerB = b.worldCenter();
        double sphereGap = centerA.distanceTo(centerB) - (radiusA + radiusB);
        double bestGap = Math.max(0.0, sphereGap);
        Vec3 delta = centerB.subtract(centerA);
        List<Vec3> axesA = a.worldAxes();
        List<Vec3> axesB = b.worldAxes();
        Vec3 extA = a.worldHalfExtents();
        Vec3 extB = b.worldHalfExtents();
        for (Vec3 axis : axesA) {
            bestGap = Math.max(bestGap, axisGap(axesA, extA, axesB, extB, delta, axis));
        }
        for (Vec3 axis : axesB) {
            bestGap = Math.max(bestGap, axisGap(axesA, extA, axesB, extB, delta, axis));
        }
        return bestGap;
    }

    private static double axisGap(List<Vec3> axesA, Vec3 extA, List<Vec3> axesB, Vec3 extB, Vec3 delta, Vec3 axis) {
        double projA = Math.abs(axis.dot(axesA.get(0))) * extA.x
                + Math.abs(axis.dot(axesA.get(1))) * extA.y
                + Math.abs(axis.dot(axesA.get(2))) * extA.z;
        double projB = Math.abs(axis.dot(axesB.get(0))) * extB.x
                + Math.abs(axis.dot(axesB.get(1))) * extB.y
                + Math.abs(axis.dot(axesB.get(2))) * extB.z;
        return Math.abs(delta.dot(axis)) - (projA + projB);
    }
}
