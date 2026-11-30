package com.kltyton.bedrockruntime.network.payload.socket;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRenderSync;

import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Fabric 1.20.1 S2C payload carrying active visual Bone Socket attachments (ITEM and SUB_MODEL).
 */
public record BoneSocketSyncPayload(BoneSocketRenderSync.EntitySnapshot snapshot) implements FabricPacket {
    public static final PacketType<BoneSocketSyncPayload> TYPE =
            PacketType.create(Constants.id("bone_socket_sync_v1"), BoneSocketSyncPayload::new);

    public BoneSocketSyncPayload(FriendlyByteBuf buf) {
        this(BoneSocketRenderSync.EntitySnapshot.read(buf));
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        snapshot.write(buf);
    }

    @Override
    public PacketType<BoneSocketSyncPayload> getType() {
        return TYPE;
    }
}
