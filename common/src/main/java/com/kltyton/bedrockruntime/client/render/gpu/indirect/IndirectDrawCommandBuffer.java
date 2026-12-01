package com.kltyton.bedrockruntime.client.render.gpu.indirect;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Packed 20-byte {@code DrawIndexedIndirectCommand} command stream (K04).
 *
 * <p>Binary layout matches Vulkan {@code VkDrawIndexedIndirectCommand}, OpenGL
 * {@code DrawElementsIndirectCommand} ({@code glMultiDrawElementsIndirect}), and MC 26.3
 * Renderpearl {@code RenderPass.INDIRECT_INDEXED_DRAW_SIZE} (20 bytes):
 * <pre>
 *   offset  0..3 : indexCount    (uint32)
 *   offset  4..7 : instanceCount (uint32)
 *   offset  8..11: firstIndex    (uint32)
 *   offset 12..15: baseVertex    (int32)
 *   offset 16..19: firstInstance (uint32)
 * </pre></p>
 */
public final class IndirectDrawCommandBuffer {
    public static final int COMMAND_STRIDE_BYTES = 20;

    private final List<Command> commands = new ArrayList<>();

    public void reset() {
        commands.clear();
    }

    public int append(int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        int idx = commands.size();
        commands.add(new Command(indexCount, instanceCount, firstIndex, baseVertex, firstInstance));
        return idx;
    }

    public int commandCount() {
        return commands.size();
    }

    public List<Command> commands() {
        return List.copyOf(commands);
    }

    public ByteBuffer buildByteBuffer() {
        int bytes = Math.max(COMMAND_STRIDE_BYTES, commands.size() * COMMAND_STRIDE_BYTES);
        ByteBuffer buf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        if (commands.isEmpty()) {
            buf.putInt(0).putInt(0).putInt(0).putInt(0).putInt(0);
        } else {
            for (Command cmd : commands) {
                buf.putInt(cmd.indexCount());
                buf.putInt(cmd.instanceCount());
                buf.putInt(cmd.firstIndex());
                buf.putInt(cmd.baseVertex());
                buf.putInt(cmd.firstInstance());
            }
        }
        buf.flip();
        return buf;
    }

    public record Command(
            int indexCount,
            int instanceCount,
            int firstIndex,
            int baseVertex,
            int firstInstance) {
    }
}
