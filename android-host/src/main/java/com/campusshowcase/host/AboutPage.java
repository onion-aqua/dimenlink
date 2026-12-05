package com.campusshowcase.host;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.Context;
import android.content.pm.PackageManager;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class AboutPage extends SettingsSubpage {
    AboutPage(Context context, GlassUi glass, Runnable back) {
        super(context, glass, context.getString(R.string.shell_settings_about), back);
        var details = new LinearLayout(context);
        details.setOrientation(VERTICAL);
        details.setGravity(Gravity.CENTER);
        details.setPadding(dp(16), dp(24), dp(16), dp(24));

        var icon = new ImageView(context);
        icon.setImageDrawable(context.getApplicationInfo().loadIcon(context.getPackageManager()));
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        details.addView(icon, new LayoutParams(dp(60), dp(60)));

        var version = new TextView(context);
        version.setGravity(Gravity.CENTER);
        version.setTextIsSelectable(true);
        version.setText(context.getString(R.string.shell_settings_about_version, installedVersion(context)));
        glass.text(version, 15, 0xff163b35);
        var versionSlot = new LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        versionSlot.topMargin = dp(14);
        details.addView(version, versionSlot);
        addSettingCard(body, details);
    }

    private static String installedVersion(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException missing) {
            return BuildConfig.VERSION_NAME;
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
