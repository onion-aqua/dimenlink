package com.campusshowcase.host;

import android.app.DatePickerDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;

final class GroupHistoryPage extends LinearLayout {
    private static final int INK = 0xff163b35, MUTED = 0xff526962;
    private final GlassUi glass;
    private final GroupChats engine;
    private final GroupChats.Group group;
    private final Function<String, String> memberName;
    private final ZoneId zone = ZoneId.systemDefault();
    private final DateTimeFormatter dayFormat, stampFormat;
    private final EditText query;
    private final TextView people, media, files, time, empty;
    private final ListView list;
    private final Results results = new Results();
    private List<GroupChats.Message> history = List.of(), visible = List.of();
    private String sender, fileExtension;
    private String kind = "";
    private LocalDate firstDay, lastDay;
    private boolean loading = true, failed;
    private int loadId;

    GroupHistoryPage(Context context, GlassUi glass, GroupChats engine, GroupChats.Group group,
                     Function<String, String> memberName, Runnable back, Consumer<String> jump) {
        super(context);
        this.glass = glass;
        this.engine = engine;
        this.group = group;
        this.memberName = memberName;
        var locale = getResources().getConfiguration().getLocales().get(0);
        dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale);
        stampFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale).withZone(zone);
        setOrientation(VERTICAL);
        setPadding(dp(12), dp(6), dp(12), dp(4));
        setFocusableInTouchMode(true);
        addView(new DetailHeader(context, glass, string(R.string.gh_title), group.title(), back, null));

        query = new EditText(context);
        query.setSingleLine(true);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setHint(R.string.gh_query);
        query.setMinHeight(AppTheme.touchSize(context));
        query.setPaddingRelative(dp(16), 0, dp(16), 0);
        GlassInput.style(query, glass);
        glass.text(query, 16, INK);
        query.setHintTextColor(glass.ink(MUTED));
        query.setOnEditorActionListener((field, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });
        addView(query, new LayoutParams(-1, -2));

        var strip = new HorizontalScrollView(context);
        strip.setHorizontalScrollBarEnabled(false);
        var filters = new LinearLayout(context);
        filters.setPaddingRelative(0, dp(6), 0, dp(6));
        people = chip(filters, this::choosePerson);
        media = chip(filters, this::chooseMedia);
        files = chip(filters, this::chooseFile);
        time = chip(filters, this::chooseTime);
        strip.addView(filters);
        addView(strip, new LayoutParams(-1, -2));

        var body = new FrameLayout(context);
        list = new ListView(context);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setAdapter(results);
        list.setOnItemClickListener((parent, child, position, id) -> {
            hideKeyboard();
            jump.accept(results.getItem(position).id());
        });
        body.addView(ElasticViewport.wrap(list), new FrameLayout.LayoutParams(-1, -1));
        empty = label(15, MUTED);
        empty.setGravity(Gravity.CENTER);
        body.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        addView(body, new LayoutParams(-1, 0, 1));
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { applyFilters(); }
            public void afterTextChanged(Editable s) {}
        });
        applyFilters();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        int request = ++loadId;
        var scope = WorldScope.capture(getContext());
        new Thread(() -> {
            try {
                var snapshot = engine.history(group.id());
                post(() -> {
                    if (request != loadId || !scope.current(getContext())) return;
                    history = snapshot;
                    loading = failed = false;
                    applyFilters();
                });
            } catch (Exception error) {
                android.util.Log.w("GroupHistory", "Could not load group messages", error);
                post(() -> {
                    if (request != loadId) return;
                    failed = true;
                    loading = false;
                    applyFilters();
                });
            }
        }, "group-history").start();
    }

    @Override protected void onDetachedFromWindow() {
        ++loadId;
        super.onDetachedFromWindow();
    }

    private void choosePerson(View anchor) {
        var menu = menu(anchor);
        option(menu, string(R.string.gh_anyone), sender == null, () -> sender = null);
        var participants = new LinkedHashSet<String>();
        participants.add("");
        participants.addAll(group.members());
        for (var message : history) participants.add(message.sender());
        for (var id : participants) option(menu, displayName(id), id.equals(sender), () -> sender = id);
        show(anchor, menu);
    }

    private void chooseMedia(View anchor) {
        var menu = menu(anchor);
        option(menu, string(R.string.gh_all_types), kind.isEmpty(), () -> setKind("", null));
        for (String category : List.of("media", "image", "video", "audio")) {
            option(menu, kindName(category), category.equals(kind), () -> setKind(category, null));
        }
        show(anchor, menu);
    }

    private void chooseFile(View anchor) {
        var menu = menu(anchor);
        option(menu, string(R.string.gh_all_types), kind.isEmpty(), () -> setKind("", null));
        option(menu, string(R.string.gh_all_files), kind.equals("file") && fileExtension == null, () -> setKind("file", null));
        var extensions = new TreeSet<String>();
        for (var message : history) {
            if (message.kind().equals("file")) {
                String extension = extensionOf(message.attachmentName());
                if (!extension.isEmpty()) extensions.add(extension);
            }
        }
        for (String extension : extensions) {
            option(menu, extension.toUpperCase(Locale.ROOT), extension.equals(fileExtension), () -> setKind("file", extension));
        }
        show(anchor, menu);
    }

    private void setKind(String value, String extension) {
        kind = value;
        fileExtension = extension;
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private void chooseTime(View anchor) {
        LocalDate today = LocalDate.now(zone);
        var menu = menu(anchor);
        option(menu, string(R.string.gh_any_date), firstDay == null, () -> setDates(null, null));
        option(menu, string(R.string.gh_today), today.equals(firstDay) && today.equals(lastDay), () -> setDates(today, today));
        option(menu, string(R.string.gh_week), today.minusDays(6).equals(firstDay) && today.equals(lastDay),
                () -> setDates(today.minusDays(6), today));
        option(menu, string(R.string.gh_month), today.minusDays(29).equals(firstDay) && today.equals(lastDay),
                () -> setDates(today.minusDays(29), today));
        menu.getMenu().add(0, menu.getMenu().size() + 1, 0, R.string.gh_range).setOnMenuItemClickListener(item -> {
            pickDay(R.string.gh_from, firstDay == null ? today : firstDay, null, from -> {
                LocalDate initial = lastDay != null && !lastDay.isBefore(from) ? lastDay : from;
                pickDay(R.string.gh_to, initial, from, to -> {
                    setDates(from, to);
                    applyFilters();
                });
            });
            return true;
        });
        show(anchor, menu);
    }

    private void setDates(LocalDate from, LocalDate to) {
        firstDay = from;
        lastDay = to;
    }

    private void pickDay(int title, LocalDate initial, LocalDate minimum, Consumer<LocalDate> next) {
        var dialog = new DatePickerDialog(getContext(), (picker, year, month, day) ->
                next.accept(LocalDate.of(year, month + 1, day)), initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
        dialog.setTitle(title);
        if (minimum != null) dialog.getDatePicker().setMinDate(minimum.atStartOfDay(zone).toInstant().toEpochMilli());
        dialog.show();
    }

    private PopupMenu menu(View anchor) {
        hideKeyboard();
        return new PopupMenu(getContext(), anchor);
    }

    private void option(PopupMenu menu, String text, boolean selected, Runnable select) {
        menu.getMenu().add(0, menu.getMenu().size() + 1, 0, text).setCheckable(true).setChecked(selected).setOnMenuItemClickListener(item -> {
            select.run();
            applyFilters();
            return true;
        });
    }

    private void show(View anchor, PopupMenu menu) {
        if (glass.fullGlass()) GlassContactMenu.show(anchor, menu.getMenu(), glass);
        else menu.show();
    }

    private void applyFilters() {
        setChip(people, R.string.gh_people, sender == null ? null : displayName(sender));
        setChip(media, R.string.gh_media, kind.isEmpty() || kind.equals("file") ? null : kindName(kind));
        setChip(files, R.string.gh_files, !kind.equals("file") ? null
                : fileExtension == null ? string(R.string.gh_all_files) : fileExtension.toUpperCase(Locale.ROOT));
        String dates = firstDay == null ? null : dayFormat.format(firstDay);
        if (firstDay != null && !firstDay.equals(lastDay)) dates += " – " + dayFormat.format(lastDay);
        setChip(time, R.string.gh_time, dates);
        String needle = query.getText().toString().strip().toLowerCase(Locale.ROOT);
        long start = firstDay == null ? 0 : firstDay.atStartOfDay(zone).toInstant().toEpochMilli();
        long end = lastDay == null ? 0 : lastDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        var matches = new ArrayList<GroupChats.Message>();
        for (var message : history) {
            if (sender != null && !sender.equals(message.sender())) continue;
            if (firstDay != null && (message.createdAt() <= 0 || message.createdAt() < start || message.createdAt() >= end)) continue;
            String mediaKind = "voice".equals(message.kind()) ? "audio" : message.kind();
            if (!kind.isEmpty() && !(kind.equals("media") ? isMedia(mediaKind) : kind.equals(mediaKind))) continue;
            if (fileExtension != null && !fileExtension.equals(extensionOf(message.attachmentName()))) continue;
            if (!needle.isEmpty() && !message.text().toLowerCase(Locale.ROOT).contains(needle)
                    && !message.attachmentName().toLowerCase(Locale.ROOT).contains(needle)) continue;
            matches.add(message);
        }
        visible = matches;
        results.notifyDataSetChanged();
        list.setSelection(0);
        empty.setText(loading ? R.string.shell_loading : failed ? R.string.group_storage_error : R.string.gh_no_results);
        empty.setVisibility(visible.isEmpty() ? VISIBLE : GONE);
    }

    private static boolean isMedia(String value) {
        return value.equals("image") || value.equals("video") || value.equals("audio");
    }

    private String kindName(String value) {
        return string(switch (value) {
            case "image" -> R.string.gh_images;
            case "video" -> R.string.gh_videos;
            case "audio", "voice" -> R.string.gh_audio;
            case "file" -> R.string.gh_files;
            default -> R.string.gh_all_media;
        });
    }

    private TextView chip(LinearLayout bar, OnClickListener listener) {
        var chip = label(14, INK);
        chip.setGravity(Gravity.CENTER);
        chip.setPaddingRelative(dp(11), 0, dp(11), 0);
        chip.setMinWidth(AppTheme.touchSize(getContext()));
        chip.setMinHeight(AppTheme.touchSize(getContext()));
        chip.setOnClickListener(listener);
        chip.setFocusable(true);
        var slot = new LayoutParams(-2, -2);
        if (bar.getChildCount() > 0) slot.setMarginStart(dp(8));
        bar.addView(chip, slot);
        return chip;
    }

    private void setChip(TextView chip, int label, String value) {
        String text = value == null ? string(label) : value;
        if (text.contentEquals(chip.getText()) && chip.isSelected() == (value != null)) return;
        chip.setSelected(value != null);
        chip.setText(text);
        chip.setContentDescription(value == null ? string(label) : string(label) + " · " + value);
        chip.setBackground(glass.controlDrawable(chip, value == null ? 0xb5e8f0ee : 0xe8a5d8be));
    }

    private String displayName(String id) {
        if (id.isEmpty()) return string(R.string.gh_me);
        String value = memberName.apply(id);
        return value == null || value.isBlank() ? id : value;
    }

    private void hideKeyboard() {
        if (!query.hasFocus()) return;
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        query.clearFocus();
        requestFocus();
    }

    private String string(int resource) { return getContext().getString(resource); }
    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private TextView label(int sp, int ink) {
        var label = new TextView(getContext());
        glass.text(label, sp, ink);
        return label;
    }

    private final class Results extends BaseAdapter {
        public int getCount() { return visible.size(); }
        public GroupChats.Message getItem(int position) { return visible.get(position); }
        public long getItemId(int position) { return position; }
        public View getView(int position, View recycled, ViewGroup parent) {
            var row = recycled == null ? new ResultRow() : (ResultRow) recycled;
            row.bind(getItem(position));
            return row;
        }
    }

    private final class ResultRow extends FrameLayout {
        final TextView who, when, excerpt;

        ResultRow() {
            super(GroupHistoryPage.this.getContext());
            setPadding(0, dp(3), 0, dp(4));
            var surface = glass.panel(18, 0xadffffff);
            var block = new LinearLayout(getContext());
            block.setOrientation(VERTICAL);
            block.setPadding(dp(14), dp(10), dp(14), dp(10));
            var heading = new LinearLayout(getContext());
            heading.setGravity(Gravity.CENTER_VERTICAL);
            who = label(15, INK);
            who.setTypeface(who.getTypeface(), Typeface.BOLD);
            who.setSingleLine();
            who.setEllipsize(TextUtils.TruncateAt.END);
            heading.addView(who, new LinearLayout.LayoutParams(0, -2, 1));
            when = label(12, MUTED);
            heading.addView(when);
            block.addView(heading);
            excerpt = label(15, INK);
            excerpt.setMaxLines(3);
            excerpt.setEllipsize(TextUtils.TruncateAt.END);
            excerpt.setPadding(0, dp(4), 0, 0);
            block.addView(excerpt);
            surface.addView(block);
            addView(surface);
        }

        void bind(GroupChats.Message message) {
            who.setText(displayName(message.sender()));
            when.setText(message.createdAt() > 0 ? stampFormat.format(Instant.ofEpochMilli(message.createdAt())) : string(R.string.gh_undated));
            String text = message.text();
            if (!message.kind().equals("text")) {
                String filename = message.attachmentName();
                String prefix = "[" + kindName(message.kind()) + "]";
                text = filename.isBlank() || filename.equals(text) ? prefix + " " + text : prefix + " " + filename + "  " + text;
            }
            excerpt.setText(text);
        }
    }
}
