package com.campusshowcase.host;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.LinkedHashSet;

final class WorldTimeDialog extends LinearLayout {
    private final GlassUi glass;
    private final DateTimeFormatter dateFormat, timeFormat;
    private final TextView zoneButton;
    private ZoneId zone;
    private LocalDateTime selectedTime;
    private boolean fixedTime;
    private TextView dateButton, timeButton;

    static void show(Context context, GlassUi glass, LivingWorld world, GlassScene liveMap,
                     Runnable clockChanged, Runnable visibilityChanged) {
        var body = new WorldTimeDialog(context, glass, world);
        var scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);
        var dialog = StoryGlassDialog.create(context, glass, scroll, liveMap);
        dialog.setCanceledOnTouchOutside(false);
        body.addSpaced(body.button("hidden".equals(world.visibility())
                ? R.string.world_show_activity : R.string.world_hide_activity, () -> {
            world.setVisibility("hidden".equals(world.visibility()) ? "presence_hint" : "hidden");
            visibilityChanged.run();
            dialog.dismiss();
        }));
        body.addSpaced(body.button(R.string.world_clock_apply, () -> {
            world.setTimezone(body.zone);
            if (BuildConfig.DEBUG)
                world.setDebugTime(body.fixedTime ? body.selectedTime.atZone(body.zone).toInstant() : null);
            clockChanged.run();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private WorldTimeDialog(Context context, GlassUi glass, LivingWorld world) {
        super(context);
        this.glass = glass;
        zone = world.timezone();
        fixedTime = BuildConfig.DEBUG && world.worldSaveId().endsWith(".debug");
        selectedTime = world.localTime().toLocalDateTime();
        if (!fixedTime) selectedTime = selectedTime.withSecond(0).withNano(0);
        var locale = getResources().getConfiguration().getLocales().get(0);
        dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale);
        timeFormat = DateTimeFormatter.ofPattern("HH:mm", locale);

        setOrientation(VERTICAL);
        int edge = dp(16);
        setPaddingRelative(edge, edge, edge, edge);
        var title = new TextView(context);
        title.setText(R.string.world_clock_settings);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        glass.text(title, 20, 0xff183b37);
        addView(title);
        zoneButton = button(R.string.world_timezone, this::pickZone);
        addSpaced(zoneButton);
        if (BuildConfig.DEBUG) {
            var mode = new GlassSegments(context, glass, fixedTime ? "fixed" : "live", true,
                    new GlassSegments.Choice("live", R.string.world_clock_follow),
                    new GlassSegments.Choice("fixed", R.string.world_clock_fixed));
            addSpaced(mode);
            var dateTime = new LinearLayout(context);
            dateTime.setBaselineAligned(false);
            dateButton = button(R.string.world_clock_pick_date, this::pickDate);
            dateTime.addView(dateButton, new LayoutParams(0, -2, 1));
            timeButton = button(R.string.world_clock_pick_time, this::pickTime);
            var timeSlot = new LayoutParams(0, -2, 1);
            timeSlot.setMarginStart(dp(8));
            dateTime.addView(timeButton, timeSlot);
            addSpaced(dateTime);
            dateTime.setVisibility(fixedTime ? VISIBLE : GONE);
            mode.onChanged(value -> {
                fixedTime = "fixed".equals(value);
                dateTime.setVisibility(fixedTime ? VISIBLE : GONE);
            });
            updateDateTime();
        }
        updateZone();
    }

    private void pickZone() {
        var choices = new LinkedHashSet<String>();
        choices.add(zone.getId());
        choices.add(ZoneId.systemDefault().getId());
        choices.add("Asia/Tokyo");
        choices.add("Asia/Shanghai");
        choices.add("UTC");
        ZoneId.getAvailableZoneIds().stream().sorted().forEach(choices::add);
        var ids = choices.toArray(new String[0]);
        new AlertDialog.Builder(getContext())
                .setTitle(R.string.world_timezone)
                .setSingleChoiceItems(ids, 0, (dialog, index) -> {
                    zone = ZoneId.of(ids[index]);
                    updateZone();
                    dialog.dismiss();
                })
                .show();
    }

    private void pickDate() {
        var date = selectedTime.toLocalDate();
        new DatePickerDialog(getContext(), (picker, year, month, day) -> {
            selectedTime = LocalDateTime.of(LocalDate.of(year, month + 1, day), selectedTime.toLocalTime());
            updateDateTime();
        }, date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth()).show();
    }

    private void pickTime() {
        var time = selectedTime.toLocalTime();
        new TimePickerDialog(getContext(), (picker, hour, minute) -> {
            selectedTime = LocalDateTime.of(selectedTime.toLocalDate(), LocalTime.of(hour, minute));
            updateDateTime();
        }, time.getHour(), time.getMinute(), true).show();
    }

    private void updateZone() {
        zoneButton.setText(getContext().getString(R.string.world_clock_zone_value, zone.getId()));
    }

    private void updateDateTime() {
        String date = dateFormat.format(selectedTime);
        String time = timeFormat.format(selectedTime);
        dateButton.setText(date);
        dateButton.setContentDescription(getContext().getString(R.string.world_clock_pick_date, date));
        timeButton.setText(time);
        timeButton.setContentDescription(getContext().getString(R.string.world_clock_pick_time, time));
    }

    private TextView button(int title, Runnable action) {
        var control = new TextView(getContext());
        control.setText(title);
        control.setGravity(Gravity.CENTER);
        control.setMinHeight(AppTheme.touchSize(getContext()));
        control.setPaddingRelative(dp(8), dp(4), dp(8), dp(4));
        glass.text(control, 14, 0xff183b37);
        control.setBackground(GlassScene.worldTint(getContext(), glass,
                glass.dark ? 0x4757786e : 0x90eaf5ef, GlassUi.PILL));
        control.setFocusable(true);
        control.setOnClickListener(view -> action.run());
        HostMotion.press(control);
        return control;
    }

    private void addSpaced(android.view.View view) {
        var slot = new LayoutParams(-1, -2);
        slot.topMargin = dp(8);
        addView(view, slot);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
