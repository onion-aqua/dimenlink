package com.campusshowcase.host;

import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.EditText;

final class GlassInput {
    static void style(EditText field, GlassUi glass) {
        style(field, glass, glass.inputDrawable(field, 0xbfffffff, 16));
    }

    static void style(EditText field, GlassUi glass, Drawable background) {
        float density = field.getResources().getDisplayMetrics().density;
        field.setBackgroundTintList(null);
        field.setBackground(background);
        GradientDrawable rim = new GradientDrawable();
        rim.setColor(Color.TRANSPARENT);
        rim.setCornerRadius(16 * density);
        rim.setStroke(1, glass.ink(0xff217d5e));
        StateListDrawable focus = new StateListDrawable();
        focus.addState(new int[]{android.R.attr.state_focused}, rim);
        field.setForeground(focus);
    }
}
