package com.kltyton.bedrockruntime.api.capability;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.kltyton.bedrockruntime.api.geometry.snapshot.ModelPoseSnapshot;
import com.kltyton.bedrockruntime.api.interop.PoseInterop;
import com.kltyton.bedrockruntime.api.interop.RenderCapability;
import com.kltyton.bedrockruntime.api.metrics.RuntimeMetrics;
import com.kltyton.bedrockruntime.server.collision.frame.MovingReferenceFrame;

import net.minecraft.world.entity.Entity;

/**
 * Loader-agnostic, zero-reflection, server-safe cross-version Capability System (C09, C10, C16).
 *
 * <p>Combines strongly typed {@link Token}-based provider resolution (matching AnimCue
 * {@code SceneCapabilities}) with namespaced capability-ID discovery (matching LumenFX
 * {@code LumenFxDiagnostics.hasCapability}) across all 10 targets (Fabric/Forge/NeoForge
 * 1.20.1–26.3) without coupling consumers to loader-specific capability APIs.</p>
 */
public final class KbrCapabilities {
    private static final Map<Token<?, ?>, CopyOnWriteArrayList<RegisteredProvider<?, ?>>> REGISTRY =
            new ConcurrentHashMap<>();
    private static final Set<String> BUILTIN_CAPABILITY_IDS = Set.of(
            "kltyton_bedrock_runtime:gpu_driven_entity_rendering",
            "kltyton_bedrock_runtime:gpu_indirect_multi_draw",
            "kltyton_bedrock_runtime:gpu_oit",
            "kltyton_bedrock_runtime:gpu_animation_sampling",
            "kltyton_bedrock_runtime:poly_mesh_emissive_overlay",
            "kltyton_bedrock_runtime:server_authoritative_pose",
            "kltyton_bedrock_runtime:parallel_pose_evaluation",
            "kltyton_bedrock_runtime:pose_history_lag_comp",
            "kltyton_bedrock_runtime:rotational_ccd",
            "kltyton_bedrock_runtime:persistent_contact_manifold",
            "kltyton_bedrock_runtime:moving_reference_frame",
            "kltyton_bedrock_runtime:destructible_model_parts",
            "kltyton_bedrock_runtime:dynamic_compound_shape",
            "kltyton_bedrock_runtime:compiled_animation_graph",
            "kltyton_bedrock_runtime:data_driven_animation_graph",
            "kltyton_bedrock_runtime:bone_sockets",
            "kltyton_bedrock_runtime:xpbd_ragdoll",
            "kltyton_bedrock_runtime:viewport_renderer"
    );
    private static final Set<String> CUSTOM_CAPABILITY_IDS = ConcurrentHashMap.newKeySet();

    /** Built-in capability token for reading KBR Lite runtime metrics snapshots (C15). */
    public static final Token<Void, RuntimeMetrics.Snapshot> DIAGNOSTICS =
            token("kltyton_bedrock_runtime:diagnostics", Void.class, RuntimeMetrics.Snapshot.class);

    /** Built-in capability token for probing active render/GPU backend capabilities (C16). */
    public static final Token<Void, RenderCapability> RENDER_CAPABILITY =
            token("kltyton_bedrock_runtime:render_capability", Void.class, RenderCapability.class);

    /** Built-in capability token for querying unified model poses on an entity (C12). */
    public static final Token<PoseInterop.PoseContext, ModelPoseSnapshot> MODEL_POSE =
            token("kltyton_bedrock_runtime:model_pose", PoseInterop.PoseContext.class, ModelPoseSnapshot.class);

    /** Built-in capability token for querying named 6-DOF bone sockets & locators (C11). */
    public static final Token<String, PoseInterop.SocketTransform> BONE_SOCKET =
            token("kltyton_bedrock_runtime:bone_socket", String.class, PoseInterop.SocketTransform.class);

    /** Built-in capability token for querying 6-DOF moving reference frames (K26/C04). */
    public static final Token<Void, MovingReferenceFrame> MOVING_FRAME =
            token("kltyton_bedrock_runtime:moving_reference_frame", Void.class, MovingReferenceFrame.class);

    private KbrCapabilities() {
    }

    public record Token<C, T>(String id, Class<C> contextType, Class<T> valueType) {
        public Token {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Capability id must not be blank");
            }
            Objects.requireNonNull(contextType, "contextType");
            Objects.requireNonNull(valueType, "valueType");
        }
    }

    @FunctionalInterface
    public interface Provider<C, T> {
        T query(Object target, C context);
    }

    private record RegisteredProvider<C, T>(String providerId, int priority, Provider<C, T> provider) {
    }

    public static <C, T> Token<C, T> token(String id, Class<C> contextType, Class<T> valueType) {
        return new Token<>(id, contextType, valueType);
    }

    public static <C, T> void register(Token<C, T> token, String providerId, int priority, Provider<C, T> provider) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(provider, "provider");
        CopyOnWriteArrayList<RegisteredProvider<?, ?>> list =
                REGISTRY.computeIfAbsent(token, ignored -> new CopyOnWriteArrayList<>());
        list.removeIf(e -> e.providerId().equals(providerId));
        list.add(new RegisteredProvider<>(providerId, priority, provider));
        list.sort(Comparator.comparingInt(RegisteredProvider<?, ?>::priority).reversed());
        CUSTOM_CAPABILITY_IDS.add(token.id());
    }

    public static void unregister(Token<?, ?> token, String providerId) {
        if (token == null || providerId == null) {
            return;
        }
        CopyOnWriteArrayList<RegisteredProvider<?, ?>> list = REGISTRY.get(token);
        if (list != null) {
            list.removeIf(e -> e.providerId().equals(providerId));
        }
    }

    public static void advertiseCapabilityId(String capabilityId) {
        if (capabilityId != null && !capabilityId.isBlank()) {
            CUSTOM_CAPABILITY_IDS.add(capabilityId.trim());
        }
    }

    public static boolean hasCapability(String capabilityId) {
        if (capabilityId == null || capabilityId.isBlank()) {
            return false;
        }
        String key = capabilityId.trim();
        if ("kltyton_bedrock_runtime:gpu_indirect_multi_draw".equals(key)) {
            return RenderCapability.Holder.current().supportsIndirectDraw();
        }
        if ("kltyton_bedrock_runtime:gpu_oit".equals(key)) {
            return RenderCapability.Holder.current().supportsOit();
        }
        return BUILTIN_CAPABILITY_IDS.contains(key) || CUSTOM_CAPABILITY_IDS.contains(key);
    }

    public static Set<String> capabilityIds() {
        Set<String> ids = new LinkedHashSet<>(BUILTIN_CAPABILITY_IDS);
        ids.addAll(CUSTOM_CAPABILITY_IDS);
        return Collections.unmodifiableSet(ids);
    }

    @SuppressWarnings("unchecked")
    public static <C, T> Optional<T> query(Token<C, T> token, Object target, C context) {
        if (token == null) {
            return Optional.empty();
        }
        CopyOnWriteArrayList<RegisteredProvider<?, ?>> list = REGISTRY.get(token);
        if (list != null) {
            for (RegisteredProvider<?, ?> entry : list) {
                try {
                    T value = ((Provider<C, T>) entry.provider()).query(target, context);
                    if (value != null) {
                        return Optional.of(value);
                    }
                } catch (RuntimeException ignored) {
                    // Defensive isolation against external provider failures.
                }
            }
        }
        // Built-in default resolutions
        if (token == DIAGNOSTICS) {
            return Optional.of((T) RuntimeMetrics.snapshot());
        }
        if (token == RENDER_CAPABILITY) {
            return Optional.of((T) RenderCapability.Holder.current());
        }
        if (token == MODEL_POSE && target instanceof Entity entity) {
            PoseInterop.PoseContext ctx = context instanceof PoseInterop.PoseContext pc
                    ? pc : new PoseInterop.PoseContext(entity, 0.0, 0.0F);
            return (Optional<T>) PoseInterop.defaultPoseProvider().sample(ctx);
        }
        if (token == BONE_SOCKET && target instanceof Entity entity && context instanceof String socketName) {
            return (Optional<T>) PoseInterop.socketProviderFor(entity).getSocketTransform(socketName);
        }
        return Optional.empty();
    }

    public static int providerCount(Token<?, ?> token) {
        CopyOnWriteArrayList<RegisteredProvider<?, ?>> list = REGISTRY.get(token);
        return list == null ? 0 : list.size();
    }

    public static List<String> providerIds(Token<?, ?> token) {
        CopyOnWriteArrayList<RegisteredProvider<?, ?>> list = REGISTRY.get(token);
        return list == null ? List.of() : list.stream().map(RegisteredProvider::providerId).toList();
    }

    public static void clearCustomProviders() {
        REGISTRY.clear();
        CUSTOM_CAPABILITY_IDS.clear();
    }
}
