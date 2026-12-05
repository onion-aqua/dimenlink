package com.campusshowcase.host;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.function.Consumer;

final class GlassSegments extends FrameLayout {
    record Choice(String value, int label) {}

    private final DockTabs tabs;
    private final Choice[] choices;
    private int active;

    GlassSegments(Context context, GlassUi glass, String selected, Choice... choices) {
        this(context, glass, selected, false, choices);
    }

    GlassSegments(Context context, GlassUi glass, String selected, boolean onWorldSurface, Choice... choices) {
        super(context);
        this.choices = choices;
        FrameLayout track = onWorldSurface ? GlassScene.worldControl(context, glass, null,
                glass.dark ? 0x46253632 : 0x47e1eae6, GlassUi.PILL) : glass.control(0x73e1eae6);
        View capsule = onWorldSurface ? GlassScene.worldControl(context, glass, null,
                glass.dark ? 0x67657e76 : 0x99f0f8f3, GlassUi.PILL) : glass.control(0xc7ecf8ef);
        addView(track, new LayoutParams(-1, -1));
        tabs = new DockTabs(context, capsule);
        int inset = Math.round(4 * getResources().getDisplayMetrics().density);
        tabs.setPadding(inset, inset, inset, inset);
        track.addView(tabs, new FrameLayout.LayoutParams(-1, AppTheme.touchSize(context) + 2 * inset));
        for (int index = 0; index < choices.length; index++) {
            Choice choice = choices[index];
            var caption = new TextView(context);
            caption.setText(choice.label());
            caption.setMaxLines(2);
            caption.setPadding(inset, 0, inset, 0);
            glass.text(caption, 14, 0xff163b35);
            int option = index;
            tabs.addTab(null, 0, caption, () -> select(option));
            if (choice.value().equals(selected)) active = index;
        }
        tabs.select(active);
    }

    private Consumer<String> changed = value -> {};

    String value() { return choices[active].value(); }

    void onChanged(Consumer<String> listener) { changed = listener; }

    private void select(int index) {
        tabs.select(index);
        if (active == index) return;
        active = index;
        changed.accept(value());
    }
}
