package com.campusshowcase.host;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

final class ResourceManagementPage extends SettingsSubpage {
    private static final int INK = 0xff163b35, MUTED = 0xff49645c;
    private final GlassUi glass;
    private final ManagedResources resources;
    private final Runnable listener = this::refresh;
    private final TextView status, overview;
    private final View clearVoice, voice, load, downloadAll, stop;
    private final LinearLayout listing;
    private final LinearLayout feedback;
    private final ProgressBar progress;
    private final EditText search;
    private ManagedResources.Storage shownStorage;
    private List<ManagedResources.Item> shownCatalog;
    private boolean shownBusy;
    private String expanded = "";

    ResourceManagementPage(Context context, GlassUi glass, Runnable back) {
        super(context, glass, context.getString(R.string.resources_title), back);
        this.glass = glass;
        resources = ManagedResources.open(context);
        heading(body, R.string.resources_downloads);
        overview = label(body, "", false);
        label(body, getString(R.string.resources_network), false);
        downloadAll = button(body, getString(R.string.resources_download_all), () ->
                confirmDownload(getString(R.string.resources_download_all), shownCatalog));

        var cacheControls = column();
        voice = button(body, "", () -> toggle(cacheControls));
        body.addView(cacheControls, new LayoutParams(-1, -2));
        cacheControls.setVisibility(GONE);
        label(cacheControls, getString(R.string.resources_voice_hint), false);
        clearVoice = button(cacheControls, getString(R.string.resources_clear_voice), () ->
                confirm(getString(R.string.resources_confirm_clear), getString(R.string.resources_voice_hint),
                        getString(R.string.resources_clear_voice), resources::clearVoice));
        var addressControls = column();
        button(body, getString(R.string.resources_catalog), () -> toggle(addressControls));
        body.addView(addressControls, new LayoutParams(-1, -2));
        addressControls.setVisibility(GONE);
        EditText address = field(addressControls, R.string.resources_catalog_hint,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(resources.catalogAddress());
        address.setContentDescription(getString(R.string.resources_catalog));
        load = button(addressControls, getString(R.string.resources_catalog_load), () -> {
            hideKeyboard(address);
            resources.loadCatalog(address.getText().toString().trim());
        });
        label(addressControls, getString(R.string.resources_catalog_help), false);
        if (RemoteStageContent.enabled(context)) stageContentControls(body);

        feedback = column();
        addView(feedback, new LayoutParams(-1, -2));
        var feedbackContent = column();
        feedbackContent.setPadding(dp(8), dp(3), dp(8), dp(3));
        addSettingCard(feedback, feedbackContent);
        status = label(feedbackContent, "", false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        feedbackContent.addView(progress, new LayoutParams(-1, dp(8)));
        stop = button(feedback, getString(R.string.resources_stop_download), () -> {
            resources.stopDownload();
            refresh();
        });
        search = field(body, R.string.resources_search, InputType.TYPE_CLASS_TEXT);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderItems();
            }
            public void afterTextChanged(Editable s) {}
        });
        listing = column();
        body.addView(listing, new LayoutParams(-1, -2));
        setFocusableInTouchMode(true);
        requestFocus();
        refresh();
    }

    private void stageContentControls(LinearLayout parent) {
        Context context = getContext();
        var controls = column();
        button(parent, getString(R.string.resources_scene_source), () -> toggle(controls));
        parent.addView(controls, new LayoutParams(-1, -2));
        controls.setVisibility(GONE);

        var address = field(controls, R.string.resources_scene_source_hint,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(RemoteStageContent.baseAddress(context));
        address.setContentDescription(getString(R.string.resources_scene_source));
        var result = new TextView(context);
        button(controls, getString(R.string.resources_scene_source_save), () -> {
            hideKeyboard(address);
            try {
                RemoteStageContent.setBaseAddress(context, address.getText().toString().trim());
                address.setText(RemoteStageContent.baseAddress(context));
                updateStageStatus(result, R.string.resources_scene_source_saved);
            } catch (IllegalArgumentException invalid) {
                updateStageStatus(result, R.string.resources_scene_source_invalid);
            }
        });
        label(controls, getString(R.string.resources_scene_source_help), false);

        String clear = getString(R.string.resources_clear_scene_cache);
        button(controls, clear, () -> {
            hideKeyboard(address);
            confirm(clear, getString(R.string.resources_clear_scene_cache_help), clear, () -> {
                updateStageStatus(result, R.string.resources_clearing_scene_cache);
                clearStageCache(context.getApplicationContext(), result);
            });
        });
        result.setPadding(dp(6), dp(3), dp(6), dp(4));
        glass.text(result, 13, MUTED);
        result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        result.setVisibility(GONE);
        controls.addView(result, new LayoutParams(-1, -2));
    }

    private void clearStageCache(Context context, TextView result) {
        new Thread(() -> {
            int message;
            try {
                RemoteStageContent.clearCache(context);
                message = R.string.resources_scene_cache_cleared;
            } catch (IOException failure) {
                message = R.string.resources_scene_cache_clear_failed;
            }
            int resultMessage = message;
            result.post(() -> updateStageStatus(result, resultMessage));
        }, "scene-cache-cleanup").start();
    }

    private void updateStageStatus(TextView status, int message) {
        status.setText(message);
        status.setVisibility(VISIBLE);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        resources.attach(listener);
    }

    @Override protected void onDetachedFromWindow() {
        resources.detach(listener);
        super.onDetachedFromWindow();
    }

    private void refresh() {
        var storage = resources.storage();
        boolean busy = resources.busy();
        int message = resources.status(), percent = resources.percent();
        var batch = resources.batch();
        setButtonLabel(voice, getContext().getString(R.string.resources_voice_size, size(storage.voice())));
        clearVoice.setEnabled(!busy && storage.voice() > 0);
        load.setEnabled(!busy);
        feedback.setVisibility(message == 0 ? GONE : VISIBLE);
        String text = message == 0 ? "" : getString(message);
        if (batch != null) {
            if (batch.stopped()) text = getString(R.string.resources_stopped);
            else if (!busy && batch.failed() > 0) text = getString(R.string.resources_batch_partial);
            text += "\n" + getContext().getString(R.string.resources_batch_count,
                    batch.processed() - batch.failed(), batch.total());
            if (batch.failed() > 0) text += "  ·  " + getContext().getString(R.string.resources_batch_errors, batch.failed());
        }
        status.setText(text);
        progress.setVisibility(percent < 0 ? GONE : VISIBLE);
        if (percent >= 0) progress.setProgress(percent);
        stop.setVisibility(resources.downloading() ? VISIBLE : GONE);
        stop.setEnabled(resources.downloading() && !resources.stopping());
        if (shownStorage != storage || shownCatalog == null || shownBusy != busy) {
            shownStorage = storage;
            shownCatalog = resources.catalog();
            shownBusy = busy;
            List<ManagedResources.Item> pending = resources.missing(shownCatalog);
            overview.setText(summary(pending));
            downloadAll.setEnabled(!busy && !pending.isEmpty());
            downloadAll.setAlpha(downloadAll.isEnabled() ? 1f : .55f);
            renderItems();
        }
    }

    private void renderItems() {
        listing.removeAllViews();
        if (shownCatalog == null) return;
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        var catalog = grouped(shownCatalog);
        var pending = grouped(resources.missing(shownCatalog));
        var installed = grouped(shownStorage.files());
        var groups = new java.util.LinkedHashSet<>(catalog.keySet());
        groups.addAll(installed.keySet());
        groups.remove(ManagedResources.SHARED);
        groups.remove(ManagedResources.SCENES);
        var roles = new ArrayList<String>();
        for (var person : ModelContacts.ALL) if (groups.remove(person.id)) roles.add(person.id);
        roles.addAll(groups);

        boolean any = false;
        for (String key : List.of(ManagedResources.SHARED, ManagedResources.SCENES)) {
            var entries = catalog.getOrDefault(key, List.of());
            var local = installed.getOrDefault(key, List.of());
            if ((!entries.isEmpty() || !local.isEmpty()) && matches(key, entries, local, query)) {
                if (!any) heading(listing, R.string.resources_common);
                groupRow(key, entries, pending.getOrDefault(key, List.of()), local);
                any = true;
            }
        }
        boolean haveRoles = false;
        for (String key : roles) {
            var entries = catalog.getOrDefault(key, List.of());
            var local = installed.getOrDefault(key, List.of());
            if (!matches(key, entries, local, query)) continue;
            if (!haveRoles) heading(listing, R.string.resources_roles);
            groupRow(key, entries, pending.getOrDefault(key, List.of()), local);
            haveRoles = true;
        }
        if (!any && !haveRoles && !resources.busy()) label(listing, getString(R.string.resources_no_groups), false);
    }

    private static LinkedHashMap<String, List<ManagedResources.Item>> grouped(List<ManagedResources.Item> items) {
        var result = new LinkedHashMap<String, List<ManagedResources.Item>>();
        for (var item : items) result.computeIfAbsent(item.group(), key -> new ArrayList<>()).add(item);
        return result;
    }

    private boolean matches(String key, List<ManagedResources.Item> entries, List<ManagedResources.Item> local, String query) {
        return title(key).toLowerCase(Locale.ROOT).contains(query) || key.contains(query)
                || java.util.stream.Stream.concat(entries.stream(), local.stream())
                        .anyMatch(item -> item.id().toLowerCase(Locale.ROOT).contains(query)
                                || item.title().toLowerCase(Locale.ROOT).contains(query));
    }

    private String title(String key) {
        if (key.equals(ManagedResources.SHARED)) return getString(R.string.resources_shared_assets);
        if (key.equals(ManagedResources.SCENES)) return getString(R.string.resources_scenes);
        var person = ModelContacts.find(key);
        return person == null ? key.toUpperCase(Locale.ROOT) : person.name;
    }

    private void groupRow(String key, List<ManagedResources.Item> entries, List<ManagedResources.Item> pending,
                          List<ManagedResources.Item> local) {
        var line = new LinearLayout(getContext());
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(12), dp(9), dp(14), dp(9));
        line.setMinimumHeight(AppTheme.touchSize(getContext()));
        var person = ModelContacts.find(key);
        if (person != null) {
            var portrait = new ImageView(getContext());
            portrait.setImageResource(person.portrait);
            portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);
            var shape = new android.graphics.drawable.GradientDrawable();
            shape.setColor(0xffddeae5);
            shape.setCornerRadius(dp(12));
            portrait.setBackground(shape);
            portrait.setClipToOutline(true);
            portrait.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            var slot = new LayoutParams(dp(34), dp(34));
            slot.setMarginEnd(dp(8));
            line.addView(portrait, slot);
        }
        int ready = entries.size() - pending.size();
        var labels = column();
        line.addView(labels, new LayoutParams(0, -2, 1));
        String title = title(key);
        label(labels, title, true);
        String detail = getContext().getString(R.string.resources_group_status, ready, entries.size());
        long bytes = local.stream().mapToLong(ManagedResources.Item::bytes).sum();
        if (bytes > 0) detail += "  ·  " + size(bytes);
        label(labels, detail, false);
        boolean open = key.equals(expanded);
        var chevron = glass.glyph("chevron", MUTED);
        chevron.setRotation(open ? -90 : 90);
        line.addView(chevron, new LayoutParams(dp(14), dp(14)));
        line.setContentDescription(title + ", " + detail);
        line.setFocusable(true);
        line.setOnClickListener(view -> {
            expanded = open ? "" : key;
            renderItems();
        });
        addSettingCard(listing, line);
        HostMotion.press(line);
        if (open) {
            var actions = column();
            listing.addView(actions, new LayoutParams(-1, -2));
            var packages = pending.stream().filter(item -> !item.original())
                    .collect(java.util.stream.Collectors.toList());
            boolean hasPackage = entries.stream().anyMatch(item -> !item.original())
                    || local.stream().anyMatch(item -> !item.original());
            if (hasPackage) {
                label(actions, getString(packages.isEmpty() ? R.string.resources_package_ready
                        : R.string.resources_package_available), false);
                if (!packages.isEmpty()) {
                    var downloadPack = button(actions, getString(R.string.resources_package_download),
                            () -> confirmDownload(title, packages));
                    downloadPack.setEnabled(!resources.busy());
                }
            }
            if (!pending.isEmpty()) {
                boolean hasRaw = pending.stream().anyMatch(ManagedResources.Item::original);
                if (hasRaw) label(actions, getString(R.string.resources_original_hint), false);
                var download = button(actions, getString(R.string.resources_download_group),
                        () -> confirmDownload(title, pending));
                download.setEnabled(!resources.busy());
                label(actions, summary(pending), false);
            }
            if (!local.isEmpty()) {
                var remove = button(actions, getString(R.string.resources_remove_group), () ->
                        confirm(title, getContext().getString(R.string.resources_remove_group_hint, local.size(), size(bytes)),
                                getString(R.string.resources_remove), () -> resources.remove(local)));
                remove.setEnabled(!resources.busy());
            }
        }
    }

    private String summary(List<ManagedResources.Item> items) {
        if (items.isEmpty()) return getString(R.string.resources_current);
        long bytes = items.stream().mapToLong(item -> Math.max(0L, item.bytes())).sum();
        boolean unknown = items.stream().anyMatch(item -> item.bytes() <= 0);
        String estimate = unknown
                ? bytes == 0 ? getString(R.string.resources_size_unknown)
                : getContext().getString(R.string.resources_size_at_least, size(bytes))
                : size(bytes);
        return getContext().getString(R.string.resources_download_size, items.size(), estimate);
    }

    private void confirmDownload(String title, List<ManagedResources.Item> items) {
        if (resources.busy() || items.isEmpty()) return;
        hideKeyboard(search);
        String message = summary(items);
        if (items.stream().anyMatch(ManagedResources.Item::original))
            message += "\n" + getString(R.string.resources_original_hint);
        confirm(title, message, getString(R.string.resources_download), () -> resources.download(items));
    }

    private void confirm(String title, String message, String accept, Runnable action) {
        var dialog = new Dialog(getContext());
        var panel = glass.panel(24, 0xf4eef7f1);
        var content = column();
        content.setPadding(dp(16), dp(12), dp(16), dp(12));
        label(content, title, true);
        TextView detail = label(content, message, false);
        detail.setPadding(dp(6), dp(5), dp(6), dp(14));
        button(content, accept, () -> {
            dialog.dismiss();
            action.run();
        });
        button(content, getString(R.string.shell_cancel), dialog::dismiss);
        panel.addView(content);
        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(false);
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dialog.show();
        window.setLayout(Math.min(getWidth() - dp(16), dp(480)), -2);
        HostMotion.page(panel);
    }

    private static void toggle(View region) {
        boolean open = region.getVisibility() != VISIBLE;
        region.setVisibility(open ? VISIBLE : GONE);
        if (open) HostMotion.content(region);
    }

    private void heading(LinearLayout parent, int title) {
        TextView text = label(parent, getString(title), true);
        text.setPadding(dp(6), dp(13), dp(6), dp(5));
    }

    private TextView label(LinearLayout parent, String text, boolean bold) {
        var view = new TextView(getContext());
        view.setText(text);
        view.setPadding(dp(6), dp(3), dp(6), dp(4));
        glass.text(view, bold ? 15 : 13, bold ? INK : MUTED);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        parent.addView(view, new LayoutParams(-1, -2));
        return view;
    }

    private EditText field(LinearLayout parent, int hint, int inputType) {
        var field = new EditText(getContext());
        field.setSingleLine(true);
        field.setInputType(inputType);
        field.setHint(hint);
        glass.text(field, 15, INK);
        field.setHintTextColor(glass.ink(MUTED));
        field.setPadding(dp(14), dp(8), dp(14), dp(8));
        field.setMinHeight(AppTheme.touchSize(getContext()));
        GlassInput.style(field, glass);
        addTile(parent, field);
        return field;
    }

    private View button(LinearLayout parent, String title, Runnable action) {
        var label = new TextView(getContext());
        label.setText(title);
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(12), dp(5), dp(12), dp(5));
        label.setMinHeight(AppTheme.touchSize(getContext()));
        glass.text(label, 15, INK);
        FrameLayout target = addSettingCard(parent, label);
        target.setFocusable(true);
        target.setOnClickListener(view -> action.run());
        if (glass.experimentalGlass()) GlassPress.attach(target);
        else HostMotion.press(target);
        return target;
    }

    private static void setButtonLabel(View button, String text) {
        ((TextView) ((FrameLayout) button).getChildAt(0)).setText(text);
    }

    private void addTile(LinearLayout parent, View tile) {
        LayoutParams params = new LayoutParams(-1, -2);
        params.bottomMargin = dp(6);
        parent.addView(tile, params);
    }

    private LinearLayout column() {
        var result = new LinearLayout(getContext());
        result.setOrientation(VERTICAL);
        result.setClipChildren(false);
        result.setClipToPadding(false);
        return result;
    }

    private void hideKeyboard(View input) {
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
        input.clearFocus();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String size(long bytes) { return Formatter.formatShortFileSize(getContext(), bytes); }
    private String getString(int id) { return getContext().getString(id); }
}
