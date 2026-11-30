package com.kltyton.bedrockruntime.model.bedrock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.bedrockruntime.animation.pose.SkeletonBinding;
import com.kltyton.bedrockruntime.geometry.mesh.BedrockMeshParser;
import com.kltyton.bedrockruntime.geometry.mesh.TriangleMesh;
import com.kltyton.bedrockruntime.model.definition.ModelGeometry;
import com.kltyton.bedrockruntime.model.definition.ModelGeometryBuilder;
import com.kltyton.bedrockruntime.model.resource.EnhancedModelData;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Pure-Java parser for Bedrock {@code .geo.json} models (1.8.0 legacy and 1.12.0+ {@code minecraft:geometry}).
 *
 * <p>Produces a topologically sorted {@link SkeletonBinding} (parent before child), {@link ModelGeometry},
 * per-bone {@link BedrockCube} bounds, locators, {@code poly_mesh} geometry, and {@link EnhancedModelData}.</p>
 */
public final class BedrockGeometryParser {
    private static final float PIXEL_TO_BLOCK = 1.0F / 16.0F;
    private static final String DEFAULT_MATERIAL = "bedrock:default";

    private BedrockGeometryParser() {
    }

    public static BedrockModelAsset parse(String resourceId, String jsonText, long generation) {
        Objects.requireNonNull(resourceId, "resourceId");
        Objects.requireNonNull(jsonText, "jsonText");
        JsonElement rootElement = JsonParser.parseString(jsonText);
        if (rootElement == null || !rootElement.isJsonObject()) {
            throw new IllegalArgumentException("Geometry resource '" + resourceId + "' root must be a JSON object");
        }
        return parse(resourceId, rootElement.getAsJsonObject(), generation);
    }

    public static BedrockModelAsset parse(String resourceId, JsonObject root, long generation) {
        Objects.requireNonNull(resourceId, "resourceId");
        Objects.requireNonNull(root, "root");

        JsonObject geometryObj = selectGeometryObject(resourceId, root);
        String identifier = resourceId;
        float texWidth = 64.0F;
        float texHeight = 64.0F;
        float visibleWidth = 0.0F;
        float visibleHeight = 0.0F;
        Vector3f visibleOffset = new Vector3f();

        if (geometryObj.has("description") && geometryObj.get("description").isJsonObject()) {
            JsonObject desc = geometryObj.getAsJsonObject("description");
            if (desc.has("identifier") && desc.get("identifier").isJsonPrimitive()) {
                identifier = desc.get("identifier").getAsString();
            }
            texWidth = floatField(desc, "texture_width", 64.0F);
            texHeight = floatField(desc, "texture_height", 64.0F);
            visibleWidth = floatField(desc, "visible_bounds_width", 0.0F);
            visibleHeight = floatField(desc, "visible_bounds_height", 0.0F);
            visibleOffset = vec3Field(desc, "visible_bounds_offset", 0.0F);
        } else {
            texWidth = floatField(geometryObj, "texturewidth", 64.0F);
            texHeight = floatField(geometryObj, "textureheight", 64.0F);
            visibleWidth = floatField(geometryObj, "visible_bounds_width", 0.0F);
            visibleHeight = floatField(geometryObj, "visible_bounds_height", 0.0F);
            visibleOffset = vec3Field(geometryObj, "visible_bounds_offset", 0.0F);
        }

        List<RawBone> rawBones = readRawBones(resourceId, geometryObj);
        List<RawBone> sortedBones = topologicalSort(resourceId, rawBones);

        EnhancedModelData enhanced = null;
        try {
            enhanced = EnhancedModelData.parse(resourceId, root);
        } catch (RuntimeException ignored) {
            // Optional enhanced metadata; standard .geo.json remains valid without it.
        }

        boolean immutableStatic = enhanced != null && enhanced.mode() == EnhancedModelData.Mode.BAKED
                && !enhanced.staticBones().isEmpty();
        ModelGeometryBuilder geoBuilder = new ModelGeometryBuilder(resourceId, immutableStatic);
        List<SkeletonBinding.Bone> skeletonBones = new ArrayList<>(sortedBones.size());
        Map<String, List<BedrockCube>> cubesByBone = new LinkedHashMap<>();
        Map<String, TriangleMesh> polyMeshes = new LinkedHashMap<>();

        for (RawBone raw : sortedBones) {
            float pivotX = -raw.pivot.x();
            float pivotY = raw.pivot.y();
            float pivotZ = raw.pivot.z();
            float rotX = (float) Math.toRadians(-raw.rotationDeg.x());
            float rotY = (float) Math.toRadians(-raw.rotationDeg.y());
            float rotZ = (float) Math.toRadians(raw.rotationDeg.z());

            Matrix4f bindLocal = bindTransform(pivotX, pivotY, pivotZ, rotX, rotY, rotZ);
            geoBuilder.addBone(raw.name, raw.parent, bindLocal, new Vector3f(pivotX, pivotY, pivotZ));
            skeletonBones.add(new SkeletonBinding.Bone(raw.name, raw.parent, pivotX, pivotY, pivotZ, rotX, rotY, rotZ));

            parseLocators(raw.json, raw.name, geoBuilder);
            List<BedrockCube> cubes = parseCubes(raw.json, raw.pivot, raw.inflate, raw.mirror);
            if (!cubes.isEmpty()) {
                cubesByBone.put(raw.name, cubes);
            }

            if (raw.json.has("poly_mesh") && raw.json.get("poly_mesh").isJsonObject()) {
                TriangleMesh mesh = BedrockMeshParser.parse(resourceId, raw.name,
                        raw.json.getAsJsonObject("poly_mesh"), texWidth, texHeight);
                polyMeshes.put(raw.name, mesh);
                geoBuilder.addPart(raw.name, DEFAULT_MATERIAL, mesh, new Matrix4f());
            } else if (raw.json.has("texture_meshes") && raw.json.get("texture_meshes").isJsonArray()) {
                TriangleMesh mesh = BedrockMeshParser.parseTextureMeshes(resourceId, raw.name,
                        raw.json.getAsJsonArray("texture_meshes"), texWidth, texHeight);
                polyMeshes.put(raw.name, mesh);
                geoBuilder.addPart(raw.name, DEFAULT_MATERIAL, mesh, new Matrix4f());
            }
        }

        ModelGeometry geometry = geoBuilder.build();
        SkeletonBinding skeleton = new SkeletonBinding(resourceId, generation, skeletonBones);
        return new BedrockModelAsset(resourceId, identifier, generation, texWidth, texHeight,
                visibleWidth, visibleHeight, visibleOffset, geometry, skeleton, cubesByBone, polyMeshes, enhanced);
    }

    private static JsonObject selectGeometryObject(String resourceId, JsonObject root) {
        if (root.has("minecraft:geometry") && root.get("minecraft:geometry").isJsonArray()) {
            JsonArray arr = root.getAsJsonArray("minecraft:geometry");
            if (!arr.isEmpty() && arr.get(0).isJsonObject()) {
                return arr.get(0).getAsJsonObject();
            }
        }
        for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
            if (entry.getKey().startsWith("geometry.") && entry.getValue().isJsonObject()) {
                return entry.getValue().getAsJsonObject();
            }
        }
        if (root.has("bones") && root.get("bones").isJsonArray()) {
            return root;
        }
        throw new IllegalArgumentException("Geometry resource '" + resourceId + "' contains no recognizable Bedrock geometry");
    }

    private static List<RawBone> readRawBones(String resourceId, JsonObject geometryObj) {
        JsonElement bonesElement = geometryObj.get("bones");
        if (bonesElement == null || !bonesElement.isJsonArray()) {
            return List.of();
        }
        JsonArray array = bonesElement.getAsJsonArray();
        List<RawBone> result = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonElement elem = array.get(i);
            if (!elem.isJsonObject()) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            String name = stringField(obj, "name", null);
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("Geometry '" + resourceId + "' bone[" + i + "] is missing a valid name");
            }
            String parent = stringField(obj, "parent", null);
            if (parent != null && parent.isBlank()) {
                parent = null;
            }
            Vector3f pivot = vec3Field(obj, "pivot", 0.0F);
            Vector3f rotation = vec3Field(obj, "rotation", 0.0F);
            float inflate = floatField(obj, "inflate", 0.0F);
            boolean mirror = boolField(obj, "mirror", false);
            result.add(new RawBone(name, parent, pivot, rotation, inflate, mirror, obj));
        }
        return result;
    }

    private static List<RawBone> topologicalSort(String resourceId, List<RawBone> rawBones) {
        Map<String, RawBone> byName = new LinkedHashMap<>();
        for (RawBone bone : rawBones) {
            if (byName.put(bone.name, bone) != null) {
                throw new IllegalArgumentException("Geometry '" + resourceId + "' has duplicate bone '" + bone.name + "'");
            }
        }
        Map<String, Integer> visitState = new HashMap<>();
        List<RawBone> sorted = new ArrayList<>(rawBones.size());
        for (RawBone bone : rawBones) {
            visitBone(resourceId, bone, byName, visitState, sorted);
        }
        return sorted;
    }

    private static void visitBone(String resourceId, RawBone bone, Map<String, RawBone> byName,
                                  Map<String, Integer> state, List<RawBone> out) {
        int current = state.getOrDefault(bone.name, 0);
        if (current == 2) {
            return;
        }
        if (current == 1) {
            throw new IllegalArgumentException("Geometry '" + resourceId + "' contains bone cycle at '" + bone.name + "'");
        }
        state.put(bone.name, 1);
        if (bone.parent != null) {
            RawBone parent = byName.get(bone.parent);
            if (parent == null) {
                throw new IllegalArgumentException("Geometry '" + resourceId + "' bone '" + bone.name
                        + "' references missing parent '" + bone.parent + "'");
            }
            visitBone(resourceId, parent, byName, state, out);
        }
        state.put(bone.name, 2);
        out.add(bone);
    }

    private static void parseLocators(JsonObject boneJson, String boneName, ModelGeometryBuilder builder) {
        JsonElement locatorsEl = boneJson.get("locators");
        if (locatorsEl == null || !locatorsEl.isJsonObject()) {
            return;
        }
        for (Map.Entry<String, JsonElement> entry : locatorsEl.getAsJsonObject().entrySet()) {
            String locatorName = entry.getKey();
            JsonElement val = entry.getValue();
            if (val.isJsonArray()) {
                Vector3f pos = readVec3(val.getAsJsonArray(), 0.0F);
                builder.addLocator(boneName, locatorName,
                        new Vector3f(-pos.x() * PIXEL_TO_BLOCK, pos.y() * PIXEL_TO_BLOCK, pos.z() * PIXEL_TO_BLOCK));
            } else if (val.isJsonObject()) {
                JsonObject locObj = val.getAsJsonObject();
                Vector3f pos = vec3Field(locObj, "offset", 0.0F);
                Vector3f rot = vec3Field(locObj, "rotation", 0.0F);
                builder.addLocator(boneName, locatorName,
                        new Vector3f(-pos.x() * PIXEL_TO_BLOCK, pos.y() * PIXEL_TO_BLOCK, pos.z() * PIXEL_TO_BLOCK),
                        new Vector3f((float) Math.toRadians(-rot.x()), (float) Math.toRadians(-rot.y()), (float) Math.toRadians(rot.z())));
            }
        }
    }

    private static List<BedrockCube> parseCubes(JsonObject boneJson, Vector3f bonePivot,
                                                float boneInflate, boolean boneMirror) {
        JsonElement cubesEl = boneJson.get("cubes");
        if (cubesEl == null || !cubesEl.isJsonArray()) {
            return List.of();
        }
        JsonArray arr = cubesEl.getAsJsonArray();
        List<BedrockCube> cubes = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            Vector3f origin = vec3Field(obj, "origin", 0.0F);
            Vector3f size = vec3Field(obj, "size", 0.0F);
            Vector3f pivot = obj.has("pivot") ? vec3Field(obj, "pivot", 0.0F) : new Vector3f(bonePivot);
            Vector3f rotDeg = vec3Field(obj, "rotation", 0.0F);
            float inflate = floatField(obj, "inflate", boneInflate);
            boolean mirror = boolField(obj, "mirror", boneMirror);
            cubes.add(new BedrockCube(i, origin, size, pivot, rotDeg, inflate, mirror));
        }
        return cubes;
    }

    private static Matrix4f bindTransform(float pivotX, float pivotY, float pivotZ,
                                          float rotX, float rotY, float rotZ) {
        float px = pivotX * PIXEL_TO_BLOCK;
        float py = pivotY * PIXEL_TO_BLOCK;
        float pz = pivotZ * PIXEL_TO_BLOCK;
        return new Matrix4f()
                .translate(px, py, pz)
                .rotateZ(rotZ)
                .rotateY(rotY)
                .rotateX(rotX)
                .translate(-px, -py, -pz);
    }

    private static String stringField(JsonObject obj, String key, String fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : fallback;
    }

    private static float floatField(JsonObject obj, String key, float fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber() ? el.getAsFloat() : fallback;
    }

    private static boolean boolField(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean() ? el.getAsBoolean() : fallback;
    }

    private static Vector3f vec3Field(JsonObject obj, String key, float fallback) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonArray()) {
            return new Vector3f(fallback, fallback, fallback);
        }
        return readVec3(el.getAsJsonArray(), fallback);
    }

    private static Vector3f readVec3(JsonArray arr, float fallback) {
        float x = arr.size() > 0 && arr.get(0).isJsonPrimitive() ? arr.get(0).getAsFloat() : fallback;
        float y = arr.size() > 1 && arr.get(1).isJsonPrimitive() ? arr.get(1).getAsFloat() : fallback;
        float z = arr.size() > 2 && arr.get(2).isJsonPrimitive() ? arr.get(2).getAsFloat() : fallback;
        return new Vector3f(x, y, z);
    }

    private record RawBone(String name, String parent, Vector3f pivot, Vector3f rotationDeg,
                           float inflate, boolean mirror, JsonObject json) {
    }
}
