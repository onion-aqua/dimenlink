package com.campusshowcase.host;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class FlowLog {
    private static final String PATH = "/v1/flow-logs";
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
    private static final Pattern PRIVATE_BLOCK = Pattern.compile(
            "<(think|thinking|reasoning)\\b[^>]*>.*?(?:</\\1\\s*>|$)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern AUTH_VALUE = Pattern.compile(
            "\\b(?:Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?i)([\\\"']?(?:[\\w-]*(?:api[_-]?key|access[_-]?token|refresh[_-]?token|password|secret)|authorization|token|cookie)[\\\"']?\\s*[:=]\\s*)(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;&}\\]]+)");
    private static final Pattern API_KEY = Pattern.compile("\\bsk-[A-Za-z0-9_-]{12,}");

    final String id, character, time, status, preview, source;

    private FlowLog(JSONObject json) throws JSONException {
        id = json.optString("turn_id", "");
        character = json.optString("character_id", "");
        time = localTime(json.optString("created_at", ""));
        status = json.optString("status", "");
        preview = json.isNull("preview") ? "" : displayText(json.optString("preview", ""));
        source = json.optString("source", "chat");
    }

    private static String localTime(String value) {
        try {
            return CLOCK.format(Instant.parse(value).atZone(ZoneId.systemDefault()));
        } catch (DateTimeParseException e) {
            return value;
        }
    }

    static String statusLabel(android.content.Context context, String status) {
        int label = switch (status) {
            case "queued" -> R.string.shell_status_queued;
            case "pending" -> R.string.shell_status_pending;
            case "running" -> R.string.shell_in_progress;
            case "completed", "succeeded" -> R.string.shell_completed;
            case "failed" -> R.string.shell_failed;
            case "cancelled" -> R.string.shell_status_cancelled;
            case "interrupted" -> R.string.shell_interrupted;
            case "skipped" -> R.string.shell_status_skipped;
            case "degraded" -> R.string.shell_status_degraded;
            case "fallback" -> R.string.shell_status_fallback;
            case "retained" -> R.string.shell_status_retained;
            case "prepared" -> R.string.shell_status_prepared;
            case "submitted" -> R.string.shell_status_submitted;
            case "requested" -> R.string.shell_status_requested;
            case "empty" -> R.string.shell_status_no_tools;
            case "no_response" -> R.string.shell_status_no_response;
            default -> 0;
        };
        return label == 0 ? status : context.getString(label);
    }

    static final class Page {
        final List<FlowLog> rows = new ArrayList<>();
        final String next;

        Page(B6Client client, String before) throws Exception {
            String path = PATH + "?limit=50";
            if (before != null) path += "&before=" + Uri.encode(before);
            JSONObject json = client.json(path, null);
            JSONArray items = json.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) rows.add(new FlowLog(items.getJSONObject(i)));
            next = json.isNull("next_cursor") ? null : json.getString("next_cursor");
        }
    }

    static final class Detail {
        final FlowLog summary;
        final List<Stage> stages = new ArrayList<>();
        final String jsonText;
        final long elapsedMs, totalTokens, toolCalls;

        Detail(B6Client client, String id) throws Exception {
            this(client.json(PATH + "/" + Uri.encode(id), null), id);
        }

        Detail(JSONObject original, String id) throws JSONException {
            JSONObject json = publicJson(original);
            summary = new FlowLog(json);
            if (!id.equals(summary.id)) throw new JSONException("服务返回了其他流程的详情");
            elapsedMs = elapsed(json);
            long tokens = 0, calls = 0;
            boolean sawLlm = false, sawTools = false, completeUsage = true, completeCalls = true;
            JSONArray items = json.optJSONArray("stages");
            if (items == null) items = new JSONArray();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                Stage stage = new Stage(item);
                stages.add(stage);
                JSONObject data = item.optJSONObject("data");
                if ("llm".equals(stage.kind) && !"skipped".equals(stage.status)) {
                    sawLlm = true;
                    JSONObject usage = data == null ? null : data.optJSONObject("usage");
                    long count = tokenCount(usage);
                    if (count < 0) completeUsage = false;
                    else tokens += count;
                } else if ("tools".equals(stage.kind)) {
                    sawTools = true;
                    JSONObject response = data == null ? null : data.optJSONObject("response");
                    JSONArray requested = response == null ? null : response.optJSONArray("tool_calls");
                    if (requested != null) calls += requested.length();
                    else if (!"empty".equals(stage.status)) completeCalls = false;
                }
            }
            totalTokens = sawLlm && completeUsage ? tokens : -1;
            toolCalls = sawTools && completeCalls ? calls : -1;
            jsonText = json.toString(2);
        }

        private static long tokenCount(JSONObject usage) {
            if (usage == null) return -1;
            long total = usage.optLong("total_tokens", -1);
            if (total >= 0) return total;
            long input = usage.optLong("prompt_tokens", -1), output = usage.optLong("completion_tokens", -1);
            return input < 0 || output < 0 ? -1 : input + output;
        }
    }

    static final class Stage {
        final String kind, status, data;

        Stage(JSONObject json) throws JSONException {
            kind = json.optString("kind", "");
            status = json.optString("status", "");
            Object value = json.opt("data");
            if (value instanceof JSONObject object) data = object.toString(2);
            else if (value instanceof JSONArray array) data = array.toString(2);
            else if (value instanceof String string) data = JSONObject.quote(string);
            else data = String.valueOf(value);
        }
    }

    static JSONObject localSummary(JSONObject turn) throws JSONException {
        String preview = displayText(preview(turn));
        int length = preview.codePointCount(0, preview.length());
        if (length > 120) preview = preview.substring(0, preview.offsetByCodePoints(0, 120));
        return object("turn_id", turn.optString("id", ""),
                "created_at", turn.optString("created_at", ""),
                "status", turn.optString("status", ""),
                "character_id", turn.optString("character_id", ""),
                "source", source(turn),
                "preview", preview);
    }

    static JSONObject localDetail(JSONObject turn, JSONObject speechJob) throws JSONException {
        return localDetail(turn, speechJob == null ? List.of() : List.of(speechJob), null);
    }

    static JSONObject localDetail(JSONObject turn, Iterable<JSONObject> speechJobs, JSONObject encounter) throws JSONException {
        JSONObject result = localSummary(turn);
        copyIfPresent(turn, result, "started_at");
        copyIfPresent(turn, result, "completed_at");
        JSONObject first = firstMessage(turn);
        if ("encounter".equals(source(turn)) && first != null) {
            copyIfPresent(first, result, "started_at");
            result.put("completed_at", first.optString("ended_at", turn.optString("created_at")));
        }
        if (turn.has("elapsed_ms") && !turn.isNull("elapsed_ms")) result.put("elapsed_ms", turn.optLong("elapsed_ms"));
        long elapsed = elapsed(result);
        result.put("elapsed_ms", elapsed < 0 ? JSONObject.NULL : elapsed);
        JSONArray stages = localStages(turn, encounter);
        for (JSONObject speechJob : speechJobs) mergeSpeechStage(stages, speechJob);
        result.put("stages", stages);
        return result;
    }

    private static long elapsed(JSONObject detail) {
        long elapsed = detail.optLong("elapsed_ms", -1);
        if (elapsed >= 0) return elapsed;
        try {
            Instant started = Instant.parse(detail.optString("started_at"));
            Instant end = "running".equals(detail.optString("status"))
                    ? Instant.now() : Instant.parse(detail.optString("completed_at"));
            return Math.max(0, end.toEpochMilli() - started.toEpochMilli());
        } catch (DateTimeParseException invalid) {
            return -1;
        }
    }

    private static void copyIfPresent(JSONObject source, JSONObject target, String key) throws JSONException {
        if (source.has(key) && !source.isNull(key)) target.put(key, source.get(key));
        else target.put(key, JSONObject.NULL);
    }

    private static String preview(JSONObject turn) throws JSONException {
        JSONArray messages = turn.optJSONArray("messages");
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message != null && "user".equals(message.optString("role"))) {
                    var presentation = message.optJSONObject("presentation");
                    String content = message.optString("content", "");
                    return presentation == null ? content : presentation.optString("displayText", content);
                }
            }
        }
        JSONObject summary = turn.optJSONObject("summary");
        return summary == null ? turn.optString("summary", "") : summary.optString("excerpt", "");
    }

    private static JSONObject firstMessage(JSONObject turn) {
        JSONArray messages = turn.optJSONArray("messages");
        return messages == null ? null : messages.optJSONObject(0);
    }

    private static String source(JSONObject turn) {
        JSONObject first = firstMessage(turn);
        if (first != null && EncounterMemory.MESSAGE_TYPE.equals(first.optString("message_type"))) return "encounter";
        if (first != null && first.has("encounter_id")) return "encounter";
        return turn.optBoolean("call") ? "call" : "chat";
    }

    private static JSONArray localStages(JSONObject turn, JSONObject encounter) throws JSONException {
        JSONArray result = new JSONArray();
        JSONArray source = turn.optJSONArray("stages");
        if (source != null) {
            for (int i = 0; i < source.length(); i++) {
                JSONObject stage = source.optJSONObject(i);
                if (stage == null) continue;
                String kind = normalizeKind(stage.optString("kind", ""));
                if (kind.isEmpty()) continue;
                result.put(projectStage(kind, stage, turn));
            }
        }
        if ("encounter".equals(source(turn))) {
            JSONObject first = firstMessage(turn);
            JSONObject data = object("encounter_id", first.optString("encounter_id"),
                    "scene", first.optString("scene_name"), "summary", first.optString("summary"));
            if (encounter != null) {
                for (String key : List.of("rows", "sharedEventId", "annotation", "stateChanges"))
                    if (encounter.has(key)) data.put(key, encounter.get(key));
            }
            result.put(stage("memory", "retained", publicJson(data)));
            return result;
        }
        JSONObject first = firstMessage(turn);
        if (!hasKind(result, "context") && first != null && "user".equals(first.optString("role")))
            result.put(stage("context", "retained", object("source", "legacy_turn",
                    "messages", publicMessages(turn))));
        if (!hasKind(result, "llm") && first != null && "user".equals(first.optString("role"))) {
            JSONObject data = object("messages", publicMessages(turn));
            String error = turn.optString("error_code", "");
            if (!error.isEmpty()) data.put("error_code", displayText(error));
            result.put(stage("llm", turn.optString("status", ""), data));
        }
        return result;
    }

    private static JSONObject projectStage(String kind, JSONObject source, JSONObject turn) throws JSONException {
        String status = source.optString("status", "");
        JSONObject raw = source.optJSONObject("data");
        JSONObject data = raw == null ? new JSONObject() : publicJson(raw);
        if ("context".equals(kind)) {
            JSONObject projected = copyWithout(data, "messages", "content");
            projected.put("messages", publicMessages(turn));
            return stage(kind, status, projected);
        }
        if ("memory".equals(kind)) return stage(kind, status, data);
        if ("llm".equals(kind)) {
            data.remove("response");
            data.put("messages", publicMessages(turn));
            return stage(kind, status, data);
        }
        if ("tools".equals(kind)) return stage(kind, status, toolData(data));
        if ("behavior".equals(kind)) return stage(kind, status, behaviorData(data));
        return stage(kind, status, data);
    }

    private static JSONObject copyWithout(JSONObject source, String... ignored) throws JSONException {
        JSONObject result = new JSONObject();
        var names = source.keys();
        while (names.hasNext()) {
            String key = names.next();
            boolean keep = true;
            for (String name : ignored) if (name.equals(key)) {
                keep = false;
                break;
            }
            if (keep) result.put(key, source.get(key));
        }
        return result;
    }

    private static JSONObject toolData(JSONObject source) throws JSONException {
        JSONObject result = copyWithout(source, "calls", "request", "response");
        JSONObject request = source.optJSONObject("request");
        result.put("request", request == null ? object("tools", new JSONArray()) : request);
        JSONObject response = source.optJSONObject("response");
        if (response != null) {
            result.put("response", response);
        } else {
            JSONArray calls = source.optJSONArray("calls");
            JSONArray projected = new JSONArray();
            if (calls != null) {
                for (int i = 0; i < calls.length(); i++) {
                    JSONObject call = calls.optJSONObject(i);
                    if (call == null) continue;
                    JSONObject item = new JSONObject();
                    if (call.has("id") && !call.isNull("id")) item.put("id", call.get("id"));
                    String name = call.optString("name", call.optString("tool", ""));
                    if (!name.isEmpty()) item.put("name", name);
                    if (call.has("arguments")) item.put("arguments", call.opt("arguments"));
                    item.put("execution_status", call.optString("execution_status",
                            call.optString("status", "not_executed")));
                    item.put("result", call.has("result") ? call.opt("result") : JSONObject.NULL);
                    projected.put(publicJson(item));
                }
            }
            result.put("response", object("tool_calls", projected));
        }
        return result;
    }

    private static JSONObject behaviorData(JSONObject source) throws JSONException {
        JSONObject result = new JSONObject();
        for (String key : new String[]{"version", "action", "expression", "gaze"}) {
            if (source.has(key) && !source.isNull(key)) result.put(key, source.get(key));
        }
        return result;
    }

    private static JSONArray publicMessages(JSONObject turn) throws JSONException {
        JSONArray result = new JSONArray();
        JSONArray messages = turn.optJSONArray("messages");
        if (messages == null) return result;
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.optJSONObject(i);
            if (message == null) continue;
            result.put(object("message_id", message.optString("id", ""),
                    "role", message.optString("role", ""),
                    "content", displayText(message.optString("content", ""))));
        }
        return result;
    }

    private static void mergeSpeechStage(JSONArray stages, JSONObject job) throws JSONException {
        String text = job.optString("text", "");
        String id = job.optString("id", "");
        JSONObject data = object("job_id", id,
                "input_characters", text.codePointCount(0, text.length()));
        for (String key : List.of("asset_id", "error_code", "segment_index", "replay_id", "provider",
                "model", "model_revision", "voice_profile_id", "attempts", "cache_hit", "alignment_available")) {
            if (!job.isNull(key)) data.put(key, job.get(key));
        }
        if (!text.isEmpty()) data.put("text", displayText(text));
        for (int i = stages.length() - 1; i >= 0; i--) {
            JSONObject current = stages.optJSONObject(i);
            if (current == null || !"tts".equals(current.optString("kind"))) continue;
            JSONObject queued = current.optJSONObject("data");
            if (queued != null && id.equals(queued.optString("job_id"))) {
                var keys = data.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    queued.put(key, data.get(key));
                }
                stages.put(i, stage("tts", job.optString("status", "queued"), publicJson(queued)));
                return;
            }
        }
        stages.put(stage("tts", job.optString("status", "queued"), publicJson(data)));
    }

    private static boolean hasKind(JSONArray stages, String kind) {
        for (int i = 0; i < stages.length(); i++) {
            JSONObject stage = stages.optJSONObject(i);
            if (stage != null && kind.equals(stage.optString("kind"))) return true;
        }
        return false;
    }

    private static String normalizeKind(String kind) {
        return switch (kind) {
            case "memory_search" -> "memory";
            case "speech" -> "tts";
            case "tool" -> "tools";
            case "llm", "tools", "context", "memory", "tts", "behavior" -> kind;
            default -> "";
        };
    }

    static JSONObject publicJson(JSONObject value) throws JSONException {
        return (JSONObject) publicValue(value);
    }

    private static Object publicValue(Object value) throws JSONException {
        if (value instanceof JSONObject object) {
            JSONObject result = new JSONObject();
            var names = object.keys();
            while (names.hasNext()) {
                String key = names.next();
                if (privateKey(key)) continue;
                result.put(key, publicValue(object.get(key)));
            }
            return result;
        }
        if (value instanceof JSONArray array) {
            JSONArray result = new JSONArray();
            for (int i = 0; i < array.length(); i++) result.put(publicValue(array.get(i)));
            return result;
        }
        return value instanceof String text ? displayText(text) : value;
    }

    private static boolean privateKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT).replace('-', '_');
        return lower.contains("reasoning") || lower.contains("thinking") || lower.contains("thought")
                || lower.equals("signature") || lower.equals("authorization") || lower.equals("cookie")
                || lower.equals("credential") || lower.equals("password") || lower.equals("secret")
                || lower.equals("token") || lower.contains("apikey") || lower.contains("api_key") || lower.contains("private_key")
                || lower.contains("access_token") || lower.contains("refresh_token") || lower.contains("auth_token");
    }

    static String displayText(String value) {
        if (value == null) return "";
        String result = PRIVATE_BLOCK.matcher(value).replaceAll("");
        result = AUTH_VALUE.matcher(result).replaceAll("[redacted]");
        result = SECRET_VALUE.matcher(result).replaceAll("$1[redacted]");
        return API_KEY.matcher(result).replaceAll("[redacted]");
    }

    private static JSONObject stage(String kind, String status, JSONObject data) throws JSONException {
        return object("kind", kind, "status", status, "data", data);
    }

    private static JSONObject object(Object... args) throws JSONException {
        JSONObject json = new JSONObject();
        for (int i = 0; i < args.length; i += 2) json.put((String) args[i], args[i + 1]);
        return json;
    }

    static int chunkEnd(String text, int start, int limit) {
        int end = start + Math.min(limit, text.length() - start);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return end;
    }
}
