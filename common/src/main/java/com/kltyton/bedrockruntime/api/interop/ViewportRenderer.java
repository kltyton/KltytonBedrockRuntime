package com.kltyton.bedrockruntime.api.interop;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Zero-hard-dependency 3D viewport extraction and submission contract for UI/preview consumers such
 * as KUI ({@code U33}, C02, C03, C10).
 *
 * <p>KUI manages the viewport RenderTarget, camera, and layout; KBR Lite provides model/animation
 * extraction and submission without requiring compile-time coupling between the two mods.</p>
 */
public interface ViewportRenderer {
    /** Immutable offscreen viewport camera and render target descriptor. */
    record ViewportContext(
            String viewportId,
            int width,
            int height,
            float partialTick,
            Matrix4f viewProjection,
            Vector3f cameraPosition,
            float fovYRadians,
            boolean zeroToOneDepth) {
        public ViewportContext {
            viewportId = viewportId == null ? "default" : viewportId;
            width = Math.max(1, width);
            height = Math.max(1, height);
            partialTick = TimeSemantics.clampPartialTick(partialTick);
            viewProjection = new Matrix4f(Objects.requireNonNull(viewProjection, "viewProjection"));
            cameraPosition = new Vector3f(Objects.requireNonNull(cameraPosition, "cameraPosition"));
            fovYRadians = Math.max(0.05F, fovYRadians);
        }

        @Override
        public Matrix4f viewProjection() {
            return new Matrix4f(viewProjection);
        }

        @Override
        public Vector3f cameraPosition() {
            return new Vector3f(cameraPosition);
        }
    }

    /** Immutable submission envelope transferred between extraction and render-thread drawing. */
    record RenderSubmission(
            String viewportId,
            long frameIndex,
            int instanceCount,
            int drawCallCount,
            Object opaquePayload) {
        public RenderSubmission {
            viewportId = viewportId == null ? "default" : viewportId;
            instanceCount = Math.max(0, instanceCount);
            drawCallCount = Math.max(0, drawCallCount);
        }
    }

    RenderSubmission extract(ViewportContext context);

    void submit(RenderSubmission submission);

    /** Server-safe registry allowing UI layers (like KUI) to discover named KBR model viewport renderers. */
    final class Registry {
        private static final Map<String, ViewportRenderer> RENDERERS = new ConcurrentHashMap<>();

        private Registry() {
        }

        public static void register(String rendererId, ViewportRenderer renderer) {
            Objects.requireNonNull(rendererId, "rendererId");
            Objects.requireNonNull(renderer, "renderer");
            RENDERERS.put(rendererId, renderer);
        }

        public static void unregister(String rendererId) {
            if (rendererId != null) {
                RENDERERS.remove(rendererId);
            }
        }

        public static Optional<ViewportRenderer> get(String rendererId) {
            return rendererId == null ? Optional.empty() : Optional.ofNullable(RENDERERS.get(rendererId));
        }

        public static void clear() {
            RENDERERS.clear();
        }
    }
}
