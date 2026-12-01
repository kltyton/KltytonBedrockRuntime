package com.kltyton.bedrockruntime.model.bedrock;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Bounded thread-safe compiled Molang expression cache (K14).
 *
 * <p>Eliminates redundant lexing/parsing when models, animations, particles, or graphs reference
 * identical Molang strings across entities and reloads.</p>
 */
public final class MolangExpressionCache {
    public static final int DEFAULT_MAX_ENTRIES = 8192;

    private static final ConcurrentHashMap<String, BedrockMolangExpression> CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();
    private static final AtomicLong CONSTANT_FOLDED = new AtomicLong();

    private MolangExpressionCache() {
    }

    public static BedrockMolangExpression getOrCompile(String normalizedSource,
                                                       Function<String, BedrockMolangExpression> compiler) {
        Objects.requireNonNull(normalizedSource, "normalizedSource");
        Objects.requireNonNull(compiler, "compiler");
        BedrockMolangExpression cached = CACHE.get(normalizedSource);
        if (cached != null) {
            HITS.incrementAndGet();
            return cached;
        }
        MISSES.incrementAndGet();
        BedrockMolangExpression compiled = compiler.apply(normalizedSource);
        if (compiled.isConstant()) {
            CONSTANT_FOLDED.incrementAndGet();
        }
        if (CACHE.size() >= DEFAULT_MAX_ENTRIES) {
            CACHE.clear();
        }
        BedrockMolangExpression existing = CACHE.putIfAbsent(normalizedSource, compiled);
        return existing != null ? existing : compiled;
    }

    public static int size() {
        return CACHE.size();
    }

    public static long hits() {
        return HITS.get();
    }

    public static long misses() {
        return MISSES.get();
    }

    public static long constantFoldedCount() {
        return CONSTANT_FOLDED.get();
    }

    public static void clear() {
        CACHE.clear();
    }
}
