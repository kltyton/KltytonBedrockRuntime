package com.kltyton.bedrockruntime.client.model.mesh;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;

import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Thread-local recorder capturing posed {@code poly_mesh} geometry emissions during a primary
 * GeckoLib render pass so an optional fullbright {@code _e.png} emissive overlay pass can replay
 * the exact same bone transforms without re-traversing the skeleton.
 */
public final class PolyMeshEmissiveRecorder {
    private static final ThreadLocal<Deque<Frame>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

    private PolyMeshEmissiveRecorder() {
    }

    public static Frame push(String emissiveTextureId, boolean translucentBlend) {
        Frame frame = new Frame(emissiveTextureId, translucentBlend);
        STACK.get().push(frame);
        return frame;
    }

    public static boolean isRecording() {
        return !STACK.get().isEmpty();
    }

    public static void record(Matrix4f pose, Matrix3f normal, TriangleMesh mesh, boolean doubleSided, int color) {
        Frame active = STACK.get().peek();
        if (active == null || mesh == null || mesh.triangleCount() == 0) {
            return;
        }
        active.entries.add(new Entry(new Matrix4f(pose), new Matrix3f(normal), mesh, doubleSided, color));
    }

    public static Frame pop() {
        Deque<Frame> stack = STACK.get();
        return stack.isEmpty() ? null : stack.pop();
    }

    public static final class Frame {
        private final String emissiveTextureId;
        private final boolean translucentBlend;
        private final List<Entry> entries = new ArrayList<>(4);

        Frame(String emissiveTextureId, boolean translucentBlend) {
            this.emissiveTextureId = emissiveTextureId;
            this.translucentBlend = translucentBlend;
        }

        public String emissiveTextureId() {
            return emissiveTextureId;
        }

        public boolean translucentBlend() {
            return translucentBlend;
        }

        public List<Entry> entries() {
            return entries;
        }

        public boolean isEmpty() {
            return entries.isEmpty();
        }
    }

    public record Entry(Matrix4f pose, Matrix3f normal, TriangleMesh mesh, boolean doubleSided, int color) {
    }
}
