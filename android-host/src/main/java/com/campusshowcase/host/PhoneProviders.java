package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import com.campusshowcase.chat.CampusChatSecrets;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

final class PhoneProviders {
    interface Delta { void append(String text) throws Exception; }
    record Reply(String text, JSONObject usage, boolean streaming, boolean transportComplete, String reportedModel) {
        Reply(String text, JSONObject usage, boolean streaming, boolean transportComplete) {
            this(text, usage, streaming, transportComplete, "");
        }
    }
    static final class StoryModel {
        private final int slot;
        private final JSONObject config;
        private final boolean routed;

        StoryModel(int slot, JSONObject config, boolean routed) {
            this.slot = slot;
            this.config = config;
            this.routed = routed;
        }

        int slot() { return slot; }
        String modelId() { return config.optString("model"); }
        String provider() { return config.optString("provider"); }
        boolean routed() { return routed; }
    }

    record EncounterRoute(EncounterModelRouter.Tier recommendedTier, EncounterModelRouter.Tier tier,
                          StoryModel primary, StoryModel fallback) {}
    record StoryReply(String text, String modelId, JSONObject usage, boolean streaming, boolean transportComplete,
                      EncounterReasoningPolicy.Level reasoningLevel, boolean relayUsage, String reportedModel) {
        StoryReply(String text, String modelId, JSONObject usage, boolean streaming, boolean transportComplete,
                   EncounterReasoningPolicy.Level reasoningLevel, boolean relayUsage) {
            this(text, modelId, usage, streaming, transportComplete, reasoningLevel, relayUsage, "");
        }

        StoryReply(String text, String modelId, JSONObject usage) {
            this(text, modelId, usage, false, true, null, false);
        }

        String cacheObservationStatus() {
            JSONObject details = usage == null ? null : usage.optJSONObject("prompt_tokens_details");
            long cached = details == null ? -1 : details.optLong("cached_tokens", -1);
            if (cached >= 0) return cached > 0 ? "hit" : "miss";
            if (!transportComplete) return "unverified";
            return relayUsage ? "compatibility_may_omit" : "not_returned";
        }
    }
    private static final int MAX_CHAT_RESPONSE = 4 * 1024 * 1024;
    static final String SONIOX_ADDRESS = "https://tts-rt.soniox.com/tts";
    static final String SONIOX_MODEL = "tts-rt-v2";
    private static final int MAX_SPEECH_BYTES = 16 * 1024 * 1024;
    private static final int PCM_IDLE_TIMEOUT_MS = 6000;
    private static final PcmFormat FISH_PCM = new PcmFormat(24000, 1, 16);

    record SpeechRequest(String provider, String model, String address, String voice, String text, String key,
                         String language, String configVersion, boolean pcmVerified) {
        SpeechRequest(String provider, String model, String address, String voice, String text, String key,
                      String language, String configVersion) {
            this(provider, model, address, voice, text, key, language, configVersion, false);
        }
        SpeechRequest(String provider, String model, String address, String voice, String text, String key,
                      String language) {
            this(provider, model, address, voice, text, key, language, "");
        }
        SpeechRequest(String provider, String model, String address, String voice, String text, String key) {
            this(provider, model, address, voice, text, key, "");
        }

        String reuseKey() throws Exception {
            var identity = new JSONArray().put(provider).put(model).put(address).put(voice).put(text);
            if (provider.equals("soniox") || provider.equals(FishMcpSpeech.PROVIDER)) identity.put(language);
            return identity.toString();
        }

        JSONObject payload() throws Exception {
            if (provider.equals(FishMcpSpeech.PROVIDER)) return FishMcpSpeech.arguments(this);
            if (provider.equals("soniox")) {
                return new JSONObject().put("model", model).put("text", text).put("voice", voice)
                        .put("language", language).put("audio_format", "wav").put("sample_rate", 24000);
            }
            if (provider.equals("fish")) {
                return new JSONObject().put("text", text).put("reference_id", voice)
                        .put("format", "wav").put("sample_rate", 24000);
            }
            if (provider.equals("qwen")) {
                var input = new JSONObject().put("text", text).put("voice", voice);
                if (model.equals("qwen-audio-3.1-tts-flash")) input.put("format", "wav").put("sample_rate", 24000);
                return new JSONObject().put("model", model).put("input", input);
            }
            return new JSONObject().put("model", model).put("input", text).put("voice", voice)
                    .put("response_format", "wav");
        }
    }

    record PcmFormat(int sampleRate, int channels, int bitsPerSample) { }
    record PcmResult(long bytes, int chunks, long firstDataMs, long transferMs, String mediaType) { }

    interface PcmSink {
        void begin(PcmFormat format) throws Exception;

        // The provider thread reuses this buffer after each callback returns.
        void chunk(byte[] bytes, int length) throws Exception;
    }
    private final Context context;
    private final SharedPreferences prefs;

    PhoneProviders(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("phone_providers", Context.MODE_PRIVATE);
    }

    private static String slotKey(String kind, int slot) { return slot == 1 ? kind : kind + ":" + slot; }

    private int activeSlot(String kind) { return prefs.getInt(kind + ":active-slot", 1); }

    synchronized JSONObject config(String kind, String action, JSONObject draft) throws Exception {
        return config(kind, action, draft, null);
    }

    synchronized JSONObject config(String kind, String action, JSONObject draft, String requestedSlot) throws Exception {
        int slot = requestedSlot == null ? activeSlot(kind) : Integer.parseInt(requestedSlot);
        if (slot < 1 || slot > 3) throw new B6Client.Failure(422, "service_slot_invalid");
        String storage = slotKey(kind, slot), secret = "phone:" + storage;
        JSONObject old = new JSONObject(prefs.getString(storage, "{}"));
        boolean llm = kind.equals("llm");
        if (llm && action.equals("routing")) {
            saveRouting(draft);
        } else if (llm && action.equals("beat-test")) {
            JSONObject capabilities = probeBeat(authorized(kind, slot));
            prefs.edit().putString(capabilityKey(slot), capabilities.toString()).apply();
        } else if (kind.equals("tts") && action.equals("pcm-test")) {
            return verifyPcm(speechRequestForSlot("先做一下热身。", List.of(), null, "zh-CN", slot));
        } else if (action.equals("reset")) {
            var edit = prefs.edit().remove(storage);
            if (llm) invalidateRouting(edit, slot, true);
            else if (kind.equals("tts")) bumpSpeechConfig(edit, storage);
            edit.commit();
            CampusChatSecrets.delete(context, secret);
        } else if (action.equals("activate")) {
            if (!old.has("provider")) throw new B6Client.Failure(422, "service_slot_empty");
            prefs.edit().putInt(kind + ":active-slot", slot).commit();
        } else if (draft != null) {
            JSONObject value = validated(kind, draft, old, secret);
            if (action.equals("test")) return probe(kind, value);
            if (FishMcpSpeech.PROVIDER.equals(value.optString("provider"))) CampusChatSecrets.delete(context, secret);
            else CampusChatSecrets.write(context, secret, value.optString("api_key"));
            value.remove("api_key");
            var edit = prefs.edit().putString(storage, value.toString()).putInt(kind + ":active-slot", slot);
            if (llm) invalidateRouting(edit, slot, !sameModel(old, value));
            else if (kind.equals("tts")) bumpSpeechConfig(edit, storage);
            if (!edit.commit())
                throw new java.io.IOException("无法保存模型配置");
        }
        JSONObject saved = new JSONObject(prefs.getString(storage, "{}"));
        var slots = new JSONArray();
        for (int number = 1; number <= 3; number++)
            slots.put(new JSONObject(prefs.getString(slotKey(kind, number), "{}")).optString("model"));
        if (llm) {
            var capabilities = new JSONArray();
            for (int number = 1; number <= 3; number++) capabilities.put(capability(number));
            saved.put(EncounterModelRouter.SETTINGS, routing()).put("encounterModelCapabilities", capabilities);
        } else if (kind.equals("tts")) {
            saved.put("pcm_verified", pcmVerified(storage, saved, speechConfigVersion(slot)));
            saved.put("fish_mcp_connected", FishMcpOAuth.connected(context));
        }
        return saved.put("editable", true).put("source", saved.has("provider") ? "custom" : "unconfigured")
                .put("has_key", !CampusChatSecrets.read(context, secret).isEmpty())
                .put("selected_slot", slot).put("active_slot", activeSlot(kind)).put("slots", slots);
    }

    private static String capabilityKey(int slot) { return slotKey("llm", slot) + ":beat-capability"; }

    private JSONObject capability(int slot) throws org.json.JSONException {
        return new JSONObject(prefs.getString(capabilityKey(slot), "{}"));
    }

    private JSONObject routing() throws org.json.JSONException {
        return new JSONObject(prefs.getString(EncounterModelRouter.SETTINGS, "{}"));
    }

    private static boolean sameModel(JSONObject old, JSONObject value) {
        return old.optString("provider").equals(value.optString("provider"))
                && old.optString("address").equals(value.optString("address"))
                && old.optString("model").equals(value.optString("model"));
    }

    private void invalidateRouting(SharedPreferences.Editor edit, int slot, boolean clearAssignment) throws Exception {
        edit.remove(capabilityKey(slot));
        if (!clearAssignment) return;
        JSONObject settings = routing();
        for (var tier : EncounterModelRouter.Tier.values()) {
            if (settings.optInt(tier.key()) == slot) settings.remove(tier.key());
        }
        edit.putString(EncounterModelRouter.SETTINGS, settings.toString());
    }

    private void saveRouting(JSONObject draft) throws Exception {
        JSONObject settings = new JSONObject().put("enabled", draft.optBoolean("enabled"))
                .put("fallbackCurrent", draft.optBoolean("fallbackCurrent"));
        String override = draft.optString("override");
        if (EncounterModelRouter.tier(override) != null || EncounterModelRouter.CURRENT.equals(override))
            settings.put("override", override);
        for (var tier : EncounterModelRouter.Tier.values()) {
            int slot = draft.optInt(tier.key());
            if (slot < 0 || slot > 3 || slot != 0 && !prefs.contains(slotKey("llm", slot)))
                throw new B6Client.Failure(422, "service_slot_empty");
            if (slot != 0) settings.put(tier.key(), slot);
        }
        if (!prefs.edit().putString(EncounterModelRouter.SETTINGS, settings.toString()).commit())
            throw new IOException("无法保存模型配置");
    }

    private JSONObject probeBeat(JSONObject config) throws Exception {
        var control = new AgentHttp.Control();
        var seen = new java.util.TreeMap<Integer, String>();
        var parser = new StreamingEncounterParser((id, scene) -> {
            if (id > 0) seen.put(id, scene.getJSONArray("lines").getJSONObject(0).getString("text"));
        });
        var messages = new JSONArray().put(message("system", StreamingEncounterParser.INSTRUCTIONS))
                .put(message("user", """
                        Return exactly three Beats. Copy each given sentence verbatim as SAY. Use no other fields.
                        Beat 1: 今天我们一起练习吧。
                        Beat 2: 今日は一緒に練習しましょう。
                        Beat 3: Let us practice together today.
                        """));
        Reply reply = chat(config, messages, parser::accept, control, true, "", null);
        boolean incrementalBeat = !seen.isEmpty();
        var completion = parser.finish();
        return observedBeatCapability(reply, completion, seen, incrementalBeat, EncounterReasoningPolicy.forProvider(
                config, EncounterReasoningPolicy.Level.LOW) != null);
    }

    static JSONObject observedBeatCapability(Reply reply, StreamingEncounterParser.Completion completion,
                                             java.util.Map<Integer, String> lines, boolean incrementalBeat,
                                             boolean nativeReasoning) throws Exception {
        var languages = new JSONArray();
        if ("今天我们一起练习吧。".equals(lines.get(1))) languages.put("zh-CN");
        if ("今日は一緒に練習しましょう。".equals(lines.get(2))) languages.put("ja");
        if ("Let us practice together today.".equals(lines.get(3))) languages.put("en");
        JSONObject usage = reply.usage();
        JSONObject cache = usage == null ? null : usage.optJSONObject("prompt_tokens_details");
        return new JSONObject().put("streaming", reply.streaming()).put("transportComplete", reply.transportComplete())
                .put("incrementalBeat", incrementalBeat)
                .put("beatV1", reply.transportComplete() && incrementalBeat
                        && "beat_v1".equals(completion.format()) && completion.beatCount() == 3)
                .put("languages", languages).put("nativeReasoning", nativeReasoning ? true : JSONObject.NULL)
                .put("tokenUsage", usage != null && usage.has("prompt_tokens") ? true : JSONObject.NULL)
                .put("cacheUsage", cache != null && cache.has("cached_tokens") ? true : JSONObject.NULL)
                .put("clientCancel", true).put("readTimeoutMs", 45000);
    }

    private JSONObject validated(String kind, JSONObject draft, JSONObject old, String secret) throws Exception {
        var value = new JSONObject(draft.toString());
        String provider = value.getString("provider");
        if (kind.equals("tts") && FishMcpSpeech.PROVIDER.equals(provider)) {
            String model = value.getString("model");
            String voice = value.optString("voice").trim();
            if (!FishMcpSpeech.MODELS.contains(model) || voice.length() > 200)
                throw new B6Client.Failure(422, "invalid_speech_config");
            if (!FishMcpOAuth.connected(context)) throw new B6Client.Failure(401, "fish_mcp_sign_in_required");
            return new JSONObject().put("provider", provider).put("address", FishMcpOAuth.ENDPOINT)
                    .put("model", model).put("voice", voice).put("api_key", "");
        }
        String address = value.getString("address");
        endpoint(address, kind.equals("llm"));
        if (value.optString("model").trim().isEmpty() ||
                (kind.equals("tts") && value.optString("voice").trim().isEmpty()))
            throw new B6Client.Failure(422, "invalid_speech_config");
        String key = value.optString("api_key");
        if (key.isEmpty() && provider.equals(old.optString("provider")) && address.equals(old.optString("address")))
            key = CampusChatSecrets.read(context, secret);
        if (key.isEmpty() && !provider.equals("compatible"))
            throw new B6Client.Failure(422, "provider_api_key_missing");
        return value.put("api_key", key);
    }

    private synchronized JSONObject active(String kind) throws Exception {
        return authorized(kind, activeSlot(kind));
    }

    private JSONObject authorized(String kind, int slot) throws Exception {
        String storage = slotKey(kind, slot);
        JSONObject value = new JSONObject(prefs.getString(storage, "{}"));
        if (!value.has("provider"))
            throw new B6Client.Failure(422, kind.equals("llm") ? "请先配置对话模型" : "请先配置语音合成");
        if (FishMcpSpeech.PROVIDER.equals(value.optString("provider"))) {
            if (!FishMcpOAuth.connected(context)) throw new B6Client.Failure(401, "fish_mcp_sign_in_required");
            return value.put("api_key", "");
        }
        return value.put("api_key", CampusChatSecrets.read(context, "phone:" + storage));
    }

    EncounterRoute planEncounter(JSONObject state, String playerText, EncounterModelRouter.Tier previousRecommendation)
            throws Exception {
        int current = activeSlot("llm");
        var settings = new JSONObject(prefs.getString(EncounterModelRouter.SETTINGS, "{}"));
        var languages = ReplyLanguages.read(state.optJSONObject("reply_languages"));
        boolean[] verified = new boolean[4];
        for (int slot = 1; slot <= 3; slot++) {
            JSONObject observed = capability(slot);
            verified[slot] = prefs.contains(slotKey("llm", slot))
                    && EncounterModelRouter.verified(observed, languages.reply())
                    && EncounterModelRouter.verified(observed, languages.tts())
                    && ("none".equals(languages.translation()) || EncounterModelRouter.verified(observed, languages.translation()));
        }
        var decision = EncounterModelRouter.choose(settings, state, playerText, previousRecommendation, current,
                slot -> verified[slot]);
        var primary = new StoryModel(decision.primary(), authorized("llm", decision.primary()), decision.routed());
        var fallback = decision.fallback() == 0 ? null
                : new StoryModel(decision.fallback(), authorized("llm", decision.fallback()), false);
        return new EncounterRoute(decision.recommendedTier(), decision.tier(), primary, fallback);
    }

    boolean hasSpeech() { return prefs.contains(slotKey("tts", activeSlot("tts"))); }
    JSONObject speechProfile() throws Exception {
        return new JSONObject(prefs.getString(slotKey("tts", activeSlot("tts")), "{}"));
    }
    boolean hasChat() { return prefs.contains(slotKey("llm", activeSlot("llm"))); }
    String storyModelId() throws Exception { return active("llm").getString("model"); }

    private JSONObject probe(String kind, JSONObject value) throws Exception {
        if (kind.equals("llm")) return new JSONObject().put("text", chat(value,
                new JSONArray().put(message("user", "只回复：连接成功")), text -> {}).text);
        byte[] audio = speech(speechRequest(value, "语音连接测试。", List.of(), null, "zh-CN"),
                new AgentHttp.Control(), 0, null);
        var player = new android.media.MediaMetadataRetriever();
        java.io.File file = java.io.File.createTempFile("voice-probe", ".wav", context.getCacheDir());
        try {
            try (var out = new java.io.FileOutputStream(file)) { out.write(audio); }
            player.setDataSource(file.getAbsolutePath());
            return new JSONObject().put("duration_ms",
                    Long.parseLong(player.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)));
        } finally {
            try { player.release(); } finally { file.delete(); }
        }
    }

    Reply chat(JSONArray messages, Delta delta) throws Exception { return chat(active("llm"), messages, delta); }
    Reply chat(JSONArray messages, Delta delta, boolean stream) throws Exception {
        return chat(messages, delta, stream, null);
    }
    Reply chat(JSONArray messages, Delta delta, boolean stream, AgentHttp.Control control) throws Exception {
        return chat(active("llm"), messages, delta, control, stream);
    }

    String translate(String text, String language, AgentHttp.Control control) throws Exception {
        var request = new JSONArray().put(message("system",
                "Translate into " + language + ". Preserve speaker names and tone. Return only the translated text."))
                .put(message("user", text));
        return chat(request, null, false, control).text().strip();
    }

    StoryReply storyChat(JSONArray messages) throws Exception {
        return storyChat(messages, null);
    }
    StoryReply storyChat(JSONArray messages, AgentHttp.Control control) throws Exception {
        return storyChat(messages, control, "");
    }
    StoryReply storyChat(JSONArray messages, AgentHttp.Control control, int claudeOutputTokens) throws Exception {
        return generatedStoryChat(messages, control, claudeOutputTokens, null);
    }
    StoryReply generatedStoryChat(JSONArray messages, AgentHttp.Control control, int claudeOutputTokens, Delta delta) throws Exception {
        var config = active("llm");
        var target = new StoryModel(activeSlot("llm"), config, false);
        int outputTokens = "claude".equals(config.getString("provider")) ? claudeOutputTokens : 0;
        return storyChat(messages, control, "", delta, null, target, outputTokens);
    }
    StoryReply storyChat(JSONArray messages, AgentHttp.Control control, String encounterId) throws Exception {
        return storyChat(messages, control, encounterId, null);
    }
    StoryReply storyChat(JSONArray messages, AgentHttp.Control control, String encounterId, Delta delta) throws Exception {
        return storyChat(messages, control, encounterId, delta, null);
    }
    StoryReply storyChat(JSONArray messages, AgentHttp.Control control, String encounterId, Delta delta,
                         EncounterReasoningPolicy.Level recommendation) throws Exception {
        return storyChat(messages, control, encounterId, delta, recommendation,
                new StoryModel(activeSlot("llm"), active("llm"), false));
    }

    StoryReply storyChat(JSONArray messages, AgentHttp.Control control, String encounterId, Delta delta,
                         EncounterReasoningPolicy.Level recommendation, StoryModel target) throws Exception {
        return storyChat(messages, control, encounterId, delta, recommendation, target, 0);
    }

    private StoryReply storyChat(JSONArray messages, AgentHttp.Control control, String encounterId, Delta delta,
                                 EncounterReasoningPolicy.Level recommendation, StoryModel target, int outputTokens) throws Exception {
        var config = target.config;
        if (recommendation == null && target.routed)
            recommendation = EncounterReasoningPolicy.configuredLevel(config);
        var reasoning = EncounterReasoningPolicy.forProvider(config, recommendation);
        String model = config.getString("model");
        boolean relayUsage = starlightGemini(config.getString("provider"), config.getString("address"), model);
        boolean stream = delta != null && config.optBoolean("encounter_streaming", true);
        var reply = chat(config, messages, delta, control, stream, encounterId, reasoning, outputTokens);
        return new StoryReply(reply.text(), model, reply.usage(), reply.streaming(), reply.transportComplete(),
                reasoning, relayUsage, reply.reportedModel());
    }
    SpeechRequest speechRequest(String text, List<SpeechExpression.Span> spans, JSONObject voices) throws Exception {
        return speechRequest(active("tts"), text, spans, voices);
    }

    private void bumpSpeechConfig(SharedPreferences.Editor edit, String storage) {
        String key = storage + ":version";
        edit.putLong(key, prefs.getLong(key, 0) + 1);
    }

    synchronized SpeechRequest speechRequest(String text, List<SpeechExpression.Span> spans, JSONObject voices, String language)
            throws Exception {
        return speechRequestForSlot(text, spans, voices, language, activeSlot("tts"));
    }

    private SpeechRequest speechRequestForSlot(String text, List<SpeechExpression.Span> spans, JSONObject voices,
                                               String language, int slot) throws Exception {
        var config = authorized("tts", slot);
        var request = speechRequest(config, text, spans, voices, language);
        String version = speechConfigVersion(slot);
        return new SpeechRequest(request.provider(), request.model(), request.address(), request.voice(), request.text(),
                request.key(), request.language(), version, pcmVerified(slotKey("tts", slot), config, version));
    }

    private String speechConfigVersion(int slot) {
        return slot + ":" + prefs.getLong(slotKey("tts", slot) + ":version", 0);
    }

    private boolean pcmVerified(String storage, JSONObject config, String version) {
        return "fish".equals(config.optString("provider")) && prefs.getString(storage + ":pcm-capability", "")
                .equals(pcmIdentity(config.optString("model"), config.optString("address"), version));
    }

    private static String pcmIdentity(String model, String address, String version) {
        return new JSONArray().put(model).put(address).put(version).toString();
    }

    static boolean supportsPcm(SpeechRequest request) {
        return "fish".equals(request.provider()) && request.pcmVerified();
    }

    JSONObject verifyPcm(SpeechRequest request) throws Exception {
        if (request.configVersion().isEmpty()) throw new IllegalArgumentException("Use a configured speech slot.");
        int slot = Integer.parseInt(request.configVersion().split(":", 2)[0]);
        var probe = new PcmSink() {
            int peak;
            @Override public void begin(PcmFormat format) { }
            @Override public void chunk(byte[] bytes, int length) {
                for (int i = 0; i < length; i += 2) {
                    int sample = (short) ((bytes[i] & 0xff) | (bytes[i + 1] << 8));
                    peak = Math.max(peak, Math.abs(sample));
                }
            }
        };
        PcmResult result = streamPcm(request, new AgentHttp.Control(), android.os.SystemClock.elapsedRealtime() + 20000, probe);
        if (result.bytes() < FISH_PCM.sampleRate() / 5 || probe.peak == 0)
            throw new IOException("PCM probe returned no playable speech.");
        synchronized (this) {
            String storage = slotKey("tts", slot);
            var config = new JSONObject(prefs.getString(storage, "{}"));
            if (!"fish".equals(config.optString("provider")) || !request.model().equals(config.optString("model"))
                    || !request.address().equals(config.optString("address"))
                    || !request.configVersion().equals(speechConfigVersion(slot)))
                throw new IOException("Speech slot changed during its PCM probe.");
            if (!prefs.edit().putString(storage + ":pcm-capability",
                    pcmIdentity(request.model(), request.address(), request.configVersion())).commit())
                throw new IOException("Unable to save the tested speech capability.");
        }
        return new JSONObject().put("pcm_verified", true).put("provider", request.provider()).put("model", request.model())
                .put("voice", request.voice()).put("config_version", request.configVersion()).put("media_type", result.mediaType())
                .put("sample_rate", FISH_PCM.sampleRate()).put("channels", FISH_PCM.channels())
                .put("bits_per_sample", FISH_PCM.bitsPerSample()).put("peak", probe.peak).put("bytes", result.bytes())
                .put("chunks", result.chunks()).put("first_pcm_ms", result.firstDataMs()).put("complete_ms", result.transferMs());
    }

    static JSONObject message(String role, String content) throws Exception {
        return new JSONObject().put("role", role).put("content", content);
    }

    Reply agentChat(JSONArray messages, AgentHttp.Control control) throws Exception {
        return chat(active("llm"), messages, text -> control.check(), control);
    }

    Reply autonomousChat(JSONArray messages, AgentHttp.Control control, int outputTokens) throws Exception {
        return chat(active("llm"), messages, null, control, false, "", null, outputTokens);
    }

    private Reply chat(JSONObject config, JSONArray messages, Delta delta) throws Exception {
        return chat(config, messages, delta, null);
    }

    private Reply chat(JSONObject config, JSONArray messages, Delta delta, AgentHttp.Control control) throws Exception {
        return chat(config, messages, delta, control, true);
    }

    private Reply chat(JSONObject config, JSONArray messages, Delta delta, AgentHttp.Control control,
                       boolean stream) throws Exception {
        return chat(config, messages, delta, control, stream, "", null);
    }

    private Reply chat(JSONObject config, JSONArray messages, Delta delta, AgentHttp.Control control,
                       boolean stream, String encounterId, EncounterReasoningPolicy.Level reasoning) throws Exception {
        return chat(config, messages, delta, control, stream, encounterId, reasoning, 0);
    }

    private Reply chat(JSONObject config, JSONArray messages, Delta delta, AgentHttp.Control control,
                       boolean stream, String encounterId, EncounterReasoningPolicy.Level reasoning, int outputTokens) throws Exception {
        String base = config.getString("address").replaceAll("/+$", "");
        String provider = config.getString("provider"), model = config.getString("model"), key = config.optString("api_key");
        boolean gemini = provider.equals("gemini"), claude = provider.equals("claude");
        var payload = new JSONObject();
        var headers = new JSONObject();
        String address;
        boolean imageRequest = false;
        var turns = new JSONArray();
        var system = new StringBuilder();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.getJSONObject(i);
            String role = message.getString("role"), text = message.getString("content");
            JSONObject image = message.optJSONObject("input_image");
            imageRequest |= image != null;
            if ((gemini || claude) && role.equals("system")) {
                if (system.length() > 0) system.append('\n');
                system.append(text);
            } else if (gemini) {
                var parts = new JSONArray().put(new JSONObject().put("text", text));
                if (image != null) parts.put(new JSONObject().put("inlineData", new JSONObject()
                        .put("mimeType", image.getString("mime_type")).put("data", image.getString("data"))));
                turns.put(new JSONObject().put("role", role.equals("assistant") ? "model" : role).put("parts", parts));
            } else if (image == null) {
                turns.put(message);
            } else {
                turns.put(imageMessage(role, text, image, claude));
            }
        }
        if (gemini || claude) {
            if (gemini) {
                if (model.startsWith("models/")) model = model.substring(7);
                address = version(base, "/v1beta") + "/models/" + Uri.encode(model)
                        + (stream ? ":streamGenerateContent?alt=sse" : ":generateContent");
                headers.put("x-goog-api-key", key);
                payload.put("contents", turns);
                if (system.length() > 0)
                    payload.put("systemInstruction", new JSONObject().put("parts",
                            new JSONArray().put(new JSONObject().put("text", system.toString()))));
                if (reasoning != null) payload.put("generationConfig", new JSONObject()
                        .put("thinkingConfig", new JSONObject().put("thinkingLevel", reasoning.name())));
                if (outputTokens > 0) payload.put("generationConfig", new JSONObject().put("maxOutputTokens", outputTokens));
            } else {
                address = base.endsWith("/messages") ? base : version(base, "/v1") + "/messages";
                headers.put("x-api-key", key).put("anthropic-version", "2023-06-01");
                payload.put("model", model).put("messages", turns).put("stream", stream)
                        .put("max_tokens", outputTokens > 0 ? outputTokens : 2048);
                if (system.length() > 0) payload.put("system", system.toString());
            }
        } else {
            address = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
            if (!key.isEmpty()) headers.put("Authorization", "Bearer " + key);
            payload.put("model", model).put("messages", turns).put("stream", stream);
            if (outputTokens > 0) payload.put("max_tokens", outputTokens);
            addEncounterAffinity(payload, provider, base, model, encounterId);
            if (stream && !encounterId.isEmpty() && starlightGemini(provider, base, model))
                payload.put("stream_options", new JSONObject().put("include_usage", true));
        }
        HttpURLConnection connection;
        try {
            connection = open(endpoint(address, true), payload, headers, control, 12000,
                    control == null ? 90000 : 45000);
        } catch (B6Client.Failure error) {
            if (imageRequest && (error.status == 400 || error.status == 415 || error.status == 422))
                throw new B6Client.Failure(error.status, context.getString(R.string.chat_attachment_model_rejected));
            throw error;
        }
        try (var input = connection.getInputStream()) {
            boolean streaming = String.valueOf(connection.getContentType()).toLowerCase(Locale.ROOT)
                    .contains("text/event-stream");
            return readChat(input, streaming, provider, delta, control);
        } catch (java.net.SocketTimeoutException error) {
            if (control != null) control.check();
            throw new B6Client.Failure(504, "provider_timeout");
        } catch (IOException error) {
            if (control != null) control.check();
            throw error;
        } finally {
            if (control != null) control.clear(connection);
            connection.disconnect();
        }
    }

    static Reply readChat(InputStream input, boolean streaming, String provider, Delta delta, AgentHttp.Control control)
            throws Exception {
        if (control != null) control.check();
        if (!streaming) {
            JSONObject frame = CharacterCardFile.object(CharacterCardFile.read(input, MAX_CHAT_RESPONSE));
            String content = deliver(frame, provider, delta, control);
            if (content.isBlank()) throw new B6Client.Failure(502, "模型没有返回文本");
            return new Reply(content, normalizeUsage(mergeUsage(null, frame, provider)), false, true,
                    reportedModel(frame, provider));
        }

        var result = new StringBuilder();
        var event = new StringBuilder();
        JSONObject usage = null;
        boolean complete = false;
        String model = "";
        int received = 0;
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        for (String line; (line = reader.readLine()) != null;) {
            if (control != null) control.check();
            received += line.length() + 1;
            if (received > MAX_CHAT_RESPONSE) throw new IOException("模型响应过大");
            if (line.startsWith("data:")) {
                event.append(line.startsWith("data: ") ? line.substring(6) : line.substring(5)).append('\n');
                continue;
            }
            if (!line.isEmpty() || event.length() == 0) continue;
            String data = event.toString().trim();
            event.setLength(0);
            if (data.isEmpty()) continue;
            if (data.equals("[DONE]")) {
                complete = true;
                break;
            }
            JSONObject frame = new JSONObject(data);
            result.append(deliver(frame, provider, delta, control));
            usage = mergeUsage(usage, frame, provider);
            String reported = reportedModel(frame, provider);
            if (!reported.isBlank()) model = reported;
            complete |= finishFrame(frame, provider);
        }
        if (control != null) control.check();
        if (result.toString().isBlank()) throw new B6Client.Failure(502, "模型没有返回文本");
        return new Reply(result.toString(), normalizeUsage(usage), true, complete, model);
    }

    private static String reportedModel(JSONObject frame, String provider) {
        JSONObject message = "claude".equals(provider) ? frame.optJSONObject("message") : null;
        if (message != null) return message.optString("model", "");
        return frame.optString("gemini".equals(provider) ? "modelVersion" : "model", "");
    }

    private static String deliver(JSONObject frame, String provider, Delta delta, AgentHttp.Control control)
            throws Exception {
        if (frame.has("error") || "error".equals(frame.optString("type")))
            throw new B6Client.Failure(502, "provider_response_failed");
        String content = chatText(frame, provider);
        if (control != null) control.check();
        if (delta != null && !content.isEmpty()) delta.append(content);
        if (control != null) control.check();
        return content;
    }

    private static boolean finishFrame(JSONObject frame, String provider) {
        if (provider.equals("claude")) return "message_stop".equals(frame.optString("type"));
        boolean gemini = provider.equals("gemini");
        JSONArray candidates = frame.optJSONArray(gemini ? "candidates" : "choices");
        JSONObject first = candidates == null ? null : candidates.optJSONObject(0);
        return first != null && !first.isNull(gemini ? "finishReason" : "finish_reason");
    }

    static void addEncounterAffinity(JSONObject payload, String provider, String base, String model, String encounterId)
            throws org.json.JSONException {
        if (encounterId.isEmpty() || !starlightGemini(provider, base, model)) return;
        // Sub2API reads this string when selecting a relay account for the encounter.
        var identity = new JSONObject().put("device_id", "dimensionlink").put("session_id", encounterId);
        payload.put("metadata", new JSONObject().put("user_id", identity.toString()));
    }

    private static boolean starlightGemini(String provider, String base, String model) {
        return provider.equals("compatible") && model.startsWith("gemini-")
                && "starlight.uno".equalsIgnoreCase(URI.create(base).getHost());
    }

    static JSONObject mergeUsage(JSONObject accumulated, JSONObject response, String provider) throws Exception {
        JSONObject frame = response.optJSONObject("usage");
        if (provider.equals("gemini") && response.optJSONObject("usageMetadata") != null) {
            frame = response.getJSONObject("usageMetadata");
        } else if (provider.equals("claude") && frame == null) {
            JSONObject message = response.optJSONObject("message");
            if (message != null) frame = message.optJSONObject("usage");
        }
        if (frame == null) return accumulated;
        JSONObject merged = accumulated == null ? new JSONObject() : accumulated;
        for (var keys = frame.keys(); keys.hasNext();) {
            String key = keys.next();
            JSONObject previous = merged.optJSONObject(key), next = frame.optJSONObject(key);
            if (previous != null && next != null && key.endsWith("_tokens_details")) {
                for (var details = next.keys(); details.hasNext();) {
                    String detail = details.next();
                    if (!next.isNull(detail) || !previous.has(detail)) previous.put(detail, next.get(detail));
                }
            } else if (!frame.isNull(key) || !merged.has(key)) {
                merged.put(key, frame.get(key));
            }
        }
        return merged;
    }

    static JSONObject normalizeUsage(JSONObject usage) throws Exception {
        if (usage == null) return null;
        long cacheRead = usage.optLong("cache_read_input_tokens", -1);
        long geminiPrompt = usage.optLong("promptTokenCount", -1);
        long claudeInput = usage.optLong("input_tokens", -1);
        if (geminiPrompt >= 0) {
            long thoughts = usage.optLong("thoughtsTokenCount", 0);
            long candidates = usage.optLong("candidatesTokenCount", -1);
            usage.put("prompt_tokens", geminiPrompt);
            if (candidates >= 0) usage.put("completion_tokens", candidates + thoughts);
            long total = usage.optLong("totalTokenCount", -1);
            if (total >= 0) usage.put("total_tokens", total);
            cacheRead = usage.optLong("cachedContentTokenCount", -1);
        } else if (claudeInput >= 0 && usage.isNull("prompt_tokens")) {
            long input = claudeInput + Math.max(0, cacheRead) + usage.optLong("cache_creation_input_tokens", 0);
            usage.put("prompt_tokens", input);
            long output = usage.optLong("output_tokens", -1);
            if (output >= 0) {
                usage.put("completion_tokens", output).put("total_tokens", input + output);
            }
        }
        if (cacheRead < 0) cacheRead = usage.optLong("prompt_cache_hit_tokens", -1);
        if (cacheRead >= 0) {
            JSONObject details = usage.optJSONObject("prompt_tokens_details");
            if (details == null) details = new JSONObject();
            if (details.isNull("cached_tokens")) details.put("cached_tokens", cacheRead);
            usage.put("prompt_tokens_details", details);
        }
        long thoughts = usage.optLong("thoughtsTokenCount", -1);
        if (thoughts >= 0) {
            JSONObject details = usage.optJSONObject("completion_tokens_details");
            if (details == null) details = new JSONObject();
            if (details.isNull("reasoning_tokens")) details.put("reasoning_tokens", thoughts);
            usage.put("completion_tokens_details", details);
        }
        return usage;
    }

    private static JSONObject imageMessage(String role, String text, JSONObject image, boolean claude) throws Exception {
        String mime = image.getString("mime_type"), data = image.getString("data");
        JSONObject part = claude
                ? new JSONObject().put("type", "image").put("source", new JSONObject()
                        .put("type", "base64").put("media_type", mime).put("data", data))
                : new JSONObject().put("type", "image_url").put("image_url",
                        new JSONObject().put("url", "data:" + mime + ";base64," + data));
        return new JSONObject().put("role", role).put("content",
                new JSONArray().put(new JSONObject().put("type", "text").put("text", text)).put(part));
    }

    private static String version(String base, String defaultVersion) {
        return URI.create(base).getPath().isEmpty() ? base + defaultVersion : base;
    }

    private static String chatText(JSONObject response, String provider) {
        if (provider.equals("gemini")) {
            JSONArray items = response.optJSONArray("candidates");
            JSONObject first = items == null ? null : items.optJSONObject(0);
            JSONObject content = first == null ? null : first.optJSONObject("content");
            return parts(content == null ? null : content.optJSONArray("parts"));
        }
        if (provider.equals("claude")) {
            JSONObject delta = response.optJSONObject("delta");
            if (delta != null) return "text_delta".equals(delta.optString("type")) ? delta.optString("text") : "";
            JSONObject block = response.optJSONObject("content_block");
            if (block != null) return "text".equals(block.optString("type")) ? block.optString("text") : "";
            return parts(response.optJSONArray("content"));
        }
        JSONArray list = response.optJSONArray("choices");
        JSONObject first = list == null ? null : list.optJSONObject(0);
        JSONObject text = first == null ? null : first.optJSONObject("delta");
        if (text == null && first != null) text = first.optJSONObject("message");
        return text == null || text.isNull("content") ? "" : text.optString("content");
    }

    private static String parts(JSONArray parts) {
        var text = new StringBuilder();
        for (int i = 0; parts != null && i < parts.length(); i++) {
            JSONObject part = parts.optJSONObject(i);
            if (part != null && !part.optBoolean("thought")) text.append(part.optString("text"));
        }
        return text.toString();
    }

    static SpeechRequest speechRequest(JSONObject config, String text, List<SpeechExpression.Span> spans, JSONObject voices)
            throws Exception {
        return speechRequest(config, text, spans, voices, "");
    }

    static SpeechRequest speechRequest(JSONObject config, String text, List<SpeechExpression.Span> spans, JSONObject voices,
                                       String language) throws Exception {
        String provider = config.getString("provider"), model = config.getString("model");
        boolean mcp = FishMcpSpeech.PROVIDER.equals(provider);
        String voice = config.getString("voice");
        String voiceProvider = voiceProvider(provider);
        String selected = voices == null ? "" : voices.optString(voiceProvider).trim();
        if (!selected.isEmpty()) voice = selected;
        if (voice.isBlank() && !mcp) throw new B6Client.Failure(422, "voice_unavailable");
        String spoken = SpeechExpression.render(text, spans, voiceProvider, model);
        if (spoken.isEmpty()) throw new B6Client.Failure(422, "speech_text_unavailable");
        String providerLanguage = "";
        if (provider.equals("soniox") || mcp) {
            providerLanguage = switch (language) {
                case "", "zh-CN", "zh" -> "zh";
                case "ja", "en" -> language;
                default -> throw new B6Client.Failure(422, "speech_language_unsupported");
            };
        }
        return new SpeechRequest(provider, model, config.getString("address"), voice, spoken,
                config.getString("api_key"), providerLanguage);
    }

    static String voiceProvider(String provider) {
        return FishMcpSpeech.PROVIDER.equals(provider) ? "fish" : provider;
    }

    byte[] speech(SpeechRequest request, AgentHttp.Control control, long deadline, Runnable firstByte) throws Exception {
        if (FishMcpSpeech.PROVIDER.equals(request.provider()))
            return FishMcpSpeech.synthesize(context, request, control, deadline, firstByte);
        var headers = new JSONObject().put("Authorization", "Bearer " + request.key());
        if (request.provider().equals("fish")) headers.put("model", request.model());
        boolean returnsAudio = !request.provider().equals("qwen");
        byte[] bytes = fetchSpeech(request.address(), request.payload(), headers, control, deadline,
                returnsAudio ? firstByte : null);
        if (!request.provider().equals("qwen")) return bytes;
        JSONObject audio = CharacterCardFile.object(bytes).getJSONObject("output").getJSONObject("audio");
        if (!audio.optString("data").isEmpty()) {
            if (firstByte != null) firstByte.run();
            return android.util.Base64.decode(audio.getString("data"), 0);
        }
        return fetchSpeech(audio.getString("url"), null, new JSONObject(), control, deadline, firstByte);
    }

    static PcmResult streamPcm(SpeechRequest request, AgentHttp.Control control, long deadline, PcmSink sink)
            throws Exception {
        if (!"fish".equals(request.provider())) throw new B6Client.Failure(422, "speech_pcm_unsupported");
        long started = System.nanoTime();
        var headers = new JSONObject().put("Authorization", "Bearer " + request.key()).put("model", request.model());
        var payload = request.payload().put("format", "pcm").put("sample_rate", FISH_PCM.sampleRate());
        int remaining = speechTimeRemaining(deadline);
        var connection = open(request.address(), payload, headers, control, Math.min(4000, remaining),
                Math.min(PCM_IDLE_TIMEOUT_MS, remaining));
        try (var input = connection.getInputStream()) {
            String mediaType = connection.getContentType();
            String type = mediaType == null ? "" : mediaType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
            if (!List.of("audio/pcm", "audio/x-pcm", "audio/raw", "application/octet-stream").contains(type))
                throw new IOException("Unexpected PCM response content type: " + type);
            var result = readPcm(input, control, deadline, sink, started, type);
            long declaredBytes = connection.getContentLengthLong();
            if (declaredBytes >= 0 && declaredBytes != result.bytes()) throw new IOException("Incomplete PCM response.");
            return result;
        } catch (IOException error) {
            control.check();
            throw error;
        } finally {
            control.clear(connection);
            connection.disconnect();
        }
    }

    static PcmResult readPcm(InputStream input, AgentHttp.Control control, long deadline, PcmSink sink, long started,
                             String mediaType) throws Exception {
        byte[] buffer = new byte[8192];
        int pending = 0, chunks = 0;
        long bytes = 0, first = -1;
        while (true) {
            control.check();
            int count = input.read(buffer, pending, buffer.length - pending);
            control.check();
            if (chunks == 0) speechTimeRemaining(deadline);
            if (count == -1) break;
            pending += count;
            if (chunks == 0 && pending < 4) continue;
            int aligned = pending & ~1;
            if (aligned == 0) continue;
            if (bytes + aligned > MAX_SPEECH_BYTES) throw new IOException("Speech response too large.");
            if (chunks == 0) {
                if (buffer[0] == 'R' && buffer[1] == 'I' && buffer[2] == 'F' && buffer[3] == 'F')
                    throw new IOException("WAV container returned for a raw PCM request.");
                first = (System.nanoTime() - started) / 1_000_000L;
                sink.begin(FISH_PCM);
                control.check();
            }
            sink.chunk(buffer, aligned);
            bytes += aligned;
            chunks++;
            pending -= aligned;
            if (pending != 0) buffer[0] = buffer[aligned];
        }
        if (pending != 0 || chunks == 0) throw new IOException("Empty or incomplete PCM sample.");
        return new PcmResult(bytes, chunks, first, (System.nanoTime() - started) / 1_000_000L, mediaType);
    }

    private static int speechTimeRemaining(long deadline) throws B6Client.Failure {
        int remaining = deadline == 0 ? 90000 : (int) (deadline - android.os.SystemClock.elapsedRealtime());
        if (remaining <= 0) throw new B6Client.Failure(504, "provider_timeout");
        return remaining;
    }

    private static byte[] fetchSpeech(String address, JSONObject data, JSONObject headers, AgentHttp.Control control,
                                      long deadline, Runnable firstByte) throws Exception {
        int remaining = speechTimeRemaining(deadline);
        int connectTimeout = deadline == 0 ? 12000 : Math.min(4000, remaining);
        var connection = open(address, data, headers, control, connectTimeout, remaining);
        try (var input = connection.getInputStream()) {
            if (deadline == 0 && firstByte == null) return CharacterCardFile.read(input, MAX_SPEECH_BYTES);
            var output = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                control.check();
                if (deadline != 0 && android.os.SystemClock.elapsedRealtime() >= deadline)
                    throw new B6Client.Failure(504, "provider_timeout");
                if (output.size() == 0 && count > 0 && firstByte != null) firstByte.run();
                if (output.size() + count > MAX_SPEECH_BYTES) throw new IOException("Speech response too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        } finally {
            control.clear(connection);
            connection.disconnect();
        }
    }

    private static URI endpoint(String address, boolean allowChatHttp) throws B6Client.Failure {
        try {
            URI uri = URI.create(address);
            boolean local = BuildConfig.DEBUG && ("127.0.0.1".equals(uri.getHost()) || "10.0.2.2".equals(uri.getHost()));
            if (uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null &&
                    ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()) && (allowChatHttp || local))) return uri;
        } catch (IllegalArgumentException ignored) { }
        throw new B6Client.Failure(422, "provider_endpoint_invalid");
    }

    private static HttpURLConnection open(String address, JSONObject data, JSONObject headers, AgentHttp.Control control,
                                          int connectTimeout, int timeout) throws Exception {
        return open(endpoint(address, false), data, headers, control, connectTimeout, timeout);
    }

    private static HttpURLConnection open(URI address, JSONObject data, JSONObject headers, AgentHttp.Control control,
                                          int connectTimeout, int timeout) throws Exception {
        var connection = (HttpURLConnection) address.toURL().openConnection();
        try {
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(timeout);
            if (control != null) control.bind(connection);
            connection.setInstanceFollowRedirects(false);
            for (var keys = headers.keys(); keys.hasNext();) {
                String key = keys.next();
                connection.setRequestProperty(key, headers.getString(key));
            }
            if (data != null) {
                byte[] encoded = data.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(encoded.length);
                try (var output = connection.getOutputStream()) { output.write(encoded); }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300)
                throw new B6Client.Failure(status, status == 401 || status == 403 ? "provider_authentication_failed" : "服务商 HTTP " + status);
            return connection;
        } catch (java.net.SocketTimeoutException e) {
            if (control != null) control.clear(connection);
            connection.disconnect();
            throw new B6Client.Failure(504, "provider_timeout");
        } catch (Exception e) {
            if (control != null) control.clear(connection);
            connection.disconnect();
            throw e;
        }
    }
}

