package com.campusshowcase.host;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.Layout;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import org.json.JSONObject;

final class ChatPage extends LinearLayout {
    enum MessageAction { FORWARD, RECALL, FAVORITE, TRANSLATE, REPLAY, REGENERATE_SPEECH, PLAY_EXISTING, REWIND }
    enum PlusAction { CAMERA, IMAGE, FILE, SELFIE, SUGGEST_REPLY, CONTINUE }
    enum AppointmentAction { ACCEPT, EDIT, REJECT }

    interface Actions extends VoiceComposer.Actions {
        void back();
        void profile();
        void more();
        void call(boolean video);
        void send();
        boolean sendSticker(ChatStickers.Sticker sticker);
        void messageAction(MessageAction action, List<ChatTimeline.Row> rows);
        void plusAction(PlusAction action);
        void openAttachment(ChatTimeline.Row row);
        boolean beginAudioSeek(String bubble);
        void seekAudio(String bubble, float fraction);
        void cancelAudioSeek(String bubble);
        void appointmentAction(AppointmentAction action, String id);
    }

    private static final int INK = 0xff163b35, SECONDARY = 0xff45635b;
    private static final int BUBBLE_RADIUS_DP = 17;
    private static final int HEADER_GLASS = 0xd6f7faf4;
    private static final android.util.LruCache<String, List<String>> RECENT_TOPICS = new android.util.LruCache<>(32);
    private final GlassUi glass;
    private final ModelContacts.Person person;
    private final ScrollView timeline;
    private final LinearLayout history;
    private final FrameLayout narrative;
    final ChatTimeline messages = new ChatTimeline();
    private List<ChatTimeline.Row> displayed = Collections.emptyList();
    private final HashMap<String, MessageView> views = new HashMap<>();
    private final Actions actions;
    private final String contactName;
    private StateAvatarOverlay stateAvatar;
    private final UserProfile selfProfile;
    private final Drawable.ConstantState selfPortrait;
    private final HashSet<String> selected = new HashSet<>();
    private final View composerArea;
    private final View stickerToggle;
    private ChatStickerPanel stickerPanel;
    private final TextView[] promptCaptions = new TextView[3];
    private final View[] promptButtons = new View[3];
    private B6Client assistClient;
    private String topicsForReply = "";
    private boolean loadingTopics, suggestingReply, continuing;
    private int suggestionRequest;
    private final FrameLayout pendingAttachment;
    private final View selectionBar;
    private final TextView selectionCount;
    private final View quotePreview;
    private final TextView quoteCaption;
    private ChatTimeline.Quote quote;
    private String quoteKey;
    private BubbleSelection bubbleSelection;
    private String translationLanguage = "none";
    private boolean translationOnly;
    private boolean showNarration;
    private String stickerToFocus = "";
    private JSONObject lastView;
    private String playingBubble = "";
    private float playbackProgress;

    private final class MessageView {
        final View root;
        final TextView text, time, quoted, translation;
        final View divider, translationBadge;
        final MessageCheck check;
        ImageView thumbnail;
        Drawable audioFill;
        TextView encounterTitle, encounterDetail, encounterStatus;
        View appointmentActions;
        ChatTimeline.Row bound;

        MessageView(View root, TextView text) {
            this(root, text, null, null, null, null, null, null);
        }

        MessageView(View root, TextView text, TextView time, TextView quoted, MessageCheck check,
                    TextView translation, View divider, View translationBadge) {
            this.root = root;
            this.text = text;
            this.time = time;
            this.quoted = quoted;
            this.check = check;
            this.translation = translation;
            this.divider = divider;
            this.translationBadge = translationBadge;
        }

        void bind(ChatTimeline.Row row) {
            var previous = bound;
            bound = row;
            if (audioFill != null) audioFill.invalidateSelf();
            if (row.equals(previous)) return;
            if (row.kind() == ChatTimeline.Kind.APPOINTMENT) {
                encounterTitle.setText(row.text());
                encounterDetail.setText(row.encounter().scene() + "\n" + row.time());
                String status = row.encounter().status();
                appointmentActions.setVisibility("proposed".equals(status) ? VISIBLE : GONE);
                encounterStatus.setText(switch (status) {
                    case "confirmed" -> R.string.life_proposal_confirmed;
                    case "cancelled" -> R.string.life_proposal_cancelled;
                    case "completed" -> R.string.life_proposal_completed;
                    case "waiting" -> R.string.life_proposal_waiting;
                    case "checked_in" -> R.string.life_proposal_checked_in;
                    case "missed" -> R.string.life_proposal_missed;
                    case "unavailable" -> R.string.life_proposal_unavailable;
                    case "expired" -> R.string.life_proposal_expired;
                    default -> R.string.life_proposal_pending;
                });
                return;
            }
            if (row.kind() == ChatTimeline.Kind.WORLD_ENCOUNTER) {
                text.setText(row.text());
                if (row.encounter().title().isEmpty()) encounterTitle.setText(R.string.world_encounter_card_title);
                else encounterTitle.setText(row.encounter().title());
                String scene = row.encounter().scene();
                String detail = scene.isEmpty() ? row.time() : row.time().isEmpty() ? scene
                        : getContext().getString(R.string.world_encounter_card_detail, scene, row.time());
                setCaption(encounterDetail, detail);
                encounterStatus.setText("committed".equals(row.encounter().status())
                        ? R.string.world_encounter_card_saved : R.string.world_encounter_card_pending);
                return;
            }
            if (time == null) {
                if (!TextUtils.equals(text.getText(), row.text())) text.setText(row.text());
                return;
            }
            showTranslation();
            if (thumbnail != null && "sticker".equals(row.mediaKind())) {
                var sticker = ChatStickers.load(getContext()).find(row.name());
                if (sticker != null && (previous == null || !previous.name().equals(row.name()))) {
                    thumbnail.setContentDescription(sticker.label());
                    ChatImages.loadSticker(thumbnail, sticker, 256, ready -> thumbnail.setVisibility(ready ? VISIBLE : GONE));
                }
            } else if (thumbnail != null && (previous == null || !previous.localPath().equals(row.localPath()))) {
                thumbnail.setVisibility(row.imageOnly() && !row.localPath().isEmpty() ? INVISIBLE : GONE);
                thumbnail.setTag(null);
                if (!row.localPath().isEmpty()) {
                    ChatImages.load(thumbnail, row.localPath(), dp(240), true, ready -> {
                        thumbnail.setVisibility(ready ? VISIBLE : GONE);
                        if (!ready && row.imageOnly()) setCaption(text, getContext().getString(R.string.chat_attachment_unreadable));
                    });
                }
            }
            setCaption(time, row.time());
            var forward = row.forward();
            setCaption(quoted, forward == null ? quoteLabel(row.quote())
                    : getContext().getString(R.string.chat_ui_forwarded_from, forward.conversation(), forward.author()));
        }

        void showTranslation() {
            if (time == null) return;
            String translated = bound.translationFor(translationLanguage);
            boolean only = translationOnly && !translated.isEmpty();
            String visible = only ? translated : visibleText(bound);
            if (!TextUtils.equals(text.getText(), visible)) text.setText(visible);
            if ("sticker".equals(bound.mediaKind()) || bound.imageOnly())
                text.setVisibility(visible.isEmpty() ? GONE : VISIBLE);
            check.setContentDescription(getContext().getString(R.string.chat_ui_select_message,
                    visible.isEmpty() ? bound.text() : visible));
            setCaption(translation, only ? "" : translated);
            divider.setVisibility(translation.getVisibility());
            translationBadge.setVisibility(only ? VISIBLE : GONE);
        }

        private static void setCaption(TextView view, String caption) {
            if (!TextUtils.equals(view.getText(), caption)) view.setText(caption);
            view.setVisibility(caption.isEmpty() ? GONE : VISIBLE);
        }
    }

    private String visibleText(ChatTimeline.Row row) {
        if (row.imageOnly() && !row.localPath().isEmpty()) return "";
        return switch (row.mediaKind()) {
            case "voice" -> row.durationMs() > 0
                    ? getContext().getString(R.string.chat_ui_voice_duration, 1 + (row.durationMs() - 1) / 1000)
                    : getContext().getString(R.string.chat_ui_voice_message);
            case "image" -> row.text().startsWith("[图片]")
                    ? getContext().getString(R.string.chat_ui_photo_message) + row.text().substring("[图片]".length()) : row.text();
            case "file" -> row.text().startsWith("[文件]")
                    ? getContext().getString(R.string.chat_ui_file_message) + row.text().substring("[文件]".length()) : row.text();
            case "continue" -> getContext().getString(R.string.chat_ui_resume);
            case "sticker" -> row.kind() == ChatTimeline.Kind.USER &&
                    ChatStickers.load(getContext()).find(row.name()) != null ? "" : row.text();
            default -> row.text();
        };
    }
    final EditText input;
    final TextView status;
    final View send;
    private final VoiceComposer voiceComposer;

    private void focusComposerInput() {
        voiceComposer.showKeyboard();
        input.requestFocus();
    }

    void voiceReady(String text, boolean hasAudio) { voiceComposer.ready(text, hasAudio); }
    void voiceFailed() { voiceComposer.failed(); }
    void voiceTranslation(String source, String translated) { voiceComposer.translation(source, translated); }
    boolean backWithinVoice() { return voiceComposer.back(); }
    void cancelVoiceUi() { voiceComposer.cancel(); }

    ChatPage(Context context, GlassUi glass, ModelContacts.Person person, String name, Actions actions) {
        super(context);
        this.glass = glass;
        this.person = person;
        this.actions = actions;
        contactName = name;
        selfProfile = UserProfile.load(context);
        var portrait = new ImageView(context);
        UserProfile.showAvatar(portrait, selfProfile.avatar);
        selfPortrait = portrait.getDrawable().getConstantState();
        setOrientation(VERTICAL);
        setPadding(dp(8), dp(6), dp(8), 0);
        status = label(getContext().getString(R.string.chat_ui_role), 12, SECONDARY);
        addView(header(name, actions), new LayoutParams(-1, -2));
        narrative = glass.control(0xb6dae5e6);
        narrative.setMinimumHeight(dp(48));
        narrative.setFocusable(true);
        narrative.setVisibility(GONE);
        addView(narrative, new LayoutParams(-1, -2));

        history = column();
        history.setPadding(dp(4), dp(12), dp(4), dp(8));
        timeline = ElasticViewport.vertical(context);
        timeline.setVerticalScrollBarEnabled(false);
        timeline.addView(history);
        addView(ElasticViewport.wrap(timeline), new LayoutParams(-1, 0, 1));

        input = new EditText(context);
        input.setSingleLine(false);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMaxLines(4);
        input.setHintTextColor(glass.ink(SECONDARY));
        glass.text(input, 16, INK);
        input.setHint(getContext().getString(R.string.chat_ui_input));
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setPadding(dp(12), dp(6), 0, dp(6));

        var prompts = row();
        for (int index = 0; index < promptButtons.length; index++) {
            var chip = glass.control(0x82ffffff);
            var caption = label("", 14, SECONDARY);
            caption.setGravity(Gravity.CENTER);
            caption.setSingleLine(true);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            caption.setPaddingRelative(dp(7), 0, dp(7), 0);
            caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            chip.addView(caption, new FrameLayout.LayoutParams(-1, -1));
            var slot = new FrameLayout(context);
            slot.addView(chip, new FrameLayout.LayoutParams(-1, dp(34), Gravity.CENTER));
            if (glass.experimentalGlass()) {
                chip.setDuplicateParentStateEnabled(true);
                GlassPress.attach(chip);
            } else HostMotion.press(slot);
            slot.setFocusable(true);
            slot.setOnClickListener(view -> {
                String prompt = caption.getText().toString();
                var draft = input.getText();
                if (TextUtils.indexOf(draft, prompt) < 0) {
                    draft.insert(Math.max(0, input.getSelectionEnd()), prompt);
                }
                focusComposerInput();
            });
            var layout = new LayoutParams(0, dp(48), 1f);
            if (index > 0) layout.setMarginStart(dp(8));
            prompts.addView(slot, layout);
            promptCaptions[index] = caption;
            promptButtons[index] = slot;
        }
        updatePromptButtons(List.of(context.getString(R.string.chat_ui_prompt_today),
                context.getString(R.string.chat_ui_prompt_news), context.getString(R.string.chat_ui_prompt_change)));
        var composerColumn = column();
        composerArea = composerColumn;
        composerColumn.addView(prompts, new LayoutParams(-1, -2));

        pendingAttachment = new FrameLayout(context);
        pendingAttachment.setVisibility(GONE);
        var attachmentSlot = new LayoutParams(-1, -2);
        attachmentSlot.bottomMargin = dp(5);
        composerColumn.addView(pendingAttachment, attachmentSlot);

        var preview = glass.panel(BUBBLE_RADIUS_DP, 0xccf1f8ef);
        quotePreview = preview;
        var previewRow = row();
        previewRow.setPaddingRelative(dp(12), 0, dp(4), 0);
        var quoteMark = square(18);
        quoteMark.setMarginEnd(dp(8));
        previewRow.addView(glass.glyph("reply", SECONDARY), quoteMark);
        quoteCaption = label("", 14, SECONDARY);
        quoteCaption.setMaxLines(2);
        quoteCaption.setEllipsize(TextUtils.TruncateAt.END);
        previewRow.addView(quoteCaption, new LayoutParams(0, -2, 1));
        previewRow.addView(actionButton("close", getContext().getString(R.string.chat_ui_cancel), getContext().getString(R.string.chat_ui_cancel_quote), HORIZONTAL, this::clearQuote));
        preview.addView(previewRow);
        preview.setVisibility(GONE);
        composerColumn.addView(preview, new LayoutParams(-1, -2));
        var plus = glass.icon("plus", getContext().getString(R.string.chat_ui_more_actions), null);
        bindPlus(plus);
        stickerToggle = glass.icon("smile", getContext().getString(R.string.chat_stickers), () -> {
            if (!closeStickers()) openStickers();
        });
        send = glass.icon("send", getContext().getString(R.string.chat_ui_send), actions::send);
        voiceComposer = new VoiceComposer(this, glass, actions, input, plus, stickerToggle, send);
        composerColumn.addView(voiceComposer, new LayoutParams(-1, -2));
        input.setOnFocusChangeListener((view, focused) -> {
            if (focused) closeStickers();
        });
        addView(composerColumn, new LayoutParams(-1, -2));

        var bar = glass.panel(22, HEADER_GLASS);
        selectionBar = bar;
        var buttons = row();
        buttons.setBaselineAligned(false);
        buttons.setPadding(dp(4), dp(3), dp(4), dp(3));
        selectionCount = label("", 14, INK);
        selectionCount.setPaddingRelative(dp(10), 0, 0, 0);
        selectionCount.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        buttons.addView(selectionCount, new LayoutParams(-2, -2));
        buttons.addView(actionButton("copy", getContext().getString(R.string.chat_ui_copy), getContext().getString(R.string.chat_ui_copy_selected), VERTICAL, () -> copy(selectedRows())), new LayoutParams(0, -2, 1));
        buttons.addView(actionButton("forward", getContext().getString(R.string.chat_ui_forward), getContext().getString(R.string.chat_ui_forward_selected), VERTICAL, () -> batch(MessageAction.FORWARD)), new LayoutParams(0, -2, 1));
        buttons.addView(actionButton("bookmark", getContext().getString(R.string.chat_ui_favorite), getContext().getString(R.string.chat_ui_favorite_selected), VERTICAL, () -> batch(MessageAction.FAVORITE)), new LayoutParams(0, -2, 1));
        buttons.addView(actionButton("close", getContext().getString(R.string.chat_ui_cancel), getContext().getString(R.string.chat_ui_cancel_selection), VERTICAL, this::clearSelection), new LayoutParams(0, -2, 1));
        bar.addView(buttons);
        bar.setVisibility(GONE);
        addView(bar, new LayoutParams(-1, -2));
    }

    private void openStickers() {
        if (stickerPanel == null) {
            var packs = ChatStickers.load(getContext()).packs();
            if (packs.isEmpty()) return;
            stickerPanel = new ChatStickerPanel(getContext(), glass, packs, person == null ? "" : person.id,
                    actions::sendSticker);
            var slot = new LayoutParams(-1, 0);
            slot.topMargin = dp(5);
            ((LinearLayout) composerArea).addView(stickerPanel, slot);
        }
        voiceComposer.useTextMode();
        getContext().getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(input.getWindowToken(), 0);
        setFocusableInTouchMode(true);
        requestFocus();
        stickerPanel.setVisibility(VISIBLE);
        stickerToggle.setSelected(true);
        stickerToggle.setContentDescription(getContext().getString(R.string.chat_stickers_close));
    }

    boolean closeStickers() {
        if (stickerPanel == null || stickerPanel.getVisibility() != VISIBLE) return false;
        stickerPanel.setVisibility(GONE);
        stickerToggle.setSelected(false);
        stickerToggle.setContentDescription(getContext().getString(R.string.chat_stickers));
        return true;
    }

    void setStickerSending(boolean sending) {
        if (stickerPanel != null) stickerPanel.setSending(sending);
    }

    void focusSentSticker(String requestId) {
        stickerToFocus = requestId;
        focusQueuedSticker();
    }

    private boolean focusQueuedSticker() {
        if (stickerToFocus.isEmpty()) return false;
        for (var row : displayed) {
            if (row.kind() != ChatTimeline.Kind.USER || !"sticker".equals(row.mediaKind())
                    || !stickerToFocus.equals(row.requestId())) continue;
            String requestId = stickerToFocus;
            HostMotion.beforeDraw(timeline, () -> {
                if (!requestId.equals(stickerToFocus)) return;
                var cell = views.get(row.key());
                if (cell == null || cell.root.getParent() != history) return;
                stickerToFocus = "";
                int maxScroll = Math.max(0, history.getHeight() - timeline.getHeight());
                timeline.smoothScrollTo(0, Math.min(maxScroll, Math.max(0, cell.root.getBottom() - timeline.getHeight())));
            });
            timeline.invalidate();
            return true;
        }
        return false;
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (stickerPanel != null && stickerPanel.getVisibility() == VISIBLE) {
            stickerPanel.getLayoutParams().height = Math.round(MeasureSpec.getSize(heightMeasureSpec) * .40f);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    void pendingAttachment(ChatAttachments.Item item, String path, Runnable open, Runnable remove) {
        pendingAttachment.removeAllViews();
        pendingAttachment.setVisibility(item == null ? GONE : VISIBLE);
        if (item == null) return;
        var panel = glass.panel(BUBBLE_RADIUS_DP, HEADER_GLASS);
        var line = row();
        line.setPaddingRelative(dp(6), dp(4), dp(4), dp(4));
        var target = row();
        target.setMinimumHeight(dp(52));
        target.setContentDescription(getContext().getString(R.string.chat_attachment_preview, item.name()));
        target.setOnClickListener(v -> open.run());
        var tile = new FrameLayout(getContext());
        var icon = glass.glyph(item.mime().startsWith("image/") ? "camera" : "folder", SECONDARY);
        tile.addView(icon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        if (item.mime().startsWith("image/") && path != null) {
            var image = ChatImages.tile(getContext(), 10);
            tile.addView(image, new FrameLayout.LayoutParams(-1, -1));
            ChatImages.load(image, path, dp(110), true, loaded -> icon.setVisibility(loaded ? GONE : VISIBLE));
        }
        target.addView(tile, square(52));
        var titles = column();
        titles.setPaddingRelative(dp(10), 0, dp(4), 0);
        var title = label(item.name(), 14, INK);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(title);
        titles.addView(label(getContext().getString(R.string.chat_attachment_ready), 12, SECONDARY));
        target.addView(titles, new LayoutParams(0, -2, 1));
        line.addView(target, new LayoutParams(0, -2, 1));
        line.addView(glass.icon("close", getContext().getString(R.string.chat_attachment_remove), remove));
        panel.addView(line);
        pendingAttachment.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        HostMotion.content(panel);
    }

    private View header(String name, Actions actions) {
        int gap = dp(8);
        int target = AppTheme.touchSize(getContext());
        var back = headerButton("back", getContext().getString(R.string.chat_ui_back), () -> { if (!backWithinPage()) actions.back(); });
        back.addView(glass.control(HEADER_GLASS), 0, new FrameLayout.LayoutParams(-1, -1));

        var identity = glass.control(HEADER_GLASS);
        var personRow = row();
        personRow.setPaddingRelative(dp(4), dp(4), dp(12), dp(4));
        var portrait = new FrameLayout(getContext());
        portrait.setClipChildren(false);
        portrait.addView(avatar(), new FrameLayout.LayoutParams(-1, -1));
        stateAvatar = new StateAvatarOverlay(getContext());
        portrait.addView(stateAvatar, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));
        personRow.addView(portrait, square(40));
        var text = column();
        var title = label(name, 18, INK);
        title.setContentDescription(getContext().getString(R.string.chat_ui_profile, name));
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(title, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        var details = row();
        var tag = label("AI", 11, SECONDARY);
        tag.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        tag.setSingleLine();
        details.addView(tag, new LayoutParams(-2, -2));
        status.setSingleLine();
        status.setEllipsize(TextUtils.TruncateAt.END);
        var statusSlot = new LayoutParams(0, -2, 1);
        statusSlot.setMarginStart(dp(4));
        details.addView(status, statusSlot);
        text.addView(details);
        var textSlot = new LayoutParams(0, -2, 1);
        textSlot.setMarginStart(dp(6));
        personRow.addView(text, textSlot);
        identity.addView(personRow, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        identity.setMinimumHeight(target);
        identity.setFocusable(true);
        identity.setOnClickListener(view -> actions.profile());
        headerFeedback(identity);
        var identitySlot = new LayoutParams(0, -2, 1);
        identitySlot.setMarginStart(gap);
        identitySlot.setMarginEnd(gap);

        var callButtons = row();
        callButtons.setPaddingRelative(0, 0, gap, 0);
        callButtons.addView(headerButton("call", getContext().getString(R.string.chat_ui_voice_call), () -> actions.call(false)), new LayoutParams(target, target));
        if (person != null && person.hasModel()) {
            var videoSlot = new LayoutParams(target, target);
            videoSlot.setMarginStart(gap);
            callButtons.addView(headerButton("video", getContext().getString(R.string.chat_ui_video_call), () -> actions.call(true)), videoSlot);
        }
        var buttons = row();
        buttons.addView(callButtons, new LayoutParams(-2, target));
        buttons.addView(headerButton("more", getContext().getString(R.string.chat_ui_more_chat), actions::more), new LayoutParams(target, target));
        var controls = glass.control(HEADER_GLASS);
        controls.addView(buttons, new FrameLayout.LayoutParams(-2, -2));

        int fixedWidth = target * 4 + gap * 4 + dp(40) + textSlot.getMarginStart()
                + personRow.getPaddingStart() + personRow.getPaddingEnd();
        var header = new LinearLayout(getContext()) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int titleWidth = (int) Math.ceil(Layout.getDesiredWidth(title.getText(), title.getPaint()));
                boolean fits = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                        || MeasureSpec.getSize(widthSpec) >= fixedWidth + titleWidth;
                callButtons.setVisibility(fits ? VISIBLE : GONE);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBaselineAligned(false);
        header.addView(back, new LayoutParams(target, target));
        header.addView(identity, identitySlot);
        header.addView(controls, new LayoutParams(-2, target));
        return header;
    }

    private FrameLayout headerButton(String key, String description, Runnable action) {
        var face = new GlassPress.Frame(getContext()) {
            @Override public CharSequence getAccessibilityClassName() {
                return android.widget.Button.class.getName();
            }
        };
        face.addView(glass.glyph(key, INK), new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        face.setContentDescription(description);
        face.setFocusable(true);
        face.setOnClickListener(view -> action.run());
        headerFeedback(face);
        return face;
    }

    private void headerFeedback(View face) {
        if (glass.experimentalGlass()) {
            GlassPress.attach(face);
        } else {
            ripple(face, GlassUi.PILL);
        }
    }

    private void ripple(View face, int cornerDp) {
        var mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(cornerDp * getResources().getDisplayMetrics().density);
        face.setForeground(new RippleDrawable(ColorStateList.valueOf(glass.dark ? 0x38ffffff : 0x28163b35),
                null, mask));
    }

    private View actionButton(String glyph, String text, String description, int orientation, Runnable click) {
        var button = new FrameLayout(getContext()) {
            @Override public CharSequence getAccessibilityClassName() {
                return android.widget.Button.class.getName();
            }
        };
        var contents = new LinearLayout(getContext());
        contents.setOrientation(orientation);
        contents.setGravity(Gravity.CENTER);
        contents.setPaddingRelative(dp(8), dp(3), dp(8), dp(3));
        contents.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        boolean close = "close".equals(glyph);
        var icon = glass.glyph(close ? "plus" : glyph, INK);
        if (close) icon.setRotation(45);
        var mark = square(18);
        if (orientation == HORIZONTAL) mark.setMarginEnd(dp(4));
        contents.addView(icon, mark);
        var caption = label(text, 14, INK);
        caption.setSingleLine();
        contents.addView(caption, new LayoutParams(-2, -2));
        button.addView(contents, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        button.setContentDescription(description);
        button.setFocusable(true);
        button.setMinimumWidth(dp(48));
        button.setMinimumHeight(dp(48));
        var lens = glass.control(glass.dark ? 0x92616b78 : 0x90eff8ef);
        lens.setDuplicateParentStateEnabled(true);
        lens.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        FrameLayout.LayoutParams chrome = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        chrome.setMargins(dp(2), dp(2), dp(2), dp(2));
        button.addView(lens, 0, chrome);
        button.setOnClickListener(v -> click.run());
        headerFeedback(lens);
        return button;
    }

    private void bindPlus(View button) {
        float[] point = {Float.NaN, Float.NaN};
        button.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                point[0] = event.getRawX();
                point[1] = event.getRawY();
            }
            return false;
        });
        button.setOnClickListener(v -> {
            plusMenu(v, point[0], point[1]);
            point[0] = point[1] = Float.NaN;
        });
    }

    private void plusMenu(View anchor, float rawX, float rawY) {
        var menu = new PopupMenu(getContext(), anchor);
        addItem(menu, R.string.chat_ui_camera, "camera", () -> actions.plusAction(PlusAction.CAMERA));
        addItem(menu, R.string.chat_ui_photo, "photo", () -> actions.plusAction(PlusAction.IMAGE));
        if (assistClient instanceof PhoneClient && person != null)
            addItem(menu, R.string.chat_selfie_request, "camera", () -> actions.plusAction(PlusAction.SELFIE));
        addItem(menu, R.string.chat_ui_file, "document", () -> actions.plusAction(PlusAction.FILE));
        addItem(menu, R.string.chat_ui_suggest, "sparkles", () -> actions.plusAction(PlusAction.SUGGEST_REPLY));
        addItem(menu, R.string.chat_ui_resume, "chat", () -> actions.plusAction(PlusAction.CONTINUE));
        ChatActionMenu.show(this, anchor, menu.getMenu(), glass, 1, rawX, rawY, null);
    }

    private void messageMenu(MessageView cell, FrameLayout anchor, float rawX, float rawY) {
        clearBubbleSelection();
        if ("text".equals(cell.bound.mediaKind()) && cell.text.length() > 0) {
            bubbleSelection = new BubbleSelection(anchor, cell.text, timeline, glass.dark);
        }
        BubbleSelection range = bubbleSelection;
        var menu = new PopupMenu(getContext(), anchor);
        String key = cell.bound.key();
        boolean imageOnly = cell.bound.imageOnly();
        addBubbleItem(menu, R.string.chat_ui_copy, "copy",
                () -> withRow(key, r -> copyText(imageOnly ? r.text() : range == null ? cell.text.getText().toString() : range.excerpt())));
        addBubbleItem(menu, R.string.chat_ui_forward, "forward", () -> singleAction(key, MessageAction.FORWARD));
        addBubbleItem(menu, R.string.chat_ui_recall, "recall", () -> singleAction(key, MessageAction.RECALL))
                .setEnabled(canRecall(cell.bound));
        addBubbleItem(menu, R.string.chat_ui_favorite, "bookmark", () -> singleAction(key, MessageAction.FAVORITE));
        addBubbleItem(menu, R.string.chat_ui_multi, "selectMessages", () -> withRow(key, r -> toggle(r.key())));
        addBubbleItem(menu, R.string.chat_ui_quote, "reply",
                () -> withRow(key, r -> setQuote(r, imageOnly ? r.text() : range == null ? cell.text.getText().toString() : range.excerpt())));
        if (!imageOnly) {
            addBubbleItem(menu, R.string.chat_ui_translate, "translate", () -> singleAction(key, MessageAction.TRANSLATE));
            addBubbleItem(menu, R.string.chat_ui_replay, "replayVoice", () -> singleAction(key, MessageAction.REPLAY));
            addBubbleItem(menu, R.string.chat_ui_regenerate_voice, "sparkles", () -> singleAction(key, MessageAction.REGENERATE_SPEECH))
                    .setEnabled(cell.bound.kind() == ChatTimeline.Kind.REPLY && !cell.bound.messageId().isEmpty());
        }
        addBubbleItem(menu, R.string.chat_ui_rewind_short, "rewind", () -> singleAction(key, MessageAction.REWIND))
                .setEnabled(!imageOnly || !cell.bound.messageId().isEmpty());
        ChatActionMenu.show(this, anchor, menu.getMenu(), glass, 5, rawX, rawY, () -> {
            if (bubbleSelection == range) clearBubbleSelection();
        });
    }

    boolean canRecall(ChatTimeline.Row row) {
        if (row.kind() != ChatTimeline.Kind.USER || !"text".equals(row.mediaKind())
                || row.turnId().isEmpty() && row.requestId().isEmpty()) return false;
        for (int i = displayed.size() - 1; i >= 0; i--) {
            ChatTimeline.Row latest = displayed.get(i);
            if (latest.kind() == ChatTimeline.Kind.USER) return latest.key().equals(row.key());
        }
        return false;
    }

    private android.view.MenuItem addBubbleItem(PopupMenu menu, int titleId, String glyph, Runnable click) {
        return ChatActionMenu.addBubbleItem(menu.getMenu(), getContext(), glass, titleId, glyph, click);
    }

    private void addItem(PopupMenu menu, int titleId, String glyph, Runnable click) {
        ChatActionMenu.addListItem(menu.getMenu(), getContext(), glass, titleId, glyph, click);
    }

    void restoreRecalledText(String text) {
        String draft = input.getText().toString();
        input.setText(mergeRecalledText(draft, text));
        input.setSelection(input.length());
        voiceComposer.showKeyboard();
    }

    static String mergeRecalledText(String draft, String text) {
        return draft.isEmpty() ? text : draft + "\n" + text;
    }

    private void withRow(String key, java.util.function.Consumer<ChatTimeline.Row> action) {
        var cell = views.get(key);
        if (cell != null) action.accept(cell.bound);
    }

    private void singleAction(String key, MessageAction action) {
        withRow(key, row -> actions.messageAction(action, Collections.singletonList(row)));
    }

    private void copy(List<ChatTimeline.Row> rows) {
        var lines = new ArrayList<String>(rows.size());
        for (var row : rows) lines.add(row.text());
        copyText(TextUtils.join("\n", lines));
    }

    private void copyText(String text) {
        var clipboard = getContext().getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText(getContext().getString(R.string.chat_ui_clipboard), text));
        if (!selected.isEmpty()) clearSelection();
        if (android.os.Build.VERSION.SDK_INT < 33) announceForAccessibility(getContext().getString(R.string.chat_ui_copied));
    }

    private void clearBubbleSelection() {
        if (bubbleSelection == null) return;
        bubbleSelection.close();
        bubbleSelection = null;
    }

    @Override protected void onDetachedFromWindow() {
        ChatActionMenu.dismiss(this);
        clearBubbleSelection();
        suggestionRequest++;
        suggestingReply = false;
        continuing = false;
        updateComposerRim();
        super.onDetachedFromWindow();
    }

    private static String quoteLabel(ChatTimeline.Quote quote) {
        return quote == null ? "" : quote.author().isEmpty() ? quote.text() : quote.author() + "：" + quote.text();
    }

    private ChatTimeline.Quote makeQuote(ChatTimeline.Row row, String excerpt) {
        String author = row.kind() == ChatTimeline.Kind.USER
                ? (selfProfile.nickname.isEmpty() ? getContext().getString(R.string.chat_ui_me) : selfProfile.nickname) : contactName;
        return new ChatTimeline.Quote(author, excerpt, row.messageId(), row.turnId(), row.requestId(), row.ordinal());
    }

    private void setQuote(ChatTimeline.Row row, String excerpt) {
        quoteKey = row.key();
        quote = makeQuote(row, excerpt);
        quoteCaption.setText(quoteLabel(quote));
        quotePreview.setVisibility(VISIBLE);
        HostMotion.content(quotePreview);
        input.requestFocus();
        input.post(() -> getContext().getSystemService(InputMethodManager.class)
                .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT));
    }

    ChatTimeline.Quote selectedQuote() { return quote; }

    void clearQuote() {
        quote = null;
        quoteKey = null;
        quoteCaption.setText("");
        quotePreview.setVisibility(GONE);
    }

    String recentText() {
        var lines = new ArrayList<String>(6);
        int remaining = 2000;
        for (int i = displayed.size() - 1; i >= 0 && lines.size() < 6 && remaining > 0; i--) {
            var row = displayed.get(i);
            if (row.kind() != ChatTimeline.Kind.REPLY || row.text().isEmpty()) continue;
            String text = row.text();
            int end = Math.min(remaining, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            if (end == 0) break;
            lines.add(text.substring(0, end));
            remaining -= end + 1;
        }
        Collections.reverse(lines);
        return TextUtils.join("\n", lines);
    }

    void setAssistClient(B6Client client) {
        assistClient = client;
        if (lastView != null) refreshQuickPrompts(lastView);
    }

    private void updatePromptButtons(List<String> prompts) {
        for (int index = 0; index < promptButtons.length; index++) {
            String prompt = prompts.get(index);
            promptCaptions[index].setText(prompt);
            promptButtons[index].setContentDescription(prompt);
        }
    }

    private void refreshQuickPrompts(JSONObject view) {
        if (assistClient == null || loadingTopics || !isAttachedToWindow()) return;
        var recent = ChatSuggestions.recent(view.optJSONArray("history"));
        if (recent == null || recent.replyId().equals(topicsForReply)) return;
        topicsForReply = recent.replyId();
        B6Client source = assistClient;
        String language = getResources().getConfiguration().getLocales().get(0).getLanguage();
        String locale = switch (language) { case "en", "ja" -> language; default -> "zh"; };
        String topicKey = locale + ":" + recent.replyId();
        List<String> cached = RECENT_TOPICS.get(topicKey);
        if (cached != null) {
            updatePromptButtons(cached);
            return;
        }
        loadingTopics = true;
        new Thread(() -> {
            List<String> topics;
            try { topics = ChatSuggestions.topics(source, recent, locale); }
            catch (Exception ignored) { topics = List.of(); }
            List<String> result = topics;
            post(() -> {
                loadingTopics = false;
                if (!isAttachedToWindow() || source != assistClient) return;
                var current = ChatSuggestions.recent(lastView.optJSONArray("history"));
                if (result.size() == 3) {
                    RECENT_TOPICS.put(topicKey, result);
                    if (current != null && current.replyId().equals(recent.replyId())) updatePromptButtons(result);
                }
                refreshQuickPrompts(lastView);
            });
        }, "chat-topics").start();
    }

    void suggestReply(java.util.function.Consumer<String> notice) {
        if (suggestingReply) return;
        if (assistClient == null) { notice.accept(getContext().getString(R.string.shell_service_required)); return; }
        var dialogue = lastView == null ? null : ChatSuggestions.recent(lastView.optJSONArray("history"));
        String recent = dialogue == null ? recentText() : dialogue.dialogue();
        if (recent.isBlank()) { notice.accept(getContext().getString(R.string.host_ui_start_chat)); return; }
        B6Client source = assistClient;
        String originalDraft = input.getText().toString();
        int request = ++suggestionRequest;
        suggestingReply = true;
        updateComposerRim();
        new Thread(() -> {
            String suggestion = "";
            int failure = R.string.shell_generation_failed;
            try {
                var body = new JSONObject().put("action", "suggest").put("text", recent);
                suggestion = source.json("/v1/message-assist", body, 130000).getString("text").strip();
            } catch (B6Client.Failure error) {
                if ("real_model_required".equals(error.code)) failure = R.string.shell_real_model_required;
            } catch (Exception ignored) {}
            String result = suggestion;
            int message = failure;
            post(() -> {
                if (request != suggestionRequest || !isAttachedToWindow()) return;
                suggestingReply = false;
                updateComposerRim();
                if (source != assistClient) return;
                if (result.isEmpty()) { notice.accept(getContext().getString(message)); return; }
                String current = input.getText().toString();
                input.setText(current.equals(originalDraft) ? result : mergeRecalledText(current, result));
                input.setSelection(input.length());
                focusComposerInput();
            });
        }, "chat-suggest-reply").start();
    }

    private void updateComposerRim() {
        voiceComposer.setGenerationInProgress(suggestingReply || continuing);
    }

    private void updateContinuation(JSONObject view) {
        continuing = false;
        var pending = view.optJSONArray("outbox");
        for (int index = 0; pending != null && index < pending.length(); index++) {
            var turn = pending.optJSONObject(index);
            if (turn == null || !turn.optString("error").isEmpty()) continue;
            var face = turn.optJSONObject("presentation");
            if (face != null && "continue".equals(face.optString("kind"))) {
                continuing = true;
                break;
            }
        }
        updateComposerRim();
    }

    boolean backWithinPage() {
        if (backWithinVoice()) return true;
        if (closeStickers()) return true;
        if (ChatActionMenu.dismiss(this)) {
            clearBubbleSelection();
            return true;
        }
        if (bubbleSelection != null) {
            clearBubbleSelection();
            return true;
        }
        if (selected.isEmpty()) return false;
        clearSelection();
        return true;
    }

    private List<ChatTimeline.Row> selectedRows() {
        var rows = new ArrayList<ChatTimeline.Row>(selected.size());
        for (var row : displayed) if (selected.contains(row.key())) rows.add(row);
        return Collections.unmodifiableList(rows);
    }

    private void batch(MessageAction action) {
        var rows = selectedRows();
        clearSelection();
        actions.messageAction(action, rows);
    }

    private void toggle(String key) {
        boolean entering = selected.isEmpty();
        if (!selected.add(key)) selected.remove(key);
        if (entering) {
            getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.clearFocus();
        }
        updateSelection();
        if (entering) HostMotion.content(selectionBar);
    }

    private void clearSelection() {
        selected.clear();
        updateSelection();
    }

    private void updateSelection() {
        boolean active = !selected.isEmpty();
        selectionBar.setVisibility(active ? VISIBLE : GONE);
        composerArea.setVisibility(active ? GONE : VISIBLE);
        selectionCount.setText(getContext().getString(R.string.chat_ui_selected, selected.size()));
        for (var cell : views.values()) {
            if (cell.check == null) continue;
            cell.check.setVisibility(active ? VISIBLE : GONE);
            cell.check.setChecked(selected.contains(cell.bound.key()));
            cell.root.setOnClickListener(active ? v -> toggle(cell.bound.key()) : null);
            cell.root.setClickable(active);
        }
    }

    void setReplyTranslation(JSONObject settings) {
        String language = settings.optString("translation", "none");
        boolean only = !"none".equals(language) && settings.optBoolean("translation_only");
        if (language.equals(translationLanguage) && only == translationOnly) return;
        translationLanguage = language;
        translationOnly = only;
        clearBubbleSelection();
        for (var cell : views.values()) cell.showTranslation();
        if (lastView != null) display(lastView);
    }

    void display(JSONObject view) {
        lastView = view;
        updateContinuation(view);
        refreshQuickPrompts(view);
        var rows = messages.rows(view, getResources().getConfiguration().getLocales().get(0),
                getContext().getString(R.string.chat_ui_today), translationLanguage, translationOnly, showNarration);
        if (displayed.equals(rows)) {
            // The history receipt may now provide a server ID for a visible pending row.
            for (var row : rows) views.get(row.key()).bound = row;
            displayed = rows;
            focusQueuedSticker();
            return;
        }
        boolean follow = !timeline.canScrollVertically(1);
        int offset = timeline.getScrollY();
        boolean first = displayed.isEmpty();
        var keys = new HashSet<String>();
        for (var row : rows) keys.add(row.key());
        for (var previous : displayed) {
            if (!keys.contains(previous.key())) history.removeView(views.remove(previous.key()).root);
        }
        for (int index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            var cell = views.get(row.key());
            if (cell != null && !cell.bound.mediaKind().equals(row.mediaKind())) {
                history.removeView(cell.root);
                cell = null;
            }
            if (cell == null) {
                cell = createRow(row);
                views.put(row.key(), cell);
                history.addView(cell.root, index);
                if (!first && row.kind() != ChatTimeline.Kind.DATE) HostMotion.content(cell.root);
            } else if (history.getChildAt(index) != cell.root) {
                history.removeView(cell.root);
                history.addView(cell.root, index);
            }
            cell.bind(row);
        }
        displayed = rows;
        if (!selected.isEmpty()) {
            selected.retainAll(keys);
            updateSelection();
        }
        if (quote != null && !keys.contains(quoteKey)) clearQuote();
        if (first) HostMotion.content(history);
        if (!focusQueuedSticker() && follow && bubbleSelection == null) HostMotion.beforeDraw(timeline, () -> {
            if (bubbleSelection != null) return;
            if (timeline.getScrollY() == offset) {
                timeline.smoothScrollTo(0, Math.max(0, history.getHeight() - timeline.getHeight()));
            }
        });
    }

    void showNarrative(String title, Runnable open) {
        narrative.removeAllViews();
        narrative.setVisibility(title.isBlank() ? GONE : VISIBLE);
        if (title.isBlank()) return;
        TextView caption = label(title, 15, INK);
        caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setMinHeight(dp(48));
        caption.setPadding(dp(12), dp(5), dp(12), dp(5));
        narrative.addView(caption, new FrameLayout.LayoutParams(-1, -2));
        narrative.setOnClickListener(view -> open.run());
        HostMotion.press(narrative);
    }

    private MessageView createRow(ChatTimeline.Row row) {
        if (row.kind() == ChatTimeline.Kind.DATE) return dateLabel(row.text());
        if (row.kind() == ChatTimeline.Kind.NARRATION) return narrationRow(row.text());
        if (row.kind() == ChatTimeline.Kind.WORLD_ENCOUNTER) return encounterCard();
        if (row.kind() == ChatTimeline.Kind.APPOINTMENT) return appointmentCard(row.messageId());
        if (row.kind() == ChatTimeline.Kind.ERROR) {
            var text = label(row.text(), 12, SECONDARY);
            return new MessageView(text, text);
        }
        return bubble(row);
    }

    private MessageView appointmentCard(String id) {
        var panel = glass.panel(18, 0x9affffff);
        var cardParams = new LayoutParams(-1, -2);
        cardParams.setMargins(dp(28), dp(4), dp(28), dp(12));
        panel.setLayoutParams(cardParams);
        var stack = new LinearLayout(getContext());
        stack.setOrientation(VERTICAL);
        stack.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.addView(stack, new FrameLayout.LayoutParams(-1, -2));
        var title = label("", 16, INK);
        var detail = label("", 13, SECONDARY);
        var status = label("", 12, SECONDARY);
        stack.addView(title);
        stack.addView(detail);
        stack.addView(status);
        var controls = row();
        for (var action : AppointmentAction.values()) {
            int caption = switch (action) {
                case ACCEPT -> R.string.life_proposal_accept;
                case EDIT -> R.string.life_proposal_edit;
                case REJECT -> R.string.life_proposal_reject;
            };
            String glyph = switch (action) {
                case ACCEPT -> "check";
                case EDIT -> "edit";
                case REJECT -> "close";
            };
            String titleText = getContext().getString(caption);
            var button = actionButton(glyph, titleText, titleText, VERTICAL, () -> actions.appointmentAction(action, id));
            var width = new LayoutParams(0, -2, 1);
            if (action != AppointmentAction.ACCEPT) width.setMarginStart(dp(8));
            controls.addView(button, width);
        }
        stack.addView(controls, new LayoutParams(-1, -2));
        var result = new MessageView(panel, title);
        result.encounterTitle = title;
        result.encounterDetail = detail;
        result.encounterStatus = status;
        result.appointmentActions = controls;
        return result;
    }

    private MessageView encounterCard() {
        var group = column();
        var panel = glass.panel(18, 0x9affffff);
        var cardParams = new LayoutParams(-1, -2);
        cardParams.setMargins(dp(28), dp(3), dp(28), dp(12));
        group.setLayoutParams(cardParams);
        group.addView(panel, new LayoutParams(-1, -2));
        var stack = new LinearLayout(getContext());
        stack.setOrientation(VERTICAL);
        stack.setPadding(dp(14), dp(12), dp(14), dp(12));
        panel.addView(stack, new FrameLayout.LayoutParams(-1, -2));
        var header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(glass.glyph("world", SECONDARY), new LayoutParams(dp(18), dp(18)));
        var title = label(getContext().getString(R.string.world_encounter_card_title), 14, INK);
        var titleParams = new LayoutParams(0, -2, 1);
        titleParams.setMarginStart(dp(8));
        header.addView(title, titleParams);
        var status = label("", 11, SECONDARY);
        header.addView(status, new LayoutParams(-2, -2));
        var chevron = glass.glyph("chevron", SECONDARY);
        chevron.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        chevron.setRotation(90);
        var chevronSlot = square(15);
        chevronSlot.setMarginStart(dp(4));
        header.addView(chevron, chevronSlot);
        stack.addView(header, new LayoutParams(-1, -2));
        var detail = label("", 12, SECONDARY);
        var detailParams = new LayoutParams(-1, -2);
        detailParams.topMargin = dp(4);
        stack.addView(detail, detailParams);
        var summary = label("", 14, INK);
        var summaryParams = new LayoutParams(-1, -2);
        summaryParams.topMargin = dp(6);
        stack.addView(summary, summaryParams);
        var transcript = new ChatEncounterTranscript(getContext(), glass, contactName);
        group.addView(transcript, new LayoutParams(-1, -2));
        var result = new MessageView(group, summary);
        result.encounterTitle = title;
        result.encounterDetail = detail;
        result.encounterStatus = status;
        panel.setFocusable(true);
        HostMotion.press(panel);
        panel.setOnClickListener(v -> {
            boolean open = transcript.toggle(assistClient, lastView.optString("branchId"), result.bound.messageId());
            chevron.animate().rotation(open ? -90 : 90).setDuration(160).start();
        });
        panel.setAccessibilityDelegate(new AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, getContext().getString(
                        transcript.getVisibility() == VISIBLE ? R.string.world_encounter_hide_lines
                                : R.string.world_encounter_show_lines)));
            }
        });
        return result;
    }

    void setShowNarration(boolean enabled) {
        if (showNarration == enabled) return;
        showNarration = enabled;
        if (lastView != null) display(lastView);
    }

    private MessageView narrationRow(String value) {
        var caption = new TextView(getContext()) {
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                Layout layout = getLayout();
                if (layout != null) {
                    android.text.TextPaint paint = layout.getPaint();
                    int color = paint.getColor();
                    int save = canvas.save();
                    canvas.translate(getTotalPaddingLeft(), getTotalPaddingTop());
                    paint.setColor(0xd9101419);
                    paint.setStyle(android.graphics.Paint.Style.STROKE);
                    paint.setStrokeWidth(Math.max(1f, getResources().getDisplayMetrics().density * .95f));
                    paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
                    layout.draw(canvas);
                    paint.setStyle(android.graphics.Paint.Style.FILL);
                    paint.setColor(color);
                    canvas.restoreToCount(save);
                }
                super.onDraw(canvas);
            }
        };
        glass.text(caption, 14, 0xfff2f3f6);
        caption.setTextColor(0xfff2f3f6);
        caption.setGravity(Gravity.CENTER_HORIZONTAL);
        caption.setPadding(dp(28), dp(3), dp(28), dp(9));
        caption.setText(value);
        caption.setLayoutParams(new LayoutParams(-1, -2));
        return new MessageView(caption, caption);
    }

    private MessageView dateLabel(String day) {
        var date = glass.panel(14, 0x82ffffff);
        var caption = label(day, 12, SECONDARY);
        caption.setPadding(dp(12), dp(4), dp(12), dp(4));
        date.addView(caption);
        var layout = new LayoutParams(-2,-2);
        layout.gravity = Gravity.CENTER_HORIZONTAL;
        layout.bottomMargin = dp(10);
        date.setLayoutParams(layout);
        return new MessageView(date, caption);
    }

    private MessageView bubble(ChatTimeline.Row row) {
        boolean self = row.kind() == ChatTimeline.Kind.USER;
        var line = row();
        line.setGravity(Gravity.TOP);
        var check = new MessageCheck(getContext(), glass);
        check.setVisibility(GONE);
        line.addView(check, square(48));
        ImageView photo = avatar(self);
        var photoLayout = square(31);
        if (!self) {
            photoLayout.setMarginEnd(dp(6));
            line.addView(photo, photoLayout);
        }
        boolean sticker = "sticker".equals(row.mediaKind());
        boolean imageOnly = row.imageOnly();
        var panel = sticker || imageOnly ? new FrameLayout(getContext()) :
                glass.panel(BUBBLE_RADIUS_DP, self ? 0xc2c5f5bc : 0xaaffffff);
        if (imageOnly) panel.setContentDescription(row.name().isEmpty()
                ? getContext().getString(R.string.chat_ui_photo_message) : row.name());
        var body = column();
        if (!imageOnly) body.setPadding(dp(12), dp(8), dp(12), dp(8));
        TextView quoted = label("", 13, SECONDARY);
        quoted.setMaxLines(2);
        quoted.setEllipsize(TextUtils.TruncateAt.END);
        quoted.setPaddingRelative(dp(7), dp(3), dp(7), dp(3));
        var quoteSurface = new GradientDrawable();
        quoteSurface.setColor(glass.dark ? 0x28ffffff : 0x16163b35);
        quoteSurface.setCornerRadius(BUBBLE_RADIUS_DP * getResources().getDisplayMetrics().density);
        quoted.setBackground(quoteSurface);
        var quoteSlot = new LayoutParams(-2,-2);
        quoteSlot.bottomMargin = dp(5);
        body.addView(quoted, quoteSlot);
        ImageView thumbnail = null;
        if (sticker) {
            thumbnail = new ImageView(getContext());
            thumbnail.setScaleType(ImageView.ScaleType.FIT_CENTER);
            thumbnail.setVisibility(INVISIBLE);
            body.addView(thumbnail, square(122));
        } else if ("image".equals(row.mediaKind())) {
            thumbnail = ChatImages.tile(getContext(), imageOnly ? BUBBLE_RADIUS_DP : 10);
            thumbnail.setVisibility(GONE);
            int imageWidth = Math.min(dp(self ? 190 : 156),
                    Math.round(getResources().getDisplayMetrics().widthPixels * .49f));
            var imageSlot = new LayoutParams(imageWidth, self ? dp(122) : imageWidth * 4 / 3);
            imageSlot.bottomMargin = dp(5);
            body.addView(thumbnail, imageSlot);
        }
        var face = row();
        String glyph = switch (row.mediaKind()) {
            case "voice" -> "play";
            case "image" -> imageOnly ? "" : "camera";
            case "file" -> "folder";
            default -> "";
        };
        if (!glyph.isEmpty()) {
            face.setMinimumHeight(dp(32));
            var slot = square(24);
            slot.setMarginEnd(dp(8));
            var mark = glass.glyph(glyph, INK);
            mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            face.addView(mark, slot);
        }
        TextView content = label("", 16, INK);
        int maxWidth = Math.round(getResources().getDisplayMetrics().widthPixels * .72f) - dp(24);
        content.setMaxWidth(maxWidth);
        quoted.setMaxWidth(maxWidth);
        face.addView(content, new LayoutParams(-2,-2));
        if (sticker && !self) {
            var captionPanel = glass.panel(BUBBLE_RADIUS_DP, 0xaaffffff);
            face.setPadding(dp(10), dp(6), dp(10), dp(6));
            captionPanel.addView(face);
            body.addView(captionPanel, new LayoutParams(-2, -2));
        } else body.addView(face);
        var divider = new View(getContext());
        divider.setBackgroundColor(glass.dark ? 0x43ffffff : 0x33163b35);
        var dividerSlot = new LayoutParams(-1, 1);
        dividerSlot.topMargin = dp(7);
        dividerSlot.bottomMargin = dp(7);
        body.addView(divider, dividerSlot);
        var translation = label("", 16, INK);
        translation.setMaxWidth(maxWidth);
        body.addView(translation, new LayoutParams(-2,-2));
        var footer = row();
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        var stamp = label("", 12, SECONDARY);
        footer.addView(stamp);
        var badge = translationBadge();
        var badgeSlot = square(24);
        badgeSlot.setMarginStart(dp(4));
        footer.addView(badge, badgeSlot);
        body.addView(footer, new LayoutParams(-1,-2));
        var cell = new MessageView(line, content, stamp, quoted, check, translation, divider, badge);
        if (!imageOnly && (!self || "voice".equals(row.mediaKind()))) {
            cell.audioFill = new ColorDrawable(glass.dark ? 0x48000000 : 0x36000000) {
                @Override public void draw(android.graphics.Canvas canvas) {
                    if (cell.bound == null || !audioKey(cell.bound).equals(playingBubble) || playbackProgress <= 0f)
                        return;
                    Rect bounds = getBounds();
                    int saved = canvas.save();
                    canvas.clipRect(bounds.left, bounds.top,
                            bounds.left + playbackProgress * bounds.width(), bounds.bottom);
                    super.draw(canvas);
                    canvas.restoreToCount(saved);
                }
            };
            body.setBackground(cell.audioFill);
        }
        panel.addView(body, new FrameLayout.LayoutParams(-2, -2));
        var space = new FrameLayout(getContext());
        space.addView(panel, new FrameLayout.LayoutParams(-2,-2, self ? Gravity.END : Gravity.START));
        line.addView(space, new LayoutParams(0,-2,1));
        if (self) {
            photoLayout.setMarginStart(dp(6));
            line.addView(photo, photoLayout);
        }
        var layout = new LayoutParams(-1,-2);
        layout.bottomMargin = dp(8);
        line.setLayoutParams(layout);

        cell.thumbnail = thumbnail;
        check.setOnClickListener(v -> toggle(cell.bound.key()));
        float[] touch = {Float.NaN, Float.NaN};
        boolean[] scrubbing = {false};
        int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
        panel.setOnTouchListener((v, event) -> {
            String clipKey = audioKey(cell.bound);
            if (bubbleSelection != null && bubbleSelection.touch(panel, event)) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                touch[0] = event.getRawX();
                touch[1] = event.getRawY();
                scrubbing[0] = false;
            } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && selected.isEmpty()
                    && clipKey.equals(playingBubble) && bubbleSelection == null) {
                float distance = Math.abs(event.getRawX() - touch[0]);
                if (!scrubbing[0] && distance > slop && distance > Math.abs(event.getRawY() - touch[1])
                        && actions.beginAudioSeek(clipKey)) {
                    scrubbing[0] = true;
                    panel.cancelLongPress();
                    panel.setPressed(false);
                    panel.getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (scrubbing[0]) {
                    audioProgress(clipKey, seekFraction(panel, event));
                    return true;
                }
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL || event.getActionMasked() == MotionEvent.ACTION_UP) {
                touch[0] = Float.NaN;
                if (scrubbing[0]) {
                    scrubbing[0] = false;
                    panel.getParent().requestDisallowInterceptTouchEvent(false);
                    if (event.getActionMasked() == MotionEvent.ACTION_UP)
                        actions.seekAudio(clipKey, seekFraction(panel, event));
                    else actions.cancelAudioSeek(clipKey);
                    return true;
                }
            }
            return false;
        });
        panel.setOnLongClickListener(v -> {
            if (selected.isEmpty()) {
                float x = touch[0], y = touch[1];
                if (Float.isNaN(x)) {
                    Rect visible = new Rect();
                    panel.getLocalVisibleRect(visible);
                    int[] origin = new int[2];
                    panel.getLocationOnScreen(origin);
                    x = origin[0] + visible.centerX();
                    y = origin[1] + visible.centerY();
                }
                messageMenu(cell, panel, x, y);
            } else toggle(cell.bound.key());
            return true;
        });
        panel.setOnClickListener(v -> {
            var current = cell.bound;
            if (!selected.isEmpty()) toggle(current.key());
            else if ("voice".equals(current.mediaKind())) actions.messageAction(MessageAction.REPLAY, Collections.singletonList(current));
            else if ("image".equals(current.mediaKind()) || "file".equals(current.mediaKind())) actions.openAttachment(current);
            else if (current.kind() == ChatTimeline.Kind.REPLY && !current.messageId().isEmpty())
                actions.messageAction(MessageAction.PLAY_EXISTING, Collections.singletonList(current));
        });
        panel.setFocusable(true);
        if (glass.experimentalGlass()) GlassPress.attachSurface(panel, BUBBLE_RADIUS_DP);
        else ripple(panel, BUBBLE_RADIUS_DP);
        return cell;
    }

    private static float seekFraction(View panel, MotionEvent event) {
        return Math.max(0f, Math.min(1f, event.getX() / Math.max(1, panel.getWidth())));
    }

    static String audioKey(ChatTimeline.Row row) {
        return row.kind() == ChatTimeline.Kind.REPLY && !row.imageOnly() ? "reply:" + row.turnId() : row.key();
    }

    void audioProgress(String bubble, float fraction) {
        String previous = playingBubble;
        playingBubble = bubble;
        playbackProgress = fraction;
        for (MessageView cell : views.values()) {
            if (cell.audioFill == null) continue;
            String key = audioKey(cell.bound);
            if (key.equals(previous) || key.equals(bubble)) cell.audioFill.invalidateSelf();
        }
    }

    private View translationBadge() {
        var badge = new FrameLayout(getContext());
        badge.setBackground(glass.controlDrawable(badge, 0x58edf6f0));
        badge.setContentDescription(getContext().getString(R.string.chat_ui_translated));
        badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        badge.addView(glass.glyph("translationBadge", SECONDARY),
                new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        return badge;
    }

    void showStateChanges(org.json.JSONArray changes) { stateAvatar.show(changes); }

    private ImageView avatar() { return avatar(false); }

    private ImageView avatar(boolean self) {
        var photo = glass.fullGlass() ? new GlassPortrait(getContext(), glass, 0xbde0efe6) : new ImageView(getContext());
        if (self) photo.setImageDrawable(selfPortrait.newDrawable(getResources()));
        else photo.setImageResource(person == null ? R.drawable.campus_chat_logo : person.portrait);
        photo.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photo.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) { outline.setOval(0,0,view.getWidth(),view.getHeight()); }
        });
        photo.setClipToOutline(true);
        return photo;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LayoutParams square(int size) { return new LayoutParams(dp(size), dp(size)); }
    private LinearLayout column() { var layout = new LinearLayout(getContext()); layout.setOrientation(VERTICAL); return layout; }
    private LinearLayout row() { var layout = new LinearLayout(getContext()); layout.setGravity(Gravity.CENTER_VERTICAL); return layout; }
    private TextView label(String value, int size, int color) {
        var label = new TextView(getContext());
        label.setText(value);
        glass.text(label, size, color);
        return label;
    }
}
