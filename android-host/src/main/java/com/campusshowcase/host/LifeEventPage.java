package com.campusshowcase.host;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;

final class LifeEventPage extends SecondaryPage {
    interface BookNarrative {
        void book(String scene, java.time.Instant start, java.time.Instant end) throws Exception;
    }
    record NarrativeBooking(String title, String scene, java.time.Instant start, java.time.Instant end, boolean reconfirm,
                            BookNarrative confirm) {}
    private static final int INK = 0xff163b35, MUTED = 0xff49645c;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final java.util.concurrent.ExecutorService BOOKINGS = Executors.newSingleThreadExecutor();
    private final Activity activity;
    private final GlassUi glass;
    private final CharacterLife life;
    private final WorldScope worldScope;
    private final ProactiveContact contact;
    private final String owner;
    private final String room;
    private final WorldAppointments.Appointment proposal;
    private final String appointmentId;
    private final NarrativeBooking narrative;
    private final ZoneId zone;
    private final Consumer<LocalDate> saved;
    private final TextView feedback, startValue, endValue, dateValue, placeValue, zoneValue;
    private final android.widget.CompoundButton fullDay;
    private final EditText name;
    private final View submit;
    private LocalDate date;
    private LocalTime start, end;
    private boolean allDay;
    private boolean saving;
    private BooleanSupplier checkpointBoundary = () -> true;
    private String sceneId = "";

    LifeEventPage(Activity activity, GlassUi glass, ProactiveContact contact, String owner,
                  LocalDate selected, Runnable back, Consumer<LocalDate> saved,
                  String appointmentId, WorldAppointments.Appointment proposal) {
        this(activity, glass, contact, owner, selected, back, saved, appointmentId, proposal, null);
    }

    LifeEventPage(Activity activity, GlassUi glass, ProactiveContact contact, String owner,
                  LocalDate selected, Runnable back, Consumer<LocalDate> saved,
                  String appointmentId, WorldAppointments.Appointment proposal, NarrativeBooking narrative) {
        super(activity, glass, "", back);
        this.activity = activity;
        this.glass = glass;
        this.saved = saved;
        this.contact = contact;
        this.owner = owner;
        this.proposal = proposal;
        this.appointmentId = appointmentId;
        this.narrative = narrative;
        life = contact.life;
        worldScope = WorldScope.capture(activity);
        zone = life.zone(owner);
        String branch = "";
        JSONObject existing = null;
        LifeSchedule.Rule previous = null;
        WorldAppointments.Appointment appointment = null;
        try {
            branch = contact.activeRoom(owner);
            appointment = proposal != null ? proposal : appointmentId.isEmpty() ? null
                    : contact.appointments(owner).stream().filter(item -> appointmentId.equals(item.id())).findFirst().orElse(null);
            var record = new JSONObject(life.customEvent(worldScope.worldId(), branch, "{}"));
            if (narrative == null && !branch.isEmpty() && branch.equals(record.optString("branch"))) {
                previous = LifeSchedule.Rule.from(record);
                existing = record;
            }
        } catch (Exception error) {
            android.util.Log.w("CharacterLife", "Could not read calendar event", error);
        }
        room = branch;
        boolean editing = previous != null || appointment != null;
        date = previous != null ? previous.singleDate() : selected == null ? LocalDate.now(zone) : selected;
        allDay = previous != null && previous.allDay();
        start = previous != null && !allDay ? previous.start() : LocalTime.of(18, 0);
        end = previous != null && !allDay ? previous.end() : start.plusHours(2);
        if (appointment != null) {
            sceneId = appointment.scene();
            date = appointment.start().atZone(contact.world.timezone()).toLocalDate();
            start = appointment.start().atZone(contact.world.timezone()).toLocalTime();
            end = appointment.end().atZone(contact.world.timezone()).toLocalTime();
            allDay = false;
        }
        if (narrative != null) {
            sceneId = narrative.scene();
            var worldZone = contact.world.timezone();
            date = narrative.start() == null ? contact.world.now().atZone(worldZone).toLocalDate().plusDays(1)
                    : narrative.start().atZone(worldZone).toLocalDate();
            start = narrative.start() == null ? LocalTime.of(16, 30) : narrative.start().atZone(worldZone).toLocalTime();
            end = narrative.end() == null ? start.plusMinutes(30) : narrative.end().atZone(worldZone).toLocalTime();
            allDay = false;
        }

        removeViewAt(0);
        var header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(button(R.string.life_event_cancel, back));
        var title = label(activity.getString(editing ? R.string.life_event_edit : R.string.life_event_new), 19, INK, true);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LayoutParams(0, -2, 1));
        submit = button(R.string.life_event_done, this::save);
        header.addView(submit);
        addView(header, 0, new LayoutParams(-1, -2));

        var identity = section();
        name = new EditText(activity);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setSingleLine(true);
        name.setHint(R.string.life_event_name);
        name.setContentDescription(activity.getString(R.string.life_event_name));
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        name.setBackground(null);
        name.setPadding(dp(15), dp(9), dp(15), dp(7));
        name.setMinHeight(dp(70));
        glass.text(name, 21, INK);
        name.setHintTextColor(glass.ink(MUTED));
        if (narrative != null) {
            name.setText(narrative.title());
            name.setEnabled(false);
        } else if (appointment != null) name.setText(appointment.title());
        else if (existing != null) name.setText(existing.optString("activity"));
        identity.addView(name, new LayoutParams(-1, -2));
        boolean appointmentEnabled = contact.world.appointmentEnabled();
        if (appointmentEnabled) divider(identity);
        placeValue = info(identity, activity.getString(R.string.life_appointment_place), "");
        View placeRow = (View) placeValue.getParent();
        if (!appointmentEnabled) placeRow.setVisibility(GONE);
        if (narrative == null || narrative.reconfirm()) {
            placeRow.setFocusable(true);
            placeRow.setOnClickListener(view -> selectPlace(view));
            HostMotion.press(placeRow);
        }

        var time = section();
        fullDay = LiquidControls.toggle(activity, glass);
        fullDay.setText(R.string.life_calendar_all_day);
        fullDay.setPadding(dp(15), 0, dp(14), 0);
        fullDay.setMinHeight(AppTheme.touchSize(activity));
        glass.text(fullDay, 15, INK);
        fullDay.setChecked(allDay);
        time.addView(fullDay, new LayoutParams(-1, -2));
        divider(time);
        var periods = new LinearLayout(activity);
        periods.setBaselineAligned(false);
        time.addView(periods, new LayoutParams(-1, -2));
        startValue = timeChoice(periods, R.string.life_event_start, () -> pickTime(true));
        endValue = timeChoice(periods, R.string.life_event_end, () -> pickTime(false));
        divider(time);
        dateValue = info(time, activity.getString(R.string.life_event_day), "");
        var dateRow = (View) dateValue.getParent();
        dateRow.setFocusable(true);
        dateRow.setOnClickListener(view -> new DatePickerDialog(activity, (picker, year, month, day) -> {
            date = LocalDate.of(year, month + 1, day);
            update();
        }, date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth()).show());
        HostMotion.press(dateRow);
        divider(time);
        zoneValue = info(time, activity.getString(R.string.life_event_timezone), zone.getId());
        info(section(), activity.getString(R.string.life_event_repeat), activity.getString(R.string.life_event_once));
        if (editing && proposal == null && narrative == null) action(activity.getString(R.string.life_event_remove), () -> {
            try {
                if (!worldScope.current(activity)) return;
                if (!appointmentId.isEmpty()) contact.cancelAppointment(owner, room, appointmentId);
                else life.saveCustomEvent(worldScope.worldId(), room, null);
                finish();
            } catch (Exception error) {
                showError();
            }
        });
        feedback = label("", 14, MUTED, false);
        feedback.setPadding(dp(13), dp(8), dp(13), dp(6));
        feedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(feedback);
        feedback.setVisibility(room.isEmpty() ? VISIBLE : GONE);
        if (room.isEmpty()) feedback.setText(R.string.life_needs_branch);
        fullDay.setOnCheckedChangeListener((view, value) -> {
            allDay = value;
            update();
        });
        name.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            public void onTextChanged(CharSequence value, int start, int before, int count) { update(); }
            public void afterTextChanged(Editable value) {}
        });
        update();
        setFocusableInTouchMode(true);
        requestFocus();
    }

    private void update() {
        boolean valid = !room.isEmpty() && !name.getText().toString().isBlank() && (allDay || !start.equals(end))
                && ((narrative == null && proposal == null && appointmentId.isEmpty()) || !sceneId.isEmpty());
        submit.setEnabled(valid && !saving);
        submit.setAlpha(valid && !saving ? 1f : .48f);
        startValue.setText(allDay ? activity.getString(R.string.life_calendar_all_day) : CLOCK.format(start));
        var until = allDay ? "" : CLOCK.format(end);
        if (!allDay && end.isBefore(start)) until = activity.getString(R.string.life_event_next_day, until);
        endValue.setText(until);
        ((View) startValue.getParent()).setEnabled(!allDay);
        ((View) endValue.getParent()).setEnabled(!allDay);
        dateValue.setText(date.toString());
        var place = contact.world.scene(sceneId);
        placeValue.setText(place == null ? activity.getString(R.string.life_appointment_contact_only) : place.displayName());
        zoneValue.setText((sceneId.isEmpty() ? zone : contact.world.timezone()).getId());
        fullDay.setEnabled(sceneId.isEmpty());
    }

    private void selectPlace(View anchor) {
        var places = contact.world.appointmentScenes();
        var menu = new android.widget.PopupMenu(activity, anchor);
        if (narrative == null && proposal == null && appointmentId.isEmpty())
            menu.getMenu().add(0, 0, 0, R.string.life_appointment_contact_only);
        for (int i = 0; i < places.size(); i++) menu.getMenu().add(0, i + 1, i + 1, places.get(i).displayName());
        menu.setOnMenuItemClickListener(item -> {
            sceneId = item.getItemId() == 0 ? "" : places.get(item.getItemId() - 1).sceneId();
            if (!sceneId.isEmpty()) fullDay.setChecked(false);
            update();
            return true;
        });
        menu.show();
    }

    private void pickTime(boolean first) {
        LocalTime value = first ? start : end;
        new TimePickerDialog(activity, (picker, hour, minute) -> {
            if (first) start = LocalTime.of(hour, minute);
            else end = LocalTime.of(hour, minute);
            update();
        }, value.getHour(), value.getMinute(), true).show();
    }

    private void save() {
        try {
            if (saving || room.isEmpty() || !worldScope.current(activity)) return;
            if (!sceneId.isEmpty()) {
                saveAppointment();
                return;
            }
            var event = PhoneClient.object("id", "user-event-" + room, "branch", room, "repeat", "ONCE",
                    "date", date.toString(), "start", allDay ? "00:00" : start.toString(),
                    "end", allDay ? "00:00" : end.toString(), "all_day", allDay,
                    "activity", name.getText().toString().trim(), "probability", 1, "source", "USER_CUSTOM",
                    "note", "用户安排的一次性联系机会。", "confidence", 1);
            LifeSchedule.Rule.from(event);
            life.saveCustomEvent(worldScope.worldId(), room, event);
            finish();
        } catch (Exception error) {
            showError();
        }
    }

    LifeEventPage checkpointBoundary(BooleanSupplier boundary) {
        checkpointBoundary = boundary;
        return this;
    }

    private void saveAppointment() {
        if (WorldCheckpoint.automaticEnabled(life.host) && !checkpointBoundary.getAsBoolean()) {
            feedback.setText("当前互动正在结算，请稍后再保存。");
            feedback.setVisibility(VISIBLE);
            return;
        }
        LocalDate bookedDate = date;
        String scene = sceneId, title = name.getText().toString().trim();
        ZoneId worldZone = contact.world.timezone(worldScope.worldId());
        var from = bookedDate.atTime(start).atZone(worldZone).toInstant();
        var until = (end.isBefore(start) ? bookedDate.plusDays(1) : bookedDate).atTime(end).atZone(worldZone).toInstant();
        saving = true;
        update();
        feedback.setVisibility(GONE);
        BOOKINGS.execute(() -> {
            Exception failure = null;
            try {
                contact.whenAppointmentCurrent(worldScope, () -> {
                    if (narrative != null) narrative.confirm().book(scene, from, until);
                    else if (proposal != null) contact.confirmProposal(owner, proposal.id(), title, scene, from, until);
                    else if (!appointmentId.isEmpty()) contact.editAppointment(owner, room, appointmentId, title, scene, from, until);
                    else {
                        contact.confirmAppointment(owner, room, title, scene, from, until);
                        life.saveCustomEvent(worldScope.worldId(), room, null);
                    }
                    return true;
                });
            } catch (Exception error) { failure = error; }
            Exception result = failure;
            activity.runOnUiThread(() -> {
                if (!isAttachedToWindow() || !worldScope.current(activity)) return;
                saving = false;
                update();
                if (result == null) finish(bookedDate);
                else if (result instanceof WorldCheckpoint.AutomaticUnavailable) {
                    feedback.setText("自动检查点的容量已用完。请在世界存档中调整预算。");
                    feedback.setVisibility(VISIBLE);
                } else showError();
            });
        });
    }

    private void showError() {
        feedback.setText(sceneId.isEmpty() ? R.string.life_event_invalid : R.string.life_appointment_conflict);
        feedback.setVisibility(VISIBLE);
    }

    private void finish() { finish(date); }

    private void finish(LocalDate selected) {
        LifeJob.schedule(activity, true);
        saved.accept(selected);
    }

    private LinearLayout section() {
        var panel = glass.panel(22, 0xd4edf7f1);
        var stack = new LinearLayout(activity);
        stack.setOrientation(VERTICAL);
        panel.addView(stack, new FrameLayout.LayoutParams(-1, -2));
        var slot = new LayoutParams(-1, -2);
        slot.bottomMargin = dp(12);
        body.addView(panel, slot);
        return stack;
    }

    private TextView info(LinearLayout parent, String title, String detail) {
        var row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(15), dp(5), dp(15), dp(5));
        row.setMinimumHeight(AppTheme.touchSize(activity));
        row.addView(label(title, 15, INK, false), new LayoutParams(0, -2, 1));
        var value = label(detail, 14, MUTED, false);
        row.addView(value);
        parent.addView(row, new LayoutParams(-1, -2));
        return value;
    }

    private TextView timeChoice(LinearLayout parent, int title, Runnable tap) {
        var column = new LinearLayout(activity);
        column.setOrientation(VERTICAL);
        column.setPadding(dp(15), dp(9), dp(10), dp(8));
        column.setMinimumHeight(dp(69));
        column.setFocusable(true);
        column.addView(label(activity.getString(title), 13, MUTED, false));
        var value = label("", 20, INK, true);
        column.addView(value);
        parent.addView(column, new LayoutParams(0, -2, 1));
        column.setOnClickListener(view -> tap.run());
        HostMotion.press(column);
        return value;
    }

    private View button(int title, Runnable callback) {
        FrameLayout control = glass.control(0xc3f0f7f4);
        var text = label(activity.getString(title), 15, INK, true);
        text.setGravity(Gravity.CENTER);
        text.setPadding(dp(13), 0, dp(13), 0);
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        control.addView(text, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));
        control.setLayoutParams(new LayoutParams(-2, AppTheme.touchSize(activity)));
        control.setFocusable(true);
        control.setContentDescription(activity.getString(title));
        control.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        control.setOnClickListener(view -> callback.run());
        if (glass.experimentalGlass()) GlassPress.attach(control);
        else HostMotion.press(control);
        return control;
    }

    private void divider(LinearLayout parent) {
        var rule = new View(activity);
        rule.setBackgroundColor(glass.dark ? 0x26ffffff : 0x260c493d);
        var slot = new LayoutParams(-1, 1);
        slot.setMargins(dp(15), 0, dp(15), 0);
        parent.addView(rule, slot);
    }

    private TextView label(String value, int size, int color, boolean bold) {
        var label = new TextView(activity);
        label.setText(value);
        glass.text(label, size, color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
