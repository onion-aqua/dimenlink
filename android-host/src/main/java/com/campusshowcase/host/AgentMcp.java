package com.campusshowcase.host;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class AgentMcp {
    private static final String VERSION = "2025-06-18";
    private static final Set<String> SUPPORTED_VERSIONS = new java.util.HashSet<>(
            java.util.Arrays.asList("2025-03-26", VERSION, "2025-11-25"));
    private final URI endpoint;
    private final String token;
    private final AgentHttp.Control control;
    private final long deadlineNanos;
    private String protocol, session;
    private int requestId;

    AgentMcp(URI endpoint, String token, AgentHttp.Control control) {
        this(endpoint, token, control, 0);
    }

    AgentMcp(URI endpoint, String token, AgentHttp.Control control, long deadlineNanos) {
        this.endpoint = endpoint;
        this.token = token;
        this.control = control;
        this.deadlineNanos = deadlineNanos;
    }

    void connect() throws Exception {
        var client = PhoneClient.object("name", "DimenLink", "version", "1.0");
        JSONObject result = rpc("initialize", PhoneClient.object("protocolVersion", VERSION,
                "capabilities", new JSONObject(), "clientInfo", client));
        protocol = result.getString("protocolVersion");
        if (!SUPPORTED_VERSIONS.contains(protocol))
            throw new IOException("MCP 协议版本不受支持");
        post("notifications/initialized", new JSONObject(), false);
    }

    JSONArray tools() throws Exception {
        JSONArray tools = new JSONArray();
        String cursor = "";
        for (int page = 0; page < 8; page++) {
            JSONObject result = rpc("tools/list", cursor.isEmpty() ? new JSONObject() : PhoneClient.object("cursor", cursor));
            var items = result.getJSONArray("tools");
            for (int i = 0; i < items.length(); i++) tools.put(items.getJSONObject(i));
            cursor = result.opt("nextCursor") instanceof String next ? next : "";
            if (cursor.isEmpty()) return tools;
        }
        throw new IOException("MCP 工具列表超过分页上限");
    }

    JSONObject call(String name, JSONObject arguments) throws Exception {
        return call(name, arguments, null);
    }

    JSONObject call(String name, JSONObject arguments, JSONObject scope) throws Exception {
        JSONObject params = PhoneClient.object("name", name, "arguments", arguments);
        if (scope != null) params.put("_meta", PhoneClient.object("dimenlink/workspace", scope));
        JSONObject value = rpc("tools/call", params);
        if (value.optBoolean("isError")) throw new IOException("MCP 工具返回错误");
        return value;
    }

    private JSONObject rpc(String method, JSONObject params) throws Exception {
        JSONObject response = post(method, params, true);
        if (response.has("error")) throw new IOException("MCP 请求失败（" + response.getJSONObject("error").optInt("code") + "）");
        return response.getJSONObject("result");
    }

    private JSONObject post(String method, JSONObject params, boolean reply) throws Exception {
        JSONObject request = PhoneClient.object("jsonrpc", "2.0", "method", method, "params", params);
        int id = ++requestId;
        if (reply) request.put("id", id);
        var connection = AgentHttp.open(endpoint, control);
        try {
            if (deadlineNanos != 0) {
                int remaining = AgentHttp.remainingMillis(deadlineNanos);
                connection.setConnectTimeout(Math.min(12_000, remaining));
                connection.setReadTimeout(Math.min(60_000, remaining));
            }
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json, text/event-stream");
            if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (protocol != null) connection.setRequestProperty("MCP-Protocol-Version", protocol);
            if (session != null) connection.setRequestProperty("Mcp-Session-Id", session);
            byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (var output = connection.getOutputStream()) { output.write(bytes); }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new B6Client.Failure(status, "MCP HTTP " + status);
            String assigned = connection.getHeaderField("Mcp-Session-Id");
            if (assigned != null) session = assigned;
            if (!reply) return new JSONObject();
            String type = connection.getContentType();
            JSONObject answer = type != null && type.contains("text/event-stream")
                    ? AgentHttp.event(connection, id, control) : AgentHttp.body(connection);
            if (answer.optInt("id", -1) != id) throw new IOException("MCP 响应编号不匹配");
            return answer;
        } finally {
            control.clear(connection);
            connection.disconnect();
        }
    }
}

