package com.campusshowcase.host;

import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class GroupChatPage extends LinearLayout implements VoiceComposer.Actions {
    private static final int INK = 0xff163b35;
    private static final int SECONDARY = 0xff45635b;
    private static final int MARGIN = 8;

    private record Bubble(View row, FrameLayout panel, TextView text, LinearLayout body) {}

    private final GlassUi glass;
    private final GroupChats engine;
    private final GroupChats.Group group;
    private final SharedPreferences preferences;
    private final String draftKey;
    private final Drawable.ConstantState selfPortrait;
    private final ScrollView timeline;
    private final LinearLayout transcript, messages;
    private final FrameLayout preview;
    private final TextView empty, status;
    private final EditText input;
    private final View send;
    private final View latest;
    private final Consumer<String> openAttachment;
    private final VoiceComposer composer;
    private final FrameLayout attachmentPreview, quotePreview;
    private final TextView quoteCaption;
    private final LinearLayout selectionBar;
    private final LinkedHashSet<String> selected = new LinkedHashSet<>();
    private final Map<String, GroupChats.Message> storedMessages = new LinkedHashMap<>();
    private final VoiceNotes notes;
    private final GroupSpeech speech;
    private ChatMessageActions actions;
    private Consumer<List<ChatTimeline.Row>> forward;
    private Consumer<ChatAttachments.Source> chooseAttachment;
    private Runnable microphonePermission;
    private ChatAttachments.Item attachment;
    private Runnable attachmentSent;
    private ChatTimeline.Quote quote;
    private BubbleSelection bubbleSelection;
    private String speaking = "";
    private String voicePath, voiceTranscript;
    private long voiceDuration;
    private boolean reviewVoice;
    private String anchorId;
    private final Map<String, View> rows = new LinkedHashMap<>();
    private final Consumer<Boolean> changed = reload -> refresh(reload, false);
    private Bubble streaming;
    private String streamingSender = "";
    private int localError;

    GroupChatPage(Context context, GlassUi glass, GroupChats engine, GroupChats.Group group, String anchorId,
                  Runnable back, Runnable settings, Runnable pickFile, Consumer<String> openAttachment) {
        super(context);
        this.glass = glass;
        this.engine = engine;
        this.group = group;
        this.anchorId = anchorId;
        this.openAttachment = openAttachment;
        preferences = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        draftKey = "group:draft:" + group.id();
        var portrait = new ImageView(context);
        UserProfile.showAvatar(portrait, UserProfile.load(context).avatar);
        selfPortrait = portrait.getDrawable().getConstantState();

        setOrientation(VERTICAL);
        setPadding(dp(8), dp(6), dp(8), dp(5));
        var options = glass.navIcon("settings", context.getString(R.string.group_settings), settings);
        var header = new DetailHeader(context, glass, group.displayTitle(),
                context.getString(R.string.group_member_count, group.members().size()), back, options);
        var avatar = new GlassPortrait(context, glass, 0xbde0efe6);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatar.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        GroupAvatar.apply(avatar, group.members(), glass, group.avatar());
        var headerLabels = column();
        headerLabels.setGravity(Gravity.CENTER_VERTICAL);
        while (header.identity.getChildCount() > 0) {
            View entry = header.identity.getChildAt(0);
            header.identity.removeViewAt(0);
            headerLabels.addView(entry);
        }
        header.identity.setOrientation(HORIZONTAL);
        var portraitSlot = new LayoutParams(dp(36), dp(36));
        portraitSlot.setMarginEnd(dp(8));
        header.identity.addView(avatar, portraitSlot);
        header.identity.addView(headerLabels, new LayoutParams(-2, -2));
        addView(header, new LayoutParams(-1, -2));

        transcript = column();
        transcript.setPadding(dp(5), dp(12), dp(5), dp(8));
        empty = label(14, SECONDARY);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(12), dp(12), dp(12), dp(12));
        empty.setText(R.string.group_chat_content_empty);
        transcript.addView(empty, new LayoutParams(-1, -2));
        messages = column();
        transcript.addView(messages, new LayoutParams(-1, -2));
        preview = new FrameLayout(context);
        preview.setVisibility(GONE);
        transcript.addView(preview, new LayoutParams(-1, -2));
        timeline = ElasticViewport.vertical(context);
        timeline.setVerticalScrollBarEnabled(false);
        timeline.addView(transcript);
        addView(ElasticViewport.wrap(timeline), new LayoutParams(-1, 0, 1));

        var latestLabel = label(14, INK);
        latestLabel.setText(R.string.group_return_latest);
        latestLabel.setGravity(Gravity.CENTER);
        latestLabel.setMinHeight(AppTheme.touchSize(context));
        latestLabel.setOnClickListener(v -> showLatest());
        latestLabel.setFocusable(true);
        latest = latestLabel;
        latest.setVisibility(anchorId == null ? GONE : VISIBLE);
        addView(latest, new LayoutParams(-1, -2));

        status = label(12, SECONDARY);
        status.setGravity(Gravity.CENTER);
        status.setMinHeight(dp(21));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(status, new LayoutParams(-1, -2));

        chooseAttachment = source -> pickFile.run();
        input = new EditText(context);
        input.setSingleLine(false);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMaxLines(4);
        input.setHint(R.string.chat_ui_input);
        input.setHintTextColor(glass.ink(SECONDARY));
        input.setPadding(dp(12), dp(6), 0, dp(6));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(GroupChats.MESSAGE_LIMIT)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        glass.text(input, 16, INK);
        input.setText(preferences.getString(draftKey, ""));
        input.setSelection(input.length());
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEND) return false;
            submit();
            return true;
        });
        attachmentPreview = new FrameLayout(context);
        attachmentPreview.setVisibility(GONE);
        addView(attachmentPreview, new LayoutParams(-1, -2));
        quotePreview = glass.panel(17, 0xccf1f8ef);
        quoteCaption = label(14, SECONDARY);
        quoteCaption.setMaxLines(2);
        quoteCaption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        quotePreview.addView(previewRow(quoteCaption, "reply", R.string.chat_ui_cancel_quote, this::clearQuote));
        quotePreview.setVisibility(GONE);
        addView(quotePreview, new LayoutParams(-1, -2));

        View plus = glass.icon("plus", context.getString(R.string.chat_ui_more_actions), null);
        plus.setOnClickListener(this::plusMenu);
        send = glass.icon("send", context.getString(R.string.chat_ui_send), this::submit);
        composer = new VoiceComposer(this, glass, this, input, plus, null, send);
        addView(composer, new LayoutParams(-1, -2));
        selectionBar = new LinearLayout(context);
        selectionBar.setGravity(Gravity.CENTER);
        selectionButton("copy", R.string.chat_ui_copy, () -> copy(selectedRows().stream().map(ChatTimeline.Row::text)
                .collect(java.util.stream.Collectors.joining("\n"))));
        selectionButton("forward", R.string.chat_ui_forward, () -> applySelection(forward));
        selectionButton("bookmark", R.string.chat_ui_favorite, () -> applySelection(this::favorite));
        selectionButton("close", R.string.chat_ui_cancel, this::clearSelection);
        selectionBar.setVisibility(GONE);
        addView(selectionBar, new LayoutParams(-1, -2));
        notes = new VoiceNotes(context, new VoiceNotes.Listener() {
            @Override public void onReady(String text, String path, long duration) {
                voicePath = path;
                voiceTranscript = text;
                voiceDuration = duration;
                if (reviewVoice || text.isEmpty()) composer.ready(text, path != null);
                else submitVoiceReview(true, text);
            }

            @Override public void onError(String message) {
                composer.failed();
                notice(message);
            }

            @Override public void onStatus(String message) { notice(message); }
        });
        speech = new GroupSpeech(context, engine, group, this::notice, this::speechProgress);
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            public void onTextChanged(CharSequence text, int start, int before, int count) {}
            public void afterTextChanged(Editable text) {
                var edit = preferences.edit();
                if (text.length() == 0) edit.remove(draftKey);
                else edit.putString(draftKey, text.toString());
                edit.apply();
                updateSend(engine.progress(group.id()) != null);
            }
        });
        updateSend(engine.progress(group.id()) != null);
    }

    GroupChatPage wireActions(ChatMessageActions actions, Consumer<List<ChatTimeline.Row>> forward,
                              Consumer<ChatAttachments.Source> pick, PhoneClient speechClient,
                              Runnable microphonePermission) {
        this.actions = actions;
        this.forward = forward;
        chooseAttachment = pick;
        this.microphonePermission = microphonePermission;
        speech.client = speechClient;
        return this;
    }

    boolean back() {
        if (ChatActionMenu.dismiss(this) || composer.back()) return true;
        if (selected.isEmpty()) return false;
        clearSelection();
        return true;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        engine.listen(group.id(), changed);
        refresh(true, true);
        if (anchorId != null) {
            View target = rows.get(anchorId);
            if (target == null) {
                status.setText(R.string.group_message_missing);
            } else {
                HostMotion.beforeDraw(this, () -> {
                    var bounds = new android.graphics.Rect(0, 0, target.getWidth(), target.getHeight());
                    timeline.offsetDescendantRectToMyCoords(target, bounds);
                    timeline.scrollTo(0, Math.max(0, bounds.top - (timeline.getHeight() - target.getHeight()) / 2));
                    target.setBackgroundColor(0x5544b69b);
                    target.postDelayed(() -> target.setBackgroundColor(android.graphics.Color.TRANSPARENT), 2300);
                });
            }
        }
    }

    @Override protected void onDetachedFromWindow() {
        engine.unlisten(group.id(), changed);
        speech.stop();
        cancelVoice();
        notes.close();
        super.onDetachedFromWindow();
    }

    private void submit() {
        if (!send.isEnabled()) return;
        String draft = input.getText().toString();
        if (attachment == null && draft.isBlank()) return;
        try {
            boolean sent = attachment == null ? engine.send(group, draft, quote)
                    : engine.sendAttachment(group, attachment, draft, quote);
            if (!sent) return;
            Runnable callback = attachmentSent;
            pendingAttachment(null, null, null, null, null);
            if (callback != null) callback.run();
            input.setText("");
            sent();
        } catch (Exception error) {
            localError = R.string.group_storage_error;
            Log.w("GroupChats", "Could not save group message", error);
            refresh(false, false);
        }
    }

    private void sent() {
        localError = 0;
        clearQuote();
        showLatest();
    }

    private void plusMenu(View anchor) {
        var menu = new PopupMenu(getContext(), anchor).getMenu();
        ChatActionMenu.addListItem(menu, getContext(), glass, R.string.group_chat_content_mention, "person",
                () -> anchor.post(() -> chooseMention(anchor)));
        for (var source : ChatAttachments.Source.values()) {
            int label = switch (source) {
                case CAMERA -> R.string.chat_ui_camera;
                case IMAGE -> R.string.chat_ui_photo;
                case FILE -> R.string.chat_ui_file;
            };
            String icon = switch (source) {
                case CAMERA -> "camera";
                case IMAGE -> "photo";
                case FILE -> "document";
            };
            ChatActionMenu.addListItem(menu, getContext(), glass, label, icon, () -> chooseAttachment.accept(source))
                    .setEnabled(attachment == null);
        }
        ChatActionMenu.show(this, anchor, menu, glass, 1, Float.NaN, Float.NaN, null);
    }

    void pendingAttachment(ChatAttachments.Item item, String path, Runnable open, Runnable remove, Runnable onSent) {
        attachment = item;
        attachmentSent = onSent;
        attachmentPreview.removeAllViews();
        attachmentPreview.setVisibility(item == null ? GONE : VISIBLE);
        if (item != null) {
            var caption = label(14, INK);
            caption.setText(item.name());
            caption.setMaxLines(2);
            caption.setOnClickListener(v -> open.run());
            var panel = glass.panel(17, 0xccf1f8ef);
            var row = previewRow(caption, item.mime().startsWith("image/") ? "photo" : "document",
                    R.string.chat_attachment_remove, () -> {
                        pendingAttachment(null, null, null, null, null);
                        remove.run();
                    });
            if (path != null && item.mime().startsWith("image/")) {
                ImageView tile = ChatImages.tile(getContext(), dp(6));
                row.removeViewAt(0);
                row.addView(tile, 0, new LayoutParams(dp(38), dp(38)));
                ChatImages.load(tile, path, dp(76), true, loaded -> {});
                tile.setOnClickListener(view -> open.run());
            }
            panel.addView(row);
            attachmentPreview.addView(panel);
        }
        updateSend(engine.progress(group.id()) != null);
    }

    private LinearLayout previewRow(TextView caption, String glyph, int dismissLabel, Runnable dismiss) {
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(dp(12), 0, dp(4), 0);
        row.addView(glass.glyph(glyph, SECONDARY), dp(18), dp(18));
        var text = new LayoutParams(0, -2, 1);
        text.setMarginStart(dp(8));
        row.addView(caption, text);
        int touch = AppTheme.touchSize(getContext());
        row.addView(glass.icon("close", getContext().getString(dismissLabel), dismiss), touch, touch);
        return row;
    }

    void showLatest() {
        if (anchorId != null) {
            anchorId = null;
            rows.clear();
            storedMessages.clear();
            messages.removeAllViews();
            latest.setVisibility(GONE);
        }
        refresh(true, true);
    }

    private void chooseMention(View anchor) {
        var menu = new PopupMenu(getContext(), anchor).getMenu();
        for (int index = 0; index < group.members().size(); index++) {
            String name = GroupChats.name(group.members().get(index));
            menu.add(0, index + 1, index, name).setOnMenuItemClickListener(item -> {
                insertMention(name);
                return true;
            });
        }
        GlassContactMenu.show(anchor, menu, glass);
    }

    private void insertMention(String name) {
        Editable text = input.getText();
        int start = input.getSelectionStart();
        int end = input.getSelectionEnd();
        if (start < 0 || end < 0) start = end = text.length();
        int from = Math.min(start, end);
        int to = Math.max(start, end);
        if (from > 0 && from == to && (text.charAt(from - 1) == '@' || text.charAt(from - 1) == '＠'))
            from--;
        String prefix = from > 0 && !Character.isWhitespace(text.charAt(from - 1)) ? " " : "";
        String mention = prefix + "@" + name + " ";
        if (text.length() - (to - from) + mention.length() > GroupChats.MESSAGE_LIMIT) {
            input.setError(getContext().getString(R.string.group_chat_content_limit, GroupChats.MESSAGE_LIMIT));
            return;
        }
        text.replace(from, to, mention);
        input.setSelection(from + mention.length());
        focusInput();
    }

    private void refresh(boolean reload, boolean forceFollow) {
        int previousScroll = timeline.getScrollY();
        boolean follow = anchorId == null && (forceFollow || !timeline.canScrollVertically(1));
        int removed = reload ? reloadMessages(!forceFollow && anchorId == null) : 0;
        GroupChats.Progress progress = engine.progress(group.id());
        updatePreview(anchorId == null ? progress : null);
        updateStatus(progress);
        updateSend(progress != null);
        if (follow || removed != 0) HostMotion.beforeDraw(this, () -> {
            if (!forceFollow && timeline.getScrollY() != previousScroll) return;
            timeline.scrollTo(0, follow ? transcript.getHeight() : Math.max(0, previousScroll - removed));
        });
    }

    private int reloadMessages(boolean speakNew) {
        int removed = 0;
        try {
            var stored = anchorId == null ? engine.messages(group.id()) : engine.messagesAround(group.id(), anchorId);
            if (localError == R.string.group_chat_content_history_error) localError = 0;
            var ids = new HashSet<String>();
            for (var message : stored) ids.add(message.id());
            var iterator = rows.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                if (ids.contains(entry.getKey())) continue;
                removed += entry.getValue().getHeight() + dp(MARGIN);
                messages.removeView(entry.getValue());
                storedMessages.remove(entry.getKey());
                selected.remove(entry.getKey());
                iterator.remove();
            }
            for (var message : stored) {
                if (rows.containsKey(message.id())) continue;
                Bubble bubble = bubble(message.sender(), bubbleText(message));
                View row = bubble.row();
                bindMessage(bubble, message);
                storedMessages.put(message.id(), message);
                rows.put(message.id(), row);
                messages.addView(row);
                if (speakNew) speech.auto(message);
            }
            empty.setVisibility(rows.isEmpty() ? VISIBLE : GONE);
            selectionBar.setVisibility(selected.isEmpty() ? GONE : VISIBLE);
        } catch (Exception error) {
            localError = R.string.group_chat_content_history_error;
            empty.setVisibility(GONE);
            Log.w("GroupChats", "Could not read group messages", error);
        }
        return removed;
    }

    private void updatePreview(GroupChats.Progress progress) {
        if (progress == null || progress.sender().isEmpty() || progress.partial().isBlank()) {
            if (streaming != null) {
                preview.removeAllViews();
                preview.setVisibility(GONE);
                streaming = null;
                streamingSender = "";
            }
        } else if (streaming == null || !streamingSender.equals(progress.sender())) {
            preview.removeAllViews();
            streaming = bubble(progress.sender(), progress.partial());
            streamingSender = progress.sender();
            preview.addView(streaming.row(), new FrameLayout.LayoutParams(-1, -2));
            preview.setVisibility(VISIBLE);
        } else if (!progress.partial().contentEquals(streaming.text().getText())) {
            streaming.text().setText(progress.partial());
        }
    }

    private void updateStatus(GroupChats.Progress progress) {
        String text = "";
        if (localError != 0) text = getContext().getString(localError);
        else if (progress != null) {
            text = progress.sender().isEmpty() ? getContext().getString(R.string.group_chat_content_waiting)
                    : getContext().getString(R.string.group_chat_content_replying, GroupChats.name(progress.sender()));
        } else {
            text = switch (engine.outcome(group.id())) {
                case QUIET -> getContext().getString(R.string.group_chat_content_quiet);
                case FAILED -> getContext().getString(R.string.group_chat_content_reply_error);
                case NONE -> "";
            };
        }
        if (!text.contentEquals(status.getText())) status.setText(text);
    }

    private void updateSend(boolean busy) {
        composer.setBusy(busy);
        send.setEnabled(!busy);
        send.setAlpha(!busy && (attachment != null || !input.getText().toString().isBlank()) ? 1f : .45f);
    }

    private String bubbleText(GroupChats.Message message) {
        return "voice".equals(message.kind()) ? timelineRow(message).text() : message.text();
    }

    private void bindMessage(Bubble bubble, GroupChats.Message message) {
        if (!"voice".equals(message.kind()) && !message.attachmentName().isEmpty()
                && !message.attachmentName().equals(message.text())) {
            var attachmentName = label(12, SECONDARY);
            attachmentName.setText(message.attachmentName());
            attachmentName.setSingleLine();
            attachmentName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            attachmentName.setPaddingRelative(dp(4), 0, dp(4), dp(3));
            bubble.body().addView(attachmentName, bubble.body().indexOfChild(bubble.panel()), new LayoutParams(-1, -2));
        }
        if (message.quote() != null) {
            var quoted = label(13, SECONDARY);
            quoted.setText(message.quote().author() + " · " + message.quote().text());
            quoted.setMaxLines(2);
            quoted.setEllipsize(android.text.TextUtils.TruncateAt.END);
            quoted.setPaddingRelative(dp(4), 0, dp(4), dp(3));
            bubble.body().addView(quoted, bubble.body().indexOfChild(bubble.panel()), new LayoutParams(-1, -2));
        }
        var location = new float[2];
        bubble.panel().setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                location[0] = event.getRawX();
                location[1] = event.getRawY();
            }
            return false;
        });
        bubble.panel().setOnLongClickListener(anchor -> {
            messageMenu(bubble, message, location[0], location[1]);
            return true;
        });
        bubble.panel().setOnClickListener(v -> {
            if (!selected.isEmpty()) toggle(message);
            else if ("voice".equals(message.kind())) replay(message, false);
            else if (!message.localKey().isEmpty()) openAttachment.accept(message.localKey());
        });
    }

    private void messageMenu(Bubble bubble, GroupChats.Message message, float x, float y) {
        FrameLayout anchor = bubble.panel();
        clearBubbleSelection();
        if ("text".equals(message.kind()) && bubble.text().length() > 0)
            bubbleSelection = new BubbleSelection(anchor, bubble.text(), timeline, glass.dark);
        BubbleSelection range = bubbleSelection;
        var menu = new PopupMenu(getContext(), anchor).getMenu();
        addAction(menu, R.string.chat_ui_copy, "copy", () -> copy(range == null ? message.text() : range.excerpt()));
        addAction(menu, R.string.chat_ui_forward, "forward", () -> forward.accept(List.of(timelineRow(message))))
                .setEnabled(forward != null);
        addAction(menu, R.string.chat_ui_recall, "recall", () -> recall(message))
                .setEnabled(canRecall(message));
        addAction(menu, R.string.chat_ui_favorite, "bookmark", () -> favorite(List.of(timelineRow(message))))
                .setEnabled(actions != null);
        addAction(menu, R.string.chat_ui_multi, "selectMessages", () -> toggle(message));
        addAction(menu, R.string.chat_ui_quote, "reply", () -> setQuote(message, range == null ? message.text() : range.excerpt()));
        addAction(menu, R.string.chat_ui_translate, "translate", () -> actions.translate(message.text()))
                .setEnabled(actions != null && !message.text().isBlank());
        boolean reply = !message.sender().isEmpty() && "text".equals(message.kind());
        addAction(menu, R.string.chat_ui_replay, "replayVoice", () -> replay(message, false))
                .setEnabled(reply || "voice".equals(message.kind()));
        addAction(menu, R.string.chat_ui_regenerate_voice, "sparkles", () -> replay(message, true)).setEnabled(reply);
        addAction(menu, R.string.chat_ui_rewind_short, "rewind", () -> continueFrom(message))
                .setEnabled(engine.progress(group.id()) == null);
        ChatActionMenu.show(this, anchor, menu, glass, 5, x, y, () -> {
            if (bubbleSelection == range) clearBubbleSelection();
        });
    }

    private MenuItem addAction(android.view.Menu menu, int title, String glyph, Runnable command) {
        return ChatActionMenu.addBubbleItem(menu, getContext(), glass, title, glyph, command);
    }

    private void clearBubbleSelection() {
        if (bubbleSelection == null) return;
        bubbleSelection.close();
        bubbleSelection = null;
    }

    private void copy(String text) {
        if (!text.isEmpty())
            getContext().getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("", text));
    }

    private void favorite(List<ChatTimeline.Row> rows) {
        if (actions != null) actions.favorite("group:" + group.id(), rows, row -> row.forward().author());
    }

    private boolean canRecall(GroupChats.Message message) {
        if (!"text".equals(message.kind()) || !message.sender().isEmpty() || engine.progress(group.id()) != null)
            return false;
        GroupChats.Message last = null;
        for (var item : storedMessages.values()) if (item.sender().isEmpty()) last = item;
        return last != null && last.id().equals(message.id());
    }

    private void recall(GroupChats.Message message) {
        try {
            if (!engine.recall(group, message)) {
                notice(getContext().getString(R.string.chat_ui_recall_unavailable));
                return;
            }
            speech.interrupt();
            input.setText(ChatPage.mergeRecalledText(input.getText().toString(), message.text()));
            input.setSelection(input.length());
            focusInput();
        } catch (Exception error) { notice(getContext().getString(R.string.group_storage_error)); }
    }

    private void continueFrom(GroupChats.Message message) {
        new android.app.AlertDialog.Builder(getContext()).setTitle(R.string.chat_ui_rewind)
                .setMessage(R.string.group_history_continue_prompt)
                .setPositiveButton(R.string.chat_ui_rewind_short, (dialog, which) -> {
                    try {
                        if (engine.continueFrom(group, message.id())) sent();
                    } catch (Exception error) { notice(getContext().getString(R.string.group_storage_error)); }
                }).setNegativeButton(R.string.chat_ui_cancel, null).show();
    }

    private void replay(GroupChats.Message message, boolean regenerate) {
        if ("voice".equals(message.kind())) {
            speech.interrupt();
            notes.play(recordingPath(message));
        } else {
            notes.stopPlayback();
            speech.play(message, regenerate);
        }
    }

    private void speechProgress(String message, float progress) {
        if (!message.isEmpty() && progress == 0f || message.equals(speaking)) return;
        View previous = rows.get(speaking);
        if (previous != null) previous.setActivated(false);
        speaking = message;
        View next = rows.get(message);
        if (next != null) next.setActivated(true);
    }

    private String recordingPath(GroupChats.Message message) {
        return new File(new File(getContext().getFilesDir(), "voice-notes"), message.localKey()).getAbsolutePath();
    }

    private String author(GroupChats.Message message) {
        if (!message.sender().isEmpty()) return GroupChats.name(message.sender());
        String name = UserProfile.load(getContext()).nickname;
        return name.isBlank() ? getContext().getString(R.string.gh_me) : name;
    }

    private ChatTimeline.Row timelineRow(GroupChats.Message message) {
        boolean self = message.sender().isEmpty();
        boolean voice = "voice".equals(message.kind());
        return new ChatTimeline.Row(message.id(), self ? ChatTimeline.Kind.USER : ChatTimeline.Kind.REPLY,
                message.text(), "", message.id(), "", "", -1, message.kind(), message.duration(),
                message.attachmentName(), voice ? "" : message.localKey(), voice ? recordingPath(message) : "", message.quote(),
                "", "", new ChatForward(group.displayTitle(), author(message)));
    }

    private void setQuote(GroupChats.Message message, String text) {
        quote = new ChatTimeline.Quote(author(message), text, message.id(), "", "", -1);
        quoteCaption.setText(quote.author() + " · " + quote.text());
        quotePreview.setVisibility(VISIBLE);
        focusInput();
    }

    private void focusInput() {
        composer.showKeyboard();
        input.requestFocus();
        input.post(() -> getContext().getSystemService(InputMethodManager.class)
                .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT));
    }

    private void clearQuote() {
        quote = null;
        quotePreview.setVisibility(GONE);
    }

    private void selectionButton(String glyph, int label, Runnable action) {
        int touch = AppTheme.touchSize(getContext());
        selectionBar.addView(glass.icon(glyph, getContext().getString(label), action), touch, touch);
    }

    private void toggle(GroupChats.Message message) {
        if (!selected.remove(message.id())) selected.add(message.id());
        rows.get(message.id()).setBackgroundColor(selected.contains(message.id()) ? 0x4444b69b : 0);
        selectionBar.setVisibility(selected.isEmpty() ? GONE : VISIBLE);
    }

    private List<ChatTimeline.Row> selectedRows() {
        var result = new ArrayList<ChatTimeline.Row>();
        for (var message : storedMessages.values()) if (selected.contains(message.id())) result.add(timelineRow(message));
        return result;
    }

    private void applySelection(Consumer<List<ChatTimeline.Row>> action) {
        if (action == null) return;
        var targets = selectedRows();
        clearSelection();
        action.accept(targets);
    }

    private void clearSelection() {
        for (String id : selected) {
            View row = rows.get(id);
            if (row != null) row.setBackgroundColor(0);
        }
        selected.clear();
        selectionBar.setVisibility(GONE);
    }

    @Override public boolean startVoice() {
        if (getContext().checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (microphonePermission != null) microphonePermission.run();
            return false;
        }
        if (attachment != null) {
            notice(getContext().getString(R.string.chat_attachment_one_at_a_time));
            return false;
        }
        speech.interrupt();
        reviewVoice = false;
        return notes.start(AsrVocabularyProvider.from(getContext(), "", group.displayTitle(), ""));
    }

    @Override public float voiceLevel() { return notes.level(); }

    @Override public void finishVoice(boolean convert) {
        reviewVoice = convert;
        notes.finishCapture();
    }

    @Override public void cancelVoice() {
        notes.onStop();
        if (voicePath != null) new File(voicePath).delete();
        voicePath = null;
        voiceTranscript = null;
        reviewVoice = false;
    }

    @Override public void submitVoiceReview(boolean original, String edited) {
        String text = original && voiceTranscript != null && !voiceTranscript.isBlank() ? voiceTranscript : edited.strip();
        if (text.isEmpty() || original && voicePath == null) {
            notice(getContext().getString(R.string.host_ui_empty_message));
            return;
        }
        try {
            boolean posted = original ? engine.sendVoice(group, text, voicePath, voiceDuration, quote) : engine.send(group, text, quote);
            if (!posted) {
                notice(getContext().getString(R.string.host_ui_send_unavailable));
                return;
            }
            if (original) voicePath = null;
            cancelVoice();
            composer.failed();
            sent();
        } catch (Exception error) { notice(getContext().getString(R.string.group_storage_error)); }
    }

    @Override public void translateVoiceReview(String text) {
        if (text.isBlank()) return;
        String language = AppLocale.selected(getContext());
        new Thread(() -> {
            try {
                String translated = engine.translate(text, language, new AgentHttp.Control());
                post(() -> { if (isAttachedToWindow()) composer.translation(text, translated); });
            } catch (Exception error) {
                post(() -> { if (isAttachedToWindow()) notice(getContext().getString(R.string.host_ui_translate_error)); });
            }
        }, "group-voice-translation").start();
    }

    private void notice(String message) { Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show(); }

    private Bubble bubble(String sender, String message) {
        boolean self = sender.isEmpty();
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.TOP);
        var margin = new LayoutParams(-1, -2);
        margin.bottomMargin = dp(MARGIN);
        row.setLayoutParams(margin);

        var photo = new GlassPortrait(getContext(), glass, 0xd9e6f0eb);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photo.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        var contact = ModelContacts.find(sender);
        if (self && selfPortrait != null) photo.setImageDrawable(selfPortrait.newDrawable(getResources()));
        else photo.setImageResource(contact == null ? R.drawable.campus_chat_logo : contact.portrait);
        var avatarSlot = new LayoutParams(dp(34), dp(34));
        if (self) avatarSlot.setMarginStart(dp(MARGIN));
        else {
            avatarSlot.setMarginEnd(dp(MARGIN));
            row.addView(photo, avatarSlot);
        }

        var body = column();
        if (!self) {
            var name = label(12, SECONDARY);
            name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            name.setPaddingRelative(dp(4), 0, dp(4), dp(3));
            name.setText(GroupChats.name(sender));
            body.addView(name);
        }
        var panel = glass.panel(18, self ? 0xeccee7d6 : 0xeaf8fbf7);
        var text = label(16, INK);
        text.setPadding(dp(13), dp(8), dp(13), dp(8));
        text.setText(message);
        panel.addView(text, new FrameLayout.LayoutParams(-2, -2));
        body.addView(panel, new LayoutParams(-2, -2));

        var space = new FrameLayout(getContext());
        space.setPaddingRelative(self ? dp(24) : 0, 0, self ? 0 : dp(24), 0);
        space.addView(body, new FrameLayout.LayoutParams(-2, -2, self ? Gravity.END : Gravity.START));
        row.addView(space, new LayoutParams(0, -2, 1));
        if (self) row.addView(photo, avatarSlot);
        return new Bubble(row, panel, text, body);
    }

    private LinearLayout column() {
        var column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        return column;
    }

    private TextView label(int size, int color) {
        var label = new TextView(getContext());
        glass.text(label, size, color);
        return label;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
