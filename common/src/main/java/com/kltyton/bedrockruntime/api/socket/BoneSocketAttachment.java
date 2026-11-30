package com.kltyton.bedrockruntime.api.socket;

import java.util.Objects;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

/**
 * Active attachment bound to a named {@link BoneSocketDefinition} on a host entity.
 */
public record BoneSocketAttachment(
        String attachmentId,
        String socketName,
        Kind kind,
        @Nullable UUID attachedEntityId,
        @Nullable String resourceOrItemId,
        boolean syncOrientation) {

    public enum Kind {
        ENTITY,
        ITEM,
        SUB_MODEL,
        PARTICLE
    }

    public BoneSocketAttachment {
        if (attachmentId == null || attachmentId.isBlank()) {
            throw new IllegalArgumentException("attachmentId must not be blank");
        }
        if (socketName == null || socketName.isBlank()) {
            throw new IllegalArgumentException("socketName must not be blank");
        }
        Objects.requireNonNull(kind, "kind");
    }

    public static BoneSocketAttachment entity(String attachmentId, String socketName, UUID entityUuid, boolean syncOrientation) {
        return new BoneSocketAttachment(attachmentId, socketName, Kind.ENTITY,
                Objects.requireNonNull(entityUuid, "entityUuid"), null, syncOrientation);
    }

    public static BoneSocketAttachment item(String attachmentId, String socketName, String itemId) {
        return new BoneSocketAttachment(attachmentId, socketName, Kind.ITEM, null,
                Objects.requireNonNull(itemId, "itemId"), true);
    }

    public static BoneSocketAttachment subModel(String attachmentId, String socketName, String modelId) {
        return new BoneSocketAttachment(attachmentId, socketName, Kind.SUB_MODEL, null,
                Objects.requireNonNull(modelId, "modelId"), true);
    }

    public static BoneSocketAttachment particle(String attachmentId, String socketName, String particleEffectId) {
        return new BoneSocketAttachment(attachmentId, socketName, Kind.PARTICLE, null,
                Objects.requireNonNull(particleEffectId, "particleEffectId"), false);
    }
}
