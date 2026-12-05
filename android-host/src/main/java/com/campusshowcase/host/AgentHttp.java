package com.campusshowcase.host;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import org.json.JSONObject;

final class AgentHttp {
    static final int MAX_RESPONSE = 256 * 1024;

    static final class Control {
        private boolean cancelled;
        private final java.util.Set<HttpURLConnection> connections = new java.util.HashSet<>();

        synchronized void check() {
            if (cancelled) throw new CancellationException();
        }

        synchronized void bind(HttpURLConnection next) {
            check();
            connections.add(next);
        }

        synchronized void clear(HttpURLConnection finished) {
            connections.remove(finished);
        }

        synchronized boolean isCancelled() { return cancelled; }

        synchronized void requestCancel() { cancelled = true; }

        void cancel() {
            java.util.List<HttpURLConnection> closing;
            synchronized (this) {
                cancelled = true;
                closing = java.util.List.copyOf(connections);
            }
            for (var connection : closing) connection.disconnect();
        }
    }

    static URI endpoint(String address, boolean local) throws IOException {
        try {
            URI uri = URI.create(address);
            if (uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null
                    && ("https".equals(uri.getScheme()) || local && "http".equals(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost()))) return uri;
        } catch (IllegalArgumentException ignored) { }
        throw new IOException("请输入 HTTPS 服务地址");
    }

    static HttpURLConnection open(URI url, Control control) throws Exception {
        var connection = (HttpURLConnection) url.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(30000);
        control.bind(connection);
        return connection;
    }

    static int remainingMillis(long deadlineNanos) throws B6Client.Failure {
        long remaining = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remaining <= 0) throw new B6Client.Failure(504, "provider_timeout");
        return (int)Math.min(Integer.MAX_VALUE, remaining);
    }

    static JSONObject body(HttpURLConnection connection) throws Exception {
        try (var input = connection.getInputStream()) {
            return new JSONObject(new String(CharacterCardFile.read(input, MAX_RESPONSE), StandardCharsets.UTF_8));
        }
    }

    static JSONObject event(HttpURLConnection connection, int id, Control control) throws Exception {
        try (var reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            var data = new StringBuilder();
            int consumed = 0;
            for (String line; (line = reader.readLine()) != null;) {
                control.check();
                consumed += line.length() + 1;
                if (consumed > MAX_RESPONSE) throw new IOException("MCP 响应过大");
                if (line.startsWith("data:")) data.append(line.substring(5).trim()).append('\n');
                if (line.isEmpty() && data.length() > 0) {
                    JSONObject message = new JSONObject(data.toString());
                    if (message.optInt("id", -1) == id) return message;
                    data.setLength(0);
                }
            }
        }
        throw new IOException("MCP 连接关闭，未返回工具结果");
    }

    static void requireSuccess(HttpURLConnection connection, String service) throws IOException {
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) throw new IOException(service + " HTTP " + status);
    }
}

