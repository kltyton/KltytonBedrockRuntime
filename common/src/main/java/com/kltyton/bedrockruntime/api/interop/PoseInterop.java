package com.kltyton.bedrockruntime.api.interop;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import com.kltyton.bedrockruntime.api.geometry.query.ObbServerGeometry;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ModelPoseSnapshot;
import com.kltyton.bedrockruntime.api.socket.BoneSockets;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Unified zero-hard-dependency Pose, Socket, and Transform provider contracts (C10, C11, C12).
 *
 * <p>Implements the ecosystem-wide {@link PoseProvider}, {@link SocketProvider}, and
 * {@link TransformProvider} interfaces and provides an optional external pose-collaborator registry
 * so KBR Lite can consume final player poses from PALMore or external libraries without compile-time
 * coupling.</p>
 */
public final class PoseInterop {
    private static final CopyOnWriteArrayList<RegisteredCollaborator> EXTERNAL_COLLABORATORS =
            new CopyOnWriteArrayList<>();

    private PoseInterop() {
    }

    /** Immutable 6-DOF socket/locator transform aligned with AnimCue {@code SceneSocket.Transform}. */
    public record SocketTransform(Vec3 position, Quaternionf orientation, Vec3 normal) {
        public SocketTransform {
            Objects.requireNonNull(position, "position");
            orientation = orientation == null ? new Quaternionf() : new Quaternionf(orientation).normalize();
            if (normal == null || normal.lengthSqr() <= 1.0E-8) {
                Vector3f fwd = orientation.transform(new Vector3f(0.0F, 0.0F, 1.0F));
                normal = new Vec3(fwd.x, fwd.y, fwd.z);
            } else {
                normal = normal.normalize();
            }
        }

        @Override
        public Quaternionf orientation() {
            return new Quaternionf(orientation);
        }

        public static SocketTransform fromMatrix(Matrix4f matrix) {
            Objects.requireNonNull(matrix, "matrix");
            Vec3 pos = CoordinateSemantics.translationOf(matrix);
            Quaternionf rot = CoordinateSemantics.rotationOf(matrix);
            Vector3f fwd = rot.transform(new Vector3f(0.0F, 0.0F, 1.0F));
            return new SocketTransform(pos, rot, new Vec3(fwd.x, fwd.y, fwd.z));
        }

        public Matrix4f toMatrix() {
            return CoordinateSemantics.matrixFromTransform(position, orientation);
        }

        public SocketTransform composeLocal(Vec3 localOffsetBlocks, Vec3 localEulerDegrees) {
            Quaternionf q = new Quaternionf(orientation);
            Vec3 worldPos = position;
            if (localOffsetBlocks != null && localOffsetBlocks.lengthSqr() > 1.0E-10) {
                Vector3f v = new Vector3f((float) localOffsetBlocks.x, (float) localOffsetBlocks.y, (float) localOffsetBlocks.z);
                q.transform(v);
                worldPos = position.add(v.x, v.y, v.z);
            }
            if (localEulerDegrees != null && localEulerDegrees.lengthSqr() > 1.0E-10) {
                q.rotateZYX(
                        (float) Math.toRadians(localEulerDegrees.z),
                        (float) Math.toRadians(localEulerDegrees.y),
                        (float) Math.toRadians(localEulerDegrees.x));
            }
            Vector3f fwd = q.transform(new Vector3f(0.0F, 0.0F, 1.0F));
            return new SocketTransform(worldPos, q, new Vec3(fwd.x, fwd.y, fwd.z));
        }

        public SocketTransform lerp(SocketTransform other, double alpha) {
            double t = Math.max(0.0, Math.min(1.0, alpha));
            return new SocketTransform(
                    position.lerp(other.position, t),
                    new Quaternionf(orientation).slerp(other.orientation, (float) t).normalize(),
                    normal.lerp(other.normal, t));
        }
    }

    public record PoseContext(Entity entity, double gameTime, float partialTick) {
        public PoseContext {
            partialTick = TimeSemantics.clampPartialTick(partialTick);
        }
    }

    @FunctionalInterface
    public interface PoseProvider {
        Optional<ModelPoseSnapshot> sample(PoseContext context);
    }

    @FunctionalInterface
    public interface SocketProvider {
        Optional<SocketTransform> getSocketTransform(String socketName);
    }

    @FunctionalInterface
    public interface TransformProvider {
        Optional<SocketTransform> sample(float partialTick);
    }

    /** Optional external pose provider hook (e.g., PALMore final player pose collaborator). */
    @FunctionalInterface
    public interface ExternalPoseCollaborator {
        Optional<ModelPoseSnapshot> sampleExternalPose(PoseContext context);
    }

    private record RegisteredCollaborator(String id, int priority, ExternalPoseCollaborator collaborator) {
    }

    public static void registerExternalPoseCollaborator(String id, int priority, ExternalPoseCollaborator collaborator) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(collaborator, "collaborator");
        EXTERNAL_COLLABORATORS.removeIf(e -> e.id().equals(id));
        EXTERNAL_COLLABORATORS.add(new RegisteredCollaborator(id, priority, collaborator));
        EXTERNAL_COLLABORATORS.sort(Comparator.comparingInt(RegisteredCollaborator::priority).reversed());
    }

    public static void unregisterExternalPoseCollaborator(String id) {
        if (id != null) {
            EXTERNAL_COLLABORATORS.removeIf(e -> e.id().equals(id));
        }
    }

    public static List<String> externalCollaboratorIds() {
        return EXTERNAL_COLLABORATORS.stream().map(RegisteredCollaborator::id).toList();
    }

    /** Default KBR Lite {@link PoseProvider} querying KBR poses with optional external collaborator fallback. */
    public static PoseProvider defaultPoseProvider() {
        return context -> {
            if (context == null || context.entity() == null) {
                return Optional.empty();
            }
            Optional<ModelPoseSnapshot> kbrPose = Double.isFinite(context.gameTime()) && context.gameTime() > 0.0
                    ? ObbServerGeometry.poseSnapshotAt(context.entity(), context.gameTime())
                    : ObbServerGeometry.poseSnapshot(context.entity());
            if (kbrPose.isPresent()) {
                return kbrPose;
            }
            for (RegisteredCollaborator entry : EXTERNAL_COLLABORATORS) {
                try {
                    Optional<ModelPoseSnapshot> external = entry.collaborator().sampleExternalPose(context);
                    if (external != null && external.isPresent()) {
                        return external;
                    }
                } catch (RuntimeException ignored) {
                    // Isolate optional collaborator failures.
                }
            }
            return Optional.empty();
        };
    }

    /** Creates a {@link SocketProvider} bound to {@code entity} backed by {@link BoneSockets} and locators. */
    public static SocketProvider socketProviderFor(Entity entity) {
        Objects.requireNonNull(entity, "entity");
        return socketName -> {
            if (socketName == null || socketName.isBlank()) {
                return Optional.empty();
            }
            Optional<Matrix4f> socketMat = BoneSockets.worldTransform(entity, socketName);
            if (socketMat.isPresent()) {
                return Optional.of(SocketTransform.fromMatrix(socketMat.get()));
            }
            Optional<ModelPoseSnapshot> snap = defaultPoseProvider().sample(new PoseContext(entity, 0.0, 0.0F));
            if (snap.isPresent()) {
                Optional<Matrix4f> loc = snap.get().locatorWorldMatrix(socketName);
                if (loc.isPresent()) {
                    return Optional.of(SocketTransform.fromMatrix(loc.get()));
                }
                Optional<Matrix4f> bone = snap.get().boneWorldMatrix(socketName);
                if (bone.isPresent()) {
                    return Optional.of(SocketTransform.fromMatrix(bone.get()));
                }
            }
            return Optional.empty();
        };
    }

    public static void clearCollaborators() {
        EXTERNAL_COLLABORATORS.clear();
    }
}
