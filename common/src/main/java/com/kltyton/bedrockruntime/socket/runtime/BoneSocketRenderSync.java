package com.kltyton.bedrockruntime.socket.runtime;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.kltyton.bedrockruntime.api.socket.BoneSocketAttachment;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;

/**
 * Shared server-to-client synchronization bridge for visual Bone Socket attachments
 * ({@link BoneSocketAttachment.Kind#ITEM} and {@link BoneSocketAttachment.Kind#SUB_MODEL}).
 *
 * <p>Server ticks publish resolved world transforms through the installed platform broadcaster
 * (sending S2C packets to tracking players), and clients cache them per entity for world-pass
 * rendering across both singleplayer and dedicated multiplayer.</p>
 */
public final class BoneSocketRenderSync {
    private static final int MAX_ENTRIES_PER_ENTITY = 64;
    private static final long CLIENT_STALE_TICKS = 40L;

    @FunctionalInterface
    public interface ServerBroadcaster {
        void broadcast(ServerLevel level, Entity host, EntitySnapshot snapshot);
    }

    private static volatile ServerBroadcaster broadcaster;
    private static final Map<Integer, ClientEntityVisuals> CLIENT_VISUALS = new ConcurrentHashMap<>();

    private BoneSocketRenderSync() {
    }

    public static void installBroadcaster(ServerBroadcaster serverBroadcaster) {
        broadcaster = serverBroadcaster;
    }

    public static void publishFromServer(ServerLevel level, Entity host, List<VisualEntry> entries) {
        if (level == null || host == null) {
            return;
        }
        String dim = level.dimension().toString();
        List<VisualEntry> safe = entries == null || entries.isEmpty() ? List.of() : List.copyOf(entries);
        EntitySnapshot snapshot = new EntitySnapshot(host.getId(), dim, safe);
        ServerBroadcaster sink = broadcaster;
        if (sink != null) {
            sink.broadcast(level, host, snapshot);
        }
    }

    public static void applyClientSnapshot(EntitySnapshot snapshot, long clientGameTime) {
        if (snapshot == null) {
            return;
        }
        if (snapshot.entries().isEmpty()) {
            CLIENT_VISUALS.remove(snapshot.entityId());
            return;
        }
        CLIENT_VISUALS.put(snapshot.entityId(), new ClientEntityVisuals(snapshot, clientGameTime));
    }

    public static List<EntitySnapshot> activeClientVisuals(String dimensionId, long clientGameTime) {
        if (CLIENT_VISUALS.isEmpty() || dimensionId == null) {
            return List.of();
        }
        List<EntitySnapshot> result = new ArrayList<>();
        Iterator<Map.Entry<Integer, ClientEntityVisuals>> it = CLIENT_VISUALS.entrySet().iterator();
        while (it.hasNext()) {
            ClientEntityVisuals visuals = it.next().getValue();
            if (clientGameTime - visuals.receivedGameTime > CLIENT_STALE_TICKS) {
                it.remove();
                continue;
            }
            if (dimensionId.equals(visuals.snapshot.dimensionId()) && !visuals.snapshot.entries().isEmpty()) {
                result.add(visuals.snapshot);
            }
        }
        return result;
    }

    public static void clearClient() {
        CLIENT_VISUALS.clear();
    }

    public static void clearAll() {
        CLIENT_VISUALS.clear();
    }

    public record VisualEntry(
            String attachmentId,
            BoneSocketAttachment.Kind kind,
            String resourceOrItemId,
            Matrix4f worldTransform) {

        public VisualEntry {
            Objects.requireNonNull(attachmentId, "attachmentId");
            Objects.requireNonNull(kind, "kind");
            resourceOrItemId = resourceOrItemId == null ? "" : resourceOrItemId;
            worldTransform = new Matrix4f(Objects.requireNonNull(worldTransform, "worldTransform"));
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeUtf(attachmentId, 256);
            buf.writeVarInt(kind.ordinal());
            buf.writeUtf(resourceOrItemId, 512);
            Matrix4f m = worldTransform;
            buf.writeFloat(m.m00()).writeFloat(m.m01()).writeFloat(m.m02()).writeFloat(m.m03());
            buf.writeFloat(m.m10()).writeFloat(m.m11()).writeFloat(m.m12()).writeFloat(m.m13());
            buf.writeFloat(m.m20()).writeFloat(m.m21()).writeFloat(m.m22()).writeFloat(m.m23());
            buf.writeFloat(m.m30()).writeFloat(m.m31()).writeFloat(m.m32()).writeFloat(m.m33());
        }

        public static VisualEntry read(FriendlyByteBuf buf) {
            String attachmentId = buf.readUtf(256);
            int ord = buf.readVarInt();
            BoneSocketAttachment.Kind[] values = BoneSocketAttachment.Kind.values();
            BoneSocketAttachment.Kind kind = (ord >= 0 && ord < values.length)
                    ? values[ord]
                    : BoneSocketAttachment.Kind.ITEM;
            String resourceOrItemId = buf.readUtf(512);
            Matrix4f m = new Matrix4f(
                    buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat());
            if (!m.isFinite()) {
                m.identity();
            }
            return new VisualEntry(attachmentId, kind, resourceOrItemId, m);
        }
    }

    public record EntitySnapshot(int entityId, String dimensionId, List<VisualEntry> entries) {
        public EntitySnapshot {
            dimensionId = dimensionId == null ? "" : dimensionId;
            entries = entries == null ? List.of() : List.copyOf(entries);
        }

        public void write(FriendlyByteBuf buf) {
            buf.writeVarInt(entityId);
            buf.writeUtf(dimensionId, 256);
            int count = Math.min(entries.size(), MAX_ENTRIES_PER_ENTITY);
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                entries.get(i).write(buf);
            }
        }

        public static EntitySnapshot read(FriendlyByteBuf buf) {
            int entityId = buf.readVarInt();
            String dim = buf.readUtf(256);
            int count = Math.max(0, Math.min(buf.readVarInt(), MAX_ENTRIES_PER_ENTITY));
            List<VisualEntry> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                list.add(VisualEntry.read(buf));
            }
            return new EntitySnapshot(entityId, dim, list);
        }
    }

    private record ClientEntityVisuals(EntitySnapshot snapshot, long receivedGameTime) {
    }
}
