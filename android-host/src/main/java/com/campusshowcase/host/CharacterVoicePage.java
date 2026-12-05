package com.campusshowcase.host;

import android.app.Activity;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import org.json.JSONObject;

final class CharacterVoicePage extends SettingsSubpage {
    interface Apply { void save(String provider, String voice) throws Exception; }

    static String path(String character) { return "/v1/speech/characters/" + Uri.encode(character) + "/voice"; }

    static JSONObject profiles(JSONObject extensions) throws Exception {
        var profiles = new JSONObject();
        JSONObject own = extensions == null ? null : extensions.optJSONObject(CharacterCardFile.NAMESPACE);
        if (own == null) return profiles;
        JSONObject previous = own.optJSONObject("voice_profile_reference");
        if (previous != null && !previous.optString("provider").isEmpty() && !previous.optString("voice_id").isEmpty())
            profiles.put(previous.getString("provider"), previous.getString("voice_id"));
        JSONObject values = own.optJSONObject("voice_profiles");
        if (values != null) for (var keys = values.keys(); keys.hasNext();) {
            String key = keys.next();
            if (values.opt(key) instanceof String id) profiles.put(key, id);
        }
        return profiles;
    }

    static void writeProfiles(JSONObject data, JSONObject profiles) throws Exception {
        JSONObject extensions = object(data, "extensions");
        JSONObject own = object(extensions, CharacterCardFile.NAMESPACE);
        if (own.optJSONObject("voice_profile_reference") != null) own.remove("voice_profile_reference");
        if (profiles.length() == 0) own.remove("voice_profiles");
        else own.put("voice_profiles", profiles);
    }

    private static JSONObject object(JSONObject parent, String key) throws Exception {
        JSONObject child = parent.optJSONObject(key);
        if (child != null) return child;
        child = new JSONObject();
        parent.put(key, child);
        return child;
    }

    CharacterVoicePage(Activity activity, GlassUi glass, B6Client client, String character, String name,
                       JSONObject draft, Runnable back, Apply apply) {
        super(activity, glass, activity.getString(R.string.shell_voice_settings), back);
        caption(glass, name);
        TextView status = caption(glass, activity.getString(R.string.shell_voice_loading));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        if (client == null) {
            status.setText(activity.getString(R.string.shell_connect_services));
            return;
        }
        request(activity, status, () -> {
            if (apply == null) return client.json(path(character), null);
            JSONObject config = client.json("/v1/service-config/tts", null);
            return new JSONObject().put("provider", config.optString("provider"))
                    .put("default_voice", config.optString("voice")).put("voices", profiles(draft.optJSONObject("extensions")));
        }, config -> {
            String provider = config.optString("provider");
            String voiceProvider = PhoneProviders.voiceProvider(provider);
            if (provider.isEmpty()) {
                status.setText(activity.getString(R.string.shell_voice_provider_required));
                return;
            }
            String providerName = switch (provider) {
                case "fish" -> "Fish Audio";
                case FishMcpSpeech.PROVIDER -> "Fish Audio MCP";
                case "soniox" -> "Soniox";
                case "qwen" -> activity.getString(R.string.shell_qwen);
                case "openai" -> activity.getString(R.string.shell_openai_compatible);
                default -> provider;
            };
            String defaultVoice = config.optString("default_voice");
            status.setText(activity.getString(R.string.shell_voice_provider_format, providerName)
                    + (defaultVoice.isEmpty() ? "" : "\n" + activity.getString(R.string.shell_voice_default_format, defaultVoice)));
            String label = switch (voiceProvider) {
                case "fish" -> activity.getString(R.string.shell_voice_reference_id);
                case "qwen" -> activity.getString(R.string.shell_voice_qwen_voice);
                default -> activity.getString(R.string.shell_voice_id);
            };
            var title = caption(glass, label);
            var field = new EditText(activity);
            field.setId(generateViewId());
            title.setLabelFor(field.getId());
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            field.setSingleLine();
            field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});
            field.setHint(activity.getString(R.string.shell_voice_empty_default));
            GlassInput.style(field, glass);
            glass.text(field, 15, 0xff163b35);
            int inset = Math.round(14 * getResources().getDisplayMetrics().density);
            field.setPaddingRelative(inset, inset / 2, inset, inset / 2);
            field.setMinHeight(AppTheme.touchSize(activity));
            JSONObject profiles = config.optJSONObject("voices");
            if (profiles != null) field.setText(profiles.optString(voiceProvider));
            body.addView(field, -1, -2);
            TextView message = caption(glass, "");
            action(apply == null ? activity.getString(R.string.shell_voice_save) : activity.getString(R.string.shell_apply_to_card), () -> {
                if (!field.isEnabled()) return;
                String voice = field.getText().toString().trim();
                activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(), 0);
                if (apply != null) {
                    try { apply.save(voiceProvider, voice); }
                    catch (Exception error) { message.setText(activity.getString(R.string.shell_voice_save_failed)); }
                    return;
                }
                field.setEnabled(false);
                message.setText(activity.getString(R.string.shell_saving));
                request(activity, message, () -> client.json(path(character),
                        new JSONObject().put("provider", provider).put("voice", voice)), saved -> {
                    try {
                        if (draft != null) writeProfiles(draft, saved.getJSONObject("voices"));
                        message.setText(voice.isEmpty() ? activity.getString(R.string.shell_voice_using_default) : activity.getString(R.string.shell_voice_saved));
                    } catch (Exception error) { message.setText(activity.getString(R.string.shell_voice_reopen_card)); }
                    field.setEnabled(true);
                }, () -> field.setEnabled(true));
            });
            message.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            setFocusableInTouchMode(true);
            requestFocus();
        }, () -> {});
    }

    private TextView caption(GlassUi glass, String text) {
        var label = new TextView(getContext());
        label.setText(text);
        glass.text(label, 13, 0xff49645c);
        int inset = Math.round(10 * getResources().getDisplayMetrics().density);
        label.setPadding(inset, inset / 2, inset, inset / 2);
        body.addView(label, -1, -2);
        return label;
    }

    private void request(Activity activity, TextView status, java.util.concurrent.Callable<JSONObject> action,
                         java.util.function.Consumer<JSONObject> result, Runnable failed) {
        new Thread(() -> {
            try {
                JSONObject data = action.call();
                activity.runOnUiThread(() -> { if (isAttachedToWindow()) result.accept(data); });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!isAttachedToWindow()) return;
                    status.setText(error instanceof B6Client.Failure failure && failure.code.equals("tts_provider_changed")
                            ? activity.getString(R.string.shell_voice_provider_changed)
                            : activity.getString(R.string.shell_voice_settings_failed));
                    failed.run();
                });
            }
        }, "character-voice").start();
    }
}

