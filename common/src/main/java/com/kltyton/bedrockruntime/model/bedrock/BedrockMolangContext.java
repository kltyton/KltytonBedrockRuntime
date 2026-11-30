package com.kltyton.bedrockruntime.model.bedrock;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.function.DoubleSupplier;

/**
 * Pure-Java Molang query, variable, and temporary value context for server- and client-side
 * Bedrock animation evaluation.
 */
public final class BedrockMolangContext {
    private final Map<String, Double> queries = new HashMap<>();
    private final Map<String, DoubleSupplier> dynamicQueries = new HashMap<>();
    private final Map<String, Double> variables = new HashMap<>();
    private final Map<String, Double> temporaries = new HashMap<>();
    private final Random random = new Random();

    public BedrockMolangContext setQuery(String name, double value) {
        String key = normalize("query.", name);
        queries.put(key, Double.isFinite(value) ? value : 0.0);
        return this;
    }

    public BedrockMolangContext setDynamicQuery(String name, DoubleSupplier supplier) {
        String key = normalize("query.", name);
        dynamicQueries.put(key, Objects.requireNonNull(supplier, "supplier"));
        return this;
    }

    public double query(String name) {
        String key = normalize("query.", name);
        DoubleSupplier dynamic = dynamicQueries.get(key);
        if (dynamic != null) {
            double v = dynamic.getAsDouble();
            return Double.isFinite(v) ? v : 0.0;
        }
        return queries.getOrDefault(key, 0.0);
    }

    public BedrockMolangContext setVariable(String name, double value) {
        variables.put(normalize("variable.", name), Double.isFinite(value) ? value : 0.0);
        return this;
    }

    public double variable(String name) {
        return variables.getOrDefault(normalize("variable.", name), 0.0);
    }

    public BedrockMolangContext setTemporary(String name, double value) {
        temporaries.put(normalize("temp.", name), Double.isFinite(value) ? value : 0.0);
        return this;
    }

    public double temporary(String name) {
        return temporaries.getOrDefault(normalize("temp.", name), 0.0);
    }

    public void clearTemporaries() {
        temporaries.clear();
    }

    public void clearVariables() {
        variables.clear();
    }

    public BedrockMolangContext setAnimTime(double seconds) {
        setQuery("anim_time", seconds);
        return this;
    }

    public BedrockMolangContext setLifeTime(double seconds) {
        setQuery("life_time", seconds);
        return this;
    }

    public Random random() {
        return random;
    }

    public BedrockMolangContext copy() {
        BedrockMolangContext copy = new BedrockMolangContext();
        copy.queries.putAll(this.queries);
        copy.dynamicQueries.putAll(this.dynamicQueries);
        copy.variables.putAll(this.variables);
        copy.temporaries.putAll(this.temporaries);
        return copy;
    }

    static String normalize(String prefix, String raw) {
        String lower = Objects.requireNonNull(raw, "name").toLowerCase(Locale.ROOT).trim();
        if (lower.startsWith("q.")) {
            lower = "query." + lower.substring(2);
        } else if (lower.startsWith("v.")) {
            lower = "variable." + lower.substring(2);
        } else if (lower.startsWith("t.")) {
            lower = "temp." + lower.substring(2);
        } else if (lower.startsWith("c.")) {
            lower = "context." + lower.substring(2);
        }
        if (lower.startsWith(prefix)) {
            return lower;
        }
        if (lower.indexOf('.') < 0) {
            return prefix + lower;
        }
        return lower;
    }
}
