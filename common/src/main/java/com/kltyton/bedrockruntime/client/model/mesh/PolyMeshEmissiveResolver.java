package com.kltyton.bedrockruntime.client.model.mesh;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import com.kltyton.bedrockruntime.model.resource.EnhancedModelData;

/**
 * Resolves and caches optional fullbright emissive overlay textures ({@code _e.png} sibling or
 * explicit {@code kltyton_bedrock_runtime.emissive_texture}) for {@code poly_mesh} models.
 *
 * <p>Cache entries are cleared automatically on client resource reloads ({@code F3+T}).</p>
 */
public final class PolyMeshEmissiveResolver {
    private static final Map<String, Optional<String>> CACHE = new ConcurrentHashMap<>();

    private PolyMeshEmissiveResolver() {
    }

    /**
     * Derives the conventional {@code _e} sibling texture ID for a diffuse texture ID.
     *
     * <p>For example, {@code "examplemod:textures/item/blade.png"} yields
     * {@code "examplemod:textures/item/blade_e.png"}. Returns {@code null} when the input is blank
     * or already carries the {@code _e} suffix.</p>
     */
    public static String deriveEmissivePath(String baseTextureId) {
        if (baseTextureId == null || baseTextureId.isBlank()) {
            return null;
        }
        String trimmed = baseTextureId.trim();
        int colon = trimmed.indexOf(':');
        String namespace = colon >= 0 ? trimmed.substring(0, colon) : "minecraft";
        String path = colon >= 0 ? trimmed.substring(colon + 1) : trimmed;
        int dot = path.lastIndexOf('.');
        int slash = path.lastIndexOf('/');
        if (dot > slash) {
            String stem = path.substring(0, dot);
            String ext = path.substring(dot);
            if (stem.endsWith("_e")) {
                return null;
            }
            return namespace + ":" + stem + "_e" + ext;
        }
        if (path.endsWith("_e")) {
            return null;
        }
        return namespace + ":" + path + "_e";
    }

    /**
     * Resolves the effective emissive overlay texture ID for a model render pass using a cached
     * resource-existence predicate.
     */
    public static Optional<String> resolve(String baseTextureId,
                                           EnhancedModelData.EmissiveConfig config,
                                           Predicate<String> resourceExists) {
        EnhancedModelData.EmissiveConfig effective = config == null ? EnhancedModelData.EmissiveConfig.DEFAULT : config;
        String candidate;
        if (effective.texture() != null && !effective.texture().isBlank()) {
            candidate = effective.texture().trim();
        } else if (effective.autoDetect()) {
            candidate = deriveEmissivePath(baseTextureId);
        } else {
            return Optional.empty();
        }
        if (candidate == null || candidate.isBlank() || resourceExists == null) {
            return Optional.empty();
        }
        return CACHE.computeIfAbsent(candidate, key -> resourceExists.test(key) ? Optional.of(key) : Optional.empty());
    }

    public static void clearCache() {
        CACHE.clear();
    }

    public static int cacheSize() {
        return CACHE.size();
    }
}
