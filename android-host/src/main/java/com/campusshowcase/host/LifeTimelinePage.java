package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class LifeTimelinePage extends LinearLayout {
    private static final int INK = 0xff163b35, MUTED = 0xff49645c;
    private static final int DAY_MINUTES = 1440;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private final GlassUi glass;
    private final ZoneId zone;
    private final String owner;
    private final Consumer<String> edit;
    private final Consumer<LocalDate> remember;
    private final List<LifeSchedule.Rule> rules;
    private final java.util.Set<String> appointmentIds = new java.util.HashSet<>();
    private final java.util.Locale locale;
    private final TextView month;
    private final LinearLayout week, allDay;
    private final HorizontalScrollView weekScroll;
    private final ScrollView scroll;
    private final FrameLayout grid;
    private final int gutter, top, hour, dayHeight, touch;
    private LocalDate date;

    LifeTimelinePage(Context context, GlassUi glass, ProactiveContact contact, String owner, LocalDate selected,
                     Runnable back, Runnable settings, Runnable chooseRole, Consumer<LocalDate> remember,
                     Consumer<String> edit, Runnable openNarrative) {
        super(context);
        this.glass = glass;
        this.owner = owner;
        this.remember = remember;
        this.edit = edit;
        zone = contact.life.zone(owner);
        locale = getResources().getConfiguration().getLocales().get(0);
        String room = "";
        try { room = contact.activeRoom(owner); }
        catch (Exception error) { android.util.Log.w("CharacterLife", "Could not read calendar branch", error); }
        rules = contact.life.rules(owner, room);
        var activities = contact.world.recentSimulationActivities(owner);
        for (int index = 0; index < activities.length(); index++) {
            var event = activities.optJSONObject(index);
            if (event == null) continue;
            int title = WorldLifeText.activity(event);
            if (title == 0) continue;
            var from = java.time.Instant.parse(event.optString("startAtUtc")).atZone(zone);
            var until = java.time.Instant.parse(event.optString("endAtUtc")).atZone(zone);
            var venue = contact.world.scene(event.optString("sceneId"));
            String caption = getContext().getString(R.string.world_sim_completed, getContext().getString(title));
            if (venue != null) caption += " · " + venue.displayName();
            rules.add(new LifeSchedule.Rule(event.optString("eventId"), LifeSchedule.Repeat.ONCE, List.of(), null,
                    from.toLocalDate(), from.toLocalTime(), until.toLocalTime(), caption, true, 1,
                    "WORLD_SIMULATION", "", 1));
        }
        try {
            for (var appointment : contact.appointments(owner)) {
                appointmentIds.add(appointment.id());
                var from = appointment.start().atZone(zone);
                var until = appointment.end().atZone(zone);
                var venue = contact.world.scene(appointment.scene());
                String name = venue == null ? appointment.title() : appointment.title() + " · " + venue.displayName();
                rules.add(new LifeSchedule.Rule(appointment.id(), LifeSchedule.Repeat.ONCE, List.of(), null,
                        from.toLocalDate(), from.toLocalTime(), until.toLocalTime(), name, true, 1,
                        "USER_CUSTOM", "World appointment", 1));
            }
        } catch (Exception error) { android.util.Log.w("CharacterLife", "Could not read world appointment", error); }
        date = selected == null ? LocalDate.now(zone) : selected;
        touch = AppTheme.touchSize(context);
        gutter = dp(59);
        top = dp(14);
        hour = dp(68);
        dayHeight = top * 2 + 24 * hour;
        setOrientation(VERTICAL);
        setPadding(dp(8), dp(6), dp(8), dp(1));
        var calendar = glass.panel(22, 0xd6eff7f2);
        var header = new LinearLayout(context);
        header.setOrientation(VERTICAL);
        calendar.addView(header, new FrameLayout.LayoutParams(-1, -2));
        addView(calendar, new LayoutParams(-1, -2));
        var title = new DetailHeader(context, glass, ModelContacts.find(owner).name + "  ▾", zone.getId(), back,
                glass.navIcon("settings", str(R.string.life_calendar_settings), settings));
        title.identity.setMinimumHeight(touch);
        title.identity.setFocusable(true);
        title.identity.setContentDescription(getContext().getString(R.string.life_calendar_switch_character,
                ModelContacts.find(owner).name));
        title.identity.setOnClickListener(view -> chooseRole.run());
        header.addView(title);

        var pager = new WeekPager();
        header.addView(pager, new LayoutParams(-1, -2));
        month = text("", 16, INK, true);
        month.setGravity(Gravity.CENTER);
        month.setMaxLines(2);
        month.setPadding(dp(6), dp(5), dp(6), dp(5));
        pager.addView(month, new LayoutParams(-1, -2));

        weekScroll = new HorizontalScrollView(context);
        weekScroll.setFillViewport(true);
        weekScroll.setHorizontalScrollBarEnabled(false);
        weekScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        week = new LinearLayout(context);
        weekScroll.addView(week, new FrameLayout.LayoutParams(-2, -2));
        pager.addView(weekScroll, new LayoutParams(-1, -2));

        allDay = new LinearLayout(context);
        allDay.setGravity(Gravity.TOP);
        var allDaySlot = new LayoutParams(-1, -2);
        allDaySlot.setMargins(dp(1), dp(6), dp(1), dp(6));
        addView(allDay, allDaySlot);
        var track = glass.panel(20, 0xb9f2f7f4);
        scroll = ElasticViewport.vertical(context);
        scroll.setVerticalScrollBarEnabled(false);
        grid = new FrameLayout(context);
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, dayHeight));
        track.addView(ElasticViewport.wrap(scroll), new FrameLayout.LayoutParams(-1, -1));
        var trackSlot = new LayoutParams(-1, 0, 1);
        trackSlot.topMargin = dp(4);
        addView(track, trackSlot);

        var actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(dp(3), dp(5), dp(3), 0);
        FrameLayout today = glass.control(0xafedf7f1);
        var todayLabel = text(str(R.string.life_calendar_today), 14, INK, true);
        todayLabel.setGravity(Gravity.CENTER);
        todayLabel.setPadding(dp(17), 0, dp(17), 0);
        today.addView(todayLabel, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));
        today.setContentDescription(str(R.string.life_calendar_today));
        today.setFocusable(true);
        today.setOnClickListener(view -> {
            if (!date.equals(LocalDate.now(zone))) select(LocalDate.now(zone));
            jump(LocalTime.now(zone).toSecondOfDay() / 60);
        });
        press(today);
        actions.addView(today, new LayoutParams(-2, touch));
        actions.addView(new View(context), new LayoutParams(0, 1, 1));
        if (openNarrative != null)
            actions.addView(glass.navIcon("bookmark", str(R.string.narrative_archive), openNarrative),
                    new LayoutParams(touch, touch));
        actions.addView(glass.navIcon("plus", str(R.string.life_calendar_add), () -> edit.accept("")),
                new LayoutParams(touch, touch));
        addView(actions, new LayoutParams(-1, -2));
        select(date);
    }

    private final class WeekPager extends LinearLayout {
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private float startX, startY;

        WeekPager() {
            super(LifeTimelinePage.this.getContext());
            setOrientation(VERTICAL);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) rememberTouch(event);
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                float x = Math.abs(event.getX() - startX), y = Math.abs(event.getY() - startY);
                return x > slop && x > y * 1.25f;
            }
            return false;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) rememberTouch(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                float distance = event.getX() - startX;
                if (Math.abs(distance) >= dp(48)) turn(distance > 0 ? -1 : 1);
                else performClick();
            }
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }

        private void rememberTouch(MotionEvent event) {
            startX = event.getX();
            startY = event.getY();
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setScrollable(true);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                turn(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1);
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        private void turn(int direction) {
            select(date.plusWeeks(direction));
            week.animate().cancel();
            week.setTranslationX(direction * dp(22));
            week.setAlpha(.55f);
            week.animate().translationX(0).alpha(1f).setDuration(180).start();
        }
    }

    private void select(LocalDate chosen) {
        date = chosen;
        remember.accept(date);
        String monthPattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMM");
        month.setText(getContext().getString(R.string.life_calendar_month_week,
                DateTimeFormatter.ofPattern(monthPattern, locale).format(date), date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)));
        buildWeek();
        buildDay();
    }

    private void buildWeek() {
        week.removeAllViews();
        LocalDate first = date.minusDays(date.getDayOfWeek().getValue() - 1);
        LocalDate today = LocalDate.now(zone);
        View selected = null;
        for (int day = 0; day < 7; day++) {
            LocalDate value = first.plusDays(day);
            boolean active = date.equals(value);
            boolean marked = !LifeSchedule.day(owner, rules, zone, value).isEmpty();
            var button = new LinearLayout(getContext());
            button.setOrientation(VERTICAL);
            button.setGravity(Gravity.CENTER);
            button.setMinimumWidth(touch);
            button.setFocusable(true);
            button.setSelected(active);
            button.setContentDescription(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL)
                    .withLocale(locale).format(value));
            var weekday = text(value.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, locale), 12, MUTED, false);
            weekday.setMaxLines(1);
            weekday.setGravity(Gravity.CENTER);
            button.addView(weekday);
            var badge = new FrameLayout(getContext());
            int color = glass.dark ? 0xff3d8d80 : 0xff247563;
            if (active) badge.setBackground(shape(color, 18));
            TextView number = text(String.valueOf(value.getDayOfMonth()), 18, active ? Color.WHITE : INK, true);
            number.setGravity(Gravity.CENTER);
            if (!active && value.equals(today)) number.setTextColor(glass.dark ? 0xff8de2ce : 0xff075e4c);
            badge.addView(number, new FrameLayout.LayoutParams(-1, -1));
            var badgeSlot = new LayoutParams(dp(34), dp(34));
            badgeSlot.topMargin = dp(3);
            button.addView(badge, badgeSlot);
            var dot = new View(getContext());
            if (marked) dot.setBackground(shape(glass.dark ? 0xff8cdbcd : color, 3));
            var dotSlot = new LayoutParams(dp(4), dp(4));
            dotSlot.topMargin = dp(3);
            button.addView(dot, dotSlot);
            button.setOnClickListener(view -> select(value));
            HostMotion.press(button);
            week.addView(button, new LayoutParams(touch, dp(69), 1));
            if (active) selected = button;
        }
        View target = selected;
        if (target != null) weekScroll.post(() -> weekScroll.scrollTo(
                Math.max(0, target.getLeft() + target.getWidth() / 2 - weekScroll.getWidth() / 2), 0));
    }

    private void buildDay() {
        var entries = LifeSchedule.day(owner, rules, zone, date);
        var dates = new ArrayList<LifeSchedule.Occurrence>();
        var blocks = new ArrayList<LifeSchedule.Occurrence>();
        for (var entry : entries) {
            if (entry.rule().repeat() == LifeSchedule.Repeat.YEARLY || entry.rule().allDay()) dates.add(entry);
            else blocks.add(entry);
        }
        allDay.removeAllViews();
        allDay.setVisibility(dates.isEmpty() ? GONE : VISIBLE);
        if (!dates.isEmpty()) {
            var title = text(str(R.string.life_calendar_all_day), 13, INK, true);
            title.setGravity(Gravity.CENTER);
            allDay.addView(title, new LayoutParams(gutter, dp(42)));
            var chips = new LinearLayout(getContext());
            chips.setOrientation(VERTICAL);
            allDay.addView(chips, new LayoutParams(0, -2, 1));
            for (var entry : dates) {
                var slot = new LayoutParams(-1, dp(42));
                slot.bottomMargin = dp(3);
                chips.addView(event(entry, true), slot);
            }
        }
        grid.removeAllViews();
        grid.addView(new HourLines(), new FrameLayout.LayoutParams(-1, dayHeight));

        var columns = new LinearLayout(getContext());
        var columnsSlot = new FrameLayout.LayoutParams(-1, dayHeight);
        columnsSlot.leftMargin = gutter;
        columnsSlot.rightMargin = dp(8);
        grid.addView(columns, columnsSlot);
        var lanes = new ArrayList<FrameLayout>();
        var ends = new ArrayList<Integer>();
        for (var entry : blocks) {
            int start = startMinute(entry);
            int end = entry.ends().toLocalDate().isAfter(date) ? DAY_MINUTES
                    : entry.ends().toLocalTime().toSecondOfDay() / 60;
            // At a DST overlap, the wall clock can repeat part of an interval.
            end = Math.min(DAY_MINUTES, Math.max(start + 1, end));
            int lane = 0;
            while (lane < ends.size() && ends.get(lane) > start) lane++;
            if (lane == ends.size()) {
                var column = new FrameLayout(getContext());
                columns.addView(column, new LayoutParams(0, -1, 1));
                lanes.add(column);
                ends.add(end);
            } else ends.set(lane, end);
            var position = new FrameLayout.LayoutParams(-1, Math.max(dp(20), y(end) - y(start) - dp(3)));
            position.topMargin = y(start) + dp(1);
            position.leftMargin = dp(3);
            position.rightMargin = dp(2);
            lanes.get(lane).addView(event(entry, false), position);
        }
        if (date.equals(LocalDate.now(zone))) grid.addView(new NowLine(), new FrameLayout.LayoutParams(-1, dayHeight));
        int start = blocks.isEmpty() ? 8 * 60 : startMinute(blocks.get(0));
        jump(start);
    }

    private int startMinute(LifeSchedule.Occurrence event) {
        return event.starts().toLocalDate().isBefore(date) ? 0 : event.starts().toLocalTime().toSecondOfDay() / 60;
    }

    private void jump(int minutes) {
        scroll.post(() -> scroll.scrollTo(0, Math.max(0, y(minutes) - hour)));
    }

    private View event(LifeSchedule.Occurrence entry, boolean allDay) {
        var rule = entry.rule();
        boolean custom = "USER_CUSTOM".equals(rule.source());
        int accent = allDay ? (glass.dark ? 0xffe6a7ce : 0xff994074)
                : custom ? (glass.dark ? 0xffa6c6fc : 0xff3d61a0)
                : (glass.dark ? 0xff8fdccd : 0xff207363);
        var panel = glass.panel(12, 0xe8eff8f4);
        var stripe = new View(getContext());
        stripe.setBackground(shape(accent, 2));
        var stripeSlot = new FrameLayout.LayoutParams(dp(3), -1, Gravity.START);
        stripeSlot.setMargins(dp(5), dp(6), 0, dp(6));
        panel.addView(stripe, stripeSlot);
        var copy = new LinearLayout(getContext());
        copy.setOrientation(VERTICAL);
        copy.setGravity(allDay ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        copy.setPadding(dp(13), dp(4), dp(7), dp(4));
        var title = text(eventName(rule), 15, INK, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        copy.addView(title);
        String label = CLOCK.format(entry.starts()) + "–" + CLOCK.format(entry.ends());
        if (!allDay) copy.addView(text(label, 12, MUTED, false));
        panel.addView(copy, new FrameLayout.LayoutParams(-1, -1));
        int source = switch (rule.source()) {
            case "CANON_CONFIRMED" -> R.string.life_canon;
            case "USER_CUSTOM" -> R.string.life_custom;
            case "WORLD_SIMULATION" -> R.string.world_sim_record;
            default -> R.string.life_inferred;
        };
        panel.setContentDescription(eventName(rule) + " · " + (allDay ? str(R.string.life_calendar_all_day) : label)
                + " · " + str(source));
        panel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (custom) {
            panel.setFocusable(true);
            panel.setOnClickListener(view -> edit.accept(appointmentIds.contains(rule.id()) ? rule.id() : ""));
            HostMotion.press(panel);
        }
        return panel;
    }

    private String eventName(LifeSchedule.Rule rule) {
        return switch (rule.id()) {
            case "birthday" -> str(R.string.life_calendar_birthday);
            case "user-birthday" -> str(R.string.life_calendar_user_birthday);
            case "valentine" -> str(R.string.life_calendar_valentine);
            case "christmas" -> str(R.string.life_calendar_christmas);
            default -> rule.activity();
        };
    }

    private final class HourLines extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int lines = glass.dark ? 0x32ffffff : 0x350c493d;
        private final String[] labels = new String[25];
        HourLines() {
            super(LifeTimelinePage.this.getContext());
            for (int mark = 0; mark < labels.length; mark++)
                labels[mark] = (mark < 10 ? "0" : "") + mark + ":00";
        }
        @Override protected void onDraw(Canvas canvas) {
            int right = getWidth() - dp(8);
            paint.setTextSize(dp(12));
            paint.setTextAlign(Paint.Align.RIGHT);
            for (int mark = 0; mark <= 24; mark++) {
                int y = y(mark * 60);
                paint.setColor(lines);
                paint.setStrokeWidth(1f);
                canvas.drawLine(gutter, y, right, y, paint);
                paint.setColor(glass.ink(MUTED));
                canvas.drawText(labels[mark], gutter - dp(7), y - (paint.ascent() + paint.descent()) / 2, paint);
            }
        }
    }

    private final class NowLine extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        NowLine() {
            super(LifeTimelinePage.this.getContext());
            paint.setColor(glass.dark ? 0xffffb4a6 : 0xffb34237);
            paint.setStrokeWidth(dp(1));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onDraw(Canvas canvas) {
            if (!date.equals(LocalDate.now(zone))) return;
            int y = y(LocalTime.now(zone).toSecondOfDay() / 60);
            canvas.drawCircle(gutter, y, dp(3), paint);
            canvas.drawLine(gutter, y, getWidth() - dp(8), y, paint);
            postInvalidateDelayed(30_000);
        }
    }

    private TextView text(String value, int size, int color, boolean bold) {
        var view = new TextView(getContext());
        view.setText(value);
        glass.text(view, size, color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private GradientDrawable shape(int color, int radius) {
        var background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private void press(View control) {
        if (glass.experimentalGlass()) GlassPress.attach(control);
        else HostMotion.press(control);
    }

    private String str(int id) { return getContext().getString(id); }
    private int y(int minute) { return top + Math.round(minute * (hour / 60f)); }
    private int dp(int units) { return Math.round(units * getResources().getDisplayMetrics().density); }
}
