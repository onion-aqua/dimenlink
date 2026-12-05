package com.campusshowcase.host;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.concurrent.Callable;
import java.util.function.Consumer;

final class AttentionPage extends SecondaryPage {
    interface Apply { void save(DialogueAttention config) throws Exception; }

    private final Activity activity;
    private final GlassUi glass;
    private final TextView status;
    private final String path;
    private RadioGroup modes, positions;
    private EditText note, depth, frequency;
    private LinearLayout options;
    private boolean busy;

    AttentionPage(Activity activity, GlassUi glass, Runnable back, DialogueAttention card, Apply apply) {
        super(activity, glass, activity.getString(R.string.shell_attention_title), back);
        this.activity = activity;
        this.glass = glass;
        path = "";
        status = status();
        form(card);
        button(getContext().getString(R.string.shell_apply_to_card), true, () -> {
            try { apply.save(configuration()); }
            catch (Exception error) { status.setText(getContext().getString(R.string.shell_attention_apply_failed)); }
        });
    }

    AttentionPage(Activity activity, GlassUi glass, Runnable back, B6Client client,
                  String room, String name, String draft) {
        super(activity, glass, activity.getString(R.string.shell_attention_title), back);
        this.activity = activity;
        this.glass = glass;
        path = "/v1/branches/" + android.net.Uri.encode(room) + "/attention";
        label(body, name);
        status = status();
        Runnable load = () -> run(getContext().getString(R.string.shell_loading), () -> client.json(path, null), saved -> {
            body.removeViews(2, body.getChildCount() - 2);
            form(DialogueAttention.read(saved));
            EditText sample = field(body, getContext().getString(R.string.shell_attention_sample_message), draft, true, 12000);
            TextView preview = new TextView(activity);
            button(getContext().getString(R.string.shell_attention_preview), false, () -> {
                DialogueAttention config = configuration();
                String message = sample.getText().toString();
                dismissKeyboard();
                run(getContext().getString(R.string.shell_attention_previewing), () -> client.json(path + "/preview",
                        PhoneClient.object("text", message, "config", config.json(true))), result -> showPreview(preview, result));
            });
            styleLabel(preview);
            preview.setVisibility(GONE);
            preview.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(preview, -1, -2);
            button(getContext().getString(R.string.shell_attention_save_chat), true, () -> {
                DialogueAttention config = configuration();
                dismissKeyboard();
                run(getContext().getString(R.string.shell_saving), () -> client.json(path, config.json(true)), ignored -> status.setText(getContext().getString(R.string.shell_saved)));
            });
        });
        button(getContext().getString(R.string.shell_reload), false, load);
        post(load);
    }

    private void form(DialogueAttention config) {
        boolean branch = !path.isEmpty();
        if (branch) {
            modes = choices(body, getContext().getString(R.string.shell_attention_this_chat), new String[]{getContext().getString(R.string.shell_attention_inherit), getContext().getString(R.string.shell_attention_override), getContext().getString(R.string.shell_off)},
                    switch (config.mode()) {
                        case DialogueAttention.OVERRIDE -> 1;
                        case DialogueAttention.OFF -> 2;
                        default -> 0;
                    });
        }
        options = new LinearLayout(activity);
        options.setOrientation(VERTICAL);
        body.addView(options, -1, -2);
        note = field(options, getContext().getString(R.string.shell_attention_text), config.text(), true, 3000);
        positions = choices(options, getContext().getString(R.string.shell_attention_position), new String[]{getContext().getString(R.string.shell_attention_near_turn), getContext().getString(R.string.shell_attention_after_card)},
                DialogueAttention.AFTER.equals(config.position()) ? 1 : 0);
        depth = field(options, getContext().getString(R.string.shell_attention_depth), Integer.toString(config.depth()), false, 9);
        frequency = field(options, getContext().getString(R.string.shell_attention_frequency), Integer.toString(config.frequency()), false, 9);
        positions.setOnCheckedChangeListener((group, id) -> updateDepth());
        updateDepth();
        if (branch) {
            modes.setOnCheckedChangeListener((group, id) -> updateMode());
            updateMode();
        }
    }

    private void updateMode() {
        options.setVisibility(choice(modes) == 1 ? VISIBLE : GONE);
    }

    private void updateDepth() {
        ((View) depth.getParent()).setVisibility(choice(positions) == 0 ? VISIBLE : GONE);
    }

    private DialogueAttention configuration() {
        String mode = modes == null ? DialogueAttention.INHERIT : switch (choice(modes)) {
            case 1 -> DialogueAttention.OVERRIDE;
            case 2 -> DialogueAttention.OFF;
            default -> DialogueAttention.INHERIT;
        };
        return new DialogueAttention(mode, note.getText().toString().trim(),
                choice(positions) == 0 ? DialogueAttention.NEAR : DialogueAttention.AFTER,
                number(depth, 0), number(frequency, 1));
    }

    private static int number(EditText field, int fallback) {
        String value = field.getText().toString().trim();
        return value.isEmpty() ? fallback : Integer.parseInt(value);
    }

    private void showPreview(TextView output, JSONObject preview) {
        String text = preview.optString("text");
        long round = preview.optLong("round");
        output.setVisibility(VISIBLE);
        if (text.isEmpty()) {
            output.setText(getContext().getString(R.string.shell_attention_no_notes, round));
        } else {
            String location = DialogueAttention.AFTER.equals(preview.optString("position"))
                    ? getContext().getString(R.string.shell_attention_after_card) : getContext().getString(R.string.shell_attention_preview_depth, preview.optInt("depth"));
            output.setText(getContext().getString(R.string.shell_attention_turn, round) + " · " + location + "\n" + text);
        }
        output.post(() -> output.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, output.getWidth(), output.getHeight()), false));
    }

    private RadioGroup choices(LinearLayout parent, String title, String[] values, int selected) {
        label(parent, title);
        var group = new RadioGroup(activity);
        group.setOrientation(VERTICAL);
        var box = glass.control(0x9adceae6);
        box.addView(group, -1, -2);
        parent.addView(box, -1, -2);
        for (String value : values) {
            var option = new RadioButton(activity);
            option.setId(View.generateViewId());
            option.setText(value);
            option.setMinHeight(AppTheme.touchSize(activity));
            option.setButtonTintList(ColorStateList.valueOf(glass.ink(0xff217d5e)));
            glass.text(option, 15, 0xff163b35);
            group.addView(option, -1, -2);
        }
        group.check(group.getChildAt(selected).getId());
        return group;
    }

    private static int choice(RadioGroup group) {
        return group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId()));
    }

    private EditText field(LinearLayout parent, String title, String value, boolean multiline, int limit) {
        var column = new LinearLayout(activity);
        column.setOrientation(VERTICAL);
        parent.addView(column, -1, -2);
        TextView name = label(column, title);
        var field = new EditText(activity);
        field.setId(View.generateViewId());
        name.setLabelFor(field.getId());
        field.setInputType(multiline ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                : InputType.TYPE_CLASS_NUMBER);
        if (multiline) field.setMinLines(2);
        field.setMinHeight(AppTheme.touchSize(activity));
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        field.setText(value);
        GlassInput.style(field, glass);
        glass.text(field, 16, 0xff163b35);
        column.addView(field, -1, -2);
        return field;
    }

    private TextView label(LinearLayout parent, String text) {
        var label = new TextView(activity);
        styleLabel(label);
        label.setText(text);
        parent.addView(label, -1, -2);
        return label;
    }

    private void styleLabel(TextView label) {
        glass.text(label, 14, 0xff49645c);
        int padding = Math.round(8 * getResources().getDisplayMetrics().density);
        label.setPadding(padding, padding, padding, padding);
    }

    private void button(String title, boolean primary, Runnable action) {
        var button = glass.control(primary ? 0xb5abd8c7 : 0xa2ffffff);
        var text = new TextView(activity);
        text.setText(title);
        text.setGravity(android.view.Gravity.CENTER);
        glass.text(text, 16, 0xff163b35);
        button.addView(text, new FrameLayout.LayoutParams(-1, -1));
        button.setFocusable(true);
        button.setContentDescription(title);
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.setOnClickListener(v -> action.run());
        var placement = new LinearLayout.LayoutParams(-1, AppTheme.touchSize(activity));
        placement.topMargin = Math.round(8 * getResources().getDisplayMetrics().density);
        body.addView(button, placement);
    }

    private TextView status() {
        var label = label(body, "");
        label.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        return label;
    }

    private void dismissKeyboard() {
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0);
        setFocusableInTouchMode(true);
        requestFocus();
    }

    private void run(String pending, Callable<JSONObject> call, Consumer<JSONObject> success) {
        if (busy) return;
        busy = true;
        status.setText(pending);
        new Thread(() -> {
            try {
                JSONObject result = call.call();
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (!isAttachedToWindow()) return;
                    status.setText("");
                    success.accept(result);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (isAttachedToWindow()) status.setText(getContext().getString(R.string.shell_operation_failed));
                });
            }
        }, "dialogue-attention").start();
    }
}
