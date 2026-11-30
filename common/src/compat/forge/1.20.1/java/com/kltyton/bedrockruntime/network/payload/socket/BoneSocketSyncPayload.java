package com.kltyton.bedrockruntime.network.payload.socket;

import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRenderSync;

import net.minecraft.network.FriendlyByteBuf;

/**
 * Forge 1.20.1 S2C payload carrying active visual Bone Socket attachments (ITEM and SUB_MODEL).
 */
public record BoneSocketSyncPayload(BoneSocketRenderSync.EntitySnapshot snapshot) {
    public BoneSocketSyncPayload(FriendlyByteBuf buf) {
        this(BoneSocketRenderSync.EntitySnapshot.read(buf));
    }

    public void write(FriendlyByteBuf buf) {
        snapshot.write(buf);
    }
}
