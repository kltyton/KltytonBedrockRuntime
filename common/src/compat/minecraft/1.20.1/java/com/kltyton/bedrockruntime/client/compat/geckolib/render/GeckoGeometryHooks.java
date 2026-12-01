package com.kltyton.bedrockruntime.client.compat.geckolib.render;

import com.kltyton.bedrockruntime.client.compat.geckolib.model.MeshGeoBone;
import com.kltyton.bedrockruntime.client.compat.geckolib.optimization.GL4CompiledGeometry;
import com.kltyton.bedrockruntime.client.compat.geckolib.optimization.GeometryRenderScope;
import com.kltyton.bedrockruntime.client.model.mesh.MeshVertexEmitter;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveRecorder;
import com.kltyton.bedrockruntime.client.model.mesh.PolyMeshEmissiveResolver;
import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;
import com.kltyton.bedrockruntime.model.resource.EnhancedModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.core.animatable.GeoAnimatable;
import software.bernie.geckolib.renderer.GeoRenderer;

import java.util.Optional;

/** Applies KBR geometry and optional {@code _e.png} fullbright emissive overlay at GeckoLib 4 boundaries. */
public final class GeckoGeometryHooks {
    private GeckoGeometryHooks() { }

    @SuppressWarnings("unchecked")
    public static PolyMeshEmissiveRecorder.Frame beginEmissivePass(GeoRenderer<?> renderer, Object animatable,
                                                                   BakedGeoModel model, boolean isReRender) {
        if (isReRender || renderer == null || animatable == null || model == null) {
            return null;
        }
        EnhancedModelData data = MeshGeoBone.modelData(model);
        if (data == null || data.meshes().isEmpty()) {
            return null;
        }
        ResourceLocation baseTexture = ((GeoRenderer<GeoAnimatable>) renderer).getTextureLocation((GeoAnimatable) animatable);
        if (baseTexture == null) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        ResourceManager resourceManager = mc == null ? null : mc.getResourceManager();
        if (resourceManager == null) {
            return null;
        }
        Optional<String> emissive = PolyMeshEmissiveResolver.resolve(
                baseTexture.toString(),
                data.emissive(),
                candidate -> {
                    ResourceLocation parsed = ResourceLocation.tryParse(candidate);
                    return parsed != null && resourceManager.getResource(parsed).isPresent();
                });
        if (emissive.isEmpty()) {
            return null;
        }
        boolean translucent = data.emissive().blend() == EnhancedModelData.EmissiveBlend.TRANSLUCENT;
        return PolyMeshEmissiveRecorder.push(emissive.get(), translucent);
    }

    public static void finishEmissivePass(PolyMeshEmissiveRecorder.Frame expected, MultiBufferSource bufferSource) {
        if (expected == null) {
            return;
        }
        PolyMeshEmissiveRecorder.Frame frame = PolyMeshEmissiveRecorder.pop();
        if (frame == null || frame.isEmpty() || bufferSource == null) {
            return;
        }
        ResourceLocation emissiveId = ResourceLocation.tryParse(frame.emissiveTextureId());
        if (emissiveId == null) {
            return;
        }
        RenderType renderType = frame.translucentBlend()
                ? RenderType.entityTranslucentEmissive(emissiveId)
                : RenderType.eyes(emissiveId);
        VertexConsumer consumer = bufferSource.getBuffer(renderType);
        for (PolyMeshEmissiveRecorder.Entry entry : frame.entries()) {
            int argb = entry.color();
            float a = ((argb >>> 24) & 0xFF) / 255.0F;
            float r = ((argb >>> 16) & 0xFF) / 255.0F;
            float g = ((argb >>> 8) & 0xFF) / 255.0F;
            float b = (argb & 0xFF) / 255.0F;
            MeshVertexEmitter.emit(entry.mesh(), entry.pose(), entry.normal(), argb,
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, entry.doubleSided(),
                    (x, y, z, packedColor, u, v, packedOverlay, packedLight, normalX, normalY, normalZ) ->
                            consumer.vertex(x, y, z)
                                    .color(r, g, b, a)
                                    .uv(u, v)
                                    .overlayCoords(packedOverlay)
                                    .uv2(packedLight)
                                    .normal(normalX, normalY, normalZ)
                                    .endVertex());
        }
    }

    public static boolean intercept(PoseStack pose, GeoBone bone, VertexConsumer buffer, int light, int overlay,
            float red, float green, float blue, float alpha) {
        return GeometryRenderScope.primary()
                && GL4CompiledGeometry.intercept(bone, pose, buffer, red, green, blue, alpha, light, overlay);
    }

    public static void emit(PoseStack pose, GeoBone bone, VertexConsumer buffer, int light, int overlay,
            float red, float green, float blue, float alpha) {
        TriangleMesh mesh = MeshGeoBone.mesh(bone);
        if (mesh == null || bone.isHidden()) { return; }
        int color = (Math.max(0, Math.min(255, Math.round(alpha * 255.0F))) << 24)
                | (Math.max(0, Math.min(255, Math.round(red * 255.0F))) << 16)
                | (Math.max(0, Math.min(255, Math.round(green * 255.0F))) << 8)
                | Math.max(0, Math.min(255, Math.round(blue * 255.0F)));
        boolean doubleSided = MeshGeoBone.doubleSided(bone);
        MeshVertexEmitter.emit(mesh, pose.last().pose(), pose.last().normal(), color, light, overlay,
                doubleSided,
                (x, y, z, packedColor, u, v, packedOverlay, packedLight, normalX, normalY, normalZ) ->
                        buffer.vertex(x, y, z)
                                .color(red, green, blue, alpha)
                                .uv(u, v)
                                .overlayCoords(packedOverlay)
                                .uv2(packedLight)
                                .normal(normalX, normalY, normalZ)
                                .endVertex());
        if (PolyMeshEmissiveRecorder.isRecording()) {
            PolyMeshEmissiveRecorder.record(pose.last().pose(), pose.last().normal(), mesh, doubleSided, color);
        }
    }
}
