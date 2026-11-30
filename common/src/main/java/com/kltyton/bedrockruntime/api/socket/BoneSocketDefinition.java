package com.kltyton.bedrockruntime.api.socket;

import java.util.Objects;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Immutable attachment socket bound to either a named bone or a Bedrock {@code ModelLocator}.
 */
public final class BoneSocketDefinition {
    private final String name;
    private final String parentBoneOrLocator;
    private final Vector3f localOffset;
    private final Vector3f localRotationRadians;
    private final Vector3f localScale;
    private final boolean inheritPosition;
    private final boolean inheritRotation;
    private final boolean inheritScale;
    private final Matrix4f localMatrix;

    public BoneSocketDefinition(String name, String parentBoneOrLocator,
                                Vector3f localOffset, Vector3f localRotationRadians, Vector3f localScale,
                                boolean inheritPosition, boolean inheritRotation, boolean inheritScale) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Socket name must not be blank");
        }
        if (parentBoneOrLocator == null || parentBoneOrLocator.isBlank()) {
            throw new IllegalArgumentException("parentBoneOrLocator must not be blank");
        }
        this.name = name;
        this.parentBoneOrLocator = parentBoneOrLocator;
        this.localOffset = new Vector3f(localOffset == null ? new Vector3f() : localOffset);
        this.localRotationRadians = new Vector3f(localRotationRadians == null ? new Vector3f() : localRotationRadians);
        this.localScale = new Vector3f(localScale == null ? new Vector3f(1, 1, 1) : localScale);
        this.inheritPosition = inheritPosition;
        this.inheritRotation = inheritRotation;
        this.inheritScale = inheritScale;

        this.localMatrix = new Matrix4f()
                .translate(this.localOffset)
                .rotateZ(this.localRotationRadians.z)
                .rotateY(this.localRotationRadians.y)
                .rotateX(this.localRotationRadians.x)
                .scale(this.localScale);
    }

    public static BoneSocketDefinition of(String name, String parentBoneOrLocator) {
        return new BoneSocketDefinition(name, parentBoneOrLocator,
                new Vector3f(), new Vector3f(), new Vector3f(1, 1, 1), true, true, true);
    }

    public String name() {
        return name;
    }

    public String parentBoneOrLocator() {
        return parentBoneOrLocator;
    }

    public Vector3f localOffset() {
        return new Vector3f(localOffset);
    }

    public Vector3f localRotationRadians() {
        return new Vector3f(localRotationRadians);
    }

    public Vector3f localScale() {
        return new Vector3f(localScale);
    }

    public boolean inheritPosition() {
        return inheritPosition;
    }

    public boolean inheritRotation() {
        return inheritRotation;
    }

    public boolean inheritScale() {
        return inheritScale;
    }

    public Matrix4f localMatrix() {
        return new Matrix4f(localMatrix);
    }
}
