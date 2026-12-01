package com.kltyton.bedrockruntime.server.navigation;

import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.api.block.shape.geometry.DynamicCompoundShape;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Evaluates spatial passability, headroom, horizontal clearance, and step-up height for complex or
 * multi-part entity envelopes navigating past vanilla blocks, {@link DynamicCompoundShape}s, and
 * KBR OBB obstacles (K32).
 */
public final class NavigationClearanceCalculator {
    private static final double EPSILON = 1.0E-4;

    private NavigationClearanceCalculator() {
    }

    public record EntityEnvelope(double width, double height, double maxStepHeight) {
        public EntityEnvelope {
            width = Math.max(0.1, width);
            height = Math.max(0.1, height);
            maxStepHeight = Math.max(0.0, maxStepHeight);
        }

        public AABB boxAt(double centerX, double footY, double centerZ) {
            double hw = width * 0.5;
            return new AABB(centerX - hw, footY, centerZ - hw, centerX + hw, footY + height, centerZ + hw);
        }
    }

    public record ClearanceResult(
            boolean passable,
            double resolvedFootY,
            double availableHeadroom,
            double requiredStepUp,
            BlockingReason blockingReason) {
    }

    public enum BlockingReason {
        NONE,
        STEP_TOO_HIGH,
        INSUFFICIENT_HEADROOM,
        OBSTRUCTED_BY_OBB,
        OBSTRUCTED_BY_BLOCK,
        OBSTRUCTED_BY_COMPOUND
    }

    /**
     * Evaluates whether an entity with {@code envelope} can occupy {@code (targetX, baseFootY, targetZ)}
     * (stepping up by at most {@code envelope.maxStepHeight()} if necessary) given nearby block AABBs,
     * optional {@link DynamicCompoundShape}s, and hard OBB obstacles.
     */
    public static ClearanceResult evaluateCell(EntityEnvelope envelope,
                                               double targetX,
                                               double baseFootY,
                                               double targetZ,
                                               List<AABB> blockColliders,
                                               List<DynamicCompoundShape> dynamicShapes,
                                               List<ObbGeometry> obbObstacles) {
        Objects.requireNonNull(envelope, "envelope");
        List<AABB> blocks = blockColliders == null ? List.of() : blockColliders;
        List<DynamicCompoundShape> shapes = dynamicShapes == null ? List.of() : dynamicShapes;
        List<ObbGeometry> obbs = obbObstacles == null ? List.of() : obbObstacles;

        double halfW = envelope.width() * 0.5;
        AABB footprint = new AABB(
                targetX - halfW, baseFootY, targetZ - halfW,
                targetX + halfW, baseFootY + envelope.maxStepHeight() + EPSILON, targetZ + halfW);

        // 1. Determine required step-up floor height from low obstacles within maxStepHeight
        double resolvedFootY = baseFootY;
        for (AABB block : blocks) {
            if (horizontalIntersects(block, footprint) && block.maxY > resolvedFootY && block.minY <= baseFootY + envelope.maxStepHeight()) {
                double neededStep = block.maxY - baseFootY;
                if (neededStep <= envelope.maxStepHeight() + EPSILON) {
                    resolvedFootY = Math.max(resolvedFootY, block.maxY);
                }
            }
        }
        for (DynamicCompoundShape shape : shapes) {
            double supportY = shape.supportHeight(footprint);
            if (Double.isFinite(supportY) && supportY > resolvedFootY && supportY - baseFootY <= envelope.maxStepHeight() + EPSILON) {
                resolvedFootY = Math.max(resolvedFootY, supportY);
            }
        }
        for (ObbGeometry obb : obbs) {
            AABB b = obb.worldBounds();
            if (!horizontalIntersects(b, footprint)) {
                continue;
            }
            var hitOpt = obb.verticalSurfaceAt(targetX, targetZ, baseFootY + envelope.maxStepHeight() + 0.1, baseFootY - 0.1);
            if (hitOpt.isPresent() && hitOpt.get().normal().y >= 0.55) {
                double hitY = hitOpt.get().position().y;
                if (hitY > resolvedFootY && hitY - baseFootY <= envelope.maxStepHeight() + EPSILON) {
                    resolvedFootY = Math.max(resolvedFootY, hitY);
                }
            }
        }

        double requiredStep = Math.max(0.0, resolvedFootY - baseFootY);
        if (requiredStep > envelope.maxStepHeight() + EPSILON) {
            return new ClearanceResult(false, resolvedFootY, 0.0, requiredStep, BlockingReason.STEP_TOO_HIGH);
        }

        // 2. Measure available vertical headroom and test body volume at resolvedFootY
        AABB bodyBox = envelope.boxAt(targetX, resolvedFootY + EPSILON, targetZ);
        double lowestCeiling = Double.POSITIVE_INFINITY;

        for (AABB block : blocks) {
            if (!horizontalIntersects(block, bodyBox)) {
                continue;
            }
            if (block.minY >= resolvedFootY + EPSILON) {
                lowestCeiling = Math.min(lowestCeiling, block.minY);
            }
            if (block.intersects(bodyBox)) {
                double headroom = Math.max(0.0, block.minY - resolvedFootY);
                BlockingReason reason = block.minY > resolvedFootY + 0.1
                        ? BlockingReason.INSUFFICIENT_HEADROOM
                        : BlockingReason.OBSTRUCTED_BY_BLOCK;
                return new ClearanceResult(false, resolvedFootY, headroom, requiredStep, reason);
            }
        }

        for (DynamicCompoundShape shape : shapes) {
            if (shape.intersects(bodyBox)) {
                return new ClearanceResult(false, resolvedFootY, 0.0, requiredStep, BlockingReason.OBSTRUCTED_BY_COMPOUND);
            }
        }

        ObbGeometry bodyObb = ObbGeometry.fromAabb(bodyBox);
        for (ObbGeometry obb : obbs) {
            if (!obb.worldBounds().intersects(bodyBox)) {
                continue;
            }
            if (bodyObb.overlap(obb).isPresent()) {
                double obbBottom = obb.worldBounds().minY;
                double headroom = Math.max(0.0, obbBottom - resolvedFootY);
                BlockingReason reason = obbBottom > resolvedFootY + 0.1
                        ? BlockingReason.INSUFFICIENT_HEADROOM
                        : BlockingReason.OBSTRUCTED_BY_OBB;
                return new ClearanceResult(false, resolvedFootY, headroom, requiredStep, reason);
            }
        }

        double headroom = Double.isFinite(lowestCeiling) ? Math.max(0.0, lowestCeiling - resolvedFootY) : Double.POSITIVE_INFINITY;
        return new ClearanceResult(true, resolvedFootY, headroom, requiredStep, BlockingReason.NONE);
    }

    /** Tests a straight corridor segment between {@code from} and {@code to} by sampling clearance along the path. */
    public static boolean isCorridorPassable(EntityEnvelope envelope,
                                             Vec3 from, Vec3 to,
                                             List<AABB> blockColliders,
                                             List<DynamicCompoundShape> dynamicShapes,
                                             List<ObbGeometry> obbObstacles) {
        double dist = from.distanceTo(to);
        int samples = Math.max(2, (int) Math.ceil(dist / Math.max(0.25, envelope.width() * 0.5)));
        double curY = from.y;
        for (int i = 0; i <= samples; i++) {
            double t = (double) i / samples;
            double x = from.x + (to.x - from.x) * t;
            double z = from.z + (to.z - from.z) * t;
            ClearanceResult res = evaluateCell(envelope, x, curY, z, blockColliders, dynamicShapes, obbObstacles);
            if (!res.passable()) {
                return false;
            }
            curY = res.resolvedFootY();
        }
        return true;
    }

    private static boolean horizontalIntersects(AABB a, AABB b) {
        return a.maxX > b.minX + EPSILON && a.minX < b.maxX - EPSILON
                && a.maxZ > b.minZ + EPSILON && a.minZ < b.maxZ - EPSILON;
    }
}
