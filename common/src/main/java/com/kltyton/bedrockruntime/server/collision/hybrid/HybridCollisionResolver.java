package com.kltyton.bedrockruntime.server.collision.hybrid;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.kltyton.bedrockruntime.api.block.shape.geometry.CompoundShape;
import com.kltyton.bedrockruntime.api.block.shape.geometry.ConvexPart;
import com.kltyton.bedrockruntime.api.block.shape.geometry.DynamicCompoundShape;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Unified hybrid collision solver coordinating vanilla {@link AABB} / {@link VoxelShape},
 * {@link DynamicCompoundShape} / {@link CompoundShape}, and KBR {@link ObbGeometry} hard obstacles
 * in a single earliest-TOI sweep-and-slide loop (K34).
 */
public final class HybridCollisionResolver {
    private static final double CONTACT_OFFSET = 1.0E-4;
    private static final int MAX_SLIDE_ITERATIONS = 4;

    private HybridCollisionResolver() {
    }

    public enum HitSource {
        NONE,
        VANILLA_VOXEL_SHAPE,
        DYNAMIC_COMPOUND_SHAPE,
        KBR_OBB
    }

    public record HybridResult(
            Vec3 resolvedMovement,
            boolean collidedHorizontal,
            boolean collidedVertical,
            boolean supportedBelow,
            HitSource primaryHitSource) {
    }

    /**
     * Resolves {@code requestedMovement} for an entity {@code entityBox} against all three collider
     * domains simultaneously (vanilla VoxelShapes, dynamic CompoundShapes, and KBR OBBs), picking the
     * earliest Time-of-Impact across all sources on each sweep-and-slide iteration.
     */
    public static HybridResult resolve(AABB entityBox,
                                       Vec3 requestedMovement,
                                       List<VoxelShape> voxelShapes,
                                       List<DynamicCompoundShape> dynamicShapes,
                                       List<ObbGeometry> obbObstacles) {
        Objects.requireNonNull(entityBox, "entityBox");
        Objects.requireNonNull(requestedMovement, "requestedMovement");
        if (requestedMovement.lengthSqr() <= 1.0E-12) {
            return new HybridResult(Vec3.ZERO, false, false, false, HitSource.NONE);
        }

        // Collect all obstacle OBBs and AABBs from vanilla VoxelShapes once for the swept query envelope
        AABB sweptBounds = entityBox.minmax(entityBox.move(requestedMovement)).inflate(0.05);
        List<ObbGeometry> vanillaBoxes = new ArrayList<>();
        List<CompoundShape> compoundShapes = new ArrayList<>();
        if (voxelShapes != null) {
            for (VoxelShape shape : voxelShapes) {
                if (shape == null || shape.isEmpty() || !shape.bounds().intersects(sweptBounds)) {
                    continue;
                }
                if (shape instanceof CompoundShape compound) {
                    compoundShapes.add(compound);
                } else {
                    for (AABB box : shape.toAabbs()) {
                        if (box.intersects(sweptBounds)) {
                            vanillaBoxes.add(ObbGeometry.fromAabb(box));
                        }
                    }
                }
            }
        }

        List<ObbGeometry> activeObbs = new ArrayList<>();
        if (obbObstacles != null) {
            for (ObbGeometry obb : obbObstacles) {
                if (obb != null && obb.worldBounds().intersects(sweptBounds)) {
                    activeObbs.add(obb);
                }
            }
        }

        Vec3 remaining = requestedMovement;
        Vec3 resolved = Vec3.ZERO;
        boolean hitH = false;
        boolean hitV = false;
        boolean supportedBelow = false;
        HitSource primarySource = HitSource.NONE;

        for (int iter = 0; iter < MAX_SLIDE_ITERATIONS && remaining.lengthSqr() > 1.0E-12; iter++) {
            AABB curBox = entityBox.move(resolved);
            ObbGeometry curObb = ObbGeometry.fromAabb(curBox);

            double earliestT = Double.POSITIVE_INFINITY;
            Vec3 earliestNormal = Vec3.ZERO;
            HitSource earliestSource = HitSource.NONE;

            // 1. Vanilla AABB / VoxelShape boxes
            for (ObbGeometry vBox : vanillaBoxes) {
                var hitOpt = curObb.sweepAgainst(vBox, remaining);
                if (hitOpt.isPresent() && hitOpt.get().time() < earliestT) {
                    earliestT = hitOpt.get().time();
                    earliestNormal = hitOpt.get().normal();
                    earliestSource = HitSource.VANILLA_VOXEL_SHAPE;
                }
            }
            // 2. CompoundShape (inside VoxelShape list)
            for (CompoundShape cs : compoundShapes) {
                ConvexPart.SweepHit hit = cs.sweep(curBox, remaining);
                if (hit != null && hit.time() < earliestT) {
                    earliestT = hit.time();
                    earliestNormal = hit.normal();
                    earliestSource = HitSource.VANILLA_VOXEL_SHAPE;
                }
            }
            // 3. DynamicCompoundShape
            if (dynamicShapes != null) {
                for (DynamicCompoundShape dyn : dynamicShapes) {
                    if (dyn == null) continue;
                    ConvexPart.SweepHit hit = dyn.sweep(curBox, remaining);
                    if (hit != null && hit.time() < earliestT) {
                        earliestT = hit.time();
                        earliestNormal = hit.normal();
                        earliestSource = HitSource.DYNAMIC_COMPOUND_SHAPE;
                    }
                }
            }
            // 4. KBR OBB obstacles
            for (ObbGeometry obb : activeObbs) {
                var hitOpt = curObb.sweepAgainst(obb, remaining);
                if (hitOpt.isPresent() && hitOpt.get().time() < earliestT) {
                    earliestT = hitOpt.get().time();
                    earliestNormal = hitOpt.get().normal();
                    earliestSource = HitSource.KBR_OBB;
                }
            }

            if (!Double.isFinite(earliestT)) {
                resolved = resolved.add(remaining);
                break;
            }

            if (primarySource == HitSource.NONE) {
                primarySource = earliestSource;
            }

            double len = remaining.length();
            double safeT = len > CONTACT_OFFSET ? Math.max(0.0, earliestT - CONTACT_OFFSET / len) : earliestT;
            Vec3 step = remaining.scale(safeT);
            resolved = resolved.add(step);
            Vec3 leftover = remaining.scale(1.0 - safeT);

            if (earliestNormal.lengthSqr() > 1.0E-12) {
                Vec3 n = earliestNormal.normalize();
                if (Math.abs(n.y) >= 0.55) {
                    hitV = true;
                    if (n.y > 0.55 && requestedMovement.y <= 0.0) {
                        supportedBelow = true;
                    }
                } else {
                    hitH = true;
                }
                double inward = leftover.dot(n);
                if (inward < 0.0) {
                    leftover = leftover.subtract(n.scale(inward));
                }
            }
            if (step.lengthSqr() <= 1.0E-14 && leftover.distanceToSqr(remaining) <= 1.0E-14) {
                break;
            }
            remaining = leftover;
        }
        return new HybridResult(resolved, hitH, hitV, supportedBelow, primarySource);
    }
}
