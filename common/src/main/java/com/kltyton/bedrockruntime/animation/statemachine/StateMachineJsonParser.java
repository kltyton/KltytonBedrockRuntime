package com.kltyton.bedrockruntime.animation.statemachine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.bedrockruntime.animation.graph.GraphDefinition;
import com.kltyton.bedrockruntime.animation.graph.GraphJsonParser;
import com.kltyton.bedrockruntime.animation.sync.SyncGroupDefinition;

/**
 * JSON v1 parser for {@link StateMachineDefinition}, including embedded graph states,
 * sync groups, and composable transition conditions.
 */
public final class StateMachineJsonParser {
    private StateMachineJsonParser() {
    }

    public static StateMachineDefinition parse(String id, String jsonText) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(jsonText, "jsonText");
        JsonElement root = JsonParser.parseString(jsonText);
        if (root == null || !root.isJsonObject()) {
            throw new IllegalArgumentException("StateMachine '" + id + "' JSON root must be an object");
        }
        return parse(id, root.getAsJsonObject());
    }

    public static StateMachineDefinition parse(String id, JsonObject root) {
        String initial = requireString(root, "initial_state");
        StateMachineDefinition.Builder builder = StateMachineDefinition.builder(id, initial);

        if (root.has("sync_groups") && root.get("sync_groups").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("sync_groups").entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                SyncGroupDefinition.Builder groupBuilder = SyncGroupDefinition.builder(entry.getKey());
                for (Map.Entry<String, JsonElement> clipEntry : entry.getValue().getAsJsonObject().entrySet()) {
                    if (!clipEntry.getValue().isJsonObject()) continue;
                    for (Map.Entry<String, JsonElement> markerEntry : clipEntry.getValue().getAsJsonObject().entrySet()) {
                        groupBuilder.marker(clipEntry.getKey(), markerEntry.getKey(), markerEntry.getValue().getAsDouble());
                    }
                }
                builder.syncGroup(groupBuilder.build());
            }
        }

        if (!root.has("states") || !root.get("states").isJsonObject()) {
            throw new IllegalArgumentException("StateMachine '" + id + "' missing 'states' object");
        }
        for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("states").entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject stateObj = entry.getValue().getAsJsonObject();
            String clip = optString(stateObj, "clip", null);
            GraphDefinition graph = null;
            if (stateObj.has("graph") && stateObj.get("graph").isJsonObject()) {
                graph = GraphJsonParser.parse(stateObj.getAsJsonObject("graph").toString());
            }
            boolean loop = optBool(stateObj, "loop", true);
            double speed = optDouble(stateObj, "speed", 1.0);
            String syncGroup = optString(stateObj, "sync_group", null);
            builder.addState(new StateMachineDefinition.StateNode(entry.getKey(), clip, graph, loop, speed, syncGroup));
        }

        if (root.has("transitions") && root.get("transitions").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("transitions")) {
                if (!el.isJsonObject()) continue;
                JsonObject tObj = el.getAsJsonObject();
                String from = optString(tObj, "from", StateMachineDefinition.ANY_STATE);
                String to = requireString(tObj, "to");
                TransitionCondition cond = tObj.has("condition")
                        ? parseCondition(tObj.get("condition"))
                        : TransitionCondition.Always.INSTANCE;
                double exitTime = optDouble(tObj, "exit_time", -1.0);
                double duration = optDouble(tObj, "duration", 0.15);
                StateMachineDefinition.BlendCurve curve = parseBlendCurve(optString(tObj, "blend", "linear"));
                StateMachineDefinition.InterruptPolicy interrupt = parseInterrupt(optString(tObj, "interrupt", "any"));
                int priority = (int) optDouble(tObj, "priority", 0.0);
                boolean self = optBool(tObj, "can_transition_to_self", false);
                builder.transition(new StateMachineDefinition.TransitionRule(
                        from, to, cond, exitTime, duration, curve, interrupt, priority, self));
            }
        }
        return builder.build();
    }

    private static TransitionCondition parseCondition(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return TransitionCondition.Always.INSTANCE;
        }
        if (!element.isJsonObject()) {
            throw new IllegalArgumentException("Transition condition must be a JSON object");
        }
        JsonObject obj = element.getAsJsonObject();
        if (obj.has("trigger")) {
            return new TransitionCondition.Trigger(obj.get("trigger").getAsString());
        }
        if (obj.has("and") && obj.get("and").isJsonArray()) {
            return new TransitionCondition.And(parseConditionList(obj.getAsJsonArray("and")));
        }
        if (obj.has("or") && obj.get("or").isJsonArray()) {
            return new TransitionCondition.Or(parseConditionList(obj.getAsJsonArray("or")));
        }
        if (obj.has("not")) {
            return new TransitionCondition.Not(parseCondition(obj.get("not")));
        }
        if (obj.has("parameter")) {
            String param = obj.get("parameter").getAsString();
            String opRaw = optString(obj, "op", "gt").toUpperCase(Locale.ROOT);
            TransitionCondition.Operator op = TransitionCondition.Operator.valueOf(opRaw);
            double value = optDouble(obj, "value", 0.0);
            return new TransitionCondition.Compare(param, op, value);
        }
        return TransitionCondition.Always.INSTANCE;
    }

    private static List<TransitionCondition> parseConditionList(JsonArray array) {
        List<TransitionCondition> list = new ArrayList<>(array.size());
        for (JsonElement el : array) {
            list.add(parseCondition(el));
        }
        return list;
    }

    private static StateMachineDefinition.BlendCurve parseBlendCurve(String raw) {
        return "hermite".equalsIgnoreCase(raw)
                ? StateMachineDefinition.BlendCurve.HERMITE
                : StateMachineDefinition.BlendCurve.LINEAR;
    }

    private static StateMachineDefinition.InterruptPolicy parseInterrupt(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "none" -> StateMachineDefinition.InterruptPolicy.NONE;
            case "current" -> StateMachineDefinition.InterruptPolicy.CURRENT;
            case "next" -> StateMachineDefinition.InterruptPolicy.NEXT;
            default -> StateMachineDefinition.InterruptPolicy.ANY;
        };
    }

    private static String requireString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            throw new IllegalArgumentException("Missing required string field '" + key + "'");
        }
        return el.getAsString();
    }

    private static String optString(JsonObject obj, String key, String fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : fallback;
    }

    private static boolean optBool(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsBoolean() : fallback;
    }

    private static double optDouble(JsonObject obj, String key, double fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsDouble() : fallback;
    }
}
