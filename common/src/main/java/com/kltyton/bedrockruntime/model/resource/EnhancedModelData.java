package com.kltyton.bedrockruntime.model.resource;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.bedrockruntime.geometry.mesh.BedrockMeshParser;
import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;
import com.kltyton.bedrockruntime.geometry.mesh.MeshCaptureData;
import com.kltyton.bedrockruntime.animation.graph.GraphDefinition;
import com.kltyton.bedrockruntime.animation.graph.GraphJsonParser;
import com.kltyton.bedrockruntime.animation.graph.GraphParseException;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** Immutable geometry and author declarations for a single baked resource revision. */
public record EnhancedModelData(String resource, long generation, Map<String, TriangleMesh> meshes,
                                Mode mode, Set<String> staticBones, Set<String> preservedBones, boolean doubleSided,
                                Map<String, MeshCaptureData> captureData, Optional<GraphDefinition> graph,
                                EmissiveConfig emissive) {
    private static final AtomicLong GENERATIONS = new AtomicLong();

    public enum Mode { TREE, BAKED }

    public enum EmissiveBlend { ADDITIVE, TRANSLUCENT }

    /**
     * Optional emissive overlay configuration for {@code poly_mesh} rendering.
     *
     * <p>By default ({@link #DEFAULT}), KBR auto-detects a sibling {@code _e.png} texture alongside the
     * model's diffuse texture and renders an additive fullbright overlay pass (like vanilla Enderman /
     * Spider Eyes) when present. Authors may explicitly specify {@code emissive_texture}, disable auto
     * detection via {@code "emissive": false}, or select {@code "emissive_blend": "translucent"}.</p>
     */
    public record EmissiveConfig(boolean autoDetect, String texture, EmissiveBlend blend) {
        public static final EmissiveConfig DEFAULT = new EmissiveConfig(true, null, EmissiveBlend.ADDITIVE);

        public EmissiveConfig {
            blend = blend == null ? EmissiveBlend.ADDITIVE : blend;
            if (texture != null && texture.isBlank()) {
                texture = null;
            }
        }
    }

    public EnhancedModelData(String resource, long generation, Map<String, TriangleMesh> meshes,
                             Mode mode, Set<String> staticBones, Set<String> preservedBones, boolean doubleSided,
                             Map<String, MeshCaptureData> captureData, Optional<GraphDefinition> graph) {
        this(resource, generation, meshes, mode, staticBones, preservedBones, doubleSided,
                captureData, graph, EmissiveConfig.DEFAULT);
    }

    public EnhancedModelData {
        meshes = Map.copyOf(meshes);
        staticBones = Set.copyOf(staticBones);
        preservedBones = Set.copyOf(preservedBones);
        captureData = Map.copyOf(captureData);
        graph = java.util.Objects.requireNonNull(graph);
        emissive = emissive == null ? EmissiveConfig.DEFAULT : emissive;
    }

    public static EnhancedModelData parse(String resource, JsonObject json) {
        JsonArray geometries = json.getAsJsonArray("minecraft:geometry");
        if (geometries == null || geometries.isEmpty()) {
            throw new IllegalArgumentException(resource + ": missing minecraft:geometry");
        }
        JsonObject geometry = geometries.get(0).getAsJsonObject();
        JsonObject description = geometry.getAsJsonObject("description");
        float width = number(description, "texture_width", 16);
        float height = number(description, "texture_height", 16);
        Map<String, TriangleMesh> meshes = new LinkedHashMap<>();
        Set<String> locatorBones = new LinkedHashSet<>();
        Set<String> boneNames = new LinkedHashSet<>();
        JsonArray bones = geometry.getAsJsonArray("bones");
        if (bones != null) {
            for (JsonElement element : bones) {
                JsonObject bone = element.getAsJsonObject();
                String name = bone.get("name").getAsString();
                if (!boneNames.add(name)) {
                    throw new IllegalArgumentException(resource + ": duplicate bone '" + name + "'");
                }
                if (bone.has("locators") && !bone.getAsJsonObject("locators").entrySet().isEmpty()) {
                    locatorBones.add(name);
                }
                if (bone.has("poly_mesh")) {
                    TriangleMesh mesh = BedrockMeshParser.parse(resource, name, bone.getAsJsonObject("poly_mesh"), width, height);
                    if (meshes.putIfAbsent(name, mesh) != null) {
                        throw new IllegalArgumentException(resource + ": duplicate mesh bone '" + name + "'");
                    }
                } else if (bone.has("texture_meshes") && bone.get("texture_meshes").isJsonArray()
                        && !bone.getAsJsonArray("texture_meshes").isEmpty()) {
                    TriangleMesh mesh = BedrockMeshParser.parseTextureMeshes(resource, name,
                            bone.getAsJsonArray("texture_meshes"), width, height);
                    if (meshes.putIfAbsent(name, mesh) != null) {
                        throw new IllegalArgumentException(resource + ": duplicate mesh bone '" + name + "'");
                    }
                }
            }
        }
        JsonObject options = json.has("kltyton_bedrock_runtime") ? json.getAsJsonObject("kltyton_bedrock_runtime") : new JsonObject();
        int version = options.has("format_version") ? options.get("format_version").getAsInt() : 1;
        if (version != 1) {
            throw new IllegalArgumentException(resource + ": unsupported kltyton_bedrock_runtime.format_version " + version);
        }
        String modeName = options.has("model_mode") ? options.get("model_mode").getAsString() : "tree";
        Mode mode = switch (modeName) {
            case "tree" -> Mode.TREE;
            case "baked" -> Mode.BAKED;
            default -> throw new IllegalArgumentException(resource + ": unknown model_mode '" + modeName + "'");
        };
        Map<String, MeshCaptureData> captureData = new LinkedHashMap<>();
        meshes.forEach((name, mesh) -> captureData.put(name, MeshCaptureData.of(mesh)));
        Set<String> preserved = new LinkedHashSet<>(names(options, "preserve_bones"));
        preserved.addAll(locatorBones);
        Set<String> staticBones = names(options, "static_bones");
        for (String name : staticBones) {
            if (!boneNames.contains(name)) {
                throw new IllegalArgumentException(resource + ": static_bones references missing bone '" + name + "'");
            }
        }
        for (String name : preserved) {
            if (!boneNames.contains(name)) {
                throw new IllegalArgumentException(resource + ": preserve_bones references missing bone '" + name + "'");
            }
        }
        return new EnhancedModelData(resource, GENERATIONS.incrementAndGet(), meshes, mode,
                staticBones, preserved,
                options.has("double_sided") && options.get("double_sided").getAsBoolean(), captureData,
                parseGraph(resource, options), parseEmissive(resource, options));
    }

    private static EmissiveConfig parseEmissive(String resource, JsonObject options) {
        boolean autoDetect = !options.has("emissive") || options.get("emissive").getAsBoolean();
        String explicitTexture = options.has("emissive_texture") && !options.get("emissive_texture").isJsonNull()
                ? options.get("emissive_texture").getAsString().trim()
                : null;
        EmissiveBlend blend = EmissiveBlend.ADDITIVE;
        if (options.has("emissive_blend") && !options.get("emissive_blend").isJsonNull()) {
            String raw = options.get("emissive_blend").getAsString().trim().toLowerCase(java.util.Locale.ROOT);
            blend = switch (raw) {
                case "additive", "eyes" -> EmissiveBlend.ADDITIVE;
                case "translucent", "alpha" -> EmissiveBlend.TRANSLUCENT;
                default -> throw new IllegalArgumentException(resource + ": unknown kltyton_bedrock_runtime.emissive_blend '" + raw + "'");
            };
        }
        return new EmissiveConfig(autoDetect, explicitTexture, blend);
    }

    private static Optional<GraphDefinition> parseGraph(String resource, JsonObject options) {
        if (!options.has("graph")) {
            return Optional.empty();
        }
        try {
            return Optional.of(GraphJsonParser.parse(options.get("graph")));
        } catch (GraphParseException exception) {
            throw new IllegalArgumentException(resource + "#kltyton_bedrock_runtime.graph: " + exception.getMessage(), exception);
        }
    }

    private static float number(JsonObject object, String key, float fallback) {
        return object != null && object.has(key) ? object.get(key).getAsFloat() : fallback;
    }

    private static Set<String> names(JsonObject object, String key) {
        if (!object.has(key)) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (JsonElement element : object.getAsJsonArray(key)) {
            names.add(element.getAsString());
        }
        return Set.copyOf(names);
    }
}
