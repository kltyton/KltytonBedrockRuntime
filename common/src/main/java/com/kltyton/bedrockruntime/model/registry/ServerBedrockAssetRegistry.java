package com.kltyton.bedrockruntime.model.registry;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationClip;
import com.kltyton.bedrockruntime.model.bedrock.BedrockAnimationParser;
import com.kltyton.bedrockruntime.model.bedrock.BedrockGeometryParser;
import com.kltyton.bedrockruntime.model.bedrock.BedrockModelAsset;

/**
 * Unified server/common Bedrock geometry and animation registry.
 *
 * <p>Resolves assets in three layers (highest priority first):
 * <ol>
 *   <li>Datapack overrides loaded under {@code data/<namespace>/geo/...} and {@code data/<namespace>/animations/...}</li>
 *   <li>Programmatic Java registrations ({@link #registerGeometry}, {@link #registerAnimations})</li>
 *   <li>On-demand mod-JAR asset fallback reading {@code assets/<namespace>/...} from registered classloaders or platform resource readers,
 *       so GeckoLib mods work on dedicated servers without duplicating files into {@code data/}</li>
 * </ol></p>
 */
public final class ServerBedrockAssetRegistry {
    private static final AtomicLong GENERATION = new AtomicLong(1L);
    private static final AtomicLong ANIMATION_GENERATION = new AtomicLong(1L);

    private static final Map<String, BedrockModelAsset> PROGRAMMATIC_MODELS = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, BedrockAnimationClip>> PROGRAMMATIC_ANIMATIONS = new ConcurrentHashMap<>();
    private static final Map<String, BedrockModelAsset> DATAPACK_MODELS = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, BedrockAnimationClip>> DATAPACK_ANIMATIONS = new ConcurrentHashMap<>();
    private static final Map<String, BedrockModelAsset> JAR_ASSET_MODELS = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, BedrockAnimationClip>> JAR_ASSET_ANIMATIONS = new ConcurrentHashMap<>();
    private static final List<ClassLoader> FALLBACK_LOADERS = Collections.synchronizedList(new ArrayList<>());
    private static volatile Function<String, Optional<String>> platformAssetReader;

    private ServerBedrockAssetRegistry() {
    }

    public static void installPlatformAssetReader(Function<String, Optional<String>> reader) {
        platformAssetReader = reader;
    }

    public static void registerClassLoaderFallback(Class<?> ownerClass) {
        Objects.requireNonNull(ownerClass, "ownerClass");
        ClassLoader loader = ownerClass.getClassLoader();
        if (loader != null && !FALLBACK_LOADERS.contains(loader)) {
            FALLBACK_LOADERS.add(loader);
        }
    }

    public static BedrockModelAsset registerGeometry(String resourceId, BedrockModelAsset asset) {
        String key = normalizeResourceId(resourceId);
        PROGRAMMATIC_MODELS.put(key, Objects.requireNonNull(asset, "asset"));
        return asset;
    }

    public static BedrockModelAsset registerGeometryJson(String resourceId, String jsonText) {
        String key = normalizeResourceId(resourceId);
        BedrockModelAsset parsed = BedrockGeometryParser.parse(key, jsonText, GENERATION.incrementAndGet());
        PROGRAMMATIC_MODELS.put(key, parsed);
        return parsed;
    }

    public static long animationGeneration() {
        return ANIMATION_GENERATION.get();
    }

    public static Map<String, BedrockAnimationClip> registerAnimations(String resourceId, Map<String, BedrockAnimationClip> clips) {
        String key = normalizeResourceId(resourceId);
        Map<String, BedrockAnimationClip> copy = Map.copyOf(Objects.requireNonNull(clips, "clips"));
        PROGRAMMATIC_ANIMATIONS.put(key, copy);
        ANIMATION_GENERATION.incrementAndGet();
        return copy;
    }

    public static Map<String, BedrockAnimationClip> registerAnimationsJson(String resourceId, String jsonText) {
        String key = normalizeResourceId(resourceId);
        Map<String, BedrockAnimationClip> parsed = BedrockAnimationParser.parse(key, jsonText);
        PROGRAMMATIC_ANIMATIONS.put(key, parsed);
        ANIMATION_GENERATION.incrementAndGet();
        return parsed;
    }

    /**
     * Replaces all datapack-loaded geometry and animation definitions during a server reload.
     */
    public static void replaceDatapackAssets(Map<String, String> geometryJsonById, Map<String, String> animationJsonById) {
        DATAPACK_MODELS.clear();
        DATAPACK_ANIMATIONS.clear();
        JAR_ASSET_MODELS.clear();
        JAR_ASSET_ANIMATIONS.clear();
        long gen = GENERATION.incrementAndGet();
        ANIMATION_GENERATION.incrementAndGet();

        if (geometryJsonById != null) {
            for (Map.Entry<String, String> entry : geometryJsonById.entrySet()) {
                String id = normalizeResourceId(entry.getKey());
                try {
                    DATAPACK_MODELS.put(id, BedrockGeometryParser.parse(id, entry.getValue(), gen));
                } catch (RuntimeException exception) {
                    Constants.LOG.error("Failed to parse server Bedrock geometry '{}': {}", id, exception.getMessage());
                }
            }
        }
        if (animationJsonById != null) {
            for (Map.Entry<String, String> entry : animationJsonById.entrySet()) {
                String id = normalizeResourceId(entry.getKey());
                try {
                    DATAPACK_ANIMATIONS.put(id, BedrockAnimationParser.parse(id, entry.getValue()));
                } catch (RuntimeException exception) {
                    Constants.LOG.error("Failed to parse server Bedrock animation '{}': {}", id, exception.getMessage());
                }
            }
        }
    }

    public static Optional<BedrockModelAsset> model(String resourceId) {
        if (resourceId == null || resourceId.isBlank()) {
            return Optional.empty();
        }
        String key = normalizeResourceId(resourceId);
        BedrockModelAsset datapack = DATAPACK_MODELS.get(key);
        if (datapack != null) {
            return Optional.of(datapack);
        }
        BedrockModelAsset programmatic = PROGRAMMATIC_MODELS.get(key);
        if (programmatic != null) {
            return Optional.of(programmatic);
        }
        BedrockModelAsset cached = JAR_ASSET_MODELS.get(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<String> raw = readJarAssetJson(key, "geo/", ".geo.json");
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        try {
            BedrockModelAsset parsed = BedrockGeometryParser.parse(key, raw.get(), GENERATION.incrementAndGet());
            JAR_ASSET_MODELS.put(key, parsed);
            return Optional.of(parsed);
        } catch (RuntimeException exception) {
            Constants.LOG.error("Failed to parse JAR-fallback Bedrock geometry '{}': {}", key, exception.getMessage());
            return Optional.empty();
        }
    }

    public static Map<String, BedrockAnimationClip> animations(String resourceId) {
        if (resourceId == null || resourceId.isBlank()) {
            return Map.of();
        }
        String key = normalizeResourceId(resourceId);
        Map<String, BedrockAnimationClip> datapack = DATAPACK_ANIMATIONS.get(key);
        if (datapack != null) {
            return datapack;
        }
        Map<String, BedrockAnimationClip> programmatic = PROGRAMMATIC_ANIMATIONS.get(key);
        if (programmatic != null) {
            return programmatic;
        }
        Map<String, BedrockAnimationClip> cached = JAR_ASSET_ANIMATIONS.get(key);
        if (cached != null) {
            return cached;
        }
        Optional<String> raw = readJarAssetJson(key, "animations/", ".animation.json");
        if (raw.isEmpty()) {
            return Map.of();
        }
        try {
            Map<String, BedrockAnimationClip> parsed = BedrockAnimationParser.parse(key, raw.get());
            JAR_ASSET_ANIMATIONS.put(key, parsed);
            return parsed;
        } catch (RuntimeException exception) {
            Constants.LOG.error("Failed to parse JAR-fallback Bedrock animation '{}': {}", key, exception.getMessage());
            return Map.of();
        }
    }

    public static Optional<BedrockAnimationClip> animation(String animationResourceId, String clipName) {
        if (clipName == null || clipName.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(animations(animationResourceId).get(clipName));
    }

    public static void clearDatapackAndCaches() {
        DATAPACK_MODELS.clear();
        DATAPACK_ANIMATIONS.clear();
        JAR_ASSET_MODELS.clear();
        JAR_ASSET_ANIMATIONS.clear();
        ANIMATION_GENERATION.incrementAndGet();
    }

    public static void clearAll() {
        clearDatapackAndCaches();
        PROGRAMMATIC_MODELS.clear();
        PROGRAMMATIC_ANIMATIONS.clear();
        ANIMATION_GENERATION.incrementAndGet();
    }

    public static String normalizeResourceId(String raw) {
        String trimmed = Objects.requireNonNull(raw, "resourceId").trim().replace('\\', '/');
        if (trimmed.indexOf(':') < 0) {
            return "minecraft:" + trimmed;
        }
        return trimmed;
    }

    private static Optional<String> readJarAssetJson(String resourceId, String defaultFolder, String defaultSuffix) {
        int colon = resourceId.indexOf(':');
        if (colon <= 0 || colon >= resourceId.length() - 1) {
            return Optional.empty();
        }
        String namespace = resourceId.substring(0, colon);
        String path = resourceId.substring(colon + 1);
        List<String> candidates = candidateAssetPaths(namespace, path, defaultFolder, defaultSuffix);

        Function<String, Optional<String>> reader = platformAssetReader;
        if (reader != null) {
            for (String candidate : candidates) {
                Optional<String> found = reader.apply(candidate);
                if (found != null && found.isPresent()) {
                    return found;
                }
            }
        }

        List<ClassLoader> loaders = new ArrayList<>();
        synchronized (FALLBACK_LOADERS) {
            loaders.addAll(FALLBACK_LOADERS);
        }
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null && !loaders.contains(tccl)) {
            loaders.add(tccl);
        }
        ClassLoader self = ServerBedrockAssetRegistry.class.getClassLoader();
        if (self != null && !loaders.contains(self)) {
            loaders.add(self);
        }

        for (String candidate : candidates) {
            for (ClassLoader loader : loaders) {
                try (InputStream stream = loader.getResourceAsStream(candidate)) {
                    if (stream != null) {
                        return Optional.of(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                    }
                } catch (IOException ignored) {
                    // Try next candidate or classloader.
                }
            }
        }
        return Optional.empty();
    }

    private static List<String> candidateAssetPaths(String namespace, String path, String defaultFolder, String defaultSuffix) {
        Map<String, Boolean> unique = new LinkedHashMap<>();
        String cleanPath = path.startsWith("/") ? path.substring(1) : path;
        unique.put("assets/" + namespace + "/" + cleanPath, Boolean.TRUE);
        if (!cleanPath.endsWith(".json")) {
            unique.put("assets/" + namespace + "/" + cleanPath + defaultSuffix, Boolean.TRUE);
            unique.put("assets/" + namespace + "/" + cleanPath + ".json", Boolean.TRUE);
        }
        if (!cleanPath.startsWith(defaultFolder)) {
            unique.put("assets/" + namespace + "/" + defaultFolder + cleanPath, Boolean.TRUE);
            if (!cleanPath.endsWith(".json")) {
                unique.put("assets/" + namespace + "/" + defaultFolder + cleanPath + defaultSuffix, Boolean.TRUE);
                unique.put("assets/" + namespace + "/" + defaultFolder + cleanPath + ".json", Boolean.TRUE);
            }
        }
        return List.copyOf(unique.keySet());
    }
}
