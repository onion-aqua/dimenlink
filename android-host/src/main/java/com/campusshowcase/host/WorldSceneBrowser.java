package com.campusshowcase.host;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;

final class WorldSceneBrowser {
    private static final int INK = 0xff183b37;
    private static final int MUTED = 0xff47655e;

    private final Context context;
    private final GlassUi glass;
    private final List<WorldScenes.Group> scenes;
    private final Function<WorldScenes.Group, WorldScenes.Scene> preferredVariant;
    private final Consumer<WorldScenes.Scene> selectScene;
    private Dialog dialog;
    private FrameLayout body;
    private View gallery;
    private ScenesAdapter galleryAdapter;
    private EditText search;
    private ImageView preview;
    private boolean livePreview;

    WorldSceneBrowser(Context context, GlassUi glass, List<WorldScenes.Group> scenes,
                      Function<WorldScenes.Group, WorldScenes.Scene> preferredVariant,
                      Consumer<WorldScenes.Scene> selectScene) {
        this.context = context;
        this.glass = glass;
        this.scenes = scenes;
        this.preferredVariant = preferredVariant;
        this.selectScene = selectScene;
    }

    void open() {
        startDialog(null, false);
        gallery = makeGallery();
        body.addView(gallery);
        gallery.requestFocus();
    }

    void preview(WorldScenes.Group group, WorldScenes.Scene scene) {
        preview(group, scene, true);
    }

    void preview(WorldScenes.Group group, WorldScenes.Scene scene, boolean allowTimeSelection) {
        preview(group, scene, allowTimeSelection, null, false);
    }

    void preview(WorldScenes.Group group, WorldScenes.Scene scene, boolean allowTimeSelection, GlassScene liveMap) {
        preview(group, scene, allowTimeSelection, liveMap, true);
    }

    private void preview(WorldScenes.Group group, WorldScenes.Scene scene, boolean allowTimeSelection,
                         GlassScene liveMap, boolean fromMap) {
        if (dialog == null) startDialog(liveMap, fromMap);
        if (search != null) {
            hideKeyboard(search);
            search.clearFocus();
        }
        body.removeAllViews();
        var layout = column();
        layout.setFocusableInTouchMode(true);
        var subtitle = label(13, MUTED);
        subtitle.setText(scene.detail());
        layout.addView(header(group.defaultScene().title(), scene.detail().isEmpty() ? null : subtitle));

        preview = new ImageView(context);
        preview.setContentDescription(context.getString(R.string.world_scene_preview));
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        WorldSceneImages.preview(preview, scene);
        var picture = new LinearLayout.LayoutParams(-1, 0, 1);
        picture.setMargins(dp(12), dp(6), dp(12), dp(12));
        layout.addView(preview, picture);
        var variants = group.variants();
        if (allowTimeSelection && variants.size() > 1) {
            var choices = new GlassSegments.Choice[variants.size()];
            for (int index = 0; index < variants.size(); index++) {
                var variant = variants.get(index);
                choices[index] = new GlassSegments.Choice(variant.id(), variant.timeLabel());
            }
            var times = new GlassSegments(context, glass, scene.id(), livePreview, choices);
            times.onChanged(id -> variants.stream().filter(variant -> variant.id().equals(id)).findFirst()
                    .ifPresent(variant -> {
                        subtitle.setText(variant.detail());
                        WorldSceneImages.preview(preview, variant);
                        selectScene.accept(variant);
                    }));
            var timesSlot = new LinearLayout.LayoutParams(-1, AppTheme.touchSize(context) + 2 * dp(4));
            timesSlot.setMargins(dp(16), 0, dp(16), dp(16));
            layout.addView(times, timesSlot);
        }
        body.addView(layout, new FrameLayout.LayoutParams(-1, -1));
        layout.requestFocus();
    }

    void dismiss() {
        if (dialog != null) dialog.dismiss();
    }

    private void back() {
        if (gallery == null || preview == null) {
            dismiss();
            return;
        }
        WorldSceneImages.clear(preview);
        preview = null;
        body.removeAllViews();
        galleryAdapter.notifyDataSetChanged();
        body.addView(gallery);
        gallery.requestFocus();
    }

    private void startDialog(GlassScene liveMap, boolean fromMap) {
        livePreview = fromMap;
        dialog = new Dialog(context, glass.dark ? R.style.HostDark : R.style.HostLight) {
            @Override public void onBackPressed() { back(); }
        };
        if (livePreview) {
            body = GlassScene.worldPanel(context, glass, liveMap, glass.dark ? 0xe0253432 : 0xe6f4faf6, 0);
        } else {
            body = new FrameLayout(context);
            glass.color(body, 0xffedf5f3);
        }
        dialog.setContentView(body);
        dialog.setOnDismissListener(ignored -> {
            if (preview != null) WorldSceneImages.clear(preview);
            dialog = null;
            body = null;
            gallery = null;
            galleryAdapter = null;
            search = null;
            preview = null;
        });
        var window = dialog.getWindow();
        if (livePreview) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        WindowCompat.setDecorFitsSystemWindows(window, false);
        ViewCompat.setOnApplyWindowInsetsListener(body, (view, insets) -> {
            var margins = insets.getInsets(WindowInsetsCompat.Type.systemBars() |
                    WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(margins.left, margins.top, margins.right, margins.bottom);
            return insets;
        });
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE |
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
        window.setLayout(-1, -1);
        var bars = WindowCompat.getInsetsController(window, window.getDecorView());
        bars.setAppearanceLightStatusBars(!glass.dark);
        bars.setAppearanceLightNavigationBars(!glass.dark);
        ViewCompat.requestApplyInsets(body);
    }

    private View makeGallery() {
        var layout = column();
        layout.setFocusableInTouchMode(true);
        layout.addView(header(context.getString(R.string.world_scenes_all), null));

        var field = glass.panel(14, 0xcce7f0ed);
        search = new EditText(context);
        glass.text(search, 16, INK);
        search.setHintTextColor(glass.ink(MUTED));
        search.setHint(R.string.world_scenes_search);
        search.setContentDescription(context.getString(R.string.world_scenes_search));
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setBackground(null);
        search.setPaddingRelative(dp(14), 0, dp(14), 0);
        search.setMinHeight(dp(48));
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard(view);
            return true;
        });
        field.addView(search, new FrameLayout.LayoutParams(-1, -2));
        var fieldSlot = new LinearLayout.LayoutParams(-1, -2);
        fieldSlot.setMargins(dp(16), dp(4), dp(16), 0);
        layout.addView(field, fieldSlot);

        var count = label(13, MUTED);
        count.setPaddingRelative(dp(16), dp(10), dp(16), dp(6));
        layout.addView(count);

        var results = new FrameLayout(context);
        var grid = new GridView(context);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(152));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing(dp(10));
        grid.setHorizontalSpacing(dp(10));
        grid.setSelector(android.R.color.transparent);
        grid.setPadding(dp(16), dp(4), dp(16), dp(14));
        grid.setClipToPadding(false);
        var adapter = new ScenesAdapter();
        galleryAdapter = adapter;
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            var group = adapter.getItem(position);
            var variant = adapter.matchingVariant(group);
            selectScene.accept(variant);
            preview(group, variant);
        });
        results.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        var empty = label(16, MUTED);
        empty.setText(R.string.world_scenes_empty);
        empty.setGravity(Gravity.CENTER);
        results.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        grid.setEmptyView(empty);
        layout.addView(results, new LinearLayout.LayoutParams(-1, 0, 1));

        count.setText(context.getString(R.string.world_scenes_count, scenes.size()));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int length) {
                adapter.filter(text.toString());
                count.setText(context.getString(R.string.world_scenes_count, adapter.getCount()));
                grid.setSelection(0);
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        return layout;
    }

    private View backControl() {
        String label = context.getString(R.string.shell_back);
        if (!livePreview) return glass.navIcon("back", label, this::back);
        var control = GlassScene.worldControl(context, glass, null,
                glass.dark ? 0x79557870 : 0x8bf4f9f7, GlassUi.PILL);
        control.addView(glass.glyph("back", INK), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        control.setContentDescription(label);
        control.setFocusable(true);
        control.setOnClickListener(view -> back());
        HostMotion.press(control);
        return control;
    }

    private View header(String title, TextView subtitle) {
        var row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(dp(12), dp(4), dp(16), dp(6));
        row.addView(backControl(),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        var labels = column();
        var heading = label(22, INK);
        heading.setText(title);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setMaxLines(2);
        ViewCompat.setAccessibilityHeading(heading, true);
        labels.addView(heading);
        if (subtitle != null) labels.addView(subtitle);
        var slot = new LinearLayout.LayoutParams(0, -2, 1);
        slot.setMarginStart(dp(8));
        row.addView(labels, slot);
        return row;
    }

    private final class ScenesAdapter extends BaseAdapter {
        private List<WorldScenes.Group> visible = scenes;
        private String[] searchWords = new String[0];

        void filter(String query) {
            String normalized = query.trim().toLowerCase(Locale.ROOT);
            searchWords = normalized.isEmpty() ? new String[0] : normalized.split("\\s+");
            if (normalized.isEmpty()) visible = scenes;
            else {
                visible = new ArrayList<>();
                for (var group : scenes)
                    if (matchingVariant(group) != null) visible.add(group);
            }
            notifyDataSetChanged();
        }

        WorldScenes.Scene matchingVariant(WorldScenes.Group group) {
            var preferred = preferredVariant.apply(group);
            if (searchWords.length == 0 || matches(group, preferred)) return preferred;
            for (var variant : group.variants())
                if (matches(group, variant)) return variant;
            return null;
        }

        private boolean matches(WorldScenes.Group group, WorldScenes.Scene variant) {
            String terms = (group.defaultScene().title() + " " + variant.title() + " " + variant.location()
                    + " " + variant.detail() + " " + variant.slug()).toLowerCase(Locale.ROOT);
            for (String word : searchWords)
                if (!terms.contains(word)) return false;
            return true;
        }

        @Override public int getCount() { return visible.size(); }
        @Override public WorldScenes.Group getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            var tile = recycled instanceof SceneTile previous ? previous : new SceneTile();
            var group = getItem(position);
            tile.bind(group.defaultScene().title(), matchingVariant(group));
            return tile;
        }
    }

    private final class SceneTile extends LinearLayout {
        private final ImageView cover;
        private final TextView title, detail;

        SceneTile() {
            super(context);
            setOrientation(VERTICAL);
            setBackground(glass.surfaceDrawable(this, 0xcde3eeeb, 14));
            setClipToOutline(true);
            cover = new ImageView(context);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(cover, new LayoutParams(-1, dp(100)));
            var caption = column();
            caption.setPaddingRelative(dp(9), dp(5), dp(9), dp(7));
            title = label(15, INK);
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            detail = label(12, MUTED);
            for (var text : List.of(title, detail)) {
                text.setSingleLine(true);
                text.setEllipsize(TextUtils.TruncateAt.END);
                caption.addView(text);
            }
            addView(caption, new LayoutParams(-1, -2));
        }

        void bind(String name, WorldScenes.Scene variant) {
            title.setText(name);
            detail.setText(variant.detail());
            setContentDescription(variant.detail().isEmpty() ? name : name + " · " + variant.detail());
            WorldSceneImages.thumbnail(cover, variant);
        }
    }

    private LinearLayout column() {
        var layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(int size, int color) {
        var text = new TextView(context);
        glass.text(text, size, color);
        return text;
    }

    private void hideKeyboard(View field) {
        context.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(), 0);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
