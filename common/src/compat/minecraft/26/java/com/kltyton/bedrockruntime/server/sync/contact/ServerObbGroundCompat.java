package com.kltyton.bedrockruntime.server.sync.contact;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

public final class ServerObbGroundCompat {
    private ServerObbGroundCompat() { }

    public static void setOnGround(Entity entity, Vec3 movement) {
        entity.setOnGroundWithMovement(true, entity.horizontalCollision, movement);
    }
}
