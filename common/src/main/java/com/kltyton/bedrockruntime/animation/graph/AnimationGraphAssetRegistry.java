package com.kltyton.bedrockruntime.animation.graph;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import com.kltyton.bedrockruntime.Constants;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;

/**
 * Standalone data-driven animation graph registry supporting datapack ({@code data/<ns>/animation_graphs/*.json}),
 * resource-pack ({@code assets/<ns>/animation_graphs/*.json}), and programmatic registration with
 * hot-reload generation tracking and compiled-plan caching (K44, C06).
 */
public final class AnimationGraphAssetRegistry {
    private static final Map<String, GraphDefinition> PROGRAMMATIC = new ConcurrentHashMap<>();
    private static final Map<String, GraphDefinition> SERVER_DATAPACK = new ConcurrentHashMap<>();
    private static final Map<String, GraphDefinition> CLIENT_RESOURCE = new ConcurrentHashMap<>();
    private static final Map<CompiledCacheKey, CompiledAnimationGraph> COMPILED_CACHE = new ConcurrentHashMap<>();
    private static final List<Runnable> RELOAD_LISTENERS = new CopyOnWriteArrayList<>();
    private static final AtomicLong GENERATION = new AtomicLong(1L);

    private AnimationGraphAssetRegistry() {
    }

    public static long generation() {
        return GENERATION.get();
    }

    public static void registerProgrammatic(String graphId, GraphDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        PROGRAMMATIC.put(normalizeId(graphId), definition);
        bumpGeneration();
    }

    public static GraphDefinition registerProgrammaticJson(String graphId, String json) {
        GraphDefinition parsed = GraphJsonParser.parse(json);
        registerProgrammatic(graphId, parsed);
        return parsed;
    }

    public static void replaceServerGraphs(Map<String, String> rawJsonById) {
        Map<String, GraphDefinition> parsed = parseBatch("datapack", rawJsonById);
        SERVER_DATAPACK.clear();
        SERVER_DATAPACK.putAll(parsed);
        bumpGeneration();
    }

    public static void replaceClientGraphs(Map<String, String> rawJsonById) {
        Map<String, GraphDefinition> parsed = parseBatch("resourcepack", rawJsonById);
        CLIENT_RESOURCE.clear();
        CLIENT_RESOURCE.putAll(parsed);
        bumpGeneration();
    }

    /**
     * Resolves a graph definition by ID (datapack > resourcepack > programmatic override order).
     */
    public static Optional<GraphDefinition> get(String graphId) {
        if (graphId == null || graphId.isBlank()) {
            return Optional.empty();
        }
        String key = normalizeId(graphId);
        GraphDefinition found = SERVER_DATAPACK.get(key);
        if (found != null) return Optional.of(found);
        found = CLIENT_RESOURCE.get(key);
        if (found != null) return Optional.of(found);
        return Optional.ofNullable(PROGRAMMATIC.get(key));
    }

    /**
     * Resolves and caches a {@link CompiledAnimationGraph} for {@code (graphId, skeleton)} under
     * the current reload generation.
     */
    public static Optional<CompiledAnimationGraph> getCompiled(String graphId, SkeletonBinding skeleton) {
        Objects.requireNonNull(skeleton, "skeleton");
        Optional<GraphDefinition> defOpt = get(graphId);
        if (defOpt.isEmpty()) {
            return Optional.empty();
        }
        String key = normalizeId(graphId);
        CompiledCacheKey cacheKey = new CompiledCacheKey(key, GENERATION.get(), skeleton);
        CompiledAnimationGraph compiled = COMPILED_CACHE.computeIfAbsent(
                cacheKey, ignored -> CompiledAnimationGraph.compile(defOpt.get(), skeleton));
        return Optional.of(compiled);
    }

    public static Set<String> ids() {
        Map<String, GraphDefinition> merged = new LinkedHashMap<>(PROGRAMMATIC);
        merged.putAll(CLIENT_RESOURCE);
        merged.putAll(SERVER_DATAPACK);
        return Collections.unmodifiableSet(merged.keySet());
    }

    public static void addReloadListener(Runnable listener) {
        RELOAD_LISTENERS.add(Objects.requireNonNull(listener, "listener"));
    }

    public static void removeReloadListener(Runnable listener) {
        RELOAD_LISTENERS.remove(listener);
    }

    public static void clear() {
        PROGRAMMATIC.clear();
        SERVER_DATAPACK.clear();
        CLIENT_RESOURCE.clear();
        COMPILED_CACHE.clear();
        GENERATION.incrementAndGet();
    }

    public static String normalizeId(String raw) {
        String s = Objects.requireNonNull(raw, "graphId").trim().toLowerCase(Locale.ROOT);
        if (s.endsWith(".json")) {
            s = s.substring(0, s.length() - 5);
        }
        int colon = s.indexOf(':');
        if (colon >= 0) {
            String ns = s.substring(0, colon);
            String path = s.substring(colon + 1);
            if (path.startsWith("animation_graphs/")) {
                path = path.substring("animation_graphs/".length());
            }
            return ns + ":" + path;
        }
        if (s.startsWith("animation_graphs/")) {
            s = s.substring("animation_graphs/".length());
        }
        return s;
    }

    private static Map<String, GraphDefinition> parseBatch(String sourceLabel, Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, GraphDefinition> out = new LinkedHashMap<>(raw.size());
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            try {
                out.put(normalizeId(entry.getKey()), GraphJsonParser.parse(entry.getValue()));
            } catch (RuntimeException exception) {
                Constants.LOG.error("Failed to parse {} animation graph '{}': {}",
                        sourceLabel, entry.getKey(), exception.getMessage());
            }
        }
        return out;
    }

    private static void bumpGeneration() {
        GENERATION.incrementAndGet();
        COMPILED_CACHE.clear();
        for (Runnable listener : RELOAD_LISTENERS) {
            try {
                listener.run();
            } catch (RuntimeException exception) {
                Constants.LOG.warn("Animation graph reload listener failed: {}", exception.getMessage());
            }
        }
    }

    private record CompiledCacheKey(String id, long generation, SkeletonBinding skeleton) {
    }
}
