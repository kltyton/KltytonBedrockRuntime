package com.kltyton.bedrockruntime.physics.articulated;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kltyton.bedrockruntime.api.data.builtin.material.ObbCollisionMaterial;
import com.kltyton.bedrockruntime.geometry.obb.ObbGeometry;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Multi-joint articulated rigid-body collision solver for mechanical entities, robotic arms,
 * multi-segment tails, and vehicles (K27).
 *
 * <p>Solves external OBB contacts together with parent-child ball/hinge/fixed joint anchor constraints
 * via iterative projected Gauss-Seidel impulse propagation so collisions on any child limb transmit
 * physically consistent reaction forces and torques across the articulated chain.</p>
 */
public final class ArticulatedCollisionSolver {
    private static final double EPSILON = 1.0E-8;

    private final Map<String, ArticulatedLink> links = new LinkedHashMap<>();
    private final List<ArticulatedJoint> joints = new ArrayList<>();

    public ArticulatedLink addLink(ArticulatedLink link) {
        Objects.requireNonNull(link, "link");
        links.put(link.name(), link);
        return link;
    }

    public void addJoint(ArticulatedJoint joint) {
        Objects.requireNonNull(joint, "joint");
        joints.add(joint);
    }

    public ArticulatedLink link(String name) {
        return links.get(name);
    }

    public Map<String, ArticulatedLink> links() {
        return Collections.unmodifiableMap(links);
    }

    public List<ArticulatedJoint> joints() {
        return Collections.unmodifiableList(joints);
    }

    /**
     * Resolves all active contacts between articulated links and external static/dynamic OBB obstacles,
     * coupling contact impulses with joint constraints over {@code iterations} PGS passes.
     */
    public SolveStats solveContacts(List<ObbGeometry> externalObstacles, double deltaSeconds, int iterations) {
        Objects.requireNonNull(externalObstacles, "externalObstacles");
        int iters = Math.max(1, iterations);
        double dt = deltaSeconds > 1.0E-5 ? deltaSeconds : 0.05;

        List<LinkContact> contacts = new ArrayList<>();
        for (ArticulatedLink link : links.values()) {
            if (link.invMass <= 0.0) {
                continue;
            }
            ObbGeometry linkObb = link.worldObb();
            for (ObbGeometry obstacle : externalObstacles) {
                if (!linkObb.worldBounds().intersects(obstacle.worldBounds())) {
                    continue;
                }
                linkObb.overlap(obstacle).ifPresent(ov ->
                        contacts.add(new LinkContact(link, ov, linkObb.estimateContactPoint(obstacle, ov))));
            }
        }

        if (contacts.isEmpty() && joints.isEmpty()) {
            return new SolveStats(0, 0);
        }

        int jointCorrections = 0;
        for (int iter = 0; iter < iters; iter++) {
            // 1. Solve contact velocity + torque impulses on hit links
            for (LinkContact lc : contacts) {
                ArticulatedLink link = lc.link;
                Vec3 n = lc.overlap.normal();
                if (n.lengthSqr() <= EPSILON) {
                    continue;
                }
                n = n.normalize();
                Vec3 r = lc.contactPoint.subtract(link.position);
                Vec3 velAtPoint = link.linearVelocity.add(link.angularVelocity.cross(r));
                double vn = velAtPoint.dot(n);
                double bias = Math.max(0.0, lc.overlap.depth() - 0.002) * (0.20 / dt);
                double restitution = (link.material.restitution() > 0.0 && vn < -0.15)
                        ? (-link.material.restitution() * vn) : 0.0;

                Vec3 rxn = r.cross(n);
                double effectiveInvMass = link.invMass + rxn.lengthSqr() * link.invInertia;
                if (effectiveInvMass <= EPSILON) {
                    continue;
                }
                double dLambda = (-vn + Math.max(bias, restitution)) / effectiveInvMass;
                double oldN = lc.accumulatedNormal;
                double newN = Math.max(0.0, oldN + dLambda);
                double applied = newN - oldN;
                lc.accumulatedNormal = newN;

                if (Math.abs(applied) > EPSILON) {
                    Vec3 impulse = n.scale(applied);
                    link.applyImpulse(impulse, r);

                    // Friction impulse at contact point
                    Vec3 postVel = link.linearVelocity.add(link.angularVelocity.cross(r));
                    Vec3 tang = postVel.subtract(n.scale(postVel.dot(n)));
                    double tangLen = tang.length();
                    if (tangLen > EPSILON) {
                        Vec3 tDir = tang.scale(-1.0 / tangLen);
                        Vec3 rxt = r.cross(tDir);
                        double tInvMass = link.invMass + rxt.lengthSqr() * link.invInertia;
                        double jT = Math.min(tangLen / Math.max(EPSILON, tInvMass),
                                link.material.dynamicFriction() * newN);
                        link.applyImpulse(tDir.scale(jT), r);
                    }
                }
            }

            // 2. Propagate impulses through articulated joints (parent <-> child coupling)
            for (ArticulatedJoint joint : joints) {
                ArticulatedLink parent = links.get(joint.parentLink());
                ArticulatedLink child = links.get(joint.childLink());
                if (parent == null || child == null) {
                    continue;
                }
                if (parent.invMass + child.invMass <= EPSILON) {
                    continue;
                }
                Vec3 rP = rotate(parent.orientation, joint.localAnchorParent());
                Vec3 rC = rotate(child.orientation, joint.localAnchorChild());
                Vec3 pP = parent.position.add(rP);
                Vec3 pC = child.position.add(rC);

                Vec3 vP = parent.linearVelocity.add(parent.angularVelocity.cross(rP));
                Vec3 vC = child.linearVelocity.add(child.angularVelocity.cross(rC));
                Vec3 posError = pC.subtract(pP);
                Vec3 relVel = vC.subtract(vP).add(posError.scale(0.25 / dt));
                double errSpeed = relVel.length();
                if (errSpeed <= EPSILON) {
                    continue;
                }
                Vec3 dir = relVel.scale(1.0 / errSpeed);
                Vec3 rxp = rP.cross(dir);
                Vec3 rxc = rC.cross(dir);
                double denom = parent.invMass + child.invMass
                        + rxp.lengthSqr() * parent.invInertia
                        + rxc.lengthSqr() * child.invInertia
                        + joint.compliance() / (dt * dt);
                if (denom <= EPSILON) {
                    continue;
                }
                Vec3 jImpulse = dir.scale(-errSpeed / denom);
                child.applyImpulse(jImpulse, rC);
                parent.applyImpulse(jImpulse.scale(-1.0), rP);
                jointCorrections++;
            }
        }

        // Integrate updated velocities over dt for dynamic links
        for (ArticulatedLink link : links.values()) {
            if (link.invMass <= 0.0) {
                continue;
            }
            link.position = link.position.add(link.linearVelocity.scale(dt));
            if (link.angularVelocity.lengthSqr() > EPSILON) {
                Quaternionf dq = new Quaternionf(
                        (float) link.angularVelocity.x,
                        (float) link.angularVelocity.y,
                        (float) link.angularVelocity.z,
                        0.0F).mul(link.orientation);
                float halfDt = (float) (0.5 * dt);
                link.orientation.add(dq.x * halfDt, dq.y * halfDt, dq.z * halfDt, dq.w * halfDt).normalize();
            }
        }
        return new SolveStats(contacts.size(), jointCorrections);
    }

    private static Vec3 rotate(Quaternionf q, Vec3 local) {
        Vector3f v = q.transform(new Vector3f((float) local.x, (float) local.y, (float) local.z));
        return new Vec3(v.x, v.y, v.z);
    }

    public static final class ArticulatedLink {
        private final String name;
        private final Vec3 halfExtents;
        private final double invMass;
        private final double invInertia;
        private final ObbCollisionMaterial material;
        private Vec3 position;
        private final Quaternionf orientation;
        private Vec3 linearVelocity = Vec3.ZERO;
        private Vec3 angularVelocity = Vec3.ZERO;

        public ArticulatedLink(String name, Vec3 position, Quaternionf orientation, Vec3 halfExtents,
                               double mass, ObbCollisionMaterial material) {
            this.name = Objects.requireNonNull(name, "name");
            this.position = Objects.requireNonNull(position, "position");
            this.orientation = orientation == null ? new Quaternionf() : new Quaternionf(orientation).normalize();
            this.halfExtents = Objects.requireNonNull(halfExtents, "halfExtents");
            this.invMass = mass <= 0.0 ? 0.0 : (1.0 / mass);
            double rSq = halfExtents.lengthSqr();
            this.invInertia = mass <= 0.0 ? 0.0 : (1.0 / Math.max(1.0E-4, 0.4 * mass * rSq));
            this.material = material == null ? ObbCollisionMaterial.DEFAULT : material;
        }

        public String name() { return name; }
        public Vec3 position() { return position; }
        public Quaternionf orientation() { return new Quaternionf(orientation); }
        public Vec3 linearVelocity() { return linearVelocity; }
        public Vec3 angularVelocity() { return angularVelocity; }
        public double invMass() { return invMass; }

        public void setLinearVelocity(Vec3 vel) { this.linearVelocity = vel == null ? Vec3.ZERO : vel; }
        public void setAngularVelocity(Vec3 angVel) { this.angularVelocity = angVel == null ? Vec3.ZERO : angVel; }

        void applyImpulse(Vec3 impulse, Vec3 leverArm) {
            if (invMass <= 0.0) {
                return;
            }
            linearVelocity = linearVelocity.add(impulse.scale(invMass));
            angularVelocity = angularVelocity.add(leverArm.cross(impulse).scale(invInertia));
        }

        public ObbGeometry worldObb() {
            Vector3f ax = orientation.transform(new Vector3f(1, 0, 0));
            Vector3f ay = orientation.transform(new Vector3f(0, 1, 0));
            Vector3f az = orientation.transform(new Vector3f(0, 0, 1));
            return ObbGeometry.fromCenterAxesHalfExtents(position,
                    new Vec3(ax.x, ax.y, ax.z),
                    new Vec3(ay.x, ay.y, ay.z),
                    new Vec3(az.x, az.y, az.z),
                    halfExtents);
        }

        public Matrix4f worldMatrix() {
            return new Matrix4f().translationRotate(
                    (float) position.x, (float) position.y, (float) position.z, orientation);
        }
    }

    public record ArticulatedJoint(
            String parentLink,
            String childLink,
            Vec3 localAnchorParent,
            Vec3 localAnchorChild,
            double compliance) {
        public ArticulatedJoint {
            Objects.requireNonNull(parentLink, "parentLink");
            Objects.requireNonNull(childLink, "childLink");
            localAnchorParent = localAnchorParent == null ? Vec3.ZERO : localAnchorParent;
            localAnchorChild = localAnchorChild == null ? Vec3.ZERO : localAnchorChild;
            compliance = Math.max(0.0, compliance);
        }
    }

    public record SolveStats(int contactCount, int jointCorrections) {
    }

    private static final class LinkContact {
        final ArticulatedLink link;
        final ObbGeometry.Overlap overlap;
        final Vec3 contactPoint;
        double accumulatedNormal;

        LinkContact(ArticulatedLink link, ObbGeometry.Overlap overlap, Vec3 contactPoint) {
            this.link = link;
            this.overlap = overlap;
            this.contactPoint = contactPoint;
        }
    }
}
