package com.kltyton.bedrockruntime.api.socket;

import java.util.List;
import java.util.Optional;

import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRuntime;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Public entrypoint for registering, attaching to, and querying runtime Bone Sockets on both
 * server and client.
 */
public final class BoneSockets {
    private BoneSockets() {
    }

    public static void registerModelSocket(String modelId, BoneSocketDefinition socket) {
        BoneSocketRuntime.registerModelSocket(modelId, socket);
    }

    public static void registerEntitySocket(Entity entity, BoneSocketDefinition socket) {
        BoneSocketRuntime.registerEntitySocket(entity, socket);
    }

    public static void attach(Entity host, BoneSocketAttachment attachment) {
        BoneSocketRuntime.attach(host, attachment);
    }

    public static boolean detach(Entity host, String attachmentId) {
        return BoneSocketRuntime.detach(host, attachmentId);
    }

    public static void detachAll(Entity host) {
        BoneSocketRuntime.detachAll(host);
    }

    public static List<BoneSocketAttachment> attachments(Entity host) {
        return BoneSocketRuntime.attachments(host);
    }

    public static Optional<Matrix4f> worldTransform(Entity host, String socketName) {
        return BoneSocketRuntime.worldTransform(host, socketName);
    }

    public static Optional<Vec3> worldPosition(Entity host, String socketName) {
        return BoneSocketRuntime.worldPosition(host, socketName);
    }
}
