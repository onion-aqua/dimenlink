package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import com.campusshowcase.chat.CampusChatSecrets;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;

final class SelfieImageApi {
    enum Provider {
        SEEDREAM("Seedream", "https://ark.cn-beijing.volces.com/api/v3",
                "doubao-seedream-5-5-261028", "/images/generations"),
        NANO_BANANA("Nano Banana", "https://generativelanguage.googleapis.com/v1beta",
                "gemini-nano-banana-2.1", "/interactions"),
        GPT_IMAGE("GPT Image", "https://api.openai.com/v1", "gpt-image-2", "/images/edits");

        final String label, base, model, route;

        Provider(String label, String base, String model, String route) {
            this.label = label;
            this.base = base;
            this.model = model;
            this.route = route;
        }
    }

    record Config(Provider provider, String address, String model, String key) {}
    record Reference(String mime, byte[] bytes) {}
    private record ResponseImage(String base64, String url) {}

    private static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;
    private final Context context;
    private final SharedPreferences preferences;

    SelfieImageApi(Context context) {
        this.context = context.getApplicationContext();
        preferences = context.getSharedPreferences("selfie_image_api", Context.MODE_PRIVATE);
    }

    Config current() {
        String selected = preferences.getString("active", "");
        for (Provider provider : Provider.values()) {
            if (provider.name().equals(selected)) {
                Config config = read(provider);
                return config.key().isEmpty() ? null : config;
            }
        }
        return null;
    }

    Config read(Provider provider) {
        String prefix = provider.name();
        String key;
        try { key = CampusChatSecrets.read(context, secret(provider)); }
        catch (Exception unavailable) { key = ""; }
        return new Config(provider, preferences.getString(prefix + ":address", provider.base),
                preferences.getString(prefix + ":model", provider.model), key);
    }

    void save(Provider provider, String address, String model, String key) throws Exception {
        Config previous = read(provider);
        address = address.strip();
        model = model.strip();
        key = key.strip();
        endpoint(provider, address);
        if (model.isEmpty()) throw new IOException("请填写生图模型或接入点 ID");
        if (key.isEmpty() && address.equals(previous.address())) key = previous.key();
        if (key.isEmpty()) throw new IOException("请填写图片生成服务的 API Key");
        CampusChatSecrets.write(context, secret(provider), key);
        String prefix = provider.name();
        if (!preferences.edit().putString(prefix + ":address", address).putString(prefix + ":model", model)
                .putString("active", prefix).commit()) throw new IOException("无法保存图片生成配置");
    }

    void disable() { preferences.edit().remove("active").apply(); }

    private static String secret(Provider provider) { return "phone:selfie:" + provider.name(); }

    static URI endpoint(Provider provider, String address) throws IOException {
        String base = address.replaceAll("/+$", "");
        URI parsed = AgentHttp.endpoint(base, BuildConfig.DEBUG);
        if (parsed.getRawQuery() != null) throw new IOException("图片生成服务地址不能包含查询参数");
        if (parsed.getPath().endsWith(provider.route)) return parsed;
        if (parsed.getPath().isEmpty()) base += URI.create(provider.base).getRawPath();
        return URI.create(base + provider.route);
    }

    static byte[] generate(Config config, String prompt, java.util.List<Reference> references, AgentHttp.Control control)
            throws Exception {
        if (references.isEmpty()) throw new IOException("没有可用的角色参考图");
        var connection = AgentHttp.open(endpoint(config.provider(), config.address()), control);
        JSONObject response;
        try {
            connection.setReadTimeout(180_000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            if (config.provider() == Provider.NANO_BANANA) {
                connection.setRequestProperty("x-goog-api-key", config.key());
                connection.setRequestProperty("Api-Revision", "2026-05-20");
            } else connection.setRequestProperty("Authorization", "Bearer " + config.key());
            byte[] body = payload(config, prompt, references).toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (var output = connection.getOutputStream()) { output.write(body); }
            AgentHttp.requireSuccess(connection, config.provider().label);
            try (var input = connection.getInputStream()) {
                response = new JSONObject(new String(CharacterCardFile.read(input, MAX_IMAGE_BYTES * 2), StandardCharsets.UTF_8));
            }
        } finally {
            control.clear(connection);
            connection.disconnect();
        }
        control.check();
        ResponseImage image = image(config.provider(), response);
        if (image == null) throw new IOException("生图服务未返回图片");
        byte[] bytes = image.base64().isEmpty() ? download(image.url(), control)
                : Base64.getDecoder().decode(image.base64());
        if (bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) throw new IOException("生图服务返回的图片大小无效");
        return bytes;
    }

    private static JSONObject payload(Config config, String prompt, java.util.List<Reference> references) throws Exception {
        var request = new JSONObject().put("model", config.model());
        var images = new JSONArray();
        switch (config.provider()) {
            case SEEDREAM -> {
                for (Reference reference : references) images.put(dataUrl(reference));
                request.put("prompt", prompt).put("image", images.length() == 1 ? images.getString(0) : images)
                        .put("size", "1536x2048").put("response_format", "b64_json");
                if (config.model().startsWith("doubao-seedream-5-")) request.put("output_format", "jpeg");
            }
            case NANO_BANANA -> {
                images.put(new JSONObject().put("type", "text").put("text", prompt));
                for (Reference reference : references) {
                    images.put(new JSONObject().put("type", "image").put("mime_type", reference.mime())
                            .put("data", Base64.getEncoder().encodeToString(reference.bytes())));
                }
                request.put("input", images).put("store", false).put("response_format", new JSONObject()
                        .put("type", "image").put("mime_type", "image/jpeg").put("aspect_ratio", "3:4")
                        .put("image_size", "1K"));
            }
            case GPT_IMAGE -> {
                for (Reference reference : references) images.put(new JSONObject().put("image_url", dataUrl(reference)));
                request.put("prompt", prompt).put("images", images).put("n", 1).put("quality", "medium")
                        .put("size", config.model().startsWith("gpt-image-2") ? "1152x1536" : "1024x1536")
                        .put("output_format", "webp").put("output_compression", 88);
                if (config.model().equals("gpt-image-1.5")) request.put("input_fidelity", "high");
            }
        }
        return request;
    }

    private static String dataUrl(Reference reference) {
        return "data:" + reference.mime() + ";base64," + Base64.getEncoder().encodeToString(reference.bytes());
    }

    private static ResponseImage image(Provider provider, JSONObject response) {
        if (provider == Provider.NANO_BANANA) {
            JSONArray steps = response.optJSONArray("steps");
            for (int i = 0; steps != null && i < steps.length(); i++) {
                JSONObject step = steps.optJSONObject(i);
                if (step == null || !"model_output".equals(step.optString("type"))) continue;
                JSONArray content = step.optJSONArray("content");
                for (int j = 0; content != null && j < content.length(); j++) {
                    JSONObject part = content.optJSONObject(j);
                    if (part != null && "image".equals(part.optString("type")) && !part.optString("data").isEmpty())
                        return new ResponseImage(part.optString("data"), "");
                }
            }
            return null;
        }
        JSONArray data = response.optJSONArray("data");
        JSONObject first = data == null ? null : data.optJSONObject(0);
        if (first == null) return null;
        String bytes = first.optString("b64_json");
        String url = first.optString("url");
        return bytes.isEmpty() && url.isEmpty() ? null : new ResponseImage(bytes, url);
    }

    private static byte[] download(String address, AgentHttp.Control control) throws Exception {
        HttpURLConnection connection = AgentHttp.open(AgentHttp.endpoint(address, BuildConfig.DEBUG), control);
        try {
            AgentHttp.requireSuccess(connection, "图片下载");
            try (var input = connection.getInputStream()) { return CharacterCardFile.read(input, MAX_IMAGE_BYTES); }
        } finally {
            control.clear(connection);
            connection.disconnect();
        }
    }
}
