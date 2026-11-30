package com.kltyton.bedrockruntime.client.render.gpu.instancing;

import java.nio.ByteBuffer;
import java.util.Objects;

import org.joml.Matrix4f;

/**
 * Cache-line-aligned (64-byte) per-instance GPU payload for hardware instanced and GPU-skinned draws.
 *
 * <p>Binary layout (64 bytes, {@code stepRate = 1} vertex stream or texel-buffer slice):
 * <pre>
 *   offset  0..15: InstMatRow0      (vec4, RGBA32_FLOAT) -> m00, m10, m20, m30
 *   offset 16..31: InstMatRow1      (vec4, RGBA32_FLOAT) -> m01, m11, m21, m31
 *   offset 32..47: InstMatRow2      (vec4, RGBA32_FLOAT) -> m02, m12, m22, m32
 *   offset 48..51: InstColor        (u8x4, RGBA8_UNORM)  -> R, G, B, A
 *   offset 52..59: InstLightOverlay (s16x4, RGBA16_SINT) -> overlayU, overlayV, lightU, lightV
 *   offset 60..63: InstSkinOffset   (u32,  R32_UINT)     -> texel offset into BonePalette, or 0xFFFFFFFF if unskinned
 * </pre></p>
 */
public record InstanceData(
        Matrix4f modelMatrix,
        int argbColor,
        int overlayPacked,
        int lightPacked,
        int skinPaletteTexelOffset) {

    public static final int STRIDE_BYTES = 64;
    public static final int UNSKINNED_OFFSET = 0xFFFFFFFF;

    public InstanceData {
        modelMatrix = new Matrix4f(Objects.requireNonNull(modelMatrix, "modelMatrix"));
    }

    public static InstanceData unskinned(Matrix4f modelMatrix, int argbColor, int overlayPacked, int lightPacked) {
        return new InstanceData(modelMatrix, argbColor, overlayPacked, lightPacked, UNSKINNED_OFFSET);
    }

    public boolean isSkinned() {
        return skinPaletteTexelOffset != UNSKINNED_OFFSET;
    }

    public void writeTo(ByteBuffer target) {
        Matrix4f m = modelMatrix;
        target.putFloat(m.m00()).putFloat(m.m10()).putFloat(m.m20()).putFloat(m.m30());
        target.putFloat(m.m01()).putFloat(m.m11()).putFloat(m.m21()).putFloat(m.m31());
        target.putFloat(m.m02()).putFloat(m.m12()).putFloat(m.m22()).putFloat(m.m32());

        // ARGB -> RGBA8 bytes
        byte a = (byte) ((argbColor >>> 24) & 0xFF);
        byte r = (byte) ((argbColor >>> 16) & 0xFF);
        byte g = (byte) ((argbColor >>> 8) & 0xFF);
        byte b = (byte) (argbColor & 0xFF);
        target.put(r).put(g).put(b).put(a);

        short uv1u = (short) (overlayPacked & 0xFFFF);
        short uv1v = (short) ((overlayPacked >>> 16) & 0xFFFF);
        short uv2u = (short) (lightPacked & 0xFFFF);
        short uv2v = (short) ((lightPacked >>> 16) & 0xFFFF);
        target.putShort(uv1u).putShort(uv1v).putShort(uv2u).putShort(uv2v);

        target.putInt(skinPaletteTexelOffset);
    }
}
