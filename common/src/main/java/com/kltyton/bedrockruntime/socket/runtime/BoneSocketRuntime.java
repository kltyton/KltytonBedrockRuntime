package com.kltyton.bedrockruntime.socket.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.kltyton.bedrockruntime.api.geometry.query.ObbServerGeometry;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ModelPoseSnapshot;
import com.kltyton.bedrockruntime.api.geometry.snapshot.ObbPartGeometrySnapshot;
import com.kltyton.bedrockruntime.api.socket.BoneSocketAttachment;
import com.kltyton.bedrockruntime.api.socket.BoneSocketDefinition;
import com.kltyton.bedrockruntime.model.registry.ServerBedrockAssetRegistry;
import com.kltyton.bedrockruntime.server.pose.ServerKeyframeEffectBridge;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Runtime registry and world-transform resolver for Bone Sockets and their active attachments.
 */
public final class BoneSocketRuntime {
    private static final Map<String, Map<String, BoneSocketDefinition>> MODEL_SOCKETS = new ConcurrentHashMap<>();
    private static final Map<UUID, EntitySocketState> ENTITY_STATES = new ConcurrentHashMap<>();

    private BoneSocketRuntime() {
    }

    public static void registerModelSocket(String modelId, BoneSocketDefinition socket) {
        String key = ServerBedrockAssetRegistry.normalizeResourceId(modelId);
        Objects.requireNonNull(socket, "socket");
        MODEL_SOCKETS.computeIfAbsent(key, ignored -> new ConcurrentHashMap<>()).put(socket.name(), socket);
    }

    public static void registerEntitySocket(Entity entity, BoneSocketDefinition socket) {
        Objects.requireNonNull(entity, "entity");
        Objects.requireNonNull(socket, "socket");
        EntitySocketState state = ENTITY_STATES.computeIfAbsent(entity.getUUID(), ignored -> new EntitySocketState(entity));
        state.host = entity;
        state.sockets.put(socket.name(), socket);
    }

    public static void attach(Entity host, BoneSocketAttachment attachment) {
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(attachment, "attachment");
        EntitySocketState state = ENTITY_STATES.computeIfAbsent(host.getUUID(), ignored -> new EntitySocketState(host));
        state.host = host;
        state.attachments.put(attachment.attachmentId(), attachment);
    }

    public static boolean detach(Entity host, String attachmentId) {
        if (host == null || attachmentId == null) {
            return false;
        }
        EntitySocketState state = ENTITY_STATES.get(host.getUUID());
        return state != null && state.attachments.remove(attachmentId) != null;
    }

    public static void detachAll(Entity host) {
        if (host == null) {
            return;
        }
        EntitySocketState state = ENTITY_STATES.get(host.getUUID());
        if (state != null) {
            state.attachments.clear();
        }
    }

    public static List<BoneSocketAttachment> attachments(Entity host) {
        if (host == null) {
            return List.of();
        }
        EntitySocketState state = ENTITY_STATES.get(host.getUUID());
        if (state == null || state.attachments.isEmpty()) {
            return List.of();
        }
        return List.copyOf(state.attachments.values());
    }

    public static Optional<BoneSocketDefinition> resolveSocketDefinition(Entity host, String socketName, String modelId) {
        EntitySocketState state = ENTITY_STATES.get(host.getUUID());
        if (state != null) {
            BoneSocketDefinition custom = state.sockets.get(socketName);
            if (custom != null) {
                return Optional.of(custom);
            }
        }
        if (modelId != null && !modelId.isBlank()) {
            Map<String, BoneSocketDefinition> byModel = MODEL_SOCKETS.get(ServerBedrockAssetRegistry.normalizeResourceId(modelId));
            if (byModel != null && byModel.containsKey(socketName)) {
                return Optional.of(byModel.get(socketName));
            }
        }
        return Optional.empty();
    }

    public static Optional<Matrix4f> worldTransform(Entity host, String socketName) {
        if (host == null || socketName == null || socketName.isBlank()) {
            return Optional.empty();
        }
        Optional<ModelPoseSnapshot> poseOpt = ObbServerGeometry.poseSnapshot(host);
        String modelId = poseOpt.map(ModelPoseSnapshot::modelId).orElse("");
        BoneSocketDefinition def = resolveSocketDefinition(host, socketName, modelId)
                .orElseGet(() -> BoneSocketDefinition.of(socketName, socketName));

        Optional<Matrix4f> parentWorld = Optional.empty();
        if (poseOpt.isPresent()) {
            ModelPoseSnapshot pose = poseOpt.get();
            parentWorld = pose.locatorWorldMatrix(def.parentBoneOrLocator());
            if (parentWorld.isEmpty()) {
                parentWorld = pose.boneWorldMatrix(def.parentBoneOrLocator());
            }
        }
        if (parentWorld.isEmpty()) {
            // Fallback to client-reported OBB snapshot bone transform when server model pose isn't active.
            List<ObbPartGeometrySnapshot> parts = ObbServerGeometry.boneParts(host, "gecko", def.parentBoneOrLocator());
            if (!parts.isEmpty()) {
                parentWorld = Optional.of(parts.get(0).geometry().localToWorld());
            }
        }
        if (parentWorld.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(composeSocketWorld(parentWorld.get(), def));
    }

    public static Optional<Vec3> worldPosition(Entity host, String socketName) {
        return worldTransform(host, socketName).map(m -> {
            Vector3f p = m.transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
            return new Vec3(p.x, p.y, p.z);
        });
    }

    public static Matrix4f composeSocketWorld(Matrix4f parentWorld, BoneSocketDefinition socket) {
        Vector3f pos = new Vector3f();
        Quaternionf rot = new Quaternionf();
        Vector3f scale = new Vector3f(1.0F, 1.0F, 1.0F);
        parentWorld.getTranslation(pos);
        parentWorld.getNormalizedRotation(rot);
        parentWorld.getScale(scale);

        Matrix4f base = new Matrix4f();
        if (socket.inheritPosition()) {
            base.translate(pos);
        }
        if (socket.inheritRotation()) {
            base.rotate(rot);
        }
        if (socket.inheritScale()) {
            base.scale(scale);
        }
        return base.mul(socket.localMatrix());
    }

    /**
     * Drives all Bone Socket attachment kinds on every server tick:
     * <ul>
     *   <li>{@link BoneSocketAttachment.Kind#ENTITY}: synchronizes attached child entity position & orientation</li>
     *   <li>{@link BoneSocketAttachment.Kind#PARTICLE}: spawns Bedrock or vanilla particles at resolved socket position</li>
     *   <li>{@link BoneSocketAttachment.Kind#ITEM} &amp; {@link BoneSocketAttachment.Kind#SUB_MODEL}:
     *       publishes resolved world transforms via {@link BoneSocketRenderSync} for tracking clients to render</li>
     * </ul>
     */
    public static void tick(MinecraftServer server) {
        Iterator<Map.Entry<UUID, EntitySocketState>> it = ENTITY_STATES.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, EntitySocketState> entry = it.next();
            EntitySocketState state = entry.getValue();
            Entity host = state.host;
            if (host == null || host.isRemoved()) {
                if (host != null && state.hadVisualAttachments && host.level() instanceof ServerLevel level) {
                    BoneSocketRenderSync.publishFromServer(level, host, List.of());
                }
                it.remove();
                continue;
            }
            if (!(host.level() instanceof ServerLevel level)) {
                continue;
            }
            if (state.attachments.isEmpty()) {
                if (state.hadVisualAttachments) {
                    BoneSocketRenderSync.publishFromServer(level, host, List.of());
                    state.hadVisualAttachments = false;
                }
                continue;
            }

            List<BoneSocketRenderSync.VisualEntry> visuals = new ArrayList<>();
            for (BoneSocketAttachment attachment : List.copyOf(state.attachments.values())) {
                Optional<Matrix4f> worldOpt = worldTransform(host, attachment.socketName());
                if (worldOpt.isEmpty()) {
                    continue;
                }
                Matrix4f world = worldOpt.get();
                switch (attachment.kind()) {
                    case ENTITY -> {
                        if (attachment.attachedEntityId() == null) {
                            continue;
                        }
                        Entity child = level.getEntity(attachment.attachedEntityId());
                        if (child == null || child.isRemoved()) {
                            state.attachments.remove(attachment.attachmentId());
                            continue;
                        }
                        Vector3f p = world.transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
                        child.setPos(p.x, p.y, p.z);
                        child.setDeltaMovement(Vec3.ZERO);
                        child.fallDistance = 0.0F;
                        if (attachment.syncOrientation()) {
                            Vector3f forward = world.transformDirection(0.0F, 0.0F, 1.0F, new Vector3f());
                            if (forward.lengthSquared() > 1.0E-6F) {
                                forward.normalize();
                                float yaw = (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
                                float pitch = (float) Math.toDegrees(-Math.asin(Math.max(-1.0F, Math.min(1.0F, forward.y))));
                                child.setYRot(yaw);
                                child.setXRot(pitch);
                            }
                        }
                    }
                    case PARTICLE -> {
                        String particleId = attachment.resourceOrItemId();
                        if (particleId != null && !particleId.isBlank()) {
                            Vector3f p = world.transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
                            ServerKeyframeEffectBridge.spawnParticle(level, host, particleId, new Vec3(p.x, p.y, p.z));
                        }
                    }
                    case ITEM, SUB_MODEL -> {
                        String resourceId = attachment.resourceOrItemId();
                        if (resourceId != null && !resourceId.isBlank()) {
                            visuals.add(new BoneSocketRenderSync.VisualEntry(
                                    attachment.attachmentId(), attachment.kind(), resourceId, world));
                        }
                    }
                }
            }

            if (!visuals.isEmpty() || state.hadVisualAttachments) {
                BoneSocketRenderSync.publishFromServer(level, host, visuals);
                state.hadVisualAttachments = !visuals.isEmpty();
            }
        }
    }

    public static void clear() {
        ENTITY_STATES.clear();
        BoneSocketRenderSync.clearAll();
    }

    private static final class EntitySocketState {
        volatile Entity host;
        boolean hadVisualAttachments;
        final Map<String, BoneSocketDefinition> sockets = new ConcurrentHashMap<>();
        final Map<String, BoneSocketAttachment> attachments = Collections.synchronizedMap(new LinkedHashMap<>());

        EntitySocketState(Entity host) {
            this.host = host;
        }
    }
}
