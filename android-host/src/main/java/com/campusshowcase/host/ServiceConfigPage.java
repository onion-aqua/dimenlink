package com.campusshowcase.host;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class ServiceConfigPage extends SettingsSubpage {
    private record Provider(String id, String name, String address, String model) {}

    private static final List<Provider> LLM = List.of(
            new Provider("compatible", "OpenAI-compatible", "", ""),
            new Provider("openai", "OpenAI", "https://api.openai.com/v1", ""),
            new Provider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", ""),
            new Provider("qwen", "Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", ""),
            new Provider("gemini", "Google Gemini", "https://generativelanguage.googleapis.com", ""),
            new Provider("claude", "Anthropic Claude", "https://api.anthropic.com", ""));
    private static final List<Provider> TTS = List.of(
            new Provider("fish", "Fish Audio", "https://api.fish.audio/v1/tts", "s2.1-pro"),
            new Provider("qwen", "Qwen", "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation",
                    "qwen3-tts-flash"));
    private static final Provider OPENAI_SPEECH = new Provider("openai", "OpenAI-compatible",
            "https://api.openai.com/v1/audio/speech", "gpt-4o-mini-tts");
    private static final Provider SONIOX_SPEECH = new Provider("soniox", "Soniox",
            PhoneProviders.SONIOX_ADDRESS, PhoneProviders.SONIOX_MODEL);
    private static final Provider FISH_MCP = new Provider(FishMcpSpeech.PROVIDER, "Fish Audio MCP",
            FishMcpOAuth.ENDPOINT, FishMcpSpeech.DEFAULT_MODEL);

    private final Activity activity;
    private final GlassUi glass;
    private final B6Client api;
    private final boolean phone;
    private final boolean speech;
    private final String path;
    private final List<Provider> providers;
    private final TextView status;
    private final TextView feedback;
    private final TextView providerLabel;
    private final LinearLayout choices;
    private final LinearLayout slotsPanel;
    private final List<TextView> slotButtons = new ArrayList<>();
    private final List<TextView> routingTiers = new ArrayList<>();
    private LinearLayout routingPanel, routingChoices;
    private android.widget.CompoundButton routingEnabled, routingFallback;
    private TextView routingOverride, routingProbe, routingObservation;
    private TextView pcmProbe, pcmObservation;
    private LinearLayout fishMcpPanel, fishMcpModels;
    private TextView fishMcpStatus, fishMcpAccount, fishMcpModel;
    private JSONObject routingSettings;
    private JSONArray routingCapabilities;
    private boolean applyingRouting;
    private org.json.JSONArray slots;
    private int selectedSlot;
    private final List<View> controls = new ArrayList<>();
    private final EditText address;
    private final EditText model;
    private final EditText key;
    private final EditText voice;
    private final View test;
    private final View save;
    private final View read;
    private final View reset;
    private Provider selected;
    private boolean editable;
    private boolean custom;
    private boolean hasKey;
    private boolean busy;
    private boolean fishMcpConnected;
    private Provider savedProvider;
    private String savedAddress = "";

    ServiceConfigPage(Activity activity, GlassUi glass, B6Client api, boolean speech, Runnable back,
                      SharedPreferences preferences) {
        super(activity, glass, activity.getString(speech ? R.string.shell_speech_synthesis : R.string.shell_llm_settings), back);
        this.activity = activity;
        this.glass = glass;
        this.api = api;
        phone = api instanceof PhoneClient;
        this.speech = speech;
        path = "/v1/service-config/" + (speech ? "tts" : "llm");
        if (speech && phone) {
            providers = new ArrayList<>(TTS);
            providers.add(1, FISH_MCP);
            providers.add(SONIOX_SPEECH);
            providers.add(OPENAI_SPEECH);
        } else providers = speech ? TTS : LLM;
        selected = providers.get(0);

        status = caption(getContext().getString(R.string.shell_config_loading));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        slotsPanel = new LinearLayout(activity);
        slotsPanel.setOrientation(VERTICAL);
        body.addView(slotsPanel, new LinearLayout.LayoutParams(-1, -2));
        slotsPanel.setVisibility(GONE);
        for (int number = 1; number <= 3; number++) {
            int slot = number;
            slotButtons.add(button(slotsPanel, "", () -> chooseSlot(slot)));
        }
        if (phone && !speech) {
            createRouting();
            var canon = LiquidControls.toggle(activity, glass);
            styleToggle(canon, R.string.encounter_route_canon);
            canon.setChecked(preferences.getBoolean("canonKnowledgeRetrievalEnabled", false));
            canon.setOnCheckedChangeListener((button, checked) ->
                    preferences.edit().putBoolean("canonKnowledgeRetrievalEnabled", checked).apply());
            addSettingCard(body, canon);
            var opening = LiquidControls.toggle(activity, glass);
            styleToggle(opening, R.string.encounter_local_opening);
            opening.setChecked(preferences.getBoolean("openingPrefetchEnabled", false));
            opening.setOnCheckedChangeListener((button, checked) ->
                    preferences.edit().putBoolean("openingPrefetchEnabled", checked).apply());
            addSettingCard(body, opening);
            var expression = LiquidControls.toggle(activity, glass);
            styleToggle(expression, R.string.encounter_emotion_v2);
            expression.setChecked(preferences.getBoolean("emotionDirectorV2Enabled", false));
            expression.setOnCheckedChangeListener((button, checked) ->
                    preferences.edit().putBoolean("emotionDirectorV2Enabled", checked).apply());
            addSettingCard(body, expression);
            var group = LiquidControls.toggle(activity, glass);
            styleToggle(group, R.string.encounter_group_enabled);
            group.setChecked(preferences.getBoolean("multiActorEncounterEnabled", false));
            group.setOnCheckedChangeListener((button, checked) ->
                    preferences.edit().putBoolean("multiActorEncounterEnabled", checked).apply());
            addSettingCard(body, group);
            var projection = LiquidControls.toggle(activity, glass);
            styleToggle(projection, R.string.encounter_group_memory_enabled);
            projection.setChecked(preferences.getBoolean("participantMemoryProjectionEnabled", true));
            projection.setOnCheckedChangeListener((button, checked) ->
                    preferences.edit().putBoolean("participantMemoryProjectionEnabled", checked).apply());
            addSettingCard(body, projection);
        }
        if (speech) {
            var replies = LiquidControls.toggle(activity, glass);
            styleToggle(replies, R.string.shell_config_reply_speech);
            replies.setChecked(preferences.getBoolean("speech", true));
            replies.setOnCheckedChangeListener((button, checked) -> preferences.edit().putBoolean("speech", checked).apply());
            addSettingCard(body, replies);
            if (phone) addSpeechTransport(preferences);
        }
        caption(getContext().getString(R.string.shell_provider));
        providerLabel = button(providerName(selected) + "  ▾", this::toggleChoices);
        choices = new LinearLayout(activity);
        choices.setOrientation(VERTICAL);
        body.addView(choices);
        choices.setVisibility(GONE);
        for (Provider provider : providers) {
            button(choices, providerName(provider), () -> choose(provider));
        }
        if (speech && phone) addFishMcpSettings();
        address = field(speech ? getContext().getString(R.string.shell_config_speech_url) : getContext().getString(R.string.shell_config_api_url),
                speech ? getContext().getString(R.string.shell_config_speech_url_hint) : getContext().getString(R.string.shell_config_api_url_hint),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        model = field(getContext().getString(R.string.shell_model), getContext().getString(R.string.shell_model_id_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        voice = speech ? field(getContext().getString(R.string.shell_default_voice), getContext().getString(R.string.shell_config_voice_hint),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) : null;
        key = field(getContext().getString(R.string.shell_api_key), getContext().getString(R.string.shell_api_key_hint),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        feedback = caption("");
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (speech && phone) {
            pcmProbe = button(getContext().getString(R.string.shell_config_pcm_probe), () -> request("/pcm-test", new JSONObject()));
            pcmObservation = caption("");
            pcmObservation.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            pcmObservation.setVisibility(GONE);
        }
        test = button(speech ? getContext().getString(R.string.shell_config_test_speech) : getContext().getString(R.string.shell_config_test_model), () -> submit("/test"));
        save = button(getContext().getString(R.string.shell_config_save), () -> submit(""));
        reset = button(phone ? getContext().getString(R.string.shell_config_clear_local) : getContext().getString(R.string.shell_config_reset_server), () -> request("/reset", new JSONObject()));
        read = button(getContext().getString(R.string.shell_config_reload), () -> request("", null));
        controls.remove(read);
        applyDefaults();
        if (api != null) startLoading(R.string.shell_config_loading);
        request("", null);
    }

    private TextView caption(String title) {
        return caption(body, title);
    }

    private TextView caption(LinearLayout parent, String title) {
        var label = new TextView(activity);
        label.setText(title);
        label.setPadding(dp(14), dp(5), dp(14), dp(5));
        glass.text(label, 13, 0xff49645c);
        parent.addView(label, new LinearLayout.LayoutParams(-1, -2));
        return label;
    }

    private void createRouting() {
        button(getContext().getString(R.string.encounter_route_title), () -> {
            boolean opening = routingPanel.getVisibility() != VISIBLE;
            routingPanel.setVisibility(opening ? VISIBLE : GONE);
            if (opening) HostMotion.content(routingPanel);
        });
        routingPanel = new LinearLayout(activity);
        routingPanel.setOrientation(VERTICAL);
        routingPanel.setVisibility(GONE);
        body.addView(routingPanel, new LinearLayout.LayoutParams(-1, -2));
        routingEnabled = routingToggle(R.string.encounter_route_enable, "enabled");
        for (var tier : EncounterModelRouter.Tier.values())
            routingTiers.add(button(routingPanel, tier.name(), () -> routingOptions(tier)));
        routingOverride = button(routingPanel, "", () -> routingOptions(null));
        routingChoices = new LinearLayout(activity);
        routingChoices.setOrientation(VERTICAL);
        routingPanel.addView(routingChoices, new LinearLayout.LayoutParams(-1, -2));
        routingChoices.setVisibility(GONE);
        routingFallback = routingToggle(R.string.encounter_route_fallback, "fallbackCurrent");
        routingProbe = button(routingPanel, getContext().getString(R.string.encounter_route_probe),
                this::routingProbeOptions);
        routingObservation = caption(routingPanel, "");
        routingObservation.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private android.widget.CompoundButton routingToggle(int label, String key) {
        var toggle = LiquidControls.toggle(activity, glass);
        styleToggle(toggle, label);
        addSettingCard(routingPanel, toggle);
        controls.add(toggle);
        toggle.setOnCheckedChangeListener((button, checked) -> {
            if (!applyingRouting) updateRouting(key, checked);
        });
        return toggle;
    }

    private void addSpeechTransport(android.content.SharedPreferences preferences) {
        caption(getContext().getString(R.string.shell_config_pcm_enable));
        var formats = new LinearLayout(activity);
        formats.setOrientation(LinearLayout.VERTICAL);
        var current = SpeechTransportPolicy.mode(preferences.getBoolean(SpeechTransportPolicy.ADAPTIVE_ENABLED, false),
                preferences.getString(SpeechTransportPolicy.MODE, "AUTO"),
                preferences.getBoolean(EncounterPcmStream.ENABLED, false));
        var selector = button(transportLabel(current) + "  ▾", () ->
                formats.setVisibility(formats.getVisibility() == VISIBLE ? GONE : VISIBLE));
        body.addView(formats);
        formats.setVisibility(GONE);
        for (var mode : SpeechTransportPolicy.Mode.values()) {
            button(formats, transportLabel(mode), () -> {
                preferences.edit().putBoolean(SpeechTransportPolicy.ADAPTIVE_ENABLED, true)
                        .putString(SpeechTransportPolicy.MODE, mode.name()).apply();
                selector.setText(transportLabel(mode) + "  ▾");
                formats.setVisibility(GONE);
            });
        }
        caption(getContext().getString(R.string.shell_config_pcm_help));
        var predictive = LiquidControls.toggle(activity, glass);
        styleToggle(predictive, R.string.shell_config_pcm_predictive);
        predictive.setChecked(preferences.getBoolean(SpeechTransportPolicy.PREDICTIVE_ENABLED, false));
        predictive.setOnCheckedChangeListener((button, checked) ->
                preferences.edit().putBoolean(SpeechTransportPolicy.PREDICTIVE_ENABLED, checked).apply());
        addSettingCard(body, predictive);
    }

    private String transportLabel(SpeechTransportPolicy.Mode mode) {
        return switch (mode) {
            case AUTO -> getContext().getString(R.string.shell_config_pcm_auto);
            case WAV -> "WAV";
            case PCM_STREAM -> getContext().getString(R.string.shell_config_pcm_stream);
        };
    }

    private void styleToggle(android.widget.CompoundButton toggle, int label) {
        toggle.setText(label);
        styleSettingToggle(toggle);
    }

    private void routingOptions(EncounterModelRouter.Tier tier) {
        if (routingSettings == null || slots == null) return;
        hideKeyboard();
        clearRoutingOptions();
        if (tier == null) {
            routeOption(getContext().getString(R.string.encounter_route_auto), "override", "");
            routeOption(getContext().getString(R.string.encounter_route_current), "override", EncounterModelRouter.CURRENT);
            for (var option : EncounterModelRouter.Tier.values()) routeOption(option.name(), "override", option.name());
        } else {
            routeOption(getContext().getString(R.string.encounter_route_current), tier.key(), 0);
            for (int slot = 1; slot <= slots.length(); slot++) {
                if (!slots.optString(slot - 1).isEmpty()) routeOption(routingSlotLabel(slot), tier.key(), slot);
            }
        }
        routingChoices.setVisibility(VISIBLE);
        HostMotion.content(routingChoices);
    }

    private void routeOption(String label, String key, Object value) {
        button(routingChoices, label, () -> updateRouting(key, value));
    }

    private void routingProbeOptions() {
        if (slots == null) return;
        clearRoutingOptions();
        for (int slot = 1; slot <= slots.length(); slot++) {
            if (slots.optString(slot - 1).isEmpty()) continue;
            int tested = slot;
            button(routingChoices, routingSlotLabel(tested), () -> {
                clearRoutingOptions();
                request("/beat-test", new JSONObject(), tested);
            });
        }
        routingChoices.setVisibility(VISIBLE);
        HostMotion.content(routingChoices);
    }

    private void clearRoutingOptions() {
        for (int i = 0; i < routingChoices.getChildCount(); i++) {
            var panel = (android.widget.FrameLayout) routingChoices.getChildAt(i);
            controls.remove(panel.getChildAt(0));
        }
        routingChoices.removeAllViews();
        routingChoices.setVisibility(GONE);
    }

    private void updateRouting(String key, Object value) {
        if (routingSettings == null) return;
        clearRoutingOptions();
        try {
            var draft = new JSONObject(routingSettings.toString()).put(key, value);
            request("/routing", draft);
        } catch (org.json.JSONException invalid) {
            showFeedback(getContext().getString(R.string.shell_config_form_error));
        }
    }

    private String routingSlotLabel(int slot) {
        String name = slots.optString(slot - 1);
        JSONObject observed = routingCapabilities == null ? null : routingCapabilities.optJSONObject(slot - 1);
        boolean verified = observed != null && observed.optBoolean("beatV1") && observed.optBoolean("streaming")
                && observed.optJSONArray("languages") != null && observed.optJSONArray("languages").length() > 0;
        return getContext().getString(R.string.shell_slot_title, slot, name) + " · "
                + getContext().getString(verified ? R.string.encounter_route_verified : R.string.encounter_route_unverified);
    }

    private void applyRouting(JSONObject config) {
        if (routingPanel == null) return;
        routingSettings = config.optJSONObject(EncounterModelRouter.SETTINGS);
        if (routingSettings == null) return;
        routingCapabilities = config.optJSONArray("encounterModelCapabilities");
        applyingRouting = true;
        routingEnabled.setChecked(routingSettings.optBoolean("enabled"));
        routingFallback.setChecked(routingSettings.optBoolean("fallbackCurrent"));
        applyingRouting = false;
        for (var tier : EncounterModelRouter.Tier.values()) {
            int slot = routingSettings.optInt(tier.key());
            String label = slot > 0 && slots != null ? routingSlotLabel(slot)
                    : getContext().getString(R.string.encounter_route_current);
            routingTiers.get(tier.ordinal()).setText(tier.name() + " · " + label);
        }
        String override = routingSettings.optString("override");
        String mode = override.isEmpty() ? getContext().getString(R.string.encounter_route_auto)
                : EncounterModelRouter.CURRENT.equals(override) ? getContext().getString(R.string.encounter_route_current) : override;
        routingOverride.setText(getContext().getString(R.string.encounter_route_override, mode));
        int observedSlot = config.optInt("selected_slot");
        if (observedSlot > 0 && slots != null && !slots.optString(observedSlot - 1).isEmpty())
            routingObservation.setText(routingSlotLabel(observedSlot));
        else routingObservation.setText(R.string.encounter_route_slot_required);
    }

    private TextView button(String title, Runnable action) {
        return button(body, title, action);
    }

    private TextView button(LinearLayout parent, String title, Runnable action) {
        var button = new TextView(activity);
        button.setText(title);
        button.setGravity(Gravity.CENTER_VERTICAL);
        button.setPadding(dp(16), dp(8), dp(16), dp(8));
        button.setMinHeight(AppTheme.touchSize(activity));
        glass.text(button, 15, 0xff163b35);
        addSettingCard(parent, button);
        button.setOnClickListener(view -> action.run());
        HostMotion.press(button);
        controls.add(button);
        return button;
    }

    private EditText field(String title, String hint, int type) {
        TextView label = caption(title);
        var input = new EditText(activity);
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setTag(label);
        input.setInputType(type);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setMinHeight(dp(48));
        GlassInput.style(input, glass);
        input.setPadding(dp(14), dp(8), dp(14), dp(8));
        glass.text(input, 15, 0xff163b35);
        input.setHintTextColor(glass.ink(0xff596f65));
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        body.addView(input, slot);
        controls.add(input);
        return input;
    }

    private void toggleChoices() {
        hideKeyboard();
        boolean opening = choices.getVisibility() != VISIBLE;
        choices.setVisibility(opening ? VISIBLE : GONE);
        providerLabel.setText(providerName(selected) + (opening ? "  ▴" : "  ▾"));
        if (opening) HostMotion.content(choices);
    }

    private void choose(Provider provider) {
        if (selected != provider) {
            selected = provider;
            applyDefaults();
            showFeedback("");
        }
        toggleChoices();
    }

    private void applyDefaults() {
        address.setText(selected.address);
        model.setText(selected.model);
        key.setText("");
        if (voice != null) voice.setText("");
        refreshKeyHint();
        if (fishMcpModels != null) fishMcpModels.setVisibility(GONE);
        updateFishMcpControls();
    }

    private void addFishMcpSettings() {
        fishMcpPanel = new LinearLayout(activity);
        fishMcpPanel.setOrientation(VERTICAL);
        fishMcpPanel.setVisibility(GONE);
        body.addView(fishMcpPanel);
        fishMcpStatus = caption(fishMcpPanel, "");
        fishMcpStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        fishMcpAccount = button(fishMcpPanel, "", this::changeFishMcpAccount);
        fishMcpModel = button(fishMcpPanel, "", () -> {
            hideKeyboard();
            fishMcpModels.setVisibility(fishMcpModels.getVisibility() == VISIBLE ? GONE : VISIBLE);
            updateFishMcpControls();
        });
        fishMcpModels = new LinearLayout(activity);
        fishMcpModels.setOrientation(VERTICAL);
        fishMcpModels.setVisibility(GONE);
        fishMcpPanel.addView(fishMcpModels);
        for (String option : FishMcpSpeech.MODELS) {
            button(fishMcpModels, fishMcpModelName(option), () -> {
                model.setText(option);
                fishMcpModels.setVisibility(GONE);
                updateFishMcpControls();
            });
        }
    }

    private String fishMcpModelName(String model) {
        return FishMcpSpeech.SERVICE_DEFAULT.equals(model) ? getContext().getString(R.string.shell_fish_mcp_default_model) : model;
    }

    private void updateFishMcpControls() {
        if (fishMcpPanel == null) return;
        boolean mcp = selected == FISH_MCP;
        fishMcpPanel.setVisibility(mcp ? VISIBLE : GONE);
        for (EditText field : List.of(address, model, key)) {
            int visibility = mcp ? GONE : VISIBLE;
            field.setVisibility(visibility);
            ((View) field.getTag()).setVisibility(visibility);
        }
        voice.setHint(mcp ? R.string.shell_fish_mcp_voice_hint : R.string.shell_config_voice_hint);
        fishMcpStatus.setText(fishMcpConnected ? R.string.shell_fish_mcp_connected : R.string.shell_fish_mcp_account_help);
        fishMcpAccount.setText(fishMcpConnected ? R.string.shell_fish_mcp_disconnect : R.string.shell_fish_mcp_connect);
        fishMcpModel.setText(getContext().getString(R.string.shell_model) + " · " + fishMcpModelName(model.getText().toString())
                + (fishMcpModels.getVisibility() == VISIBLE ? "  ▴" : "  ▾"));
        test.setEnabled(editable && !busy && (!mcp || fishMcpConnected));
        save.setEnabled(editable && !busy && (!mcp || fishMcpConnected));
        if (pcmProbe != null) {
            int visibility = "fish".equals(selected.id) && savedProvider == selected ? VISIBLE : GONE;
            ((View) pcmProbe.getParent()).setVisibility(visibility);
            pcmObservation.setVisibility(visibility);
        }
    }

    void refreshFishMcpAccount() {
        if (selected != FISH_MCP) return;
        new Thread(() -> {
            boolean connected;
            try { connected = FishMcpOAuth.connected(getContext()); }
            catch (Exception unavailable) { connected = false; }
            boolean authorized = connected;
            activity.runOnUiThread(() -> {
                if (!isAttachedToWindow() || busy) return;
                fishMcpConnected = authorized;
                updateFishMcpControls();
            });
        }, "fish-mcp-status").start();
    }

    private void changeFishMcpAccount() {
        hideKeyboard();
        boolean disconnect = fishMcpConnected;
        setBusy(true);
        showFeedback(disconnect ? "" : getContext().getString(R.string.shell_fish_mcp_opening));
        new Thread(() -> {
            Uri url = null;
            try {
                if (disconnect) FishMcpOAuth.disconnect(getContext());
                else url = FishMcpOAuth.begin(getContext());
            } catch (Exception failure) {
                activity.runOnUiThread(() -> finishFishMcpAccountChange(null, true));
                return;
            }
            Uri authorization = url;
            activity.runOnUiThread(() -> finishFishMcpAccountChange(authorization, false));
        }, "fish-mcp-account").start();
    }

    private void finishFishMcpAccountChange(Uri authorization, boolean failed) {
        if (!isAttachedToWindow() || activity.isDestroyed()) return;
        setBusy(false);
        if (failed) {
            showFeedback(getContext().getString(R.string.shell_fish_mcp_auth_failed));
            return;
        }
        fishMcpConnected = false;
        updateFishMcpControls();
        showFeedback("");
        if (authorization == null) return;
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, authorization).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (android.content.ActivityNotFoundException unavailable) {
            showFeedback(getContext().getString(R.string.shell_fish_mcp_browser_required));
        }
    }

    private void refreshKeyHint() {
        key.setHint(hasKey && selected == savedProvider && savedAddress.contentEquals(address.getText())
                ? getContext().getString(R.string.shell_config_key_saved)
                : selected.id.equals("compatible") ? getContext().getString(R.string.shell_config_key_optional) : getContext().getString(R.string.shell_api_key_hint));
    }

    private void submit(String endpoint) {
        var draft = new JSONObject();
        try {
            if (selected != FISH_MCP && (!required(address) || !required(model) || voice != null && !required(voice))) return;
            draft.put("provider", selected.id);
            draft.put("address", address.getText().toString().trim());
            draft.put("model", model.getText().toString().trim());
            draft.put("api_key", key.getText().toString().trim());
            if (voice != null) draft.put("voice", voice.getText().toString().trim());
        } catch (org.json.JSONException invalid) {
            showFeedback(getContext().getString(R.string.shell_config_form_error));
            return;
        }
        request(endpoint, draft);
    }

    private boolean required(EditText input) {
        if (!input.getText().toString().trim().isEmpty()) return true;
        input.setError(getContext().getString(R.string.shell_required_field));
        input.requestFocus();
        return false;
    }

    private void request(String endpoint, JSONObject payload) {
        request(endpoint, payload, selectedSlot);
    }

    private void chooseSlot(int slot) {
        if (slot == selectedSlot || slots == null) return;
        if (slots.optString(slot - 1).isEmpty()) request("", null, slot);
        else request("/activate", new JSONObject(), slot);
    }

    private void request(String endpoint, JSONObject payload, int slot) {
        hideKeyboard();
        setBusy(true);
        if (api == null) {
            status.setText(getContext().getString(R.string.shell_config_save_access));
            setBusy(false);
            return;
        }
        boolean beatProbe = endpoint.equals("/beat-test");
        boolean speechProbe = endpoint.equals("/pcm-test");
        boolean routingUpdate = endpoint.equals("/routing");
        boolean probing = endpoint.equals("/test");
        if (beatProbe) routingObservation.setText(R.string.shell_config_probing);
        showFeedback(probing || beatProbe || speechProbe ? getContext().getString(R.string.shell_config_probing)
                : payload == null ? "" : getContext().getString(R.string.shell_saving));
        new Thread(() -> {
            try {
                JSONObject result = api.json(path + endpoint + (slot == 0 ? "" : "?slot=" + slot),
                        payload, probing || beatProbe || speechProbe ? 50000 : 16000);
                activity.runOnUiThread(() -> {
                    if (!isAttachedToWindow() || activity.isDestroyed()) return;
                    if (beatProbe || routingUpdate) {
                        applyRouting(result);
                        showFeedback(beatProbe ? "" : getContext().getString(R.string.shell_config_saved));
                    } else if (probing) {
                        showFeedback(voice == null ? getContext().getString(R.string.shell_connection_success) + "\n" + result.optString("text")
                                : getContext().getString(R.string.shell_config_synthesis_ok, result.optInt("duration_ms")));
                    } else if (speechProbe) {
                        pcmObservation.setText(R.string.shell_config_pcm_verified);
                        showFeedback(getContext().getString(R.string.shell_config_pcm_probe_ok,
                                result.optLong("first_pcm_ms"), result.optLong("complete_ms")));
                    } else {
                        apply(result);
                        showFeedback(payload == null ? "" : endpoint.equals("/reset")
                                ? phone ? getContext().getString(R.string.shell_config_cleared) : getContext().getString(R.string.shell_config_server_reset) : getContext().getString(R.string.shell_config_saved));
                    }
                    setBusy(false);
                    finishLoading();
                });
            } catch (Exception failure) {
                activity.runOnUiThread(() -> {
                    if (!isAttachedToWindow() || activity.isDestroyed()) return;
                    if (payload == null) status.setText(getContext().getString(R.string.shell_config_load_failed));
                    showFeedback(problem(failure, phone));
                    if (beatProbe) routingObservation.setText(problem(failure, phone));
                    if (routingUpdate && routingSettings != null) {
                        applyingRouting = true;
                        routingEnabled.setChecked(routingSettings.optBoolean("enabled"));
                        routingFallback.setChecked(routingSettings.optBoolean("fallbackCurrent"));
                        applyingRouting = false;
                    }
                    setBusy(false);
                    finishLoading();
                    refreshFishMcpAccount();
                });
            }
        }, "service-config").start();
    }

    private void apply(JSONObject config) {
        editable = config.optBoolean("editable");
        slots = config.optJSONArray("slots");
        selectedSlot = config.optInt("selected_slot");
        applyRouting(config);
        slotsPanel.setVisibility(slots != null && editable ? VISIBLE : GONE);
        for (int i = 0; slots != null && i < slotButtons.size(); i++) {
            String name = slots.optString(i);
            String label = getContext().getString(R.string.shell_slot_title, i + 1,
                    name.isEmpty() ? getContext().getString(R.string.shell_slot_empty) : name);
            if (i + 1 == config.optInt("active_slot") && !name.isEmpty())
                label += " · " + getContext().getString(R.string.shell_slot_active);
            slotButtons.get(i).setText(label);
            slotButtons.get(i).setSelected(i + 1 == selectedSlot);
        }
        custom = config.optString("source").equals("custom");
        hasKey = config.optBoolean("has_key");
        fishMcpConnected = config.optBoolean("fish_mcp_connected");
        selected = providers.get(0);
        if (custom) {
            for (Provider option : providers) {
                if (option.id.equals(config.optString("provider"))) selected = option;
            }
        }
        savedProvider = custom ? selected : null;
        savedAddress = config.optString("address");
        if (pcmProbe != null) {
            boolean fish = custom && "fish".equals(config.optString("provider"));
            ((View) pcmProbe.getParent()).setVisibility(fish ? VISIBLE : GONE);
            pcmObservation.setVisibility(fish ? VISIBLE : GONE);
            pcmObservation.setText(config.optBoolean("pcm_verified") ? R.string.shell_config_pcm_verified
                    : R.string.shell_config_pcm_unverified);
        }
        providerLabel.setText(providerName(selected) + "  ▾");
        choices.setVisibility(GONE);
        applyDefaults();
        if (custom) {
            address.setText(savedAddress);
            model.setText(config.optString("model"));
            if (voice != null) voice.setText(config.optString("voice"));
            refreshKeyHint();
        }
        updateFishMcpControls();
        status.setText(phone ? custom ? getContext().getString(R.string.shell_config_phone_saved) : getContext().getString(R.string.shell_config_phone_help)
                : !editable ? getContext().getString(R.string.shell_config_server_managed)
                : custom ? getContext().getString(R.string.shell_config_custom)
                : config.optString("source").equals("mock") ? getContext().getString(R.string.shell_config_mock) : getContext().getString(R.string.shell_config_server_default));
    }

    private void setBusy(boolean busy) {
        this.busy = busy;
        for (View control : controls) control.setEnabled(!busy && editable);
        read.setEnabled(!busy);
        if (routingProbe != null) {
            boolean canTest = false;
            for (int i = 0; slots != null && i < slots.length(); i++) canTest |= !slots.optString(i).isEmpty();
            routingProbe.setEnabled(!busy && editable && canTest);
        }
        View resetPanel = (View) reset.getParent();
        resetPanel.setVisibility(custom && editable ? VISIBLE : GONE);
        updateFishMcpControls();
    }

    private void showFeedback(String text) {
        feedback.setText(text);
        feedback.setVisibility(text.isEmpty() ? GONE : VISIBLE);
        if (!text.isEmpty() && feedback.isLaidOut()) HostMotion.content(feedback);
    }

    private String providerName(Provider provider) {
        if (provider.id.equals("qwen")) return getContext().getString(R.string.shell_qwen);
        if (provider.id.equals("compatible") || provider == OPENAI_SPEECH) {
            return getContext().getString(R.string.shell_openai_compatible);
        }
        return provider.name;
    }

    private String problem(Exception failure, boolean phone) {
        if (!(failure instanceof B6Client.Failure error))
            return phone ? getContext().getString(R.string.shell_config_provider_connect_failed) : getContext().getString(R.string.shell_config_server_connect_failed);
        if (error.code.equals("fish_mcp_sign_in_required")) return getContext().getString(R.string.shell_fish_mcp_account_help);
        if (error.code.equals("fish_mcp_model_unsupported")) return getContext().getString(R.string.shell_fish_mcp_model_unsupported);
        if (error.code.equals("fish_mcp_tool_unavailable")) return getContext().getString(R.string.shell_fish_mcp_tool_unavailable);
        if (phone && (error.status == 404 || error.status == 401 || error.status == 403))
            return error.status == 404 ? getContext().getString(R.string.shell_config_not_found) : getContext().getString(R.string.shell_config_key_rejected);
        if (error.status == 401) return getContext().getString(R.string.shell_config_token_invalid);
        if (error.status == 404) return getContext().getString(R.string.shell_config_server_unsupported);
        return switch (error.code) {
            case "provider_endpoint_invalid" -> getContext().getString(phone && !speech
                    ? R.string.shell_config_chat_endpoint_invalid : R.string.shell_config_endpoint_invalid);
            case "provider_api_key_invalid", "provider_api_key_missing" -> getContext().getString(R.string.shell_config_key_check);
            case "provider_authentication_failed", "provider_auth_failed" -> getContext().getString(R.string.shell_config_key_rejected);
            case "provider_timeout" -> getContext().getString(R.string.shell_config_timeout);
            case "invalid_speech_config" -> getContext().getString(R.string.shell_config_speech_invalid);
            case "service_config_managed" -> getContext().getString(R.string.shell_config_managed_on_server);
            default -> getContext().getString(R.string.shell_operation_failed_code, error.code);
        };
    }

    private void hideKeyboard() {
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0);
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
