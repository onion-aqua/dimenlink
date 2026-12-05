package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.LocalTime;
import java.time.ZonedDateTime;

final class CampusSceneTime {
    static final int SUNRISE_MINUTE = 6 * 60;
    static final int SUNSET_MINUTE = 19 * 60;
    static final int MINUTES_PER_DAY = 24 * 60;

    private final SharedPreferences settings;
    private final String key;

    CampusSceneTime(Context context, String worldId) {
        settings = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        key = "map_scene_minute:" + worldId;
    }

    Integer overrideMinute() {
        int value = settings.getInt(key, -1);
        return value >= 0 && value < MINUTES_PER_DAY ? value : null;
    }

    void setOverride(Integer minute) {
        var edit = settings.edit();
        if (minute == null) edit.remove(key);
        else if (minute >= 0 && minute < MINUTES_PER_DAY) edit.putInt(key, minute);
        else throw new IllegalArgumentException("Invalid minute of day");
        edit.apply();
    }

    ZonedDateTime selectedTime(ZonedDateTime worldTime) {
        Integer selected = overrideMinute();
        return selected == null ? null : worldTime.with(LocalTime.ofSecondOfDay(selected * 60L));
    }

    static WorldScenes.Scene variant(WorldScenes.Group group, int minute) {
        var chosen = group.defaultScene();
        int bestDistance = distance(chosen.timeLabel(), minute);
        for (var scene : group.variants()) {
            int distance = distance(scene.timeLabel(), minute);
            if (distance < bestDistance) {
                chosen = scene;
                bestDistance = distance;
            }
        }
        return chosen;
    }

    // Intervals match LivingWorld.timePeriod. Night crosses local midnight.
    static int distance(int label, int minute) {
        int start, end;
        if (label == R.string.world_scene_time_morning) { start = SUNRISE_MINUTE; end = 600; }
        else if (label == R.string.world_scene_time_daytime) { start = 600; end = 960; }
        else if (label == R.string.world_scene_time_evening) { start = 960; end = SUNSET_MINUTE; }
        else if (label == R.string.world_scene_time_night) { start = SUNSET_MINUTE; end = MINUTES_PER_DAY + SUNRISE_MINUTE; }
        else return Integer.MAX_VALUE;
        int relative = Math.floorMod(minute - start, MINUTES_PER_DAY);
        int length = end - start;
        return relative < length ? 0 : Math.min(relative - length + 1, MINUTES_PER_DAY - relative);
    }
}
