package com.kltyton.bedrockruntime.server.navigation;

import java.util.OptionalDouble;

import com.kltyton.bedrockruntime.api.block.shape.geometry.CompoundShape;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Evaluates exact walkable surface height and passability for {@link CompoundShape} blocks
 * (such as {@code AutoPartShapeBlock} ramps and multi-cell custom models) with zero cost on
 * ordinary vanilla blocks.
 */
public final class AutoShapePathClassifier {
    private static final double[][] SAMPLE_OFFSETS = {
            { 0.5, 0.5 },
            { 0.25, 0.25 },
            { 0.75, 0.25 },
            { 0.25, 0.75 },
            { 0.75, 0.75 }
    };

    private AutoShapePathClassifier() {
    }

    /**
     * Returns the exact top support surface world Y if {@code pos} holds a {@link CompoundShape},
     * or empty for regular vanilla blocks.
     */
    public static OptionalDouble exactFloorY(BlockGetter level, BlockPos pos) {
        if (level == null || pos == null) {
            return OptionalDouble.empty();
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return OptionalDouble.empty();
        }
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (!(shape instanceof CompoundShape compound)) {
            return OptionalDouble.empty();
        }
        double bestY = Double.NEGATIVE_INFINITY;
        double topStart = pos.getY() + Math.max(1.05, compound.bounds().maxY + 0.05);
        double bottomEnd = pos.getY() - 0.05;
        for (double[] offset : SAMPLE_OFFSETS) {
            Vec3 from = new Vec3(pos.getX() + offset[0], topStart, pos.getZ() + offset[1]);
            Vec3 to = new Vec3(pos.getX() + offset[0], bottomEnd, pos.getZ() + offset[1]);
            BlockHitResult hit = compound.clip(from, to, pos);
            if (hit != null && hit.getLocation().y > bestY) {
                bestY = hit.getLocation().y;
            }
        }
        if (Double.isFinite(bestY)) {
            return OptionalDouble.of(bestY);
        }
        return OptionalDouble.of(pos.getY() + compound.bounds().maxY);
    }

    /**
     * Returns true when a {@link CompoundShape} at {@code pos} forms a low walkable ramp/step
     * (surface height within vanilla step-up tolerance above the cell floor).
     */
    public static boolean isWalkableSlopeOrStep(BlockGetter level, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return false;
        }
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (!(shape instanceof CompoundShape)) {
            return false;
        }
        OptionalDouble floorY = exactFloorY(level, pos);
        if (floorY.isEmpty()) {
            return false;
        }
        double localHeight = floorY.getAsDouble() - pos.getY();
        return localHeight > 0.0 && localHeight <= 0.65;
    }
}
