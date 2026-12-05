package com.campusshowcase.host;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.ThumbnailUtils;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.function.Consumer;

public final class ThemePage extends LinearLayout {
    private static final int INK = 0xff163b35, GREEN = 0xff17684d, PAPER = 0xffe4f1ed;
    private static final int MIN_PERCENT = 80, MAX_PERCENT = 150, STEP = 5;
    private static final int SECTION_RADIUS = 22, SECTION_INSET = 6, ITEM_GAP = 8;
    private static final String FROST = "frost", CONTROLS = "controls", ALL = "all";
    private enum Preset {
        CAMPUS(R.string.shell_theme_system, 0, 0),
        SKY(R.string.shell_theme_sky, GlassUi.SKY_THEME_BACKGROUND, 0xff203f62),
        NIGHT(R.string.shell_theme_night, 0xff192b38, 0xffedf4f6);

        final int title;
        final int background, foreground;

        Preset(int title, int background, int foreground) {
            this.title = title;
            this.background = background;
            this.foreground = foreground;
        }
    }

    private final GlassUi glass;
    private final int cardTint;
    private final float appliedUiScale;
    private AppTheme theme;
    private final FrameLayout preview, previewImages;
    private final ColorDrawable previewExposure = new ColorDrawable();
    private final FrameLayout.LayoutParams sampleSlot;
    private boolean liveSample, previewLensUnavailable;
    private int liveSampleTint;
    private float liveSampleBlur = -1f;
    private final ImageView scenery, previewImage;
    private Bitmap wallpaperThumbnail;
    private int previewWallpaperBackground;
    private final TextView previewTitle, previewBody;
    private final Button backgroundButton, foregroundButton, pickButton, removeButton;
    private final View saveButton;
    private final TextView wallpaperError;
    private final LinearLayout presets, colorEditor, sample, wallpaperAdjustments;
    private boolean editingBackground;
    private int candidate;
    private int imageRequest;

    public ThemePage(Context context, GlassUi glass, AppTheme initial, float appliedUiScale, Runnable back, Runnable pick,
                     Consumer<AppTheme> save, Consumer<String> changeLocale) {
        super(context);
        this.glass = glass;
        cardTint = glass.fullGlass() ? 0x65f9fffc : glass.experimentalGlass() ? GlassUi.CLEAR_GLASS : 0x72edf7f1;
        this.appliedUiScale = appliedUiScale;
        theme = initial;
        setOrientation(VERTICAL);
        setPadding(dp(10), dp(6), dp(10), 0);

        saveButton = glass.navIcon("check", getContext().getString(R.string.shell_save), () -> save.accept(draft()));
        addView(new DetailHeader(context, glass, context.getString(R.string.shell_theme_title), "", back, saveButton, true),
                new LayoutParams(-1, -2));

        LinearLayout body = column();
        body.setPadding(0, 0, 0, dp(16));
        preview = glass.panel(22, 0x92f6f9ff);
        previewImages = new FrameLayout(context);
        previewImages.setForeground(previewExposure);
        preview.addView(previewImages);
        scenery = new ImageView(context);
        scenery.setScaleType(ImageView.ScaleType.CENTER_CROP);
        scenery.setBackgroundColor(PAPER);
        previewImages.addView(scenery);
        previewImage = new ImageView(context);
        previewImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        previewImages.addView(previewImage);
        sample = column();
        sample.setGravity(Gravity.CENTER_VERTICAL);
        sample.setPadding(dp(12), dp(6), dp(12), dp(6));
        previewTitle = label(getContext().getString(R.string.shell_theme_preview), 20, true);
        previewBody = label(getContext().getString(R.string.shell_theme_sample), 16, false);
        sample.addView(previewTitle);
        sample.addView(previewBody, spaced(4));
        sampleSlot = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
        sampleSlot.setMargins(dp(10), 0, dp(10), 0);
        preview.addView(sample, sampleSlot);
        LayoutParams previewSlot = spaced(10);
        previewSlot.height = dp(120);
        // Keep the controls reachable in short landscape and split-screen windows.
        LinearLayout previewParent = getResources().getConfiguration().screenHeightDp >= 560 ? this : body;
        previewParent.addView(preview, previewSlot);

        addLanguageSelector(body, changeLocale);

        LinearLayout palette = section(body, context.getString(R.string.shell_theme_presets), false);
        presets = new LinearLayout(context);
        palette.addView(presets);
        for (Preset preset : Preset.values()) {
            int fill = AppTheme.resolvedBackground(context, preset.background);
            if (fill == 0) fill = 0xffe0f1e8;
            int ink = preset.foreground == 0 ? (AppTheme.darkBackground(fill) ? AppTheme.NIGHT_TEXT : INK) : preset.foreground;
            Button choice = button(context.getString(preset.title), fill, ink,
                    () -> setColors(preset.background, preset.foreground));
            presets.addView(choice, weighted(presets.getChildCount() == 0 ? 0 : 8));
        }

        LinearLayout type = section(body, "", true);
        percentSlider(settingItem(type), getContext().getString(R.string.shell_theme_interface_size),
                initial.uiScale, AppTheme.UI_MIN_PERCENT, AppTheme.UI_MAX_PERCENT, value -> {
            theme = new AppTheme(theme.scale, theme.background, theme.foreground, theme.wallpaper,
                    theme.experimentalGlass, theme.allGlassSurfaces, value, theme.frostTransparency, theme.wallpaperGray,
                    theme.settingsGlassTransparency, theme.settingsGlassBlur, theme.wallpaperBlur, theme.wallpaperBrightness);
            updateSample();
        });
        percentSlider(settingItem(type), getContext().getString(R.string.shell_theme_text_size),
                initial.scale, MIN_PERCENT, MAX_PERCENT, value -> {
            theme = new AppTheme(value, theme.background, theme.foreground, theme.wallpaper,
                    theme.experimentalGlass, theme.allGlassSurfaces, theme.uiScale, theme.frostTransparency, theme.wallpaperGray,
                    theme.settingsGlassTransparency, theme.settingsGlassBlur, theme.wallpaperBlur, theme.wallpaperBrightness);
            updateSample();
        });
        backgroundButton = colorButton(getContext().getString(R.string.shell_theme_background_color), true);
        foregroundButton = colorButton(getContext().getString(R.string.shell_theme_text_color), false);
        addSettingCard(type, backgroundButton);
        addSettingCard(type, foregroundButton);
        colorEditor = column();
        colorEditor.setPadding(dp(8), 0, dp(8), dp(6));
        colorEditor.setVisibility(GONE);
        type.addView(colorEditor, spaced(12));

        LinearLayout wallpaper = section(body, getContext().getString(R.string.shell_theme_wallpaper), true);
        LinearLayout actions = new LinearLayout(context);
        pickButton = neutralButton(getContext().getString(R.string.shell_select_image), GREEN, pick);
        removeButton = neutralButton(getContext().getString(R.string.shell_remove), INK, () -> wallpaperSelected(""));
        actions.addView(pickButton, weighted(0));
        actions.addView(removeButton, weighted(8));
        wallpaper.addView(actions);
        wallpaperAdjustments = column();
        wallpaper.addView(wallpaperAdjustments, spaced(ITEM_GAP));
        percentSlider(settingItem(wallpaperAdjustments), context.getString(R.string.shell_theme_wallpaper_gray),
                initial.wallpaperGray, 0, 100,
                value -> updateWallpaper(value, theme.wallpaperBlur, theme.wallpaperBrightness));
        percentSlider(settingItem(wallpaperAdjustments), context.getString(R.string.shell_theme_wallpaper_blur),
                initial.wallpaperBlur, 0, 100,
                value -> updateWallpaper(theme.wallpaperGray, value, theme.wallpaperBrightness));
        percentSlider(settingItem(wallpaperAdjustments), context.getString(R.string.shell_theme_wallpaper_brightness),
                initial.wallpaperBrightness, AppTheme.WALLPAPER_MIN_BRIGHTNESS, AppTheme.WALLPAPER_MAX_BRIGHTNESS,
                value -> updateWallpaper(theme.wallpaperGray, theme.wallpaperBlur, value));
        wallpaperError = label(getContext().getString(R.string.shell_theme_preview_error), 13, false);
        wallpaperError.setPaddingRelative(dp(8), 0, dp(8), dp(6));
        wallpaperError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        wallpaper.addView(wallpaperError, spaced(8));

        boolean hasGlassModes = Build.VERSION.SDK_INT >= 33;
        LinearLayout material = section(body, context.getString(R.string.shell_theme_glass), hasGlassModes);
        addGlassSelector(hasGlassModes ? settingItem(material) : material);
        percentSlider(hasGlassModes ? settingItem(material) : material, context.getString(R.string.shell_theme_frost_transparency),
                initial.frostTransparency, 0, AppTheme.FROST_MAX_TRANSPARENCY, value -> {
                    theme = new AppTheme(theme.scale, theme.background, theme.foreground, theme.wallpaper,
                            theme.experimentalGlass, theme.allGlassSurfaces, theme.uiScale, value, theme.wallpaperGray,
                            theme.settingsGlassTransparency, theme.settingsGlassBlur, theme.wallpaperBlur, theme.wallpaperBrightness);
                    updateSample();
                });

        LinearLayout settingCards = section(body, context.getString(R.string.shell_theme_settings_glass), true);
        TextView cardHint = label(context.getString(R.string.shell_theme_settings_glass_hint), 13, false);
        cardHint.setPaddingRelative(dp(8), dp(4), dp(8), 0);
        settingCards.addView(cardHint);
        percentSlider(settingItem(settingCards), context.getString(R.string.shell_theme_settings_glass_transparency),
                initial.settingsGlassTransparency, 0, 100,
                value -> updateCardMaterial(value, theme.settingsGlassBlur));
        percentSlider(settingItem(settingCards), context.getString(R.string.shell_theme_settings_glass_blur),
                initial.settingsGlassBlur, 0, 100,
                value -> updateCardMaterial(theme.settingsGlassTransparency, value));

        ScrollView scroll = ElasticViewport.vertical(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);
        addView(ElasticViewport.wrap(scroll), new LayoutParams(-1, 0, 1));
        updateColors();
        showWallpaper();
    }

    public AppTheme draft() {
        return theme;
    }

    private void addLanguageSelector(LinearLayout body, Consumer<String> changeLocale) {
        Context context = getContext();
        LinearLayout section = section(body, context.getString(R.string.shell_display_language), false);
        var languages = new GlassSegments(context, glass, AppLocale.selected(context),
                new GlassSegments.Choice(AppLocale.CHINESE, R.string.shell_language_zh),
                new GlassSegments.Choice(AppLocale.ENGLISH, R.string.shell_language_en),
                new GlassSegments.Choice(AppLocale.JAPANESE, R.string.shell_language_ja));
        languages.onChanged(changeLocale);
        section.addView(languages);
    }

    private void addGlassSelector(LinearLayout material) {
        Context context = getContext();
        if (Build.VERSION.SDK_INT < 33) {
            material.addView(label(context.getString(R.string.shell_theme_glass_unsupported), 13, false));
            return;
        }
        String selected = FROST;
        if (theme.experimentalGlass) selected = theme.allGlassSurfaces ? ALL : CONTROLS;
        var modes = new GlassSegments(context, glass, selected,
                new GlassSegments.Choice(FROST, R.string.shell_theme_glass_frost),
                new GlassSegments.Choice(CONTROLS, R.string.shell_theme_glass_controls),
                new GlassSegments.Choice(ALL, R.string.shell_theme_glass_all));
        material.addView(modes);
        TextView hint = label(glassHint(selected), 13, false);
        material.addView(hint, spaced(4));
        modes.onChanged(mode -> {
            boolean enabled = !FROST.equals(mode);
            boolean allSurfaces = enabled ? ALL.equals(mode) : theme.allGlassSurfaces;
            theme = new AppTheme(theme.scale, theme.background, theme.foreground, theme.wallpaper,
                    enabled, allSurfaces, theme.uiScale, theme.frostTransparency, theme.wallpaperGray,
                    theme.settingsGlassTransparency, theme.settingsGlassBlur, theme.wallpaperBlur, theme.wallpaperBrightness);
            hint.setText(glassHint(mode));
            updateSample();
        });
    }

    private String glassHint(String mode) {
        Context context = getContext();
        if (FROST.equals(mode)) return context.getString(R.string.shell_theme_glass_off);
        int coverage = ALL.equals(mode) ? R.string.shell_theme_glass_coverage_all
                : R.string.shell_theme_glass_coverage_controls;
        return context.getString(coverage) + "\n" + context.getString(R.string.shell_theme_glass_warning);
    }

    public void wallpaperSelected(String path) {
        theme = new AppTheme(theme.scale, theme.background, theme.foreground, path,
                theme.experimentalGlass, theme.allGlassSurfaces, theme.uiScale, theme.frostTransparency, theme.wallpaperGray,
                theme.settingsGlassTransparency, theme.settingsGlassBlur, theme.wallpaperBlur, theme.wallpaperBrightness);
        showWallpaper();
    }

    private void showWallpaper() {
        String path = theme.wallpaper;
        int request = ++imageRequest;
        wallpaperThumbnail = null;
        previewImage.setImageDrawable(null);
        wallpaperError.setVisibility(GONE);
        boolean selected = !path.isEmpty();
        wallpaperAdjustments.setVisibility(selected ? VISIBLE : GONE);
        pickButton.setText(selected ? getContext().getString(R.string.shell_change_image) : getContext().getString(R.string.shell_select_image));
        removeButton.setVisibility(selected ? VISIBLE : GONE);
        updateSample();
        if (!selected) return;
        int fullWidth = getResources().getDisplayMetrics().widthPixels;
        int previewWidth = Math.min(460, fullWidth);
        Size target = new Size(previewWidth, Math.max(1, Math.round(dp(120) * previewWidth / (float) fullWidth)));
        new Thread(() -> {
            Bitmap bitmap = thumbnail(path, target);
            post(() -> {
                if (request != imageRequest) return;
                wallpaperThumbnail = bitmap;
                refreshWallpaperPreview();
                wallpaperError.setVisibility(bitmap == null ? VISIBLE : GONE);
                updateSample();
            });
        }, "theme-wallpaper-preview").start();
    }

    private static Bitmap thumbnail(String path, Size target) {
        try {
            Bitmap source = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? ThumbnailUtils.createImageThumbnail(new File(path), target, null)
                    : ChatImages.decode(path, Math.max(target.getWidth(), target.getHeight()));
            if (source == null) return null;
            Bitmap bitmap = GlassScenery.blurSize(source);
            if (bitmap != source) source.recycle();
            bitmap.setDensity(Bitmap.DENSITY_NONE);
            return bitmap;
        } catch (IOException | SecurityException error) {
            return null;
        }
    }

    private void updateWallpaper(float gray, float blur, float brightness) {
        theme = theme.withWallpaperAdjustments(gray, blur, brightness);
        refreshWallpaperPreview();
    }

    private void refreshWallpaperPreview() {
        if (wallpaperThumbnail != null)
            previewImage.setImageBitmap(GlassScenery.adjustWallpaper(wallpaperThumbnail, previewWallpaperBackground, theme));
    }

    private void updateCardMaterial(float transparency, float blur) {
        theme = theme.withSettingsGlass(transparency, blur);
        updateSample();
    }

    private Button colorButton(String title, boolean background) {
        Button action = new Button(getContext());
        glass.text(action, 14, INK);
        action.setAllCaps(false);
        action.setMinimumHeight(AppTheme.touchSize(getContext()));
        action.setStateListAnimator(null);
        action.setBackground(null);
        action.setPaddingRelative(dp(12), dp(6), dp(12), dp(6));
        if (glass.experimentalGlass()) GlassPress.attachSurface(action, SECTION_RADIUS - SECTION_INSET);
        else action.setForeground(new RippleDrawable(ColorStateList.valueOf(0x242e4c42), null,
                new ColorDrawable(Color.WHITE)));
        action.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        action.setCompoundDrawablePadding(dp(12));
        action.setOnClickListener(view -> editColor(title, background));
        return action;
    }

    private void editColor(String title, boolean background) {
        editingBackground = background;
        candidate = background ? theme.background : theme.foreground;
        colorEditor.removeAllViews();
        colorEditor.setVisibility(VISIBLE);
        saveButton.setVisibility(INVISIBLE);
        TextView heading = label(getContext().getString(R.string.shell_theme_custom_color, title), 16, true);
        colorEditor.addView(heading);
        EditText input = new EditText(getContext());
        input.setId(View.generateViewId());
        heading.setLabelFor(input.getId());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setHint(getContext().getString(R.string.shell_theme_color_hint));
        glass.text(input, 16, INK);
        input.setHintTextColor(glass.ink(0xff53665e));
        if (glass.fullGlass() || !glass.experimentalGlass()) GlassInput.style(input, glass);
        else input.setBackground(face(glass.dark ? AppTheme.NIGHT_BASE : Color.WHITE, glass.edge(0xff738b80), 1));
        input.setPadding(dp(12), dp(6), dp(12), dp(6));
        input.setMinHeight(AppTheme.touchSize(getContext()));
        input.setSelectAllOnFocus(true);
        LinearLayout swatches = new LinearLayout(getContext());
        for (Preset preset : Preset.values()) {
            int color = background ? preset.background : preset.foreground;
            int fill = color == 0 ? (background ? PAPER : INK) : color;
            Button chip = button(getContext().getString(preset.title), fill,
                    Color.luminance(fill) > .18f ? Color.BLACK : Color.WHITE,
                    () -> {
                        input.setText(color == 0 ? "" : hex(color));
                        input.setSelection(input.length());
                    });
            swatches.addView(chip, weighted(swatches.getChildCount() == 0 ? 0 : 8));
        }
        colorEditor.addView(swatches, spaced(8));
        colorEditor.addView(input, spaced(8));
        TextView error = label(getContext().getString(R.string.shell_theme_color_error), 14, false);
        colorEditor.addView(error, spaced(4));
        LinearLayout actions = new LinearLayout(getContext());
        actions.addView(neutralButton(getContext().getString(R.string.shell_cancel), INK, () -> {
            closeColorEditor();
            updateSample();
        }), weighted(0));
        Button confirm = button(getContext().getString(R.string.shell_confirm), GREEN, Color.WHITE, () -> setColors(
                background ? candidate : theme.background, background ? theme.foreground : candidate));
        actions.addView(confirm, weighted(8));
        colorEditor.addView(actions, spaced(8));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String value = s.toString().trim();
                boolean valid = value.isEmpty() || value.matches("#?(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})");
                confirm.setEnabled(valid);
                confirm.setAlpha(valid ? 1f : .55f);
                error.setVisibility(valid ? GONE : VISIBLE);
                if (valid) {
                    candidate = value.isEmpty() ? 0 : Color.parseColor(value.startsWith("#") ? value : "#" + value);
                    updateSample();
                }
                for (Preset preset : Preset.values()) {
                    int color = background ? preset.background : preset.foreground;
                    swatches.getChildAt(preset.ordinal()).setSelected(valid && candidate == color);
                }
            }
        });
        input.setText(candidate == 0 ? "" : hex(candidate));
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            if (confirm.isEnabled()) confirm.performClick();
            return true;
        });
        colorEditor.post(() -> colorEditor.requestRectangleOnScreen(
                new Rect(0, 0, colorEditor.getWidth(), colorEditor.getHeight()), false));
    }

    private void closeColorEditor() {
        if (colorEditor.getVisibility() != VISIBLE) return;
        InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(colorEditor.getWindowToken(), 0);
        colorEditor.setVisibility(GONE);
        colorEditor.removeAllViews();
        saveButton.setVisibility(VISIBLE);
    }

    private void setColors(int background, int foreground) {
        closeColorEditor();
        theme = new AppTheme(theme.scale, background, foreground, theme.wallpaper,
                theme.experimentalGlass, theme.allGlassSurfaces, theme.uiScale, theme.frostTransparency, theme.wallpaperGray,
                theme.settingsGlassTransparency, theme.settingsGlassBlur, theme.wallpaperBlur, theme.wallpaperBrightness);
        updateColors();
    }

    private void updateColors() {
        for (Preset preset : Preset.values()) {
            presets.getChildAt(preset.ordinal()).setSelected(
                    preset.background == theme.background && preset.foreground == theme.foreground);
        }
        int resolved = AppTheme.resolvedBackground(getContext(), theme.background);
        showColor(backgroundButton, getContext().getString(R.string.shell_theme_background_color), theme.background, resolved == 0 ? 0xffe0f1e8 : resolved);
        showColor(foregroundButton, getContext().getString(R.string.shell_theme_text_color), theme.foreground, AppTheme.darkBackground(resolved) ? AppTheme.NIGHT_TEXT : INK);
        updateSample();
    }

    private void showColor(Button button, String title, int color, int fallback) {
        GradientDrawable dot = face(color == 0 ? fallback : color, 0x59577567, 1);
        dot.setBounds(0, 0, dp(17), dp(17));
        button.setCompoundDrawablesRelative(dot, null, null, null);
        button.setText(title + "　" + (color == 0 ? getContext().getString(R.string.shell_default) : hex(color)));
    }

    private static String hex(int color) {
        return Color.alpha(color) == 255 ? String.format(Locale.ROOT, "#%06X", color & 0xffffff)
                : String.format(Locale.ROOT, "#%08X", color);
    }

    private void updateSample() {
        boolean editing = colorEditor.getVisibility() == VISIBLE;
        int background = editing && editingBackground ? candidate : theme.background;
        int foreground = editing && !editingBackground ? candidate : theme.foreground;
        boolean showWallpaper = wallpaperThumbnail != null;
        background = AppTheme.resolvedBackground(getContext(), background);
        if (previewWallpaperBackground != background) {
            previewWallpaperBackground = background;
            refreshWallpaperPreview();
        }
        boolean darkPreview = AppTheme.darkBackground(background);
        scenery.setImageBitmap(background == 0 && !showWallpaper ? GlassScenery.base(0).clear : null);
        previewImage.setBackgroundColor(background);
        previewExposure.setColor(GlassUi.backgroundShade(darkPreview));
        // The host draws the wallpaper over its base and tints the glass surfaces above it.
        updatePreviewMaterial(background, darkPreview);
        if (!liveSample) {
            int tint = darkPreview ? 0xff414754 : 0xffedf5f0;
            int fill = (tint & 0x00ffffff) | (Math.round(255 * (1f - theme.settingsGlassTransparency)
                    * theme.frostStrength()) << 24);
            sample.setBackground(face(fill, darkPreview ? 0x28ffffff : 0x66ffffff, 1, 16));
        } else {
            sample.setBackground(null);
        }
        int ink = foreground != 0 ? foreground : (darkPreview ? AppTheme.NIGHT_TEXT : INK);
        previewTitle.setTextColor(ink);
        previewBody.setTextColor(ink);
        if (GlassUi.textGlowEnabled(background)) {
            GlassUi.readableInk(previewTitle);
            GlassUi.readableInk(previewBody);
        } else {
            GlassUi.clearTextGlow(previewTitle);
            GlassUi.clearTextGlow(previewBody);
        }
        float previewScale = theme.uiScale / appliedUiScale;
        sample.setPadding(Math.round(dp(12) * previewScale), Math.round(dp(6) * previewScale),
                Math.round(dp(12) * previewScale), Math.round(dp(6) * previewScale));
        previewTitle.setTextSize(20 * theme.scale * previewScale);
        previewBody.setTextSize(16 * theme.scale * previewScale);
    }

    private void percentSlider(LinearLayout parent, String title, float current, int min, int max,
                               Consumer<Float> change) {
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label(title, 14, true), new LayoutParams(0, -2, 1));
        TextView valueLabel = label("", 13, false);
        row.addView(valueLabel);
        parent.addView(row, spaced(parent.getChildCount() == 0 ? 0 : 8));

        SeekBar slider = LiquidControls.slider(getContext(), glass, valueLabel.getTextColors());
        slider.setContentDescription(title);
        slider.setMax((max - min) / STEP);
        slider.setProgress(Math.round((current * 100 - min) / STEP));
        parent.addView(slider, new LayoutParams(-1, AppTheme.touchSize(getContext())));
        setPercent(slider, valueLabel, Math.round(current * 100));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int percent = min + progress * STEP;
                setPercent(bar, valueLabel, percent);
                change.accept(percent / 100f);
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
    }

    private static void setPercent(SeekBar slider, TextView label, int value) {
        String percent = value + "%";
        label.setText(percent);
        slider.invalidate();
        if (Build.VERSION.SDK_INT >= 30) slider.setStateDescription(percent);
    }

    private void updatePreviewMaterial(int background, boolean dark) {
        boolean full = Build.VERSION.SDK_INT >= 33 && theme.experimentalGlass && theme.allGlassSurfaces
                && !previewLensUnavailable;
        int tint = ((background == 0 ? PAPER : background) & 0x00ffffff)
                | (Math.round((1f - theme.settingsGlassTransparency) * 255) << 24);
        if (full == liveSample && (!full || (tint == liveSampleTint && theme.settingsGlassBlur == liveSampleBlur))) return;

        // Record the draft imagery alone. The text lens is its sibling, outside the sampled layer.
        GlassScene scene = null;
        FrameLayout lens = null;
        if (full) {
            try {
                scene = new GlassScene(getContext(), glass);
                lens = scene.lens(tint, 16, dark, theme.settingsGlassBlur);
            } catch (IllegalArgumentException unavailable) {
                previewLensUnavailable = true;
            }
        }
        ((ViewGroup) previewImages.getParent()).removeView(previewImages);
        ((ViewGroup) sample.getParent()).removeView(sample);
        preview.removeAllViews();
        liveSample = lens != null;
        liveSampleTint = tint;
        liveSampleBlur = theme.settingsGlassBlur;
        if (liveSample) {
            scene.addView(previewImages);
            preview.addView(scene);
            lens.addView(sample, new FrameLayout.LayoutParams(-2, -2));
            preview.addView(lens, sampleSlot);
        } else {
            preview.addView(previewImages);
            preview.addView(sample, sampleSlot);
        }
    }

    private LinearLayout section(LinearLayout parent, String heading, boolean nested) {
        LinearLayout group = column();
        if (!heading.isEmpty()) {
            TextView title = label(heading, 15, true);
            title.setPaddingRelative(dp(4), 0, dp(4), 0);
            if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
            group.addView(title);
        }
        FrameLayout panel = glass.settingsPanel(SECTION_RADIUS, cardTint);
        LinearLayout content = column();
        int horizontal = dp(nested ? SECTION_INSET : 12);
        int vertical = dp(nested ? SECTION_INSET : 10);
        content.setPadding(horizontal, vertical, horizontal, vertical);
        panel.addView(content, new FrameLayout.LayoutParams(-1, -2));
        group.addView(panel, spaced(heading.isEmpty() ? 0 : 8));
        parent.addView(group, spaced(12));
        return content;
    }

    private LinearLayout settingItem(LinearLayout parent) {
        LinearLayout content = column();
        content.setPadding(dp(12), dp(8), dp(12), dp(2));
        addSettingCard(parent, content);
        return content;
    }

    private void addSettingCard(LinearLayout parent, View content) {
        FrameLayout card = glass.settingsPanel(SECTION_RADIUS - SECTION_INSET, cardTint);
        card.addView(content, new FrameLayout.LayoutParams(-1, -2));
        parent.addView(card, spaced(parent.getChildCount() == 0 ? 0 : ITEM_GAP));
    }

    private Button neutralButton(String title, int ink, Runnable action) {
        return button(title, glass.dark ? 0xff343944 : 0xe8ffffff, glass.dark ? glass.ink(ink) : ink, action);
    }

    private Button button(String title, int fill, int ink, Runnable action) {
        Button button = new GlassPress.TextButton(getContext());
        button.setText(title);
        glass.text(button, 14, ink);
        button.setTextColor(ink);
        button.setBackgroundTintList(null);
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setMinWidth(AppTheme.touchSize(getContext()));
        button.setMinHeight(AppTheme.touchSize(getContext()));
        button.setPadding(dp(10), dp(6), dp(10), dp(6));
        StateListDrawable states = new StateListDrawable();
        Drawable material = glass.controlDrawable(button, fill);
        states.addState(new int[]{android.R.attr.state_selected}, face(Color.TRANSPARENT, ink, 2, GlassUi.PILL));
        Drawable background = new LayerDrawable(new Drawable[]{material, states});
        if (glass.experimentalGlass()) {
            button.setBackground(background);
            GlassPress.attach(button);
        } else {
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x242e4c42), background, null));
        }
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private GradientDrawable face(int fill, int stroke, int width) {
        return face(fill, stroke, width, 16);
    }

    private GradientDrawable face(int fill, int stroke, int width, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        int strokePx = width > 0 && (stroke | 0xff000000) == Color.WHITE ? 1 : dp(width);
        shape.setStroke(strokePx, stroke);
        return shape;
    }

    private TextView label(String text, int size, boolean bold) {
        TextView label = new TextView(getContext());
        label.setText(text);
        glass.text(label, size, INK);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        return column;
    }

    private LayoutParams spaced(int top) {
        LayoutParams slot = new LayoutParams(-1, -2);
        slot.topMargin = dp(top);
        return slot;
    }

    private LayoutParams weighted(int start) {
        LayoutParams slot = new LayoutParams(0, -2, 1);
        slot.setMarginStart(dp(start));
        return slot;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
