package com.campusshowcase.host;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

class B6Client {
    static final class Failure extends IOException {
        final int status;
        final String code;

        Failure(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }
    }

    final URI base;
    private final String token;

    B6Client() {
        base = null;
        token = "";
    }

    B6Client(String address, String token, boolean development) {
        base = URI.create(address.trim());
        boolean loopback = "127.0.0.1".equals(base.getHost()) || "10.0.2.2".equals(base.getHost());
        if (base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null || base.getFragment() != null
                || !(base.getPath().isEmpty() || base.getPath().equals("/"))
                || !("https".equals(base.getScheme()) || development && loopback && "http".equals(base.getScheme()))) {
            throw new IllegalArgumentException("使用 HTTPS 服务地址，或本机调试地址。");
        }
        this.token = token;
    }

    private HttpURLConnection open(String path, JSONObject body, String accept, long cursor, int timeoutMs) throws Exception {
        return open(path, body == null ? "GET" : "POST",
                body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json; charset=utf-8", accept, cursor, timeoutMs);
    }

    private HttpURLConnection open(String path, String method, byte[] body, String contentType,
                                   String accept, long cursor, int timeoutMs) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) base.resolve(path).toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(timeoutMs);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestMethod(method);
            if (cursor > 0) connection.setRequestProperty("Last-Event-ID", Long.toString(cursor));
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", contentType);
                connection.setFixedLengthStreamingMode(body.length);
                try (var output = connection.getOutputStream()) {
                    output.write(body);
                }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                String code = "HTTP " + status;
                try (InputStream error = connection.getErrorStream()) {
                    if (error != null) {
                        JSONObject problem = new JSONObject(readText(error));
                        JSONObject nested = problem.optJSONObject("error");
                        code = (nested == null ? problem : nested).optString("code", code);
                    }
                } catch (Exception ignored) { }
                throw new Failure(status, code);
            }
            return connection;
        } catch (Exception error) {
            connection.disconnect();
            throw error;
        }
    }

    JSONObject json(String path, JSONObject body) throws Exception {
        return json(path, body, 16000);
    }

    byte[] request(String path, String method, byte[] body, String contentType, String accept, int limit)
            throws Exception {
        var connection = open(path, method, body, contentType, accept, 0, 20000);
        try (var input = connection.getInputStream()) {
            return CharacterCardFile.read(input, limit);
        } finally { connection.disconnect(); }
    }

    JSONObject json(String path, JSONObject body, int timeoutMs) throws Exception {
        HttpURLConnection connection = open(path, body, "application/json", 0, timeoutMs);
        try (InputStream input = connection.getInputStream()) {
            return new JSONObject(readText(input));
        } finally { connection.disconnect(); }
    }

    void events(String turnId, long cursor, SseEvents.Listener listener) throws Exception {
        HttpURLConnection connection = open("/v1/turns/" + turnId + "/events", null, "text/event-stream", cursor, 16000);
        try (var reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            SseEvents.read(reader, cursor, listener);
        } finally { connection.disconnect(); }
    }

    void audio(String assetId, File file) throws Exception {
        HttpURLConnection connection = open("/v1/speech/assets/" + assetId, null, "audio/wav", 0, 16000);
        try (var input = connection.getInputStream(); var output = new FileOutputStream(file)) {
            byte[] buffer = new byte[16384];
            for (int count; (count = input.read(buffer)) != -1;) output.write(buffer, 0, count);
        } finally { connection.disconnect(); }
    }

    private static String readText(InputStream input) throws IOException {
        var result = new StringBuilder();
        var reader = new InputStreamReader(input, StandardCharsets.UTF_8);
        char[] buffer = new char[4096];
        for (int count; (count = reader.read(buffer)) != -1;) result.append(buffer, 0, count);
        return result.toString();
    }
}
