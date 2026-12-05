package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.widget.LinearLayout;
import android.widget.TextView;

final class PerformancePage extends SettingsSubpage {
    private static final GlassSegments.Choice LOW = new GlassSegments.Choice("0", R.string.performance_low);
    private static final GlassSegments.Choice STANDARD = new GlassSegments.Choice("1", R.string.performance_standard);
    private static final GlassSegments.Choice HIGH = new GlassSegments.Choice("2", R.string.performance_high);
    private final GlassUi glass;
    private final PerformanceSettings saved;
    private final GlassSegments detail, cadence, scene, lighting, character;

    PerformancePage(Context context, GlassUi glass, Runnable back) {
        super(context, glass, context.getString(R.string.performance_title), back);
        this.glass = glass;
        saved = PerformanceSettings.load(context);

        heading(R.string.performance_glass);
        detail = option(R.string.performance_glass_detail, R.string.performance_glass_detail_hint,
                saved.glassDetail(), LOW, STANDARD, HIGH);
        cadence = option(R.string.performance_glass_cadence, R.string.performance_glass_cadence_hint,
                saved.glassCadence(), new GlassSegments.Choice("0", R.string.performance_cadence_low),
                new GlassSegments.Choice("1", R.string.performance_cadence_standard),
                new GlassSegments.Choice("2", R.string.performance_cadence_high));
        heading(R.string.performance_rendering);
        scene = option(R.string.performance_scene, R.string.performance_scene_hint,
                saved.sceneQuality(), LOW, STANDARD, HIGH);
        lighting = option(R.string.performance_lighting, R.string.performance_lighting_hint,
                saved.lightingQuality(), LOW, STANDARD, HIGH);
        character = option(R.string.performance_character, R.string.performance_character_hint,
                saved.characterQuality(), LOW, STANDARD);
        for (GlassSegments control : new GlassSegments[]{detail, cadence, scene, lighting, character}) {
            control.onChanged(value -> save());
        }
    }

    private void save() {
        new PerformanceSettings(level(detail), level(cadence), level(scene), level(lighting),
                level(character)).save(getContext());
    }

    boolean glassChanged() {
        return saved.glassDetail() != level(detail) || saved.glassCadence() != level(cadence);
    }

    private static int level(GlassSegments control) {
        return Integer.parseInt(control.value());
    }

    private void heading(int title) {
        TextView label = label(title, 15, 0xff48645a);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        label.setPaddingRelative(dp(12), dp(5), dp(12), dp(8));
        body.addView(label);
    }

    private GlassSegments option(int title, int hint, int selected, GlassSegments.Choice... choices) {
        LinearLayout content = new LinearLayout(getContext());
        content.setOrientation(VERTICAL);
        content.setPaddingRelative(dp(12), dp(10), dp(12), dp(10));
        TextView name = label(title, 15, 0xff163b35);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(name);
        TextView description = label(hint, 13, 0xff48645a);
        description.setPadding(0, dp(3), 0, dp(8));
        content.addView(description);
        GlassSegments control = new GlassSegments(getContext(), glass, Integer.toString(selected), choices);
        content.addView(control, new LinearLayout.LayoutParams(-1, AppTheme.touchSize(getContext()) + 2 * dp(4)));
        addSettingCard(body, content);
        return control;
    }

    private TextView label(int stringId, int size, int color) {
        TextView label = new TextView(getContext());
        label.setText(stringId);
        glass.text(label, size, color);
        return label;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
