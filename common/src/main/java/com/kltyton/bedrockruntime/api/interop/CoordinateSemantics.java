package com.kltyton.bedrockruntime.api.interop;

import com.kltyton.bedrockruntime.animation.pose.PoseBuffer;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/**
 * Shared coordinate space definitions and deterministic unit conversions (C04).
 *
 * <p>Semantically aligned across KBR Lite, AnimCue, PAL More Rotation, LumenFX, and KUI:</p>
 * <ul>
 *   <li>{@link Space#WORLD}: Minecraft right-handed world meters ({@code +X} East, {@code +Y} Up,
 *       {@code +Z} South); entity yaw rotates clockwise around {@code -Y} so {@code yaw = 0} faces {@code +Z}.</li>
 *   <li>{@link Space#BEDROCK_MODEL_PX}: Bedrock / Blockbench model pixels ({@code 16 px = 1 block},
 *       {@code +Y} Up, mirrored X); rotations are intrinsic {@code ZYX} Euler angles (degrees in JSON,
 *       radians internally).</li>
 *   <li>{@link Space#VANILLA_MODEL_PART}: Vanilla {@code ModelPart} space ({@code +Y} Down, pivot origin
 *       at {@code y = 24 px} above entity feet, rotations in radians).</li>
 * </ul>
 */
public final class CoordinateSemantics {
    public static final double PIXELS_PER_BLOCK = 16.0;
    public static final double BLOCKS_PER_PIXEL = 1.0 / PIXELS_PER_BLOCK;
    public static final double VANILLA_MODEL_PIVOT_Y_PX = 24.0;

    public enum Space {
        WORLD,
        ENTITY_LOCAL,
        BEDROCK_MODEL_PX,
        VANILLA_MODEL_PART,
        BONE_LOCAL
    }

    private CoordinateSemantics() {
    }

    public static Vec3 pixelsToBlocks(Vec3 pixels) {
        return pixels == null ? Vec3.ZERO : pixels.scale(BLOCKS_PER_PIXEL);
    }

    public static Vec3 blocksToPixels(Vec3 blocks) {
        return blocks == null ? Vec3.ZERO : blocks.scale(PIXELS_PER_BLOCK);
    }

    /** Unit horizontal forward vector for Minecraft entity yaw (degrees). */
    public static Vec3 entityYawForward(double yawDegrees) {
        double rad = Math.toRadians(yawDegrees);
        return new Vec3(-Math.sin(rad), 0.0, Math.cos(rad));
    }

    /** Converts Bedrock Euler angles in degrees (X, Y, Z) to a unit JOML quaternion in intrinsic ZYX order. */
    public static Quaternionf bedrockDegreesToQuaternion(Vec3 eulerDegrees) {
        if (eulerDegrees == null) {
            return new Quaternionf();
        }
        return new Quaternionf().rotationZYX(
                (float) Math.toRadians(eulerDegrees.z),
                (float) Math.toRadians(eulerDegrees.y),
                (float) Math.toRadians(eulerDegrees.x));
    }

    /**
     * JOML-version-independent quaternion to intrinsic ZYX Euler degrees conversion (safe across
     * both JOML 1.10.5 in MC 1.20.1/1.21.1 and JOML 1.10.8 in MC 26.x).
     */
    public static Vec3 quaternionToBedrockDegrees(Quaternionfc q) {
        if (q == null) {
            return Vec3.ZERO;
        }
        Vector3f rad = PoseBuffer.quaternionToEulerZYX(q, new Vector3f());
        return new Vec3(Math.toDegrees(rad.x), Math.toDegrees(rad.y), Math.toDegrees(rad.z));
    }

    /** Converts a vanilla {@code ModelPart} pixel coordinate to entity-local meters. */
    public static Vec3 modelPartPixelsToEntityLocal(double partX, double partY, double partZ, double entityScale) {
        double scale = (Double.isFinite(entityScale) && entityScale > 0.0) ? entityScale : 1.0;
        return new Vec3(
                (partX * BLOCKS_PER_PIXEL) * scale,
                ((VANILLA_MODEL_PIVOT_Y_PX - partY) * BLOCKS_PER_PIXEL) * scale,
                (-partZ * BLOCKS_PER_PIXEL) * scale);
    }

    /** Extracts world-space origin from a column-major {@link Matrix4fc}. */
    public static Vec3 translationOf(Matrix4fc matrix) {
        if (matrix == null) {
            return Vec3.ZERO;
        }
        Vector3f p = matrix.getTranslation(new Vector3f());
        return new Vec3(p.x, p.y, p.z);
    }

    /** Extracts a normalized world-space orientation quaternion from a column-major {@link Matrix4fc}. */
    public static Quaternionf rotationOf(Matrix4fc matrix) {
        if (matrix == null) {
            return new Quaternionf();
        }
        return matrix.getUnnormalizedRotation(new Quaternionf()).normalize();
    }

    /** Builds a world-space column-major transform from position and unit quaternion. */
    public static Matrix4f matrixFromTransform(Vec3 position, Quaternionfc orientation) {
        Vec3 pos = position == null ? Vec3.ZERO : position;
        Quaternionf q = orientation == null ? new Quaternionf() : new Quaternionf(orientation).normalize();
        return new Matrix4f().translationRotate((float) pos.x, (float) pos.y, (float) pos.z, q);
    }

    /** Normalizes an angle in degrees into {@code [-180, 180)}. */
    public static double wrapDegrees(double degrees) {
        if (!Double.isFinite(degrees)) {
            return 0.0;
        }
        double d = degrees % 360.0;
        if (d >= 180.0) d -= 360.0;
        if (d < -180.0) d += 360.0;
        return d;
    }
}
