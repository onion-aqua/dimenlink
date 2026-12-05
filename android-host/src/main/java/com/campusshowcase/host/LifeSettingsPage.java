package com.campusshowcase.host;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

final class LifeSettingsPage extends SettingsSubpage {
    private static final int TEXT = 0xff163b35, DETAIL = 0xff49645c;
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private final Activity activity;
    private final CharacterLife life;
    private final GlassUi glass;
    private final TextView feedback;
    private final Consumer<String> openRole;
    private String room = "";

    LifeSettingsPage(Activity activity, GlassUi glass, ProactiveContact contact, String owner,
                     Runnable back, Consumer<String> openRole) {
        super(activity, glass, owner.isEmpty() ? activity.getString(R.string.life_title) : ModelContacts.find(owner).name, back);
        this.activity = activity;
        this.glass = glass;
        this.openRole = openRole;
        life = contact.life;
        feedback = label(body, text(R.string.life_mode), false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(life.phoneMode() ? View.GONE : View.VISIBLE);
        if (owner.isEmpty()) global(contact.world);
        else role(owner, contact);
        setFocusableInTouchMode(true);
        requestFocus();
    }

    private void global(LivingWorld world) {
        label(R.string.world_sim_heading, true);
        simulationToggle(R.string.world_sim_enabled, WorldSimulationEngine.ENABLED, true);
        simulationToggle(R.string.world_sim_offline, WorldSimulationEngine.OFFLINE, true);
        simulationToggle(R.string.world_sim_routine, WorldSimulationEngine.ACTIVITIES, true);
        simulationToggle(R.string.world_sim_social, WorldSimulationEngine.SOCIAL, true);
        simulationToggle(R.string.world_sim_relationships, NpcRelationshipGraph.V2_ENABLED, true);
        simulationToggle(R.string.world_sim_memory, WorldSimulationEngine.PERSONAL_MEMORY, true);
        simulationToggle(R.string.world_sim_transfer, WorldSimulationEngine.TRANSFER, false);
        simulationToggle(R.string.world_sim_timeline, WorldSimulationEngine.TIMELINE, true);
        simulationToggle(R.string.world_sim_paid, AutonomousNarrative.ENABLED, false);
        simulationToggle(R.string.narrative_enabled, NarrativeDirector.ENABLED, true);
        simulationToggle(R.string.narrative_planning, NarrativePlan.ENABLED, false);
        label(R.string.world_sim_frequency, true);
        var socialLimit = number(R.string.world_sim_social_limit,
                life.host.getInt(WorldSimulationEngine.SOCIAL_DAILY_LIMIT, 2));
        action(text(R.string.life_save), () -> {
            try {
                life.host.edit().putInt(WorldSimulationEngine.SOCIAL_DAILY_LIMIT, value(socialLimit, 0, 4)).apply();
                LifeJob.schedule(activity, true);
                saved();
            } catch (IllegalArgumentException error) { status(R.string.life_invalid); }
        });
        label(R.string.life_background, true);
        toggle(R.string.life_enable, life.enabled(), enabled -> {
            life.settings.edit().putBoolean("enabled", enabled).apply();
            LifeJob.schedule(activity, enabled);
        }).setEnabled(life.phoneMode());
        toggle(R.string.life_world_contact_enable, life.worldContactEnabled(), enabled -> {
            life.host.edit().putBoolean(CharacterLife.WORLD_CONTACT_ENABLED, enabled).apply();
            LifeJob.schedule(activity, true);
        }).setEnabled(life.phoneMode());
        toggle(R.string.life_event_durability_enable, life.eventDurabilityEnabled(), enabled -> {
            life.host.edit().putBoolean(CharacterLife.EVENT_DURABILITY_ENABLED, enabled).apply();
            LifeJob.schedule(activity, true);
        }).setEnabled(life.phoneMode());
        toggle(R.string.life_no_contact_enable, life.noContactEnabled(), enabled -> {
            life.host.edit().putBoolean(CharacterLife.NO_CONTACT_ENABLED, enabled).apply();
            LifeJob.schedule(activity, true);
        }).setEnabled(life.phoneMode());
        toggle(R.string.life_appointment_enable, world.appointmentEnabled(), enabled -> {
            life.host.edit().putBoolean(LivingWorld.APPOINTMENT_ENABLED, enabled).apply();
            LifeJob.schedule(activity, true);
        });
        toggle(R.string.life_proposal_enable, world.appointmentProposalEnabled(), enabled ->
                life.host.edit().putBoolean(LivingWorld.APPOINTMENT_PROPOSAL_ENABLED, enabled).apply());
        toggle(R.string.life_multi_appointment_enable, world.multiAppointmentEnabled(), enabled ->
                life.host.edit().putBoolean(LivingWorld.MULTI_APPOINTMENT_ENABLED, enabled).apply());
        action(text(R.string.life_notifications), () -> {
            if (Build.VERSION.SDK_INT >= 33
                    && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, AppointmentNotifications.PERMISSION);
            else if (!activity.getSystemService(NotificationManager.class).areNotificationsEnabled())
                activity.startActivity(new android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
            else status(R.string.life_notifications_on);
        });
        if (Build.VERSION.SDK_INT >= 31) action(text(R.string.life_exact_appointments), () -> {
            if (activity.getSystemService(android.app.AlarmManager.class).canScheduleExactAlarms()) {
                status(R.string.life_exact_appointments_on);
            } else {
                activity.startActivity(new android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        android.net.Uri.fromParts("package", activity.getPackageName(), null)));
            }
        });
        label(R.string.life_limits, true);
        var cap = number(R.string.life_daily, life.daily());
        var gap = number(R.string.life_gap, life.gap());
        label(R.string.life_quiet, true);
        var start = time(R.string.life_event_start, life.quietStart());
        var end = time(R.string.life_event_end, life.quietEnd());
        action(text(R.string.life_save), () -> {
            try {
                life.settings.edit().putInt("daily", value(cap, 1, 12)).putInt("gap", value(gap, 15, 1440))
                        .putString("quiet_start", start.getText().toString())
                        .putString("quiet_end", end.getText().toString()).apply();
                saved();
            } catch (IllegalArgumentException | java.time.DateTimeException error) { status(R.string.life_invalid); }
        });
        label(R.string.life_roles, true);
        for (var person : ModelContacts.ALL) action(person.name, () -> openRole.accept(person.id));
        action(ModelContacts.ROBIN.name, () -> openRole.accept(ModelContacts.ROBIN.id));
    }

    private void simulationToggle(int title, String key, boolean defaultValue) {
        boolean current = NpcRelationshipGraph.V2_ENABLED.equals(key)
                ? NpcRelationshipGraph.enabled(life.host) : life.host.getBoolean(key, defaultValue);
        toggle(title, current, enabled -> {
            life.host.edit().putBoolean(key, enabled).apply();
            LifeJob.schedule(activity, true);
        });
    }

    private void role(String owner, ProactiveContact contact) {
        try { room = contact.activeRoom(owner); }
        catch (Exception error) { status(R.string.life_history_error); }
        toggle(R.string.life_role_enable, life.roleEnabled(owner), enabled -> {
            life.settings.edit().putBoolean("role:" + owner, enabled).apply();
            refreshSchedule(owner, scheduleLabel);
            LifeJob.schedule(activity, enabled);
        });
        scheduleLabel = label(R.string.life_schedule, false);
        label(R.string.life_limits, true);
        var cap = number(R.string.life_daily, life.roleDaily(owner));
        var gap = number(R.string.life_gap, life.roleGap(owner));
        label(R.string.life_event_timezone, true);
        var zone = field(body, R.string.life_event_timezone, life.savedZone(owner), InputType.TYPE_CLASS_TEXT);
        zone.setHint(life.zone(owner).getId());
        action(text(R.string.life_save), () -> {
            try {
                String name = value(zone);
                if (!name.isEmpty()) ZoneId.of(name);
                life.settings.edit().putInt("daily:" + owner, value(cap, 1, 12)).putInt("gap:" + owner, value(gap, 15, 1440))
                        .putString("zone:" + owner, name).apply();
                refreshSchedule(owner, scheduleLabel);
                saved();
            } catch (IllegalArgumentException | java.time.DateTimeException error) { status(R.string.life_invalid); }
        });
        refreshSchedule(owner, scheduleLabel);

        label(R.string.life_recent, true);
        try {
            var records = contact.recent(owner);
            if (records.length() == 0) label(R.string.life_empty, false);
            for (int i = 0; i < records.length(); i++) {
                var record = records.getJSONObject(i);
                String timeLabel = DATE_TIME.format(Instant.parse(record.getString("updated_at")).atZone(life.zone(owner)));
                int state = switch (record.optString("status")) {
                    case "SENT", "DELIVERED" -> R.string.life_sent;
                    case "COMMITTED" -> R.string.life_message_saved;
                    case "FAILED" -> R.string.life_failed;
                    case "SKIPPED", "SUPPRESSED" -> R.string.life_skipped;
                    case "CANCELLED", "EXPIRED" -> R.string.life_cancelled;
                    default -> R.string.life_pending;
                };
                label(body, timeLabel + " · " + record.optString("activity") + " · " + text(state), false);
            }
        } catch (Exception error) { label(R.string.life_history_error, false); }
    }

    private TextView scheduleLabel;

    private void refreshSchedule(String id, TextView label) {
        if (label == null) return;
        var now = Instant.now();
        var zone = life.zone(id);
        var list = life.rules(id, room);
        var current = LifeSchedule.current(id, list, zone, now);
        var upcoming = LifeSchedule.next(id, list, zone, now);
        String present = current.isEmpty() ? text(R.string.life_idle) : current.get(0).rule().activity();
        label.setText(activity.getString(R.string.life_current, present)
                + "\n" + (!life.allows(id) || upcoming == null ? text(R.string.life_no_window)
                : activity.getString(R.string.life_next, DATE_TIME.format(upcoming.starts()), zone.getId())));
    }

    private View toggle(int title, boolean enabled, Consumer<Boolean> change) {
        var button = LiquidControls.toggle(activity, glass);
        button.setText(text(title));
        styleSettingToggle(button);
        button.setChecked(enabled);
        button.setOnCheckedChangeListener((view, value) -> change.accept(value));
        addSettingCard(body, button);
        return button;
    }

    private TextView label(int id, boolean heading) { return label(body, text(id), heading); }
    private TextView label(LinearLayout parent, String value, boolean heading) {
        var text = new TextView(activity);
        text.setText(value);
        text.setPadding(dp(12), dp(heading ? 13 : 7), dp(12), dp(7));
        glass.text(text, heading ? 15 : 13, heading ? TEXT : DETAIL);
        if (heading) text.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        parent.addView(text, new LayoutParams(-1, -2));
        return text;
    }

    private LinearLayout settingRow(int id) {
        var line = new LinearLayout(activity);
        line.setPadding(dp(14), 0, dp(14), 0);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(AppTheme.touchSize(activity));
        var title = new TextView(activity);
        title.setText(id);
        glass.text(title, 15, TEXT);
        line.addView(title, new LayoutParams(0, -2, 1));
        addSettingCard(body, line);
        return line;
    }

    private EditText number(int id, int initial) {
        return field(settingRow(id), id, String.valueOf(initial), InputType.TYPE_CLASS_NUMBER);
    }

    private EditText field(LinearLayout parent, int id, String value, int type) {
        var input = new EditText(activity);
        input.setSingleLine(true);
        input.setInputType(type);
        input.setText(value);
        input.setContentDescription(text(id));
        input.setPadding(dp(7), dp(6), dp(3), dp(6));
        input.setMinHeight(AppTheme.touchSize(activity));
        input.setBackground(null);
        input.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        glass.text(input, 15, TEXT);
        boolean numeric = type == InputType.TYPE_CLASS_NUMBER;
        if (numeric) parent.addView(input, new LayoutParams(dp(68), -2));
        else {
            input.setPadding(dp(14), dp(6), dp(14), dp(6));
            input.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            addSettingCard(parent, input);
        }
        return input;
    }

    private TextView time(int id, LocalTime initial) {
        var line = settingRow(id);
        var value = new TextView(activity);
        value.setText(initial.toString());
        glass.text(value, 15, TEXT);
        line.addView(value);
        line.setFocusable(true);
        line.setOnClickListener(view -> {
            LocalTime current = LocalTime.parse(value.getText());
            new android.app.TimePickerDialog(activity, (picker, hours, minutes) ->
                    value.setText(LocalTime.of(hours, minutes).toString()),
                    current.getHour(), current.getMinute(), true).show();
        });
        HostMotion.press(line);
        return value;
    }

    private static String value(EditText field) { return field.getText().toString().trim(); }
    private static int value(EditText field, int min, int max) {
        int value = Integer.parseInt(value(field));
        if (value < min || value > max) throw new IllegalArgumentException();
        return value;
    }

    private void saved() {
        status(R.string.life_saved);
        LifeJob.schedule(activity, true);
    }

    private void status(int id) {
        feedback.setText(id);
        feedback.setVisibility(View.VISIBLE);
        feedback.requestRectangleOnScreen(new android.graphics.Rect(0, 0, feedback.getWidth(), feedback.getHeight()));
    }
    private String text(int id) { return activity.getString(id); }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
}
