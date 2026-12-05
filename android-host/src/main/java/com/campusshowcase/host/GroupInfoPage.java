package com.campusshowcase.host;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;

final class GroupInfoPage extends SecondaryPage {
    private enum MemberList { ALL, INVITE, REMOVE }
    private static final int INK = 0xff163b35, MUTED = 0xff526a62;
    private final GlassUi glass;
    private final GroupChats engine;
    private final Function<String, String> memberName;
    private final Runnable manage, history;
    private Runnable chooseAvatar, restoreAvatar;
    private GroupChats.Group group;

    GroupInfoPage(Context context, GlassUi glass, GroupChats engine, GroupChats.Group group,
                  Function<String, String> memberName, Runnable back, Runnable manage, Runnable history) {
        super(context, glass, context.getString(R.string.group_info_title), back);
        this.glass = glass;
        this.engine = engine;
        this.group = group;
        this.memberName = memberName;
        this.manage = manage;
        this.history = history;
        render();
    }

    void avatarActions(Runnable choose, Runnable restore) {
        chooseAvatar = choose;
        restoreAvatar = restore;
        render();
    }

    private void render() {
        body.removeAllViews();
        var profile = section();
        var identity = new LinearLayout(getContext());
        identity.setGravity(Gravity.CENTER_VERTICAL);
        var avatar = new GlassPortrait(getContext(), glass, 0xbde0efe6);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GroupAvatar.apply(avatar, group.members(), glass, group.avatar());
        identity.addView(avatar, new LayoutParams(dp(58), dp(58)));
        var title = label(group.displayTitle(), 22, INK, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        var titleSlot = new LayoutParams(0, -2, 1);
        titleSlot.setMarginStart(dp(14));
        identity.addView(title, titleSlot);
        profile.addView(identity);

        var members = section();
        String countLabel = getContext().getString(R.string.group_member_count, group.members().size());
        row(members, R.string.group_info_members, countLabel, () -> members(MemberList.ALL));
        var strip = new LinearLayout(getContext());
        strip.setGravity(Gravity.START);
        for (int index = 0; index < Math.min(3, group.members().size()); index++) {
            String id = group.members().get(index);
            memberTile(strip, portrait(id), memberName.apply(id), null);
        }
        var invite = memberTile(strip, symbol("+"), text(R.string.group_info_invite), () -> members(MemberList.INVITE));
        invite.setEnabled(group.members().size() < ModelContacts.ALL.size() + 1);
        invite.setAlpha(invite.isEnabled() ? 1 : .45f);
        var remove = memberTile(strip, symbol("−"), text(R.string.group_info_remove), () -> members(MemberList.REMOVE));
        remove.setEnabled(group.members().size() > 2);
        remove.setAlpha(remove.isEnabled() ? 1 : .45f);
        members.addView(strip, -1, -2);

        var settings = section();
        row(settings, R.string.group_name, group.title(), () -> edit(R.string.group_name));
        row(settings, R.string.group_info_remark, valueOrEmpty(group.remark()), () -> edit(R.string.group_info_remark));
        row(settings, R.string.group_info_announcement, valueOrEmpty(group.announcement()), () -> edit(R.string.group_info_announcement));
        if (chooseAvatar != null) row(settings, R.string.shell_change_avatar, "", this::avatarMenu);
        row(settings, R.string.group_info_manage, text(R.string.group_info_rules_summary), manage);
        var speech = section();
        boolean enabled = GroupSpeech.enabled(getContext(), group.id());
        row(speech, R.string.group_tts_auto, text(enabled ? R.string.shell_enabled : R.string.shell_off), () -> {
            GroupSpeech.setEnabled(getContext(), group.id(), !enabled);
            render();
        });
        int language = GroupSpeech.LANGUAGES.indexOf(GroupSpeech.language(getContext(), group.id()));
        row(speech, R.string.group_tts_language, text(GroupSpeech.LANGUAGE_LABELS[language]), () -> chooseLanguage(language));
        row(section(), R.string.group_info_history, "", history);
    }

    private void avatarMenu() {
        if (group.avatar().isEmpty()) {
            chooseAvatar.run();
            return;
        }
        new android.app.AlertDialog.Builder(getContext()).setTitle(R.string.shell_change_avatar)
                .setItems(new CharSequence[]{text(R.string.shell_change_avatar), text(R.string.group_avatar_restore)},
                        (dialog, option) -> {
                            if (option == 0) chooseAvatar.run();
                            else restoreAvatar.run();
                        }).show();
    }

    private void chooseLanguage(int selected) {
        var sheet = sheet(R.string.group_tts_language);
        var dialog = StoryGlassDialog.create(getContext(), glass, sheet);
        for (int index = 0; index < GroupSpeech.LANGUAGES.size(); index++) {
            String code = GroupSpeech.LANGUAGES.get(index);
            row(sheet, GroupSpeech.LANGUAGE_LABELS[index], index == selected ? "✓" : "", () -> {
                GroupSpeech.setLanguage(getContext(), group.id(), code);
                dialog.dismiss();
                render();
            });
        }
        dialog.show();
    }

    private LinearLayout section() {
        var surface = glass.panel(22, 0xb1f5fcf9);
        var column = column();
        column.setPadding(dp(16), dp(8), dp(16), dp(8));
        surface.addView(column, new FrameLayout.LayoutParams(-1, -2));
        var space = new LayoutParams(-1, -2);
        space.bottomMargin = dp(12);
        body.addView(surface, space);
        return column;
    }

    private void row(LinearLayout container, int title, String value, Runnable onClick) {
        if (container.getChildCount() > 0) {
            var rule = new View(getContext());
            rule.setBackgroundColor(glass.dark ? 0x32ffffff : 0x25425148);
            container.addView(rule, -1, 1);
        }
        var line = new LinearLayout(getContext());
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(Math.max(dp(52), AppTheme.touchSize(getContext())));
        var key = label(text(title), 16, INK, false);
        key.setMaxLines(2);
        key.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(key, new LayoutParams(0, -2, value.isEmpty() ? 1f : .95f));
        if (!value.isEmpty()) {
            var summary = label(value, 14, MUTED, false);
            summary.setGravity(Gravity.END);
            summary.setSingleLine();
            summary.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(summary, new LayoutParams(0, -2, 1.1f));
        }
        var chevron = glass.glyph("chevron", MUTED);
        var inset = new LayoutParams(dp(15), dp(15));
        inset.setMarginStart(dp(5));
        line.addView(chevron, inset);
        line.setFocusable(true);
        line.setOnClickListener(v -> onClick.run());
        GlassPress.attachSurface(line, 10);
        container.addView(line, -1, -2);
    }

    private ImageView portrait(String id) {
        var view = new GlassPortrait(getContext(), glass, 0xbde0efe6);
        var person = ModelContacts.find(id);
        view.setImageResource(person == null ? R.drawable.campus_chat_logo : person.portrait);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        return view;
    }

    private View symbol(String mark) {
        var button = glass.control(0x96d5ebe3);
        var symbol = label(mark, 25, INK, false);
        symbol.setGravity(Gravity.CENTER);
        button.addView(symbol, new FrameLayout.LayoutParams(-1, -1));
        return button;
    }

    private View memberTile(LinearLayout strip, View image, String name, Runnable action) {
        var tile = column();
        tile.setPadding(dp(2), dp(4), dp(2), dp(3));
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.addView(image, new LayoutParams(dp(40), dp(40)));
        var caption = label(name, 12, MUTED, false);
        caption.setSingleLine();
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setGravity(Gravity.CENTER);
        var captionSlot = new LayoutParams(-1, -2);
        captionSlot.topMargin = dp(3);
        tile.addView(caption, captionSlot);
        if (action != null) {
            tile.setContentDescription(name);
            tile.setFocusable(true);
            tile.setOnClickListener(v -> action.run());
            GlassPress.attachSurface(tile, 12);
        }
        strip.addView(tile, new LayoutParams(0, -2, 1));
        return tile;
    }

    private void members(MemberList mode) {
        var contacts = new ArrayList<>(ModelContacts.ALL);
        contacts.add(ModelContacts.ROBIN);
        boolean inviting = mode == MemberList.INVITE;
        int title = switch (mode) {
            case ALL -> R.string.group_info_members;
            case INVITE -> R.string.group_info_invite;
            case REMOVE -> R.string.group_info_remove;
        };
        var sheet = sheet(title);
        var list = column();
        var selected = new LinkedHashSet<String>();
        for (var person : contacts) {
            if (group.members().contains(person.id) == inviting) continue;
            String name = memberName.apply(person.id);
            if (mode == MemberList.ALL) {
                var row = new LinearLayout(getContext());
                row.setMinimumHeight(dp(54));
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.addView(portrait(person.id), new LayoutParams(dp(38), dp(38)));
                var member = label(name, 15, INK, false);
                var slot = new LayoutParams(0, -2, 1);
                slot.setMarginStart(dp(12));
                row.addView(member, slot);
                list.addView(row, -1, -2);
            } else {
                var slot = new LayoutParams(-1, -2);
                slot.bottomMargin = dp(6);
                list.addView(GroupEditorPage.memberRow(getContext(), glass, person, name, selected), slot);
            }
        }
        var scroll = new ScrollView(getContext()) {
            @Override protected void onMeasure(int width, int height) {
                int cap = Math.max(dp(100), GroupInfoPage.this.getHeight() / 2);
                if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) cap = Math.min(cap, MeasureSpec.getSize(height));
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(list);
        sheet.addView(scroll, -1, -2);
        var dialog = StoryGlassDialog.create(getContext(), glass, sheet);
        if (mode == MemberList.ALL) {
            buttons(sheet, dialog, 0, null);
        } else {
            buttons(sheet, dialog, title, () -> {
                if (selected.isEmpty()) { dialog.dismiss(); return; }
                var next = new LinkedHashSet<>(group.members());
                if (inviting) next.addAll(selected);
                else next.removeAll(selected);
                if (next.size() < 2) {
                    Toast.makeText(getContext(), R.string.group_members_required, Toast.LENGTH_SHORT).show();
                    return;
                }
                save(dialog, group.title(), group.remark(), group.announcement(), List.copyOf(next));
            });
        }
        dialog.show();
    }

    private void edit(int field) {
        boolean isTitle = field == R.string.group_name;
        boolean notice = field == R.string.group_info_announcement;
        var sheet = sheet(field);
        var input = new EditText(getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES |
                (notice ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        input.setSingleLine(!notice);
        if (notice) {
            input.setMinLines(3);
            input.setMaxLines(5);
            input.setGravity(Gravity.START | Gravity.TOP);
        }
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(isTitle ? GroupChats.NAME_LIMIT :
                notice ? GroupChats.ANNOUNCEMENT_LIMIT : GroupChats.REMARK_LIMIT)});
        input.setHint(field);
        input.setText(isTitle ? group.title() : notice ? group.announcement() : group.remark());
        input.setSelection(input.length());
        input.setMinHeight(AppTheme.touchSize(getContext()));
        glass.text(input, 16, INK);
        GlassInput.style(input, glass);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        sheet.addView(input, -1, -2);
        var dialog = StoryGlassDialog.create(getContext(), glass, sheet);
        buttons(sheet, dialog, R.string.shell_save, () -> {
            String next = input.getText().toString().strip();
            if (isTitle && next.isEmpty()) { input.setError(text(R.string.group_name_required)); return; }
            save(dialog, isTitle ? next : group.title(), field == R.string.group_info_remark ? next : group.remark(),
                    notice ? next : group.announcement(), group.members());
        });
        dialog.setCanceledOnTouchOutside(false);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE |
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        input.requestFocus();
        dialog.show();
    }

    private void save(Dialog dialog, String title, String remark, String announcement, List<String> members) {
        try {
            group = engine.updateInfo(group.id(), title, remark, announcement, members);
            dialog.dismiss();
            render();
        } catch (Exception error) {
            android.util.Log.w("GroupChats", "Could not update group information", error);
            Toast.makeText(getContext(), R.string.group_storage_error, Toast.LENGTH_SHORT).show();
        }
    }

    private LinearLayout sheet(int title) {
        var sheet = column();
        sheet.setPadding(dp(18), dp(18), dp(18), dp(12));
        var label = label(text(title), 18, INK, true);
        var slot = new LayoutParams(-1, -2);
        slot.bottomMargin = dp(12);
        sheet.addView(label, slot);
        return sheet;
    }

    private void buttons(LinearLayout sheet, Dialog dialog, int action, Runnable apply) {
        var bar = new LinearLayout(getContext());
        var pos = new LayoutParams(-1, -2);
        pos.topMargin = dp(12);
        sheet.addView(bar, pos);
        bar.addView(button(apply == null ? android.R.string.ok : android.R.string.cancel, dialog::dismiss),
                new LayoutParams(0, -2, 1));
        if (apply != null) {
            var slot = new LayoutParams(0, -2, 1);
            slot.setMarginStart(dp(8));
            bar.addView(button(action, apply), slot);
        }
    }

    private View button(int labelId, Runnable click) {
        var tile = glass.control(0xadd7eee4);
        var title = label(text(labelId), 16, INK, true);
        title.setGravity(Gravity.CENTER);
        title.setMinHeight(AppTheme.touchSize(getContext()));
        tile.addView(title, new FrameLayout.LayoutParams(-1, -2));
        tile.setContentDescription(title.getText());
        tile.setFocusable(true);
        tile.setOnClickListener(v -> click.run());
        HostMotion.press(tile);
        return tile;
    }

    private LinearLayout column() {
        var layout = new LinearLayout(getContext());
        layout.setOrientation(VERTICAL);
        return layout;
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        var label = new TextView(getContext());
        glass.text(label, sp, color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label.setText(text);
        return label;
    }

    private String text(int resource) { return getContext().getString(resource); }
    private String valueOrEmpty(String value) { return value.isBlank() ? text(R.string.group_info_unset) : value; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
