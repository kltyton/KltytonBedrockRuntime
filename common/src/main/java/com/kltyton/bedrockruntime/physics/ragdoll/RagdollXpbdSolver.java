package com.kltyton.bedrockruntime.physics.ragdoll;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Extended Position Based Dynamics (XPBD) articulated rigid-body ragdoll solver (K33).
 *
 * <p>Solves ball-socket/hinge anchor constraints with multi-pass Gauss-Seidel relaxation, swing-twist
 * angular limits, optional PD powered pose tracking, world contact planes with friction, velocity
 * stability clamping, and per-island sleep/wake hysteresis.</p>
 */
public final class RagdollXpbdSolver {
    private static final float SLEEP_LINEAR_SQ = 0.015F * 0.015F;
    private static final float SLEEP_ANGULAR_SQ = 0.04F * 0.04F;
    private static final float WAKE_LINEAR_SQ = 0.045F * 0.045F;
    private static final float WAKE_ANGULAR_SQ = 0.10F * 0.10F;
    private static final int SLEEP_TICKS_REQUIRED = 25;
    private static final float MAX_LINEAR_SPEED = 40.0F;
    private static final float MAX_ANGULAR_SPEED = 30.0F;
    private static final int CONSTRAINT_RELAXATION_PASSES = 2;

    private final RagdollDefinition definition;
    private final Map<String, RagdollBody> bodies = new LinkedHashMap<>();
    private final List<List<RagdollBody>> islands = new ArrayList<>();
    private final Map<String, Integer> bodyToIsland = new HashMap<>();

    public RagdollXpbdSolver(RagdollDefinition definition) {
        this.definition = Objects.requireNonNull(definition, "definition");
        for (RagdollDefinition.BodySpec spec : definition.bodies().values()) {
            bodies.put(spec.boneName(), new RagdollBody(spec));
        }
        buildIslands();
    }

    private void buildIslands() {
        Map<String, List<String>> adj = new HashMap<>();
        for (String name : bodies.keySet()) {
            adj.put(name, new ArrayList<>());
        }
        for (RagdollDefinition.JointSpec joint : definition.joints()) {
            List<String> pAdj = adj.get(joint.parentBone());
            List<String> cAdj = adj.get(joint.childBone());
            if (pAdj != null && cAdj != null) {
                pAdj.add(joint.childBone());
                cAdj.add(joint.parentBone());
            }
        }
        Set<String> visited = new HashSet<>();
        for (String start : bodies.keySet()) {
            if (!visited.add(start)) {
                continue;
            }
            int islandId = islands.size();
            List<RagdollBody> members = new ArrayList<>();
            ArrayDeque<String> queue = new ArrayDeque<>();
            queue.add(start);
            while (!queue.isEmpty()) {
                String cur = queue.removeFirst();
                RagdollBody b = bodies.get(cur);
                if (b != null) {
                    members.add(b);
                    bodyToIsland.put(cur, islandId);
                }
                for (String next : adj.getOrDefault(cur, List.of())) {
                    if (visited.add(next)) {
                        queue.addLast(next);
                    }
                }
            }
            islands.add(List.copyOf(members));
        }
    }

    public int islandCount() {
        return islands.size();
    }

    public boolean isIslandSleeping(int islandIndex) {
        if (islandIndex < 0 || islandIndex >= islands.size()) {
            return true;
        }
        for (RagdollBody body : islands.get(islandIndex)) {
            if (!body.kinematic && !body.sleeping) {
                return false;
            }
        }
        return true;
    }

    public void wakeIsland(String boneName) {
        Integer islandId = bodyToIsland.get(boneName);
        if (islandId == null) {
            return;
        }
        for (RagdollBody body : islands.get(islandId)) {
            body.wake();
        }
    }

    public RagdollDefinition definition() {
        return definition;
    }

    public Map<String, RagdollBody> bodies() {
        return Collections.unmodifiableMap(bodies);
    }

    public RagdollBody body(String boneName) {
        return bodies.get(boneName);
    }

    public boolean isAllSleeping() {
        for (RagdollBody body : bodies.values()) {
            if (!body.kinematic && !body.sleeping) {
                return false;
            }
        }
        return true;
    }

    public void wakeAll() {
        for (RagdollBody body : bodies.values()) {
            body.wake();
        }
    }

    public void applyImpulse(String boneName, Vector3f impulse, Vector3f worldPoint) {
        RagdollBody target = bodies.get(boneName);
        if (target != null) {
            wakeIsland(boneName);
            target.applyImpulse(impulse, worldPoint);
        }
    }

    /**
     * Advances the ragdoll by {@code deltaSeconds}.
     *
     * @param poweredTargetOrientations optional per-bone target world orientations for partial powered ragdoll springs
     * @param poweredStiffness          stiffness in [0, 1] pulling dynamic bones softly toward powered targets (0 = pure ragdoll)
     */
    public void step(double deltaSeconds, RagdollCollisionProbe probe,
                     Map<String, Quaternionf> poweredTargetOrientations, float poweredStiffness) {
        if (deltaSeconds <= 0.0 || isAllSleeping()) {
            return;
        }
        com.kltyton.bedrockruntime.api.metrics.RuntimeMetrics.recordXpbdStep();
        RagdollCollisionProbe effectiveProbe = probe == null ? RagdollCollisionProbe.NONE : probe;
        int substeps = definition.substeps();
        float h = (float) Math.min(0.1, deltaSeconds) / substeps;
        float invH = 1.0F / Math.max(1.0E-5F, h);

        for (int s = 0; s < substeps; s++) {
            // 1. Predict positions and orientations under gravity (skipping sleeping islands).
            for (RagdollBody body : bodies.values()) {
                if (body.kinematic || body.sleeping) {
                    continue;
                }
                body.previousPosition.set(body.position);
                body.previousOrientation.set(body.orientation);

                body.velocity.y += definition.gravity() * h;
                clampSpeed(body.velocity, MAX_LINEAR_SPEED);
                body.position.fma(h, body.velocity);

                // Quaternion angular integration: q' = normalize(q + 0.5 * h * (w, 0) * q)
                clampSpeed(body.angularVelocity, MAX_ANGULAR_SPEED);
                Quaternionf dq = new Quaternionf(body.angularVelocity.x, body.angularVelocity.y, body.angularVelocity.z, 0.0F)
                        .mul(body.orientation);
                body.orientation.add(dq.x * 0.5F * h, dq.y * 0.5F * h, dq.z * 0.5F * h, dq.w * 0.5F * h).normalize();

                // Optional powered PD pull toward animated pose for partial ragdoll mode.
                if (poweredStiffness > 1.0E-5F && poweredTargetOrientations != null) {
                    Quaternionf target = poweredTargetOrientations.get(body.boneName());
                    if (target != null) {
                        body.orientation.slerp(target, Math.min(0.6F, poweredStiffness * h * 15.0F)).normalize();
                    }
                }
            }

            // 2. Solve inter-bone positional and angular joint constraints (multi-pass Gauss-Seidel relaxation).
            for (int pass = 0; pass < CONSTRAINT_RELAXATION_PASSES; pass++) {
                for (RagdollDefinition.JointSpec joint : definition.joints()) {
                    RagdollBody parent = bodies.get(joint.parentBone());
                    RagdollBody child = bodies.get(joint.childBone());
                    if (parent == null || child == null || (parent.sleeping && child.sleeping)) {
                        continue;
                    }
                    solvePositionalJoint(parent, child, joint, h);
                    solveAngularJointLimit(parent, child, joint);
                }
            }

            // 3. Solve environment collisions with linear and rotational Coulomb friction.
            for (RagdollBody body : bodies.values()) {
                if (body.kinematic || body.sleeping) {
                    continue;
                }
                Optional<RagdollCollisionProbe.ContactPlane> hitOpt =
                        effectiveProbe.collideSphere(body.position, body.spec().radius());
                if (hitOpt.isPresent()) {
                    RagdollCollisionProbe.ContactPlane contact = hitOpt.get();
                    if (contact.penetrationDepth() > 0.0F) {
                        body.position.fma(contact.penetrationDepth(), contact.normal());
                        // Tangential Coulomb friction via previousPosition projection.
                        Vector3f disp = new Vector3f(body.position).sub(body.previousPosition);
                        float vn = disp.dot(contact.normal());
                        Vector3f tangent = disp.sub(new Vector3f(contact.normal()).mul(vn));
                        float mu = Math.min(0.95F, contact.friction());
                        body.position.fma(-mu, tangent);
                        // Rotational rolling/sliding friction while resting on a contact surface.
                        body.orientation.slerp(body.previousOrientation, mu * 0.5F).normalize();
                    }
                }
            }

            // 4. Derive velocities, clamp outliers, and apply damping.
            for (RagdollBody body : bodies.values()) {
                if (body.kinematic || body.sleeping) {
                    continue;
                }
                body.velocity.set(body.position).sub(body.previousPosition).mul(invH);
                Quaternionf qDelta = new Quaternionf(body.orientation)
                        .mul(new Quaternionf(body.previousOrientation).conjugate());
                if (qDelta.w < 0.0F) {
                    qDelta.set(-qDelta.x, -qDelta.y, -qDelta.z, -qDelta.w);
                }
                body.angularVelocity.set(qDelta.x * 2.0F * invH, qDelta.y * 2.0F * invH, qDelta.z * 2.0F * invH);

                float linDamp = Math.max(0.0F, 1.0F - body.spec().linearDamping() * h * 12.0F);
                float angDamp = Math.max(0.0F, 1.0F - body.spec().angularDamping() * h * 15.0F);
                body.velocity.mul(linDamp);
                body.angularVelocity.mul(angDamp);
                clampSpeed(body.velocity, MAX_LINEAR_SPEED);
                clampSpeed(body.angularVelocity, MAX_ANGULAR_SPEED);
            }
        }

        // 5. Update per-island sleep state with wake/sleep hysteresis (K33).
        for (List<RagdollBody> island : islands) {
            boolean allCalm = true;
            boolean anyExceededWake = false;
            for (RagdollBody body : island) {
                if (body.kinematic) {
                    continue;
                }
                float linSq = body.velocity.lengthSquared();
                float angSq = body.angularVelocity.lengthSquared();
                if (linSq > SLEEP_LINEAR_SQ || angSq > SLEEP_ANGULAR_SQ) {
                    allCalm = false;
                }
                if (linSq > WAKE_LINEAR_SQ || angSq > WAKE_ANGULAR_SQ) {
                    anyExceededWake = true;
                }
            }
            if (allCalm) {
                boolean readyToSleep = true;
                for (RagdollBody body : island) {
                    if (body.kinematic) continue;
                    body.sleepCounter++;
                    if (body.sleepCounter < SLEEP_TICKS_REQUIRED) {
                        readyToSleep = false;
                    }
                }
                if (readyToSleep) {
                    for (RagdollBody body : island) {
                        if (body.kinematic) continue;
                        body.sleeping = true;
                        body.velocity.zero();
                        body.angularVelocity.zero();
                    }
                }
            } else if (anyExceededWake) {
                for (RagdollBody body : island) {
                    if (!body.kinematic) {
                        body.wake();
                    }
                }
            } else {
                for (RagdollBody body : island) {
                    if (!body.kinematic) {
                        body.sleepCounter = Math.max(0, body.sleepCounter - 1);
                    }
                }
            }
        }
    }

    private static void clampSpeed(Vector3f v, float maxSpeed) {
        float lenSq = v.lengthSquared();
        if (lenSq > maxSpeed * maxSpeed) {
            v.mul(maxSpeed / (float) Math.sqrt(lenSq));
        }
    }

    private static void solvePositionalJoint(RagdollBody parent, RagdollBody child,
                                             RagdollDefinition.JointSpec joint, float h) {
        float w1 = parent.effectiveInvMass();
        float w2 = child.effectiveInvMass();
        if (w1 + w2 <= 0.0F) {
            return;
        }
        Vector3f r1 = parent.orientation.transform(new Vector3f(joint.localAnchorParent()));
        Vector3f r2 = child.orientation.transform(new Vector3f(joint.localAnchorChild()));
        Vector3f p1 = new Vector3f(parent.position).add(r1);
        Vector3f p2 = new Vector3f(child.position).add(r2);

        Vector3f diff = new Vector3f(p2).sub(p1);
        float dist = diff.length();
        if (dist <= 1.0E-6F) {
            return;
        }
        Vector3f n = diff.div(dist);
        Vector3f rxn1 = new Vector3f(r1).cross(n);
        Vector3f rxn2 = new Vector3f(r2).cross(n);
        float wRot1 = rxn1.lengthSquared() * parent.effectiveInvInertia();
        float wRot2 = rxn2.lengthSquared() * child.effectiveInvInertia();
        float alpha = joint.compliance() / (h * h);
        float denom = w1 + w2 + wRot1 + wRot2 + alpha;
        if (denom <= 1.0E-8F) {
            return;
        }
        float lambda = -dist / denom;
        Vector3f impulse = new Vector3f(n).mul(lambda);

        if (w1 > 0.0F) {
            parent.position.fma(-w1, impulse);
            Vector3f dRot1 = new Vector3f(r1).cross(impulse).mul(-parent.effectiveInvInertia());
            applySmallRotation(parent.orientation, dRot1);
        }
        if (w2 > 0.0F) {
            child.position.fma(w2, impulse);
            Vector3f dRot2 = new Vector3f(r2).cross(impulse).mul(child.effectiveInvInertia());
            applySmallRotation(child.orientation, dRot2);
        }
    }

    private static void solveAngularJointLimit(RagdollBody parent, RagdollBody child,
                                               RagdollDefinition.JointSpec joint) {
        float wi1 = parent.effectiveInvInertia();
        float wi2 = child.effectiveInvInertia();
        if (wi1 + wi2 <= 0.0F) {
            return;
        }
        Quaternionf rel = new Quaternionf(parent.orientation).conjugate().mul(child.orientation).normalize();
        if (rel.w < 0.0F) {
            rel.set(-rel.x, -rel.y, -rel.z, -rel.w);
        }

        Vector3f axis = joint.twistAxis();
        Vector3f r = new Vector3f(rel.x, rel.y, rel.z);
        float proj = r.dot(axis);
        Quaternionf twist = new Quaternionf(axis.x * proj, axis.y * proj, axis.z * proj, rel.w);
        if (twist.lengthSquared() < 1.0E-10F) {
            twist.identity();
        } else {
            twist.normalize();
        }
        Quaternionf swing = new Quaternionf(rel).mul(new Quaternionf(twist).conjugate()).normalize();
        if (swing.w < 0.0F) {
            swing.set(-swing.x, -swing.y, -swing.z, -swing.w);
        }

        boolean violated = false;
        Quaternionf clampedSwing = swing;
        if (joint.jointType() == RagdollDefinition.JointType.HINGE) {
            clampedSwing = new Quaternionf();
            violated = swing.w < 0.9999F;
        } else {
            float swingAngle = 2.0F * (float) Math.acos(Math.max(-1.0F, Math.min(1.0F, swing.w)));
            if (swingAngle > joint.maxSwingRad() && swingAngle > 1.0E-5F) {
                Vector3f sAxis = new Vector3f(swing.x, swing.y, swing.z);
                if (sAxis.lengthSquared() > 1.0E-10F) {
                    sAxis.normalize();
                    clampedSwing = new Quaternionf().fromAxisAngleRad(sAxis, joint.maxSwingRad());
                    violated = true;
                }
            }
        }

        float sinHalf = (float) Math.sqrt(Math.max(0.0F, 1.0F - twist.w * twist.w));
        float twistAngle = 2.0F * (float) Math.atan2(sinHalf, twist.w);
        if (twist.x * axis.x + twist.y * axis.y + twist.z * axis.z < 0.0F) {
            twistAngle = -twistAngle;
        }
        float clampedTwistAngle = Math.max(joint.minTwistRad(), Math.min(joint.maxTwistRad(), twistAngle));
        if (Math.abs(clampedTwistAngle - twistAngle) > 1.0E-4F) {
            violated = true;
        }
        if (!violated) {
            return;
        }

        Quaternionf targetRel = new Quaternionf(clampedSwing)
                .mul(new Quaternionf().fromAxisAngleRad(axis, clampedTwistAngle)).normalize();
        Quaternionf targetChild = new Quaternionf(parent.orientation).mul(targetRel).normalize();
        float childWeight = wi2 / (wi1 + wi2);
        child.orientation.slerp(targetChild, childWeight).normalize();
        if (wi1 > 0.0F) {
            Quaternionf targetParent = new Quaternionf(child.orientation)
                    .mul(new Quaternionf(targetRel).conjugate()).normalize();
            parent.orientation.slerp(targetParent, 1.0F - childWeight).normalize();
        }
    }

    private static void applySmallRotation(Quaternionf q, Vector3f dTheta) {
        Quaternionf dq = new Quaternionf(dTheta.x, dTheta.y, dTheta.z, 0.0F).mul(q);
        q.add(dq.x, dq.y, dq.z, dq.w).normalize();
    }
}
