package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;

record WorldScope(String worldId, long epoch) {
    private static final String EPOCH = "worldRuntimeEpoch";
    private static final String SELECTED = "living_world_save";

    static SharedPreferences settings(Context context) {
        return context.getApplicationContext().getSharedPreferences("host", Context.MODE_PRIVATE);
    }

    static synchronized WorldScope capture(Context context) {
        var settings = settings(context);
        return new WorldScope(LivingWorld.worldSaveId(settings), settings.getLong(EPOCH, 0));
    }

    boolean current(Context context) { return equals(capture(context)); }

    static synchronized <T> T whenCurrent(Context context, WorldScope expected,
                                          PhoneStore.Operation<T> operation) throws Exception {
        return expected.current(context) ? operation.run() : null;
    }

    static synchronized void activate(Context context, WorldScope expected, String target) {
        if (!expected.current(context)) throw new IllegalStateException("world_changed");
        if (!settings(context).edit().putString(SELECTED, target).putLong(EPOCH, expected.epoch + 1).commit())
            throw new IllegalStateException("world_save_failed");
    }

    static String presentationScope(String world) {
        return world.equals(LivingWorld.DEFAULT_WORLD) ? PhoneClient.SCOPE : PhoneClient.SCOPE + ":world:" + world;
    }
}
