package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Consumer;
import org.json.JSONObject;

final class EncounterControls extends FrameLayout {
    private final GlassUi glass;
    private final Consumer<JSONObject> send;
    private final LinearLayout content, composer;
    private final GridLayout choices;
    private final FrameLayout panel;
    private final TextView status;
    private final EditText input;
    private final View stop, retry;
    private String encounter = "", character = "", state = "Idle";
    private boolean landscape, near, panelVisible, hasState;
    private int choiceHeight;
    private final int ink, tint;

    EncounterControls(Context context, GlassUi glass, Consumer<JSONObject> send) {
        super(context);
        this.glass = glass;
        this.send = send;
        ink = glass.dark ? 0xfff2f8f5 : 0xff183b37;
        tint = glass.dark ? 0x66121212 : 0x99fafafa;
        setFocusableInTouchMode(true);
        panel = glass.panel(24, tint);
        panel.setClickable(true);
        var slot = new LayoutParams(-1, -2, Gravity.BOTTOM);
        slot.setMargins(dp(14), 0, dp(14), dp(14));
        addView(panel, slot);
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(10), dp(8), dp(10), dp(8));
        panel.addView(content, new LayoutParams(-1, -2));

        var header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(header);
        status = label(14);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        retry = button(context.getString(R.string.encounter_retry), () -> action("encounterRetry", "", ""));
        stop = button(context.getString(R.string.encounter_end), this::end);
        stop.setVisibility(GONE);
        var retrySlot = new LinearLayout.LayoutParams(-2, dp(48));
        retrySlot.setMarginStart(dp(8));
        header.addView(retry, retrySlot);
        choices = new GridLayout(context);
        choices.setColumnCount(1);
        var choiceScroll = new ScrollView(context) {
            @Override protected void onMeasure(int width, int height) {
                if (landscape) height = MeasureSpec.makeMeasureSpec(choiceHeight, MeasureSpec.AT_MOST);
                super.onMeasure(width, height);
            }
        };
        choiceScroll.addView(choices, new ScrollView.LayoutParams(-1, -2));
        content.addView(choiceScroll, new LinearLayout.LayoutParams(-1, -2));
        composer = new LinearLayout(context);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        var composeSlot = new LinearLayout.LayoutParams(-1, -2);
        composeSlot.topMargin = dp(8);
        content.addView(composer, composeSlot);
        input = new EditText(context);
        glass.text(input, 16, ink);
        input.setHint(R.string.encounter_hint);
        input.setHintTextColor(glass.dark ? 0xffb7ccca : 0xff4c6661);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setBackground(glass.inputDrawable(input, tint, GlassUi.PILL));
        input.setPaddingRelative(dp(16), 0, dp(16), 0);
        input.setMinHeight(dp(48));
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEND) return false;
            submit(input.getText().toString());
            return true;
        });
        composer.addView(input, new LinearLayout.LayoutParams(0, dp(48), 1));
        var submit = button(context.getString(R.string.encounter_send), () -> submit(input.getText().toString()));
        var sendSlot = new LinearLayout.LayoutParams(-2, dp(48));
        sendSlot.setMarginStart(dp(8));
        composer.addView(submit, sendSlot);
        panel.setAlpha(0f);
        setVisibility(GONE);
    }

    FrameLayout replyPanel() { return panel; }

    View endButton() { return stop; }

    void setNear(boolean near) {
        this.near = near;
        updatePanelVisibility();
    }

    boolean isNear() { return near; }
    boolean replyPanelVisible() { return panelVisible; }

    private void updatePanelVisibility() {
        boolean show = hasState && switch (state) {
            case "Idle" -> near;
            case "Playing", "Generating" -> false;
            default -> true;
        };
        if (show == panelVisible) return;
        panelVisible = show;
        panel.animate().cancel();
        if (show) {
            setVisibility(VISIBLE);
            panel.setVisibility(VISIBLE);
        }
        panel.setImportantForAccessibility(show ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        panel.animate().alpha(show ? 1f : 0f).setDuration(show ? 200 : 160).withEndAction(() -> {
            if (!panelVisible) {
                panel.setVisibility(GONE);
                setVisibility(GONE);
            }
        }).start();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return panelVisible && super.dispatchTouchEvent(event);
    }

    void setLandscape(boolean landscape) {
        if (this.landscape == landscape) return;
        this.landscape = landscape;
        var buttons = new ArrayList<View>(choices.getChildCount());
        for (int i = 0; i < choices.getChildCount(); i++)
            buttons.add(choices.getChildAt(i));
        // Detach children before shrinking the grid so their old column indices are cleared.
        choices.removeAllViews();
        choices.setColumnCount(landscape ? 2 : 1);
        for (View button : buttons) addChoice(button);
    }

    @Override protected void onMeasure(int width, int height) {
        int available = MeasureSpec.getSize(height) - getPaddingTop() - getPaddingBottom();
        choiceHeight = Math.max(dp(56), Math.round(available * .36f));
        super.onMeasure(width, height);
    }

    void receive(JSONObject packet) {
        hasState = true;
        String next = packet.optString("state");
        if (!next.equals(state) && !"WaitingForPlayer".equals(next)) hideKeyboard();
        state = next;
        encounter = packet.optString("encounterId");
        character = packet.optString("characterId");
        boolean idle = "Idle".equals(state);
        boolean rosterChanging = packet.optBoolean("rosterChanging");
        boolean waiting = "WaitingForPlayer".equals(state) && !rosterChanging;
        if (rosterChanging) hideKeyboard();
        stop.setVisibility(idle ? GONE : VISIBLE);
        stop.setEnabled(!"Ending".equals(state));
        retry.setVisibility("Failed".equals(state) ? VISIBLE : GONE);
        composer.setVisibility(waiting ? VISIBLE : GONE);
        choices.removeAllViews();
        if (idle) {
            var actors = packet.optJSONArray("actors");
            boolean present = actors != null && actors.length() > 0;
            status.setText(present ? R.string.encounter_present : R.string.encounter_empty);
            int activity = packet.optInt("activityLabel");
            if (activity != 0) status.setText(activity);
            if ("actor_unavailable".equals(packet.optString("reason"))) status.setText(R.string.encounter_actor_failed);
            if ("appointment_unavailable".equals(packet.optString("reason"))) status.setText(R.string.encounter_appointment_unavailable);
            boolean selecting = packet.optBoolean("selecting");
            String appointment = packet.optString("appointmentId");
            if (!appointment.isEmpty() && !selecting) {
                var join = button(getContext().getString(R.string.encounter_appointment_action, packet.optString("appointmentTitle")),
                        () -> send.accept(WorldEncounter.object("version", 1, "type", "encounterAppointment", "appointmentId", appointment)));
                addChoice(join);
            }
            if (actors != null) for (int i = 0; i < actors.length(); i++) {
                var actor = actors.optJSONObject(i);
                if (actor == null) continue;
                String id = actor.optString("characterId");
                boolean selected = id.equals(packet.optString("characterId"));
                boolean available = actor.optBoolean("available");
                boolean presentable = actor.optBoolean("presentable");
                int availability = !presentable ? R.string.encounter_actor_unavailable
                        : !available ? R.string.encounter_actor_busy
                        : selected ? packet.optBoolean("canJoinActivity") ? R.string.world_sim_join : R.string.encounter_talk
                        : R.string.encounter_actor_select;
                var pick = button(getContext().getString(R.string.encounter_actor_action, name(id),
                        getContext().getString(availability)), () -> action(selected ? "encounterTalk" : "encounterChoose", id, ""));
                pick.setEnabled(!selecting && presentable && (!selected || available));
                addChoice(pick);
            }
        } else {
            status.setText(switch (state) {
                case "Preparing" -> R.string.encounter_preparing;
                case "Generating", "Playing" -> R.string.encounter_playing;
                case "WaitingForPlayer" -> rosterChanging ? R.string.encounter_roster_updating : switch (packet.optString("reason")) {
                    case "playback_failed" -> R.string.encounter_playback_failed;
                    case "roster_failed" -> R.string.encounter_roster_failed;
                    default -> R.string.encounter_reply;
                };
                case "Failed" -> R.string.encounter_generation_failed;
                default -> R.string.encounter_ending;
            });
            var replies = packet.optJSONArray("quickReplies");
            if (waiting && replies != null) for (int i = 0; i < replies.length(); i++) {
                String reply = replies.optString(i);
                if (!reply.isBlank()) addChoice(button(reply, () -> submit(reply)));
            }
            String partner = packet.optString("partnerId");
            if (waiting && !partner.isEmpty()) {
                int actionLabel = packet.optBoolean("partnerPresent")
                        ? R.string.encounter_partner_depart : R.string.encounter_partner_return;
                addChoice(button(getContext().getString(actionLabel, name(partner)),
                        () -> action("encounterTogglePartner", partner, "")));
            }
        }
        updatePanelVisibility();
    }

    boolean active() { return !encounter.isEmpty(); }

    void end() { action("encounterStop", "", ""); }

    private void submit(String value) {
        value = value.strip();
        if (!"WaitingForPlayer".equals(state) || value.isEmpty()) return;
        state = "Submitting";
        hideKeyboard();
        input.setText("");
        action("encounterSubmit", "", value);
    }

    private void action(String type, String actor, String text) {
        send.accept(WorldEncounter.object("version", 1, "type", type, "encounterId", encounter,
                "characterId", actor, "text", text, "inputId", UUID.randomUUID().toString()));
    }

    private void hideKeyboard() {
        if (!input.hasFocus()) return;
        var keyboard = getContext().getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(input.getWindowToken(), 0);
        input.clearFocus();
    }

    private String name(String id) {
        int localized = WorldScenes.characterLabel(id);
        if (localized != 0) return getContext().getString(localized);
        var contact = ModelContacts.find(id);
        return contact == null ? id : contact.name;
    }

    private TextView label(int size) {
        var label = new TextView(getContext());
        glass.text(label, size, ink);
        return label;
    }

    private View button(String text, Runnable click) {
        var view = glass.control(tint);
        view.setMinimumWidth(dp(48));
        view.setFocusable(true);
        view.setContentDescription(text);
        var label = label(14);
        label.setGravity(Gravity.CENTER);
        label.setText(text);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label.setPaddingRelative(dp(16), 0, dp(16), 0);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.addView(label, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));
        if (glass.experimentalGlass()) GlassPress.attach(view);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private void addChoice(View button) {
        choices.addView(button, choiceSlot(choices.getChildCount()));
    }

    private GridLayout.LayoutParams choiceSlot(int index) {
        var slot = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, 1f));
        slot.width = 0;
        slot.height = AppTheme.touchSize(getContext());
        slot.topMargin = dp(8);
        if (landscape && (index & 1) == 0) slot.setMarginEnd(dp(8));
        slot.setGravity(Gravity.FILL_HORIZONTAL);
        return slot;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
