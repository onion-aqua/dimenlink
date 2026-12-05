package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

final class GeneratedStoryPage extends SecondaryPage {
    private static final int CARD_RADIUS = 22;
    private static final int TITLE_INK = 0xff183b37;
    private static final int BODY_INK = 0xff3b5550;
    private static final int PRIMARY_TINT = 0xb9b9e3d4;
    private static final int SECONDARY_TINT = 0x93dae5e6;
    private static final int DELETE_TINT = 0xa8efd9d9;
    private final GlassUi glass;
    private final Runnable importPackage;
    private final Runnable generateStory;
    private final Consumer<StoryPackageStore.Version> play;
    private final Consumer<StoryPackageStore.Version> delete;
    private final Function<String, String> characterName;
    private List<StoryPackageStore.Version> versions = List.of();
    private String selectedScript, selectedRevision;
    private String notice = "";
    private boolean busy;

    GeneratedStoryPage(Context context, GlassUi glass, Runnable back, Runnable importPackage,
                       Runnable generateStory,
                       Consumer<StoryPackageStore.Version> play, Consumer<StoryPackageStore.Version> delete,
                       Function<String, String> characterName) {
        super(context, glass, context.getString(R.string.generated_story_title), back);
        this.glass = glass;
        this.importPackage = importPackage;
        this.generateStory = generateStory;
        this.play = play;
        this.delete = delete;
        this.characterName = characterName;
    }

    void show(List<StoryPackageStore.Version> entries, boolean busy, String message) {
        if (entries != null) versions = entries;
        this.busy = busy;
        if (message != null) notice = message;
        render();
        if (!busy) finishLoading();
    }

    void showNotice(String message) {
        notice = message == null ? "" : message;
        render();
    }

    void select(StoryPackageStore.Version version) {
        selectedScript = version.scriptId;
        selectedRevision = version.revisionId;
        render();
    }

    boolean backWithinPage() {
        if (selectedScript == null) return false;
        selectedScript = selectedRevision = null;
        render();
        return true;
    }

    private void render() {
        body.removeAllViews();
        if (!notice.isEmpty()) add(message(notice));
        if (selectedScript != null) {
            var revisions = versions.stream().filter(version -> selectedScript.equals(version.scriptId)).sorted(
                    Comparator.comparingLong((StoryPackageStore.Version version) -> version.importedAt).reversed())
                    .collect(Collectors.toList());
            if (!revisions.isEmpty()) {
                StoryPackageStore.Version selected = revisions.stream().filter(version -> version.revisionId.equals(selectedRevision))
                        .findFirst().orElse(revisions.get(0));
                selectedRevision = selected.revisionId;
                showDetails(selected, revisions);
                return;
            }
            selectedScript = selectedRevision = null;
        }

        add(control(R.string.story_generation_open, PRIMARY_TINT, generateStory, !busy));
        add(control(R.string.generated_story_import, SECONDARY_TINT, importPackage, !busy));
        if (versions.isEmpty() && !busy && notice.isEmpty()) add(message(text(R.string.generated_story_empty)));
        var groups = new LinkedHashMap<String, List<StoryPackageStore.Version>>();
        versions.stream().sorted(Comparator.comparingLong((StoryPackageStore.Version version) -> version.importedAt).reversed())
                .forEach(version -> groups.computeIfAbsent(version.scriptId, ignored -> new ArrayList<>()).add(version));
        for (var group : groups.values()) {
            var version = group.get(0);
            String summary = language(version.language) + "  ·  " + time(version.durationSeconds) + "  ·  " +
                    text(R.string.generated_story_revision_count, group.size());
            add(card(version.title, summary, false, () -> select(version), !busy));
        }
    }

    private void showDetails(StoryPackageStore.Version version, List<StoryPackageStore.Version> revisions) {
        var cast = version.characters.stream().map(characterName).collect(Collectors.toList());
        String voice = version.audioCount > 0 ? text(R.string.generated_story_voice_ready, version.audioCount)
                : text(R.string.generated_story_subtitles);
        String imported = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale()).format(new Date(version.importedAt));
        String detail = language(version.language) + "  ·  " + time(version.durationSeconds) + "\n" + String.join("、", cast) +
                "\n" + voice + "\n" + text(R.string.generated_story_imported, imported) + "\n" + playback(version);
        add(card(version.title, detail, false, null, true));
        boolean resumable = version.progressSeconds > 0 && !"Completed".equals(version.playbackState);
        add(control(resumable ? R.string.generated_story_resume : R.string.generated_story_play, PRIMARY_TINT,
                () -> play.accept(version), !busy && !version.playing));
        var versionHeading = label(text(R.string.generated_story_versions), 16, true);
        versionHeading.setPaddingRelative(dp(6), dp(8), dp(6), 0);
        add(versionHeading);
        for (var option : revisions) {
            boolean selected = option.revisionId.equals(version.revisionId);
            String detailLine = (selected ? text(R.string.generated_story_selected) + "  ·  " : "") + playback(option);
            add(card(option.revisionId, detailLine, selected, () -> select(option), !busy));
        }
        if (!version.playing)
            add(control(R.string.generated_story_delete, DELETE_TINT, () -> confirmDelete(version), !busy));
    }

    private String playback(StoryPackageStore.Version version) {
        if (version.playing) return text(R.string.generated_story_playing);
        if ("Completed".equals(version.playbackState)) return text(R.string.generated_story_completed);
        if (version.progressSeconds > 0) return text(R.string.generated_story_progress, time(version.progressSeconds));
        return text(R.string.generated_story_not_started);
    }

    private void confirmDelete(StoryPackageStore.Version version) {
        var content = new LinearLayout(getContext());
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPaddingRelative(dp(16), dp(16), dp(16), dp(16));
        var prompt = new LinearLayout(getContext());
        prompt.setOrientation(LinearLayout.VERTICAL);
        prompt.setPaddingRelative(0, 0, 0, dp(8));
        prompt.addView(label(text(R.string.generated_story_delete), 20, true), -1, -2);
        var explanation = label(text(R.string.generated_story_delete_confirm, version.title, version.revisionId), 14, false);
        explanation.setPaddingRelative(0, dp(8), 0, 0);
        prompt.addView(explanation, -1, -2);
        content.addView(prompt, -1, -2);

        var dialog = StoryGlassDialog.overPage(this, glass, content, null);
        var confirm = control(StoryGlassDialog.control(this, glass, DELETE_TINT), R.string.generated_story_delete, () -> {
            dialog.dismiss();
            delete.accept(version);
        }, true);
        var cancel = control(StoryGlassDialog.control(this, glass, SECONDARY_TINT),
                android.R.string.cancel, dialog::dismiss, true);
        for (View action : List.of(confirm, cancel)) {
            var slot = new LinearLayout.LayoutParams(-1, -2);
            slot.topMargin = dp(8);
            content.addView(action, slot);
        }
        dialog.show();
    }

    private View card(String title, String detail, boolean selected, Runnable action, boolean enabled) {
        int tint = selected ? 0xc6cbe9df : glass.fullGlass() ? 0x9fe9f5f3 : 0xb9f1f7f5;
        var panel = glass.panel(CARD_RADIUS, tint);
        var stack = new LinearLayout(getContext());
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setPaddingRelative(dp(17), dp(14), dp(action == null ? 17 : 42), dp(14));
        stack.setMinimumHeight(AppTheme.touchSize(getContext()));
        stack.addView(label(title, action == null ? 20 : 17, true), -1, -2);
        var description = label(detail, 14, false);
        description.setPadding(0, dp(5), 0, 0);
        description.setLineSpacing(dp(2), 1f);
        stack.addView(description, -1, -2);
        panel.addView(stack, new FrameLayout.LayoutParams(-1, -2));
        if (action != null) {
            var mark = glass.glyph("chevron", glass.ink(BODY_INK));
            mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var markSlot = new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.END | Gravity.CENTER_VERTICAL);
            markSlot.setMarginEnd(dp(16));
            panel.addView(mark, markSlot);
            panel.setContentDescription(title + "  " + detail);
            panel.setFocusable(true);
            panel.setOnClickListener(view -> action.run());
            panel.setEnabled(enabled);
            if (glass.fullGlass()) GlassPress.attachSurface(panel, CARD_RADIUS);
            else HostMotion.press(panel);
        }
        return panel;
    }

    private View message(String value) {
        var panel = glass.panel(16, glass.fullGlass() ? 0x85edf8f5 : 0xa8f1f7f5);
        var message = label(value, 14, false);
        message.setPaddingRelative(dp(13), dp(10), dp(13), dp(10));
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(message, new FrameLayout.LayoutParams(-1, -2));
        return panel;
    }

    private View control(int title, int tint, Runnable action, boolean enabled) {
        return control(glass.control(tint), title, action, enabled);
    }

    private View control(FrameLayout panel, int title, Runnable action, boolean enabled) {
        var label = label(text(title), 16, true);
        label.setPaddingRelative(dp(16), dp(10), dp(16), dp(10));
        label.setGravity(Gravity.CENTER);
        label.setMinimumHeight(AppTheme.touchSize(getContext()));
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        panel.addView(label, new FrameLayout.LayoutParams(-1, -2));
        panel.setContentDescription(text(title));
        panel.setFocusable(true);
        panel.setOnClickListener(view -> action.run());
        panel.setEnabled(enabled);
        panel.setAlpha(enabled ? 1f : .65f);
        if (glass.experimentalGlass()) GlassPress.attach(panel);
        else HostMotion.press(panel);
        return panel;
    }

    private TextView label(String value, int size, boolean bold) {
        var view = new TextView(getContext());
        view.setText(value);
        glass.text(view, size, bold ? TITLE_INK : BODY_INK);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void add(View view) {
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        body.addView(view, slot);
    }

    private Locale locale() { return getResources().getConfiguration().getLocales().get(0); }
    private String language(String tag) {
        var value = Locale.forLanguageTag(tag).getDisplayLanguage(locale());
        return value.isEmpty() ? tag : value;
    }
    private String time(double seconds) {
        long rounded = Math.max(0, Math.round(seconds));
        return String.format(locale(), "%d:%02d", rounded / 60, rounded % 60);
    }
    private String text(int resource, Object... values) { return getContext().getString(resource, values); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
