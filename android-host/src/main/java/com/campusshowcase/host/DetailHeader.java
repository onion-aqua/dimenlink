package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class DetailHeader extends FrameLayout {
    final LinearLayout identity;

    DetailHeader(Context context, GlassUi glass, String title, String subtitle, Runnable back, View trailing) {
        this(context, glass, title, subtitle, back, trailing, false);
    }

    DetailHeader(Context context, GlassUi glass, String title, String subtitle, Runnable back,
                 View trailing, boolean wrapTitle) {
        super(context);
        int size = AppTheme.touchSize(context);
        setMinimumHeight(dp(56));
        identity = new LinearLayout(context);
        identity.setOrientation(LinearLayout.VERTICAL);
        identity.setGravity(Gravity.CENTER);
        TextView heading = line(glass, title, 18, 0xff193731, true);
        if (wrapTitle) {
            heading.setSingleLine(false);
            heading.setMaxLines(2);
        }
        identity.addView(heading);
        if (!subtitle.isEmpty()) identity.addView(line(glass, subtitle, 13, 0xff627871, false));
        LayoutParams middle = new LayoutParams(-1, -2, Gravity.CENTER);
        middle.setMargins(dp(56), dp(3), dp(56), dp(3));
        addView(identity, middle);
        addView(glass.navIcon("back", context.getString(R.string.shell_back), back), new LayoutParams(size, size, Gravity.START | Gravity.CENTER_VERTICAL));
        if (trailing != null) addView(trailing, new LayoutParams(size, size, Gravity.END | Gravity.CENTER_VERTICAL));
    }

    private TextView line(GlassUi glass, String value, int sp, int color, boolean bold) {
        TextView text = new TextView(getContext());
        text.setText(value);
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setGravity(Gravity.CENTER);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        glass.text(text, sp, color);
        return text;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
