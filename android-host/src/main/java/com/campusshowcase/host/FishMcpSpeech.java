package com.campusshowcase.host;

import android.content.Context;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

final class FishMcpSpeech {
    static final String PROVIDER = "fish_mcp";
    static final String DEFAULT_MODEL = "drama-3";
    static final String SERVICE_DEFAULT = "default";
    static final List<String> MODELS = List.of(DEFAULT_MODEL, "s2.1-pro", SERVICE_DEFAULT);
    private static final String SYNTHESIZE = "text_to_speech";
    private static final String POLL = "get_speech";
    private static final int MAX_AUDIO = 16 << 20;

    private FishMcpSpeech() {}

    static JSONObject arguments(PhoneProviders.SpeechRequest request) throws Exception {
        var args = new JSONObject().put("text", request.text());
        if (!request.voice().isEmpty()) args.put("voice_id", request.voice());
        else args.put("language", request.language());
        if (!SERVICE_DEFAULT.equals(request.model())) args.put("model", request.model());
        return args;
    }

    static byte[] synthesize(Context context, PhoneProviders.SpeechRequest request, AgentHttp.Control control,
                             long deadline, Runnable firstByte) throws Exception {
        long budget = deadline == 0 ? 90_000 : deadline - SystemClock.elapsedRealtime();
        if (budget <= 0) throw new B6Client.Failure(504, "provider_timeout");
        long limit = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget);
        URI endpoint = URI.create(FishMcpOAuth.ENDPOINT);
        String access = FishMcpOAuth.accessToken(context, null, control);
        AgentMcp server = new AgentMcp(endpoint, access, control, limit);
        try {
            server.connect();
        } catch (B6Client.Failure rejected) {
            if (rejected.status != 401) throw rejected;
            access = FishMcpOAuth.accessToken(context, access, control);
            server = new AgentMcp(endpoint, access, control, limit);
            server.connect();
        }
        try {
            JSONObject result = generate(server, arguments(request), control, limit);
            byte[] audio;
            String url = result.optString("audio_url");
            if (!url.isBlank()) {
                audio = download(AgentHttp.endpoint(url, false), control, limit, firstByte);
            } else {
                String data = result.optString("audio_data");
                if (data.isBlank()) throw new B6Client.Failure(502, "fish_mcp_audio_missing");
                audio = Base64.getDecoder().decode(data);
                if (firstByte != null) firstByte.run();
            }
            return FishMcpAudio.wave(audio, control, limit);
        } catch (SocketTimeoutException timeout) {
            control.check();
            throw new B6Client.Failure(504, "provider_timeout");
        } catch (B6Client.Failure failure) {
            if (failure.status == 401) throw new B6Client.Failure(401, "fish_mcp_sign_in_required");
            throw failure;
        }
    }

    static JSONObject generate(AgentMcp server, JSONObject args, AgentHttp.Control control, long limit) throws Exception {
        JSONArray tools = server.tools();
        JSONObject synthesis = null;
        boolean canPoll = false;
        for (int i = 0; i < tools.length(); i++) {
            var tool = tools.getJSONObject(i);
            if (SYNTHESIZE.equals(tool.optString("name"))) synthesis = tool;
            if (POLL.equals(tool.optString("name"))) canPoll = true;
        }
        if (synthesis == null) throw new B6Client.Failure(422, "fish_mcp_tool_unavailable");
        if (args.has("model")) {
            String model = args.getString("model");
            var schema = synthesis.optJSONObject("inputSchema");
            String field = modelField(schema, model);
            if (field.isEmpty()) throw new B6Client.Failure(422, "fish_mcp_model_unsupported");
            args.remove("model");
            args.put(field, model);
        }
        JSONObject data = result(server.call(SYNTHESIZE, args));
        String task = data.optString("task_id");
        while ("running".equals(data.optString("status"))) {
            if (!canPoll || task.isBlank()) throw new B6Client.Failure(502, "fish_mcp_task_unavailable");
            long delay = Math.max(1_000, (long)(data.optDouble("poll_after_seconds", 2) * 1000));
            while (delay > 0) {
                control.check();
                int remaining = AgentHttp.remainingMillis(limit);
                if (delay >= remaining) throw new B6Client.Failure(504, "provider_timeout");
                long sleep = Math.min(250, delay);
                Thread.sleep(sleep);
                delay -= sleep;
            }
            data = result(server.call(POLL, new JSONObject().put("task_id", task)));
        }
        if ("failed".equals(data.optString("status"))) throw new B6Client.Failure(502, "fish_mcp_synthesis_failed");
        return data;
    }

    private static String modelField(JSONObject schema, String model) {
        var fields = schema == null ? null : schema.optJSONObject("properties");
        if (fields == null) return "";
        for (String name : List.of("model", "model_id", "modelId"))
            if (allowsModel(fields.optJSONObject(name), model)) return name;
        return "";
    }

    private static boolean allowsModel(JSONObject field, String model) {
        if (field == null) return false;
        if (field.has("const")) return model.equals(field.opt("const"));
        JSONArray options = field.optJSONArray("enum");
        if (options != null) {
            for (int i = 0; i < options.length(); i++) if (model.equals(options.opt(i))) return true;
            return false;
        }
        for (String key : List.of("anyOf", "oneOf")) {
            JSONArray choices = field.optJSONArray(key);
            for (int i = 0; choices != null && i < choices.length(); i++)
                if (allowsModel(choices.optJSONObject(i), model)) return true;
        }
        return "string".equals(field.optString("type"));
    }

    private static JSONObject result(JSONObject message) throws Exception {
        JSONObject data = message.optJSONObject("structuredContent");
        if (data != null && data.length() > 0) return data;
        JSONArray content = message.optJSONArray("content");
        for (int i = 0; content != null && i < content.length(); i++) {
            JSONObject item = content.getJSONObject(i);
            if ("audio".equals(item.optString("type"))) return new JSONObject().put("audio_data", item.getString("data"));
            String text = item.optString("text").strip();
            if (text.startsWith("{")) return new JSONObject(text);
        }
        throw new B6Client.Failure(502, "fish_mcp_audio_missing");
    }

    private static byte[] download(URI url, AgentHttp.Control control, long limit, Runnable firstByte) throws Exception {
        for (int redirects = 0; redirects < 4; redirects++) {
            var connection = AgentHttp.open(url, control);
            try {
                int remaining = AgentHttp.remainingMillis(limit);
                connection.setConnectTimeout(Math.min(12_000, remaining));
                connection.setReadTimeout(remaining);
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Missing Fish Audio download location");
                    url = AgentHttp.endpoint(url.resolve(location).toString(), false);
                    continue;
                }
                if (status < 200 || status >= 300) throw new B6Client.Failure(status, "fish_mcp_audio_download_failed");
                try (var input = connection.getInputStream()) {
                    var output = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    for (int count; (count = input.read(buffer)) != -1;) {
                        control.check();
                        AgentHttp.remainingMillis(limit);
                        if (output.size() == 0 && count > 0 && firstByte != null) firstByte.run();
                        if (output.size() + count > MAX_AUDIO) throw new IOException("Fish Audio response too large");
                        output.write(buffer, 0, count);
                    }
                    return output.toByteArray();
                }
            } finally {
                control.clear(connection);
                connection.disconnect();
            }
        }
        throw new IOException("Too many Fish Audio download redirects");
    }
}
