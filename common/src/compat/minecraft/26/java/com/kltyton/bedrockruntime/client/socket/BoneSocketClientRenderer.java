package com.kltyton.bedrockruntime.client.socket;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.kltyton.bedrockruntime.api.socket.BoneSocketAttachment;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshCompiler;
import com.kltyton.bedrockruntime.client.render.gpu.skinning.SkinnedMeshData;
import com.kltyton.bedrockruntime.model.bedrock.BedrockGeometryParser;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;
import com.kltyton.bedrockruntime.model.registry.ServerBedrockAssetRegistry;
import com.kltyton.bedrockruntime.socket.runtime.BoneSocketRenderSync;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * MC 26.x (26.1.2 / 26.2 / 26.3) world-pass renderer for synchronized Bone Socket
 * {@link BoneSocketAttachment.Kind#ITEM} and {@link BoneSocketAttachment.Kind#SUB_MODEL} attachments.
 */
public final class BoneSocketClientRenderer {
    private static final Identifier DEFAULT_SUBMODEL_TEXTURE =
            Identifier.withDefaultNamespace("textures/block/white_concrete.png");

    private static final Map<String, CachedMesh> SUBMODEL_CACHE = new ConcurrentHashMap<>();
    private static final ItemStackRenderState SCRATCH_ITEM_STATE = new ItemStackRenderState();

    private BoneSocketClientRenderer() {
    }

    public static void submitAll(PoseStack poseStack, Vec3 cameraPos, SubmitNodeCollector collector) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || cameraPos == null || collector == null) {
            return;
        }
        List<BoneSocketRenderSync.EntitySnapshot> snapshots =
                BoneSocketRenderSync.activeClientVisuals(level.dimension().toString(), level.getGameTime());
        if (snapshots.isEmpty()) {
            return;
        }

        Vector3f pos = new Vector3f();
        Quaternionf rot = new Quaternionf();
        Vector3f scale = new Vector3f();

        for (BoneSocketRenderSync.EntitySnapshot entitySnapshot : snapshots) {
            Entity host = level.getEntity(entitySnapshot.entityId());
            if (host == null || host.isRemoved()) {
                continue;
            }
            for (BoneSocketRenderSync.VisualEntry entry : entitySnapshot.entries()) {
                Matrix4f world = entry.worldTransform();
                world.getTranslation(pos);
                world.getNormalizedRotation(rot);
                world.getScale(scale);
                BlockPos bp = BlockPos.containing(pos.x, pos.y, pos.z);
                int blockLight = level.getBrightness(LightLayer.BLOCK, bp) & 0xF;
                int skyLight = level.getBrightness(LightLayer.SKY, bp) & 0xF;
                int packedLight = (blockLight << 4) | (skyLight << 20);

                float relX = (float) (pos.x - cameraPos.x);
                float relY = (float) (pos.y - cameraPos.y);
                float relZ = (float) (pos.z - cameraPos.z);

                if (entry.kind() == BoneSocketAttachment.Kind.ITEM) {
                    submitItem(mc, level, entitySnapshot.entityId(), entry.resourceOrItemId(),
                            poseStack, collector, relX, relY, relZ, rot, scale, packedLight);
                } else if (entry.kind() == BoneSocketAttachment.Kind.SUB_MODEL) {
                    Matrix4f camRel = new Matrix4f()
                            .translate(relX, relY, relZ)
                            .rotate(rot)
                            .scale(scale);
                    submitSubModel(mc, entry.resourceOrItemId(), collector, camRel, packedLight);
                }
            }
        }
    }

    private static void submitItem(Minecraft mc, ClientLevel level, int entityId, String itemId,
                                   PoseStack poseStack, SubmitNodeCollector collector,
                                   float relX, float relY, float relZ, Quaternionf rot, Vector3f scale,
                                   int packedLight) {
        Identifier id = Identifier.tryParse(ServerBedrockAssetRegistry.normalizeResourceId(itemId));
        if (id == null) {
            return;
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.AIR);
        if (item == Items.AIR) {
            return;
        }
        ItemStack stack = new ItemStack(item);
        SCRATCH_ITEM_STATE.clear();
        mc.getItemModelResolver().updateForTopItem(
                SCRATCH_ITEM_STATE, stack, ItemDisplayContext.FIXED, level, null, entityId);
        if (SCRATCH_ITEM_STATE.isEmpty()) {
            return;
        }
        poseStack.pushPose();
        poseStack.translate(relX, relY, relZ);
        poseStack.mulPose(new Matrix4f().rotation(rot));
        poseStack.scale(scale.x, scale.y, scale.z);
        SCRATCH_ITEM_STATE.submit(poseStack, collector, packedLight, OverlayTexture.NO_OVERLAY, 0);
        poseStack.popPose();
    }

    private static void submitSubModel(Minecraft mc, String modelId, SubmitNodeCollector collector,
                                       Matrix4f camRelTransform, int packedLight) {
        SkinnedMeshData mesh = resolveSubModelMesh(mc, modelId);
        if (mesh == null || mesh.indexCount() < 3) {
            return;
        }
        Identifier textureId = resolveSubModelTexture(mc, modelId);
        PoseStack identity = new PoseStack();
        Matrix4f poseCopy = new Matrix4f(camRelTransform);
        collector.submitCustomGeometry(identity, RenderTypes.entityCutout(textureId),
                (ignored, buffer) -> mesh.emitAsQuads(poseCopy, 0xFFFFFFFF, OverlayTexture.NO_OVERLAY, packedLight,
                        (x, y, z, color, u, v, overlay, light, nx, ny, nz) ->
                                buffer.addVertex(x, y, z, color, u, v, overlay, light, nx, ny, nz)));
    }

    private static SkinnedMeshData resolveSubModelMesh(Minecraft mc, String rawModelId) {
        String key = ServerBedrockAssetRegistry.normalizeResourceId(rawModelId);
        Optional<BedrockModelAsset> assetOpt = ServerBedrockAssetRegistry.model(key);
        if (assetOpt.isPresent()) {
            BedrockModelAsset asset = assetOpt.get();
            CachedMesh cached = SUBMODEL_CACHE.get(key);
            if (cached != null && cached.generation == asset.generation()) {
                return cached.mesh;
            }
            SkinnedMeshData compiled = SkinnedMeshCompiler.compile(asset);
            SUBMODEL_CACHE.put(key, new CachedMesh(asset.generation(), compiled));
            return compiled;
        }

        CachedMesh existing = SUBMODEL_CACHE.get(key);
        if (existing != null) {
            return existing.mesh;
        }
        Identifier resId = Identifier.tryParse(key);
        if (resId == null) {
            return null;
        }
        Optional<Resource> resource = mc.getResourceManager().getResource(resId);
        if (resource.isEmpty() && !resId.getPath().startsWith("geo/")) {
            Identifier withGeo = Identifier.fromNamespaceAndPath(resId.getNamespace(),
                    resId.getPath().endsWith(".json") ? "geo/" + resId.getPath() : "geo/" + resId.getPath() + ".geo.json");
            resource = mc.getResourceManager().getResource(withGeo);
        }
        if (resource.isEmpty()) {
            return null;
        }
        try (var in = resource.get().open()) {
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            BedrockModelAsset parsed = BedrockGeometryParser.parse(key, json, 1L);
            SkinnedMeshData compiled = SkinnedMeshCompiler.compile(parsed);
            SUBMODEL_CACHE.put(key, new CachedMesh(1L, compiled));
            return compiled;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static Identifier resolveSubModelTexture(Minecraft mc, String rawModelId) {
        Identifier parsed = Identifier.tryParse(ServerBedrockAssetRegistry.normalizeResourceId(rawModelId));
        if (parsed != null) {
            String path = parsed.getPath();
            if (path.endsWith(".png") && mc.getResourceManager().getResource(parsed).isPresent()) {
                return parsed;
            }
            int slash = path.lastIndexOf('/');
            String stem = slash >= 0 ? path.substring(slash + 1) : path;
            if (stem.endsWith(".geo.json")) {
                stem = stem.substring(0, stem.length() - ".geo.json".length());
            } else if (stem.endsWith(".json")) {
                stem = stem.substring(0, stem.length() - ".json".length());
            }
            Identifier candidate = Identifier.fromNamespaceAndPath(parsed.getNamespace(), "textures/entity/" + stem + ".png");
            if (mc.getResourceManager().getResource(candidate).isPresent()) {
                return candidate;
            }
        }
        return DEFAULT_SUBMODEL_TEXTURE;
    }

    public static void clearCache() {
        SUBMODEL_CACHE.clear();
    }

    private record CachedMesh(long generation, SkinnedMeshData mesh) {
    }
}
