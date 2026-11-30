package com.kltyton.bedrockruntime.model.bedrock;

import java.util.Objects;

import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Immutable cube entry from a Bedrock {@code .geo.json} bone in GeckoLib/KBR block-unit space.
 */
public final class BedrockCube {
    private static final float PIXEL_TO_BLOCK = 1.0F / 16.0F;

    private final int index;
    private final Vector3f originPixels;
    private final Vector3f sizePixels;
    private final Vector3f pivotPixels;
    private final Vector3f rotationRadians;
    private final float inflatePixels;
    private final boolean mirror;
    private final AABB localBounds;
    private final Matrix4f localTransform;

    public BedrockCube(int index, Vector3f originPixels, Vector3f sizePixels,
                       Vector3f pivotPixels, Vector3f rotationDegrees,
                       float inflatePixels, boolean mirror) {
        if (index < 0) {
            throw new IllegalArgumentException("cube index must be non-negative");
        }
        this.index = index;
        this.originPixels = new Vector3f(Objects.requireNonNull(originPixels, "originPixels"));
        this.sizePixels = new Vector3f(Objects.requireNonNull(sizePixels, "sizePixels"));
        this.pivotPixels = new Vector3f(Objects.requireNonNull(pivotPixels, "pivotPixels"));
        Vector3f rotDeg = Objects.requireNonNull(rotationDegrees, "rotationDegrees");
        this.rotationRadians = new Vector3f(
                (float) Math.toRadians(-rotDeg.x()),
                (float) Math.toRadians(-rotDeg.y()),
                (float) Math.toRadians(rotDeg.z()));
        this.inflatePixels = inflatePixels;
        this.mirror = mirror;

        double minX = (-(originPixels.x() + sizePixels.x()) - inflatePixels) * PIXEL_TO_BLOCK;
        double maxX = (-originPixels.x() + inflatePixels) * PIXEL_TO_BLOCK;
        double minY = (originPixels.y() - inflatePixels) * PIXEL_TO_BLOCK;
        double maxY = (originPixels.y() + sizePixels.y() + inflatePixels) * PIXEL_TO_BLOCK;
        double minZ = (originPixels.z() - inflatePixels) * PIXEL_TO_BLOCK;
        double maxZ = (originPixels.z() + sizePixels.z() + inflatePixels) * PIXEL_TO_BLOCK;
        this.localBounds = new AABB(
                Math.min(minX, maxX), Math.min(minY, maxY), Math.min(minZ, maxZ),
                Math.max(minX, maxX), Math.max(minY, maxY), Math.max(minZ, maxZ));

        float px = -pivotPixels.x() * PIXEL_TO_BLOCK;
        float py = pivotPixels.y() * PIXEL_TO_BLOCK;
        float pz = pivotPixels.z() * PIXEL_TO_BLOCK;
        Matrix4f transform = new Matrix4f();
        if (rotationRadians.lengthSquared() > 1.0E-12F) {
            transform.translate(px, py, pz)
                    .rotateZ(rotationRadians.z())
                    .rotateY(rotationRadians.y())
                    .rotateX(rotationRadians.x())
                    .translate(-px, -py, -pz);
        }
        this.localTransform = transform;
    }

    public int index() {
        return index;
    }

    public Vector3f originPixels() {
        return new Vector3f(originPixels);
    }

    public Vector3f sizePixels() {
        return new Vector3f(sizePixels);
    }

    public Vector3f pivotPixels() {
        return new Vector3f(pivotPixels);
    }

    public Vector3f rotationRadians() {
        return new Vector3f(rotationRadians);
    }

    public float inflatePixels() {
        return inflatePixels;
    }

    public boolean mirror() {
        return mirror;
    }

    public AABB localBounds() {
        return localBounds;
    }

    public Matrix4f localTransform() {
        return new Matrix4f(localTransform);
    }
}
