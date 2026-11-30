package com.kltyton.bedrockruntime.network.payload.socket;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRenderSync;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server-to-client synchronization payload carrying active visual Bone Socket attachments
 * (ITEM and SUB_MODEL) for one host entity across Minecraft 1.21.1 and 26.x targets.
 */
public record BoneSocketSyncPayload(BoneSocketRenderSync.EntitySnapshot snapshot) implements CustomPacketPayload {
    public static final Type<BoneSocketSyncPayload> TYPE = new Type<>(Constants.id("bone_socket_sync_v1"));
    public static final StreamCodec<RegistryFriendlyByteBuf, BoneSocketSyncPayload> STREAM_CODEC =
            StreamCodec.ofMember(
                    (payload, buf) -> payload.snapshot().write(buf),
                    buf -> new BoneSocketSyncPayload(BoneSocketRenderSync.EntitySnapshot.read(buf)));

    @Override
    public Type<BoneSocketSyncPayload> type() {
        return TYPE;
    }
}
