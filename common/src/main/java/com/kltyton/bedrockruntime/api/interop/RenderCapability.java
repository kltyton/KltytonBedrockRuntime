package com.kltyton.bedrockruntime.api.interop;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Server-safe render capability detection and execution-tier contract (C09, C16).
 *
 * <p>Dedicated servers return {@link #SERVER_NONE} without loading any client or GPU classes.
 * Clients install a live probe wired to the active graphics backend ({@code Renderpearl-26.3},
 * {@code Blaze3D-26.2}, or {@code OpenGL-3.2/4.3}) so KBR Lite, LumenFX, and KUI share a consistent
 * Modern / Compat / Fallback tier model.</p>
 */
public interface RenderCapability {
    enum ExecutionTier {
        MODERN,
        COMPAT,
        FALLBACK
    }

    String backendName();

    boolean supportsCompute();

    boolean supportsIndirectDraw();

    boolean supportsOit();

    boolean supportsHardwareInstancing();

    boolean supportsGpuSkinning();

    default ExecutionTier tier() {
        if (supportsIndirectDraw() || supportsCompute() || supportsOit()) {
            return ExecutionTier.MODERN;
        }
        if (supportsHardwareInstancing() || supportsGpuSkinning()) {
            return ExecutionTier.COMPAT;
        }
        return ExecutionTier.FALLBACK;
    }

    RenderCapability SERVER_NONE = new Snapshot("DedicatedServer", false, false, false, false, false);

    record Snapshot(
            String backendName,
            boolean supportsCompute,
            boolean supportsIndirectDraw,
            boolean supportsOit,
            boolean supportsHardwareInstancing,
            boolean supportsGpuSkinning) implements RenderCapability {
        public Snapshot {
            backendName = backendName == null || backendName.isBlank() ? "None" : backendName;
        }
    }

    /** Server-safe holder allowing client init to install a live GPU capability supplier. */
    final class Holder {
        private static volatile Supplier<RenderCapability> supplier = () -> SERVER_NONE;

        private Holder() {
        }

        public static void install(Supplier<RenderCapability> capabilitySupplier) {
            supplier = Objects.requireNonNull(capabilitySupplier, "capabilitySupplier");
        }

        public static RenderCapability current() {
            RenderCapability cap = supplier.get();
            return cap == null ? SERVER_NONE : cap;
        }

        public static void reset() {
            supplier = () -> SERVER_NONE;
        }
    }
}
