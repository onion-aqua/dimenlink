package com.campusshowcase.host;

import android.content.Context;
import android.net.Uri;
import com.campusshowcase.chat.CampusChatSecrets;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.StringJoiner;
import org.json.JSONArray;
import org.json.JSONObject;

final class FishMcpOAuth {
    static final String ENDPOINT = "https://api.fish.audio/mcp";
    private static final String ISSUER = "https://api.fish.audio";
    private static final String REDIRECT = BuildConfig.APPLICATION_ID + ".fishmcp://oauth/callback";
    private static final String CLIENT = "fish-mcp:client";
    private static final String PENDING = "fish-mcp:pending";
    private static final String CREDENTIALS = "fish-mcp:credentials";
    private static final SecureRandom RANDOM = new SecureRandom();

    private FishMcpOAuth() {}

    static synchronized Uri begin(Context context) throws Exception {
        String client = CampusChatSecrets.read(context, CLIENT);
        if (client.isEmpty()) {
            JSONObject registration = PhoneClient.object("client_name", "DimenLink", "redirect_uris",
                    new JSONArray().put(REDIRECT), "grant_types", new JSONArray().put("authorization_code")
                            .put("refresh_token"), "response_types", new JSONArray().put("code"),
                    "token_endpoint_auth_method", "none");
            client = post("/oauth/register", "application/json", registration.toString(), new AgentHttp.Control())
                    .getString("client_id");
            CampusChatSecrets.write(context, CLIENT, client);
        }
        String verifier = random(48);
        String state = random(32);
        String challenge = base64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        CampusChatSecrets.write(context, PENDING, PhoneClient.object("client_id", client, "state", state,
                "verifier", verifier).toString());
        return Uri.parse("https://fish.audio/oauth/authorize").buildUpon()
                .appendQueryParameter("response_type", "code").appendQueryParameter("client_id", client)
                .appendQueryParameter("redirect_uri", REDIRECT).appendQueryParameter("scope", "mcp")
                .appendQueryParameter("state", state).appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256").appendQueryParameter("resource", ENDPOINT).build();
    }

    static synchronized void complete(Context context, Uri callback) throws Exception {
        if (callback == null || !(BuildConfig.APPLICATION_ID + ".fishmcp").equals(callback.getScheme())
                || !"oauth".equals(callback.getAuthority()) || !"/callback".equals(callback.getPath()))
            throw new B6Client.Failure(400, "fish_mcp_callback_invalid");
        String raw = CampusChatSecrets.read(context, PENDING);
        JSONObject pending = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        String state = callback.getQueryParameter("state");
        String issuer = callback.getQueryParameter("iss");
        if (state == null || !state.equals(pending.optString("state")) || issuer != null && !ISSUER.equals(issuer))
            throw new B6Client.Failure(400, "fish_mcp_callback_invalid");
        CampusChatSecrets.delete(context, PENDING);
        if ("access_denied".equals(callback.getQueryParameter("error")))
            throw new B6Client.Failure(403, "fish_mcp_access_denied");
        String code = callback.getQueryParameter("code");
        if (code == null || code.isBlank()) throw new B6Client.Failure(400, "fish_mcp_callback_invalid");
        String client = pending.getString("client_id");
        var tokens = token(PhoneClient.object("grant_type", "authorization_code", "client_id", client, "code", code,
                "redirect_uri", REDIRECT, "code_verifier", pending.getString("verifier"), "resource", ENDPOINT),
                new AgentHttp.Control());
        storeTokens(context, tokens, "");
    }

    static synchronized boolean connected(Context context) throws Exception {
        return !CampusChatSecrets.read(context, CREDENTIALS).isEmpty();
    }

    static synchronized void disconnect(Context context) {
        CampusChatSecrets.delete(context, PENDING);
        CampusChatSecrets.delete(context, CREDENTIALS);
    }

    static synchronized String accessToken(Context context, String rejected, AgentHttp.Control control) throws Exception {
        control.check();
        String raw = CampusChatSecrets.read(context, CREDENTIALS);
        if (!raw.isEmpty()) {
            var current = new JSONObject(raw);
            String access = current.getString("access_token");
            long expiry = current.optLong("expires_at");
            if (!access.equals(rejected) && (expiry == 0 || expiry > System.currentTimeMillis() + 30_000)) return access;
            String refresh = current.optString("refresh_token");
            if (!refresh.isEmpty()) {
                try {
                    var tokens = token(PhoneClient.object("grant_type", "refresh_token",
                            "client_id", CampusChatSecrets.read(context, CLIENT), "refresh_token", refresh,
                            "resource", ENDPOINT), control);
                    return storeTokens(context, tokens, refresh);
                } catch (B6Client.Failure failure) {
                    if (failure.status != 400 && failure.status != 401) throw failure;
                }
            }
            CampusChatSecrets.delete(context, CREDENTIALS);
        }
        throw new B6Client.Failure(401, "fish_mcp_sign_in_required");
    }

    private static String storeTokens(Context context, JSONObject reply, String priorRefresh) throws Exception {
        String access = reply.getString("access_token");
        if (access.isBlank()) throw new B6Client.Failure(502, "fish_mcp_oauth_failed");
        long expiresIn = reply.optLong("expires_in");
        CampusChatSecrets.write(context, CREDENTIALS, PhoneClient.object("access_token", access,
                "refresh_token", reply.optString("refresh_token", priorRefresh),
                "expires_at", expiresIn > 0 ? System.currentTimeMillis() + expiresIn * 1000 : 0).toString());
        return access;
    }

    private static JSONObject token(JSONObject fields, AgentHttp.Control control) throws Exception {
        var form = new StringJoiner("&");
        for (var names = fields.keys(); names.hasNext();) {
            String name = names.next();
            form.add(name + "=" + URLEncoder.encode(fields.getString(name), "UTF-8"));
        }
        return post("/oauth/token", "application/x-www-form-urlencoded", form.toString(), control);
    }

    private static JSONObject post(String path, String type, String content, AgentHttp.Control control) throws Exception {
        var connection = AgentHttp.open(URI.create(ISSUER + path), control);
        try {
            connection.setReadTimeout(20_000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", type);
            byte[] data = content.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(data.length);
            try (var output = connection.getOutputStream()) { output.write(data); }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new B6Client.Failure(status, "fish_mcp_oauth_failed");
            return AgentHttp.body(connection);
        } finally {
            control.clear(connection);
            connection.disconnect();
        }
    }

    private static String random(int length) {
        byte[] data = new byte[length];
        RANDOM.nextBytes(data);
        return base64(data);
    }

    private static String base64(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
