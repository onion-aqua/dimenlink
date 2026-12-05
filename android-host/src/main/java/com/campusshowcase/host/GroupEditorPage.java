package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;

final class GroupEditorPage extends SecondaryPage {
    interface Save {
        void group(String name, List<String> members, String rules, int limit, boolean respectSchedule);
    }

    private final GlassUi glass;

    GroupEditorPage(Context context, GlassUi glass, GroupChats.Group existing,
                    Function<String, String> displayName, Runnable back, Save save) {
        super(context, glass, context.getString(existing == null ? R.string.group_new : R.string.group_settings), back);
        this.glass = glass;
        var members = new LinkedHashSet<String>();
        if (existing != null) members.addAll(existing.members());

        section(R.string.group_name);
        EditText name = field(R.string.group_name, existing == null ? "" : existing.title(), GroupChats.NAME_LIMIT, false);
        section(R.string.group_members);
        for (var person : ModelContacts.ALL) member(person, displayName.apply(person.id), members);
        member(ModelContacts.ROBIN, displayName.apply(ModelContacts.ROBIN.id), members);

        section(R.string.group_reply_limit);
        var limits = new GlassSegments(context, glass, Integer.toString(existing == null ? 2 : existing.replyLimit()),
                new GlassSegments.Choice("1", R.string.group_limit_one),
                new GlassSegments.Choice("2", R.string.group_limit_two),
                new GlassSegments.Choice("3", R.string.group_limit_three));
        body.addView(limits, new LayoutParams(-1, -2));

        var schedule = LiquidControls.toggle(context, glass);
        glass.text(schedule, 15, 0xff163b35);
        schedule.setText(R.string.group_respect_schedule);
        schedule.setPaddingRelative(dp(12), 0, dp(12), 0);
        schedule.setMinHeight(AppTheme.touchSize(context));
        schedule.setChecked(existing == null || existing.respectSchedule());
        var scheduleCard = glass.panel(18, 0xafffffff);
        scheduleCard.addView(schedule, new FrameLayout.LayoutParams(-1, -2));
        var option = new LayoutParams(-1, -2);
        option.topMargin = dp(8);
        body.addView(scheduleCard, option);

        section(R.string.group_rules);
        EditText rules = field(R.string.group_rules_hint, existing == null ? "" : existing.rules(),
                GroupChats.RULES_LIMIT, true);
        var button = glass.control(0xff207b5c);
        var label = new TextView(context);
        label.setText(existing == null ? R.string.group_create : R.string.shell_save);
        label.setTextColor(0xffffffff);
        label.setGravity(Gravity.CENTER);
        label.setTextSize(16);
        button.setContentDescription(label.getText());
        button.addView(label, new FrameLayout.LayoutParams(-1, -1));
        button.setFocusable(true);
        button.setOnClickListener(view -> {
            String title = name.getText().toString().strip();
            if (title.isEmpty()) {
                name.setError(context.getString(R.string.group_name_required));
                name.requestFocus();
                return;
            }
            if (members.size() < 2) {
                android.widget.Toast.makeText(context, R.string.group_members_required, android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            save.group(title, List.copyOf(members), rules.getText().toString(), Integer.parseInt(limits.value()), schedule.isChecked());
        });
        HostMotion.press(button);
        var footer = new LayoutParams(-1, AppTheme.touchSize(context));
        footer.topMargin = dp(8);
        footer.bottomMargin = dp(4);
        addView(button, footer);
        setFocusableInTouchMode(true);
        requestFocus();
    }

    private void section(int resource) {
        var title = new TextView(getContext());
        title.setText(resource);
        glass.text(title, 14, 0xff45635b);
        var slot = new LayoutParams(-1, -2);
        slot.topMargin = dp(12);
        slot.bottomMargin = dp(5);
        body.addView(title, slot);
    }

    private EditText field(int hint, String value, int maxLength, boolean multiline) {
        var field = new EditText(getContext());
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        field.setSingleLine(!multiline);
        if (multiline) field.setMinLines(2);
        field.setMinimumHeight(AppTheme.touchSize(getContext()));
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        field.setHint(hint);
        field.setText(value);
        glass.text(field, 15, 0xff163b35);
        GlassInput.style(field, glass);
        field.setPadding(dp(14), dp(8), dp(14), dp(8));
        body.addView(field, new LayoutParams(-1, -2));
        return field;
    }

    private void member(ModelContacts.Person person, String displayName, LinkedHashSet<String> members) {
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        body.addView(memberRow(getContext(), glass, person, displayName, members), slot);
    }

    static View memberRow(Context context, GlassUi glass, ModelContacts.Person person, String displayName,
                          LinkedHashSet<String> members) {
        int inset = dp(context, 14), gap = dp(context, 12), indicatorSize = dp(context, 22), portraitSize = dp(context, 42);
        int portraitStart = inset + indicatorSize + gap;
        var row = glass.panel(15, 0x70ffffff);

        var indicator = new FrameLayout(context);
        var ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        indicator.setBackground(ring);
        indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        var tick = glass.glyph("check", Color.WHITE);
        indicator.addView(tick, new FrameLayout.LayoutParams(dp(context, 16), dp(context, 16), Gravity.CENTER));
        var indicatorSlot = new FrameLayout.LayoutParams(indicatorSize, indicatorSize, Gravity.START | Gravity.CENTER_VERTICAL);
        indicatorSlot.setMarginStart(inset);
        row.addView(indicator, indicatorSlot);

        var portrait = new GlassPortrait(context, glass, 0xbde0efe6);
        portrait.setImageResource(person.portrait);
        portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);
        portrait.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        var portraitSlot = new FrameLayout.LayoutParams(portraitSize, portraitSize, Gravity.START | Gravity.CENTER_VERTICAL);
        portraitSlot.setMarginStart(portraitStart);
        row.addView(portrait, portraitSlot);

        var selected = new CheckBox(context);
        selected.setButtonDrawable((Drawable) null);
        selected.setBackground(null);
        selected.setText(displayName == null || displayName.isBlank() ? person.name : displayName);
        selected.setSingleLine(true);
        selected.setEllipsize(TextUtils.TruncateAt.END);
        selected.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        selected.setChecked(members.contains(person.id));
        selected.setMinHeight(Math.max(AppTheme.touchSize(context), portraitSize + dp(context, 12)));
        selected.setPaddingRelative(portraitStart + portraitSize + gap, 0, inset, 0);
        updateMemberIndicator(context, glass, ring, tick, selected.isChecked());
        selected.setOnCheckedChangeListener((view, checked) -> {
            if (checked) members.add(person.id);
            else members.remove(person.id);
            updateMemberIndicator(context, glass, ring, tick, checked);
        });
        glass.text(selected, 15, 0xff163b35);
        GlassPress.attachSurface(selected, 15);
        row.addView(selected, new FrameLayout.LayoutParams(-1, -2));
        return row;
    }

    private static void updateMemberIndicator(Context context, GlassUi glass, GradientDrawable ring, View tick, boolean selected) {
        ring.setColor(selected ? 0xff207b5c : Color.TRANSPARENT);
        ring.setStroke(dp(context, 1.5f), selected ? Color.TRANSPARENT : glass.ink(0xff396e61));
        tick.setVisibility(selected ? VISIBLE : INVISIBLE);
    }

    private static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private int dp(float value) { return dp(getContext(), value); }
}
