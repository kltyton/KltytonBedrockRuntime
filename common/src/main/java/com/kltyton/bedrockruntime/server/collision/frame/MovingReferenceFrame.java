package com.kltyton.bedrockruntime.server.collision.frame;

import java.util.Objects;

import com.kltyton.bedrockruntime.geometry.obb.BoneSurfaceVelocity;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 6-DOF moving reference frame capturing both translation and rotation of moving structures,
 * rotating decks, vehicles, and articulated platforms across a tick interval (K26, C04).
 *
 * <p>Transports world positions, velocities, and entity yaw consistently from {@code previousWorld}
 * to {@code currentWorld} and exposes bidirectional {@code worldToLocal} / {@code localToWorld}
 * transforms.</p>
 */
public final class MovingReferenceFrame {
    private final String frameId;
    private final Matrix4f previousWorld;
    private final Matrix4f currentWorld;
    private final Matrix4f currentInverse;
    private final Matrix4f deltaTransform;
    private final double deltaSeconds;
    private final BoneSurfaceVelocity surfaceVelocity;
    private final float deltaYawDegrees;

    public MovingReferenceFrame(String frameId, Matrix4fc previousWorld, Matrix4fc currentWorld, double deltaSeconds) {
        this.frameId = frameId == null ? "" : frameId;
        this.previousWorld = new Matrix4f(Objects.requireNonNull(previousWorld, "previousWorld"));
        this.currentWorld = new Matrix4f(Objects.requireNonNull(currentWorld, "currentWorld"));
        this.currentInverse = new Matrix4f(this.currentWorld).invert();
        this.deltaSeconds = deltaSeconds > 1.0E-6 ? deltaSeconds : 0.05;
        Matrix4f prevInv = new Matrix4f(this.previousWorld).invert();
        this.deltaTransform = new Matrix4f(this.currentWorld).mul(prevInv);
        this.surfaceVelocity = BoneSurfaceVelocity.fromTransforms(this.previousWorld, this.currentWorld, this.deltaSeconds, Vec3.ZERO);
        this.deltaYawDegrees = computeDeltaYawDegrees(this.previousWorld, this.currentWorld);
    }

    public String frameId() { return frameId; }
    public Matrix4f previousWorld() { return new Matrix4f(previousWorld); }
    public Matrix4f currentWorld() { return new Matrix4f(currentWorld); }
    public Matrix4f deltaTransform() { return new Matrix4f(deltaTransform); }
    public double deltaSeconds() { return deltaSeconds; }
    public BoneSurfaceVelocity surfaceVelocity() { return surfaceVelocity; }
    public float deltaYawDegrees() { return deltaYawDegrees; }

    /**
     * Transports a world point rigidly attached to this frame from the previous tick to the current tick,
     * applying both linear translation and rotation around the frame's pivot.
     */
    public Vec3 transportPoint(Vec3 previousWorldPoint) {
        Objects.requireNonNull(previousWorldPoint, "previousWorldPoint");
        Vector3f p = deltaTransform.transformPosition(
                (float) previousWorldPoint.x,
                (float) previousWorldPoint.y,
                (float) previousWorldPoint.z,
                new Vector3f());
        return new Vec3(p.x, p.y, p.z);
    }

    /** Returns the world displacement vector {@code transportPoint(p) - p}. */
    public Vec3 displacementAt(Vec3 previousWorldPoint) {
        return transportPoint(previousWorldPoint).subtract(previousWorldPoint);
    }

    /** Instantaneous world velocity of the frame at {@code worldPoint}. */
    public Vec3 frameVelocityAt(Vec3 worldPoint) {
        return surfaceVelocity.velocityAt(worldPoint);
    }

    /** Rotates a passenger's horizontal yaw by this frame's tick yaw increment. */
    public float transportYaw(float previousYawDegrees) {
        return previousYawDegrees + deltaYawDegrees;
    }

    /** Rotates a world velocity vector into the new frame orientation (for spinning platforms). */
    public Vec3 transportVelocityDirection(Vec3 worldVelocity) {
        Objects.requireNonNull(worldVelocity, "worldVelocity");
        Vector3f v = deltaTransform.transformDirection(
                (float) worldVelocity.x, (float) worldVelocity.y, (float) worldVelocity.z, new Vector3f());
        return new Vec3(v.x, v.y, v.z);
    }

    public Vec3 worldToLocal(Vec3 worldPoint) {
        Vector3f p = currentInverse.transformPosition(
                (float) worldPoint.x, (float) worldPoint.y, (float) worldPoint.z, new Vector3f());
        return new Vec3(p.x, p.y, p.z);
    }

    public Vec3 localToWorld(Vec3 localPoint) {
        Vector3f p = currentWorld.transformPosition(
                (float) localPoint.x, (float) localPoint.y, (float) localPoint.z, new Vector3f());
        return new Vec3(p.x, p.y, p.z);
    }

    private static float computeDeltaYawDegrees(Matrix4f prev, Matrix4f curr) {
        Vector3f prevFwd = prev.transformDirection(new Vector3f(0.0F, 0.0F, 1.0F));
        Vector3f currFwd = curr.transformDirection(new Vector3f(0.0F, 0.0F, 1.0F));
        double prevLen = Math.hypot(prevFwd.x, prevFwd.z);
        double currLen = Math.hypot(currFwd.x, currFwd.z);
        if (prevLen <= 1.0E-5 || currLen <= 1.0E-5) {
            return 0.0F;
        }
        // Minecraft yaw: atan2(-x, z)
        double prevYaw = Math.toDegrees(Math.atan2(-prevFwd.x, prevFwd.z));
        double currYaw = Math.toDegrees(Math.atan2(-currFwd.x, currFwd.z));
        double diff = ((currYaw - prevYaw + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return (float) diff;
    }

    public Quaternionf deltaRotation() {
        return deltaTransform.getUnnormalizedRotation(new Quaternionf()).normalize();
    }
}
