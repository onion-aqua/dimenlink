package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;

record PerformanceSettings(int glassDetail, int glassCadence, int sceneQuality,
                           int lightingQuality, int characterQuality) {
    static PerformanceSettings load(Context context) {
        SharedPreferences prefs = preferences(context);
        return new PerformanceSettings(prefs.getInt("performanceGlassDetail", 1),
                prefs.getInt("performanceGlassCadence", 1), prefs.getInt("performanceSceneQuality", 1),
                prefs.getInt("performanceLightingQuality", 1), prefs.getInt("performanceCharacterQuality", 1));
    }

    void save(Context context) {
        preferences(context).edit()
                .putInt("performanceGlassDetail", glassDetail)
                .putInt("performanceGlassCadence", glassCadence)
                .putInt("performanceSceneQuality", sceneQuality)
                .putInt("performanceLightingQuality", lightingQuality)
                .putInt("performanceCharacterQuality", characterQuality)
                .apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("host", Context.MODE_PRIVATE);
    }
}
