package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.ConcurrentHashMap;

final class WorldClock {
    enum Mode { REAL_TIME, OFFSET_TIME, TEST_CLOCK }
    record Mapping(Mode mode, ZoneId zone, Instant realAnchor, Instant worldAnchor) {
        Instant at(Instant real) {
            return mode == Mode.OFFSET_TIME ? worldAnchor.plus(Duration.between(realAnchor, real)) : real;
        }
    }

    private static final ConcurrentHashMap<String, Instant> highest = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Instant> testing = new ConcurrentHashMap<>();
    private static final long SAVE_INTERVAL_SECONDS = 30;

    static Instant now(String world, Mapping mapping, Instant real) {
        var fixed = testing.get(world);
        if (fixed != null) return fixed;
        return highest.merge(world, mapping.at(real), (prior, next) -> prior.isAfter(next) ? prior : next);
    }

    static synchronized Instant now(Context context, String world, Mapping mapping, Instant real) {
        var fixed = testing.get(world);
        if (fixed != null) return fixed;
        SharedPreferences saved = context.getSharedPreferences("world-clock", Context.MODE_PRIVATE);
        long floor = saved.getLong(world, Long.MIN_VALUE);
        if (floor != Long.MIN_VALUE) restoreWatermark(world, Instant.ofEpochSecond(floor));
        Instant time = now(world, mapping, real);
        long seconds = time.getEpochSecond();
        if (floor == Long.MIN_VALUE || seconds - floor >= SAVE_INTERVAL_SECONDS)
            saved.edit().putLong(world, seconds).apply();
        return time;
    }

    static synchronized void flush(Context context, String world) {
        var time = highest.get(world);
        if (time == null || testing.containsKey(world)) return;
        var saved = context.getSharedPreferences("world-clock", Context.MODE_PRIVATE);
        if (time.getEpochSecond() >= saved.getLong(world, Long.MIN_VALUE))
            saved.edit().putLong(world, time.getEpochSecond()).commit();
    }

    static long storedFloor(Context context, String world) {
        return context.getSharedPreferences("world-clock", Context.MODE_PRIVATE).getLong(world, Long.MIN_VALUE);
    }

    static void importFloor(Context context, String world, long floor) {
        if (floor == Long.MIN_VALUE) return;
        restoreWatermark(world, Instant.ofEpochSecond(floor));
        flush(context, world);
    }

    static Instant testTime(String world) { return testing.get(world); }

    static void setTestTime(String world, Instant time) {
        if (time == null) testing.remove(world);
        else testing.put(world, time);
    }

    static void restoreWatermark(String world, Instant watermark) {
        if (watermark != null) highest.merge(world, watermark, (prior, next) -> prior.isAfter(next) ? prior : next);
    }

    private WorldClock() {}
}
