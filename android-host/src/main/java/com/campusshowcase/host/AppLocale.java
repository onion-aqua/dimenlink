package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.LocaleList;

import java.util.Locale;

/** Display language for the Android host. */
final class AppLocale {
    static final String CHINESE = "zh-CN";
    static final String ENGLISH = "en";
    static final String JAPANESE = "ja";

    private AppLocale() {}

    static String selected(Context context) {
        return preferences(context).getString("language", CHINESE);
    }

    /** Saves a supported language and returns whether the activity needs to be recreated. */
    static boolean set(Context context, String tag) {
        if (!CHINESE.equals(tag) && !ENGLISH.equals(tag) && !JAPANESE.equals(tag)) {
            throw new IllegalArgumentException("Unsupported display language: " + tag);
        }
        SharedPreferences settings = preferences(context);
        if (tag.equals(settings.getString("language", CHINESE))) return false;
        settings.edit().putString("language", tag).apply();
        return true;
    }

    static Context wrap(Context context) {
        Locale locale = Locale.forLanguageTag(selected(context));
        Configuration override = new Configuration();
        override.fontScale = 0;
        override.setLocales(new LocaleList(locale));
        return context.createConfigurationContext(override);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("app_locale", Context.MODE_PRIVATE);
    }
}
