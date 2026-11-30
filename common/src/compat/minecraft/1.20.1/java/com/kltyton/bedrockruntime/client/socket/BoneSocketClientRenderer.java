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
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * MC 1.20.1 world-pass renderer for synchronized Bone Socket ITEM and SUB_MODEL attachments.
 */
public final class BoneSocketClientRenderer {
    private static final ResourceLocation DEFAULT_SUBMODEL_TEXTURE =
            new ResourceLocation("minecraft", "textures/block/white_concrete.png");

    private static final Map<String, CachedMesh> SUBMODEL_CACHE = new ConcurrentHashMap<>();

    private BoneSocketClientRenderer() {
    }

    public static void renderAll(PoseStack poseStack, Vec3 cameraPos, MultiBufferSource bufferSource) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || cameraPos == null || bufferSource == null) {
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
                int packedLight = LevelRenderer.getLightColor(level, BlockPos.containing(pos.x, pos.y, pos.z));

                float relX = (float) (pos.x - cameraPos.x);
                float relY = (float) (pos.y - cameraPos.y);
                float relZ = (float) (pos.z - cameraPos.z);

                poseStack.pushPose();
                poseStack.translate(relX, relY, relZ);
                poseStack.mulPose(rot);
                poseStack.scale(scale.x, scale.y, scale.z);
                if (entry.kind() == BoneSocketAttachment.Kind.ITEM) {
                    renderItem(mc, level, entitySnapshot.entityId(), entry.resourceOrItemId(),
                            poseStack, bufferSource, packedLight);
                } else if (entry.kind() == BoneSocketAttachment.Kind.SUB_MODEL) {
                    renderSubModel(mc, entry.resourceOrItemId(), poseStack, bufferSource, packedLight);
                }
                poseStack.popPose();
            }
        }
    }

    private static void renderItem(Minecraft mc, ClientLevel level, int entityId, String itemId,
                                   PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
        ResourceLocation id = ResourceLocation.tryParse(ServerBedrockAssetRegistry.normalizeResourceId(itemId));
        if (id == null) {
            return;
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.AIR);
        if (item == Items.AIR) {
            return;
        }
        mc.getItemRenderer().renderStatic(new ItemStack(item), ItemDisplayContext.FIXED,
                packedLight, OverlayTexture.NO_OVERLAY, poseStack, bufferSource, level, entityId);
    }

    private static void renderSubModel(Minecraft mc, String modelId, PoseStack poseStack,
                                       MultiBufferSource bufferSource, int packedLight) {
        SkinnedMeshData mesh = resolveSubModelMesh(mc, modelId);
        if (mesh == null || mesh.indexCount() < 3) {
            return;
        }
        ResourceLocation textureId = resolveSubModelTexture(mc, modelId);
        VertexConsumer buffer = bufferSource.getBuffer(RenderType.entityCutoutNoCull(textureId));
        Matrix4f pose = new Matrix4f(poseStack.last().pose());
        mesh.emitAsQuads(pose, 0xFFFFFFFF, OverlayTexture.NO_OVERLAY, packedLight,
                (x, y, z, color, u, v, overlay, light, nx, ny, nz) ->
                        buffer.vertex(x, y, z).color(color).uv(u, v).overlayCoords(overlay).uv2(light).normal(nx, ny, nz).endVertex());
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
        ResourceLocation resId = ResourceLocation.tryParse(key);
        if (resId == null) {
            return null;
        }
        Optional<Resource> resource = mc.getResourceManager().getResource(resId);
        if (resource.isEmpty() && !resId.getPath().startsWith("geo/")) {
            ResourceLocation withGeo = new ResourceLocation(resId.getNamespace(),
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

    private static ResourceLocation resolveSubModelTexture(Minecraft mc, String rawModelId) {
        ResourceLocation parsed = ResourceLocation.tryParse(ServerBedrockAssetRegistry.normalizeResourceId(rawModelId));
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
            ResourceLocation candidate = new ResourceLocation(parsed.getNamespace(), "textures/entity/" + stem + ".png");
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
