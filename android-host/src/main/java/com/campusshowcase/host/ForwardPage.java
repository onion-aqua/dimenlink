package com.campusshowcase.host;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

final class ForwardPage extends LinearLayout {
    record Recipient(String id, String name, int portrait, String conversationSince, String roomName, String preview) {}
    private record Target(Recipient recipient, View tile, TextView check) {}

    private static final int INK = 0xff163b35, MUTED = 0xff4a655d;
    private final Activity activity;
    private final GlassUi glass;
    private final List<Recipient> recipients;
    private final List<String> recent;
    private final int messageCount;
    private final BiConsumer<Recipient, Consumer<String>> send;
    private final IntConsumer done;
    private final List<Target> visible = new ArrayList<>();
    private final LinkedHashSet<Recipient> selected = new LinkedHashSet<>();
    private final HashSet<Recipient> submitted = new HashSet<>();
    private final LinearLayout results;
    private final EditText search;
    private final TextView mode, counter, sendLabel, feedback;
    private final View modeButton, sendButton;
    private boolean multi, sending;

    ForwardPage(Activity activity, GlassUi glass, List<Recipient> recipients, List<String> recent,
                int messageCount, Runnable back, BiConsumer<Recipient, Consumer<String>> send, IntConsumer done) {
        super(activity);
        this.activity = activity;
        this.glass = glass;
        this.recipients = recipients.stream().sorted(Comparator.comparing(Recipient::conversationSince).reversed())
                .collect(Collectors.toList());
        this.recent = recent;
        this.messageCount = messageCount;
        this.send = send;
        this.done = done;
        setOrientation(VERTICAL);
        setPadding(dp(16), dp(6), dp(16), dp(10));
        setFocusableInTouchMode(true);
        setClipChildren(false);

        var header = new FrameLayout(activity);
        TextView title = text(getContext().getString(R.string.shell_forward_title), 18, INK, true);
        title.setGravity(Gravity.CENTER);
        var middle = new FrameLayout.LayoutParams(-1, -1);
        middle.setMargins(dp(76), 0, dp(76), 0);
        header.addView(title, middle);
        TextView cancel = buttonText(getContext().getString(R.string.shell_cancel));
        header.addView(control(cancel, false, back), new FrameLayout.LayoutParams(dp(68), dp(48),
                Gravity.START | Gravity.CENTER_VERTICAL));
        mode = buttonText(getContext().getString(R.string.shell_multiselect));
        modeButton = control(mode, false, this::toggleMode);
        header.addView(modeButton, new FrameLayout.LayoutParams(dp(68), dp(48), Gravity.END | Gravity.CENTER_VERTICAL));
        addView(header, new LayoutParams(-1, dp(58)));

        var searchBox = new FrameLayout(activity);
        search = new EditText(activity);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setHint(getContext().getString(R.string.shell_forward_search));
        GlassInput.style(search, glass);
        glass.text(search, 15, INK);
        search.setHintTextColor(glass.ink(MUTED));
        search.setPadding(dp(42), 0, dp(12), 0);
        searchBox.addView(search, new FrameLayout.LayoutParams(-1, -1));
        var iconSlot = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.START | Gravity.CENTER_VERTICAL);
        iconSlot.setMarginStart(dp(14));
        searchBox.addView(glass.glyph("search", MUTED), iconSlot);
        var searchSlot = new LayoutParams(-1, dp(50));
        searchSlot.topMargin = dp(8);
        addView(searchBox, searchSlot);

        ScrollView scroll = ElasticViewport.vertical(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        results = column();
        results.setPadding(0, dp(12), 0, dp(4));
        scroll.addView(results);
        addView(ElasticViewport.wrap(scroll), new LayoutParams(-1, 0, 1));

        feedback = text("", 13, MUTED, false);
        feedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(feedback, new LayoutParams(-1, -2));
        feedback.setVisibility(GONE);
        var footer = glass.panel(24, 0xd5f0f8f6);
        var bar = new LinearLayout(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(6), dp(6), dp(6));
        counter = text("", 13, MUTED, false);
        bar.addView(counter, new LayoutParams(0, -2, 1));
        sendLabel = buttonText(getContext().getString(R.string.shell_forward));
        sendButton = control(sendLabel, true, this::confirm);
        var sendSlot = new LayoutParams(-2, dp(48));
        sendSlot.setMarginStart(dp(8));
        bar.addView(sendButton, sendSlot);
        footer.addView(bar, new FrameLayout.LayoutParams(-1, -2));
        var footerSlot = new LayoutParams(-1, -2);
        footerSlot.topMargin = dp(6);
        addView(footer, footerSlot);

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            public void onTextChanged(CharSequence text, int start, int before, int count) { populate(); }
            public void afterTextChanged(Editable text) {}
        });
        populate();
        requestFocus();
    }

    private void populate() {
        visible.clear();
        results.removeAllViews();
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) {
            List<Recipient> chats = recipients.stream().filter(p -> !p.conversationSince().isEmpty()).collect(Collectors.toList());
            var shortcuts = new ArrayList<Recipient>();
            for (String id : recent) {
                for (Recipient person : recipients) {
                    if (id.equals(person.id())) { shortcuts.add(person); break; }
                }
            }
            boolean hasForwardHistory = !shortcuts.isEmpty();
            if (!hasForwardHistory) shortcuts.addAll(chats.subList(0, Math.min(6, chats.size())));
            if (!shortcuts.isEmpty()) {
                heading(hasForwardHistory ? getContext().getString(R.string.shell_forward_recent) : getContext().getString(R.string.shell_forward_quick_select));
                var strip = new HorizontalScrollView(activity);
                strip.setHorizontalScrollBarEnabled(false);
                var row = new LinearLayout(activity);
                for (Recipient person : shortcuts) row.addView(recipientTile(person, true), new LayoutParams(dp(90), -2));
                strip.addView(row);
                results.addView(strip, new LayoutParams(-1, -2));
            }
            if (!chats.isEmpty()) addGroup(getContext().getString(R.string.shell_forward_recent_chats), chats);
            List<Recipient> others = recipients.stream().filter(p -> p.conversationSince().isEmpty()).collect(Collectors.toList());
            if (!others.isEmpty()) addGroup(getContext().getString(R.string.shell_character_contact), others);
            if (chats.isEmpty() && others.isEmpty()) heading(getContext().getString(R.string.shell_forward_no_contacts));
        } else {
            List<Recipient> matches = recipients.stream().filter(person ->
                    person.name().toLowerCase(Locale.ROOT).contains(query) ||
                            person.roomName().toLowerCase(Locale.ROOT).contains(query) ||
                            person.id().toLowerCase(Locale.ROOT).contains(query)).collect(Collectors.toList());
            if (matches.isEmpty()) heading(getContext().getString(R.string.shell_forward_no_match));
            else addGroup(getContext().getString(R.string.shell_search_results), matches);
        }
        updateSelection(false);
    }

    private void heading(String value) {
        TextView section = text(value, 15, INK, true);
        section.setPadding(dp(4), dp(8), 0, dp(8));
        results.addView(section, new LayoutParams(-1, -2));
    }

    private void addGroup(String title, List<Recipient> people) {
        heading(title);
        for (Recipient person : people) {
            var slot = new LayoutParams(-1, -2);
            slot.bottomMargin = dp(8);
            results.addView(recipientTile(person, false), slot);
        }
    }

    private View recipientTile(Recipient person, boolean shortcut) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(shortcut ? VERTICAL : HORIZONTAL);
        row.setGravity(shortcut ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
        row.setPadding(dp(shortcut ? 6 : 12), dp(5), dp(shortcut ? 6 : 14), dp(5));
        var portrait = new FrameLayout(activity);
        int imageSize = dp(shortcut ? 54 : 44);
        var image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImageResource(person.portrait());
        image.setBackground(outline(Color.TRANSPARENT, Color.TRANSPARENT));
        image.setClipToOutline(true);
        portrait.addView(image, new FrameLayout.LayoutParams(imageSize, imageSize, Gravity.BOTTOM | Gravity.RIGHT));
        var check = text("", 12, Color.WHITE, true);
        check.setGravity(Gravity.CENTER);
        check.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        portrait.addView(check, new FrameLayout.LayoutParams(dp(19), dp(19), Gravity.TOP | Gravity.LEFT));
        var avatarSlot = new LayoutParams(imageSize + dp(4), imageSize + dp(4));
        avatarSlot.setMarginEnd(shortcut ? 0 : dp(12));
        row.addView(portrait, avatarSlot);
        var words = column();
        TextView name = text(person.name(), shortcut ? 13 : 16, INK, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        if (shortcut) {
            name.setGravity(Gravity.CENTER);
            name.setPadding(0, dp(6), 0, 0);
        }
        words.addView(name, new LayoutParams(-1, -2));
        String detail = person.preview().isEmpty() ? person.roomName() : person.preview();
        if (!shortcut && !detail.isEmpty()) {
            TextView snippet = text(detail, 12, MUTED, false);
            snippet.setSingleLine(true);
            snippet.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(snippet, new LayoutParams(-1, -2));
        }
        row.addView(words, shortcut ? new LayoutParams(-1, -2) : new LayoutParams(0, -2, 1));
        View tile = row;
        if (!shortcut) {
            var material = glass.panel(20, 0xa9f2f8f7);
            material.addView(row, new FrameLayout.LayoutParams(-1, -2));
            tile = material;
        }
        tile.setMinimumHeight(dp(54));
        tile.setFocusable(true);
        tile.setOnClickListener(view -> choose(person));
        HostMotion.press(tile);
        visible.add(new Target(person, tile, check));
        return tile;
    }

    private void toggleMode() {
        multi = !multi;
        if (!multi && selected.size() > 1) {
            Recipient first = selected.iterator().next();
            selected.clear();
            selected.add(first);
        }
        updateSelection(true);
    }

    private void choose(Recipient person) {
        if (sending || submitted.contains(person)) return;
        if (!selected.remove(person)) {
            if (!multi) selected.clear();
            selected.add(person);
        }
        updateSelection(false);
    }

    private void updateSelection(boolean reveal) {
        mode.setText(multi ? getContext().getString(R.string.shell_single_select) : getContext().getString(R.string.shell_multiselect));
        modeButton.setEnabled(!sending);
        for (Target target : visible) {
            boolean chosen = selected.contains(target.recipient());
            boolean alreadySent = submitted.contains(target.recipient());
            target.tile().setSelected(chosen);
            target.tile().setEnabled(!sending && !alreadySent);
            target.tile().setAlpha(alreadySent ? .48f : 1f);
            int state = alreadySent ? R.string.shell_forward_queued
                    : chosen ? R.string.shell_forward_selected : R.string.shell_forward_unselected;
            target.tile().setContentDescription(getContext().getString(state, target.recipient().name()));
            TextView check = target.check();
            boolean show = multi || chosen || alreadySent;
            check.setVisibility(show ? VISIBLE : INVISIBLE);
            check.setText(chosen || alreadySent ? "✓" : "");
            check.setTextColor(Color.WHITE);
            boolean checked = chosen || alreadySent;
            int ring = checked || glass.dark ? 0xeef1faf8 : 0xff31584f;
            check.setBackground(outline(checked ? 0xff2e826d : glass.dark ? 0xb921353b : 0xdaf2faf8, ring));
            if (show && reveal && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                check.setScaleX(.55f);
                check.setScaleY(.55f);
                check.animate().scaleX(1f).scaleY(1f).setDuration(180).start();
            }
        }
        counter.setText(getContext().getString(R.string.shell_forward_count, messageCount, selected.size()));
        sendLabel.setText(sending ? getContext().getString(R.string.shell_forward_sending) : selected.isEmpty() ? getContext().getString(R.string.shell_forward) : getContext().getString(R.string.shell_forward_button_count, selected.size()));
        sendButton.setEnabled(!sending && !selected.isEmpty() && messageCount > 0);
        sendButton.setAlpha(sendButton.isEnabled() ? 1f : .48f);
    }

    private void confirm() {
        if (sending || selected.isEmpty()) return;
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
        sending = true;
        feedback.setVisibility(GONE);
        updateSelection(false);
        submit(List.copyOf(selected), 0, new ArrayList<>());
    }

    private void submit(List<Recipient> batch, int index, List<String> failures) {
        if (index == batch.size()) {
            sending = false;
            if (!isAttachedToWindow()) return;
            if (failures.isEmpty()) done.accept(submitted.size());
            else {
                feedback.setText(TextUtils.join("\n", failures));
                feedback.setVisibility(VISIBLE);
                updateSelection(false);
            }
            return;
        }
        Recipient person = batch.get(index);
        send.accept(person, error -> {
            if (error.isEmpty()) {
                submitted.add(person);
                selected.remove(person);
            } else failures.add(person.name() + " · " + error);
            submit(batch, index + 1, failures);
        });
    }

    private GradientDrawable outline(int color, int stroke) {
        var drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        if (stroke != Color.TRANSPARENT) drawable.setStroke(1, stroke);
        return drawable;
    }

    private View control(TextView label, boolean primary, Runnable action) {
        var panel = glass.control(primary ? 0xc791ceb9 : 0xb8dae5e6);
        panel.addView(label, new FrameLayout.LayoutParams(-1, -1));
        panel.setOnClickListener(view -> action.run());
        panel.setFocusable(true);
        return panel;
    }

    private TextView buttonText(String value) {
        TextView label = text(value, 14, INK, true);
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(12), 0, dp(12), 0);
        label.setMinWidth(dp(66));
        return label;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        var label = new TextView(activity);
        label.setText(value);
        if (bold) label.setTypeface(label.getTypeface(), Typeface.BOLD);
        glass.text(label, size, color);
        return label;
    }

    private LinearLayout column() {
        var layout = new LinearLayout(activity);
        layout.setOrientation(VERTICAL);
        return layout;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
