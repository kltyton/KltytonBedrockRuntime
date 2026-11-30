package com.kltyton.bedrockruntime.model.bedrock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/**
 * Pure-Java parser for Bedrock {@code .animation.json} files, including bone TRS keyframes,
 * Molang expressions, {@code sound_effects}, {@code particle_effects}, and {@code timeline} instructions.
 */
public final class BedrockAnimationParser {
    private BedrockAnimationParser() {
    }

    public static Map<String, BedrockAnimationClip> parse(String resourceId, String jsonText) {
        Objects.requireNonNull(resourceId, "resourceId");
        Objects.requireNonNull(jsonText, "jsonText");
        JsonElement rootElement = JsonParser.parseString(jsonText);
        if (rootElement == null || !rootElement.isJsonObject()) {
            throw new IllegalArgumentException("Animation resource '" + resourceId + "' root must be a JSON object");
        }
        return parse(resourceId, rootElement.getAsJsonObject());
    }

    public static Map<String, BedrockAnimationClip> parse(String resourceId, JsonObject root) {
        Objects.requireNonNull(resourceId, "resourceId");
        Objects.requireNonNull(root, "root");
        JsonElement animsEl = root.get("animations");
        if (animsEl == null || !animsEl.isJsonObject()) {
            return Map.of();
        }
        Map<String, BedrockAnimationClip> clips = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : animsEl.getAsJsonObject().entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            BedrockAnimationClip clip = parseClip(entry.getKey(), entry.getValue().getAsJsonObject());
            clips.put(clip.name(), clip);
        }
        return Collections.unmodifiableMap(clips);
    }

    private static BedrockAnimationClip parseClip(String name, JsonObject obj) {
        BedrockAnimationClip.LoopMode loopMode = parseLoopMode(obj.get("loop"));
        boolean overridePrevious = obj.has("override_previous_animation")
                && obj.get("override_previous_animation").isJsonPrimitive()
                && obj.get("override_previous_animation").getAsBoolean();

        double maxTime = 0.0;
        Map<String, BedrockAnimationClip.BoneTimeline> bones = new LinkedHashMap<>();
        if (obj.has("bones") && obj.get("bones").isJsonObject()) {
            for (Map.Entry<String, JsonElement> boneEntry : obj.getAsJsonObject("bones").entrySet()) {
                if (!boneEntry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject boneObj = boneEntry.getValue().getAsJsonObject();
                BedrockKeyframeTrack pos = parseTrack(boneObj.get("position"), 0.0);
                BedrockKeyframeTrack rot = parseTrack(boneObj.get("rotation"), 0.0);
                BedrockKeyframeTrack scale = parseTrack(boneObj.get("scale"), 1.0);
                if (pos != null) maxTime = Math.max(maxTime, pos.maxTimeSeconds());
                if (rot != null) maxTime = Math.max(maxTime, rot.maxTimeSeconds());
                if (scale != null) maxTime = Math.max(maxTime, scale.maxTimeSeconds());
                bones.put(boneEntry.getKey(), new BedrockAnimationClip.BoneTimeline(boneEntry.getKey(), pos, rot, scale));
            }
        }

        List<BedrockKeyframeEvent> events = new ArrayList<>();
        maxTime = Math.max(maxTime, parseSoundEvents(obj.get("sound_effects"), events));
        maxTime = Math.max(maxTime, parseParticleEvents(obj.get("particle_effects"), events));
        maxTime = Math.max(maxTime, parseTimelineEvents(obj.get("timeline"), events));

        double length = maxTime;
        if (obj.has("animation_length") && obj.get("animation_length").isJsonPrimitive()
                && obj.get("animation_length").getAsJsonPrimitive().isNumber()) {
            length = Math.max(0.0, obj.get("animation_length").getAsDouble());
        }
        return new BedrockAnimationClip(name, length, loopMode, overridePrevious, bones, events);
    }

    private static BedrockAnimationClip.LoopMode parseLoopMode(JsonElement element) {
        if (element == null || !element.isJsonPrimitive()) {
            return BedrockAnimationClip.LoopMode.ONCE;
        }
        JsonPrimitive prim = element.getAsJsonPrimitive();
        if (prim.isBoolean()) {
            return prim.getAsBoolean() ? BedrockAnimationClip.LoopMode.LOOP : BedrockAnimationClip.LoopMode.ONCE;
        }
        if (prim.isString()) {
            String value = prim.getAsString().toLowerCase(Locale.ROOT).trim();
            if ("hold_on_last_frame".equals(value)) {
                return BedrockAnimationClip.LoopMode.HOLD_ON_LAST_FRAME;
            }
            if ("true".equals(value) || "loop".equals(value)) {
                return BedrockAnimationClip.LoopMode.LOOP;
            }
        }
        return BedrockAnimationClip.LoopMode.ONCE;
    }

    private static BedrockKeyframeTrack parseTrack(JsonElement element, double defaultScalar) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive() || element.isJsonArray()) {
            return BedrockKeyframeTrack.constant(parseVec3Expression(element, defaultScalar));
        }
        if (!element.isJsonObject()) {
            return null;
        }
        JsonObject map = element.getAsJsonObject();
        if (map.has("vector") || map.has("post") || map.has("pre")) {
            return BedrockKeyframeTrack.constant(parseKeyframeValue(map, defaultScalar).post());
        }
        List<BedrockKeyframeTrack.Keyframe> keyframes = new ArrayList<>(map.size());
        for (Map.Entry<String, JsonElement> entry : map.entrySet()) {
            double time = parseTimestamp(entry.getKey());
            if (!Double.isFinite(time) || time < 0.0) {
                continue;
            }
            JsonElement val = entry.getValue();
            if (val.isJsonObject()) {
                BedrockKeyframeTrack.Keyframe parsed = parseKeyframeObject(time, val.getAsJsonObject(), defaultScalar);
                keyframes.add(parsed);
            } else {
                BedrockKeyframeTrack.Vec3Expression vec = parseVec3Expression(val, defaultScalar);
                keyframes.add(new BedrockKeyframeTrack.Keyframe(time, vec, vec, BedrockKeyframeTrack.LerpMode.LINEAR));
            }
        }
        return keyframes.isEmpty() ? null : new BedrockKeyframeTrack(keyframes);
    }

    private static BedrockKeyframeTrack.Keyframe parseKeyframeValue(JsonObject obj, double defaultScalar) {
        return parseKeyframeObject(0.0, obj, defaultScalar);
    }

    private static BedrockKeyframeTrack.Keyframe parseKeyframeObject(double time, JsonObject obj, double defaultScalar) {
        BedrockKeyframeTrack.Vec3Expression post;
        if (obj.has("post")) {
            post = parseVec3Expression(obj.get("post"), defaultScalar);
        } else if (obj.has("vector")) {
            post = parseVec3Expression(obj.get("vector"), defaultScalar);
        } else {
            BedrockMolangExpression d = BedrockMolangExpression.constant(defaultScalar);
            post = new BedrockKeyframeTrack.Vec3Expression(d, d, d);
        }
        BedrockKeyframeTrack.Vec3Expression pre = obj.has("pre")
                ? parseVec3Expression(obj.get("pre"), defaultScalar)
                : post;
        BedrockKeyframeTrack.LerpMode lerpMode = BedrockKeyframeTrack.LerpMode.LINEAR;
        if (obj.has("lerp_mode") && obj.get("lerp_mode").isJsonPrimitive()) {
            String mode = obj.get("lerp_mode").getAsString().toLowerCase(Locale.ROOT).trim();
            if ("catmullrom".equals(mode)) {
                lerpMode = BedrockKeyframeTrack.LerpMode.CATMULLROM;
            } else if ("step".equals(mode)) {
                lerpMode = BedrockKeyframeTrack.LerpMode.STEP;
            }
        }
        return new BedrockKeyframeTrack.Keyframe(time, pre, post, lerpMode);
    }

    private static BedrockKeyframeTrack.Vec3Expression parseVec3Expression(JsonElement element, double defaultScalar) {
        if (element == null || element.isJsonNull()) {
            BedrockMolangExpression d = BedrockMolangExpression.constant(defaultScalar);
            return new BedrockKeyframeTrack.Vec3Expression(d, d, d);
        }
        if (element.isJsonPrimitive()) {
            BedrockMolangExpression expr = parseScalar(element, defaultScalar);
            return new BedrockKeyframeTrack.Vec3Expression(expr, expr, expr);
        }
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            BedrockMolangExpression x = arr.size() > 0 ? parseScalar(arr.get(0), defaultScalar) : BedrockMolangExpression.constant(defaultScalar);
            BedrockMolangExpression y = arr.size() > 1 ? parseScalar(arr.get(1), defaultScalar) : x;
            BedrockMolangExpression z = arr.size() > 2 ? parseScalar(arr.get(2), defaultScalar) : y;
            return new BedrockKeyframeTrack.Vec3Expression(x, y, z);
        }
        if (element.isJsonObject() && element.getAsJsonObject().has("vector")) {
            return parseVec3Expression(element.getAsJsonObject().get("vector"), defaultScalar);
        }
        BedrockMolangExpression d = BedrockMolangExpression.constant(defaultScalar);
        return new BedrockKeyframeTrack.Vec3Expression(d, d, d);
    }

    private static BedrockMolangExpression parseScalar(JsonElement element, double defaultScalar) {
        if (element == null || !element.isJsonPrimitive()) {
            return BedrockMolangExpression.constant(defaultScalar);
        }
        JsonPrimitive prim = element.getAsJsonPrimitive();
        if (prim.isNumber()) {
            return BedrockMolangExpression.constant(prim.getAsDouble());
        }
        if (prim.isString()) {
            return BedrockMolangExpression.compile(prim.getAsString());
        }
        return BedrockMolangExpression.constant(defaultScalar);
    }

    private static double parseSoundEvents(JsonElement element, List<BedrockKeyframeEvent> out) {
        if (element == null || !element.isJsonObject()) {
            return 0.0;
        }
        double max = 0.0;
        for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
            double time = parseTimestamp(entry.getKey());
            if (!Double.isFinite(time) || time < 0.0) continue;
            max = Math.max(max, time);
            for (JsonElement item : asItemList(entry.getValue())) {
                if (item.isJsonObject()) {
                    JsonObject obj = item.getAsJsonObject();
                    String effect = stringOrEmpty(obj.get("effect"));
                    if (!effect.isEmpty()) {
                        out.add(new BedrockKeyframeEvent(
                                BedrockKeyframeEvent.Kind.SOUND, time, effect,
                                stringOrEmpty(obj.get("locator")), "", false));
                    }
                } else if (item.isJsonPrimitive()) {
                    String effect = item.getAsString().trim();
                    if (!effect.isEmpty()) {
                        out.add(new BedrockKeyframeEvent(BedrockKeyframeEvent.Kind.SOUND, time, effect, "", "", false));
                    }
                }
            }
        }
        return max;
    }

    private static double parseParticleEvents(JsonElement element, List<BedrockKeyframeEvent> out) {
        if (element == null || !element.isJsonObject()) {
            return 0.0;
        }
        double max = 0.0;
        for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
            double time = parseTimestamp(entry.getKey());
            if (!Double.isFinite(time) || time < 0.0) continue;
            max = Math.max(max, time);
            for (JsonElement item : asItemList(entry.getValue())) {
                if (!item.isJsonObject()) continue;
                JsonObject obj = item.getAsJsonObject();
                String effect = stringOrEmpty(obj.get("effect"));
                if (effect.isEmpty()) continue;
                String locator = stringOrEmpty(obj.get("locator"));
                String preScript = stringOrEmpty(obj.get("pre_effect_script"));
                boolean bindToActor = obj.has("bind_to_actor")
                        && obj.get("bind_to_actor").isJsonPrimitive()
                        && obj.get("bind_to_actor").getAsBoolean();
                out.add(new BedrockKeyframeEvent(
                        BedrockKeyframeEvent.Kind.PARTICLE, time, effect, locator, preScript, bindToActor));
            }
        }
        return max;
    }

    private static double parseTimelineEvents(JsonElement element, List<BedrockKeyframeEvent> out) {
        if (element == null || !element.isJsonObject()) {
            return 0.0;
        }
        double max = 0.0;
        for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
            double time = parseTimestamp(entry.getKey());
            if (!Double.isFinite(time) || time < 0.0) continue;
            max = Math.max(max, time);
            for (JsonElement item : asItemList(entry.getValue())) {
                if (item.isJsonPrimitive()) {
                    String payload = item.getAsString().trim();
                    if (!payload.isEmpty()) {
                        out.add(new BedrockKeyframeEvent(BedrockKeyframeEvent.Kind.INSTRUCTION, time, payload, "", "", false));
                    }
                } else if (item.isJsonObject() && item.getAsJsonObject().has("instruction")) {
                    String payload = stringOrEmpty(item.getAsJsonObject().get("instruction"));
                    if (!payload.isEmpty()) {
                        out.add(new BedrockKeyframeEvent(BedrockKeyframeEvent.Kind.INSTRUCTION, time, payload, "", "", false));
                    }
                }
            }
        }
        return max;
    }

    private static List<JsonElement> asItemList(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return List.of();
        }
        if (element.isJsonArray()) {
            List<JsonElement> list = new ArrayList<>();
            element.getAsJsonArray().forEach(list::add);
            return list;
        }
        return List.of(element);
    }

    private static String stringOrEmpty(JsonElement el) {
        return el != null && el.isJsonPrimitive() ? el.getAsString().trim() : "";
    }

    private static double parseTimestamp(String key) {
        try {
            return Double.parseDouble(key.trim());
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }
}
