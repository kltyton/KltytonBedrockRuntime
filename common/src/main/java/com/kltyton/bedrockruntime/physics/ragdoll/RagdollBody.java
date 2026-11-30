package com.kltyton.bedrockruntime.physics.ragdoll;

import java.util.Objects;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Mutable per-bone rigid-body particle state used by {@link RagdollXpbdSolver}.
 */
public final class RagdollBody {
    private final RagdollDefinition.BodySpec spec;
    final Vector3f position = new Vector3f();
    final Vector3f previousPosition = new Vector3f();
    final Vector3f velocity = new Vector3f();
    final Quaternionf orientation = new Quaternionf();
    final Quaternionf previousOrientation = new Quaternionf();
    final Vector3f angularVelocity = new Vector3f();
    final float invMass;
    final float invInertia;
    boolean kinematic;
    boolean sleeping;
    int sleepCounter;

    public RagdollBody(RagdollDefinition.BodySpec spec) {
        this.spec = Objects.requireNonNull(spec, "spec");
        this.kinematic = spec.kinematic();
        this.invMass = kinematic ? 0.0F : (1.0F / spec.mass());
        float approxInertia = Math.max(0.01F, 0.4F * spec.mass() * (spec.radius() * spec.radius() + spec.halfLength() * spec.halfLength()));
        this.invInertia = kinematic ? 0.0F : (1.0F / approxInertia);
    }

    public RagdollDefinition.BodySpec spec() {
        return spec;
    }

    public String boneName() {
        return spec.boneName();
    }

    public Vector3f position(Vector3f target) {
        return target.set(position);
    }

    public Vector3f velocity(Vector3f target) {
        return target.set(velocity);
    }

    public Quaternionf orientation(Quaternionf target) {
        return target.set(orientation);
    }

    public boolean isKinematic() {
        return kinematic;
    }

    public void setKinematic(boolean kinematic) {
        this.kinematic = kinematic;
    }

    public boolean isSleeping() {
        return sleeping;
    }

    public void wake() {
        this.sleeping = false;
        this.sleepCounter = 0;
    }

    public void teleport(Vector3f worldPos, Quaternionf worldRot, Vector3f initialVelocity) {
        this.position.set(worldPos);
        this.previousPosition.set(worldPos);
        this.orientation.set(worldRot).normalize();
        this.previousOrientation.set(this.orientation);
        this.velocity.set(initialVelocity == null ? new Vector3f() : initialVelocity);
        this.angularVelocity.zero();
        wake();
    }

    public void applyImpulse(Vector3f impulse, Vector3f worldApplicationPoint) {
        if (kinematic || invMass <= 0.0F) {
            return;
        }
        wake();
        velocity.fma(invMass, impulse);
        if (worldApplicationPoint != null) {
            Vector3f r = new Vector3f(worldApplicationPoint).sub(position);
            Vector3f torqueImpulse = r.cross(impulse);
            angularVelocity.fma(invInertia, torqueImpulse);
        }
    }

    float effectiveInvMass() {
        return kinematic ? 0.0F : invMass;
    }

    float effectiveInvInertia() {
        return kinematic ? 0.0F : invInertia;
    }
}
