package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

final class WorldBooks {
    static final int SLOT_COUNT = 3;
    private final SharedPreferences store;
    private final String prefix;

    WorldBooks(Context context, String scope) {
        store = context.getSharedPreferences("world_books", Context.MODE_PRIVATE);
        prefix = scope + ":";
    }

    JSONObject book(int slot) {
        try { return new JSONObject(store.getString(prefix + slot, "{}")); }
        catch (org.json.JSONException invalid) { throw new IllegalStateException(invalid); }
    }

    int activeSlot() { return store.getInt(prefix + "active", 0); }

    JSONObject activeBook() {
        int slot = activeSlot();
        return slot == 0 ? null : book(slot);
    }

    void save(int slot, JSONObject book, boolean activate) {
        var edit = store.edit().putString(prefix + slot, book.toString());
        if (activate) edit.putInt(prefix + "active", slot);
        edit.apply();
    }

    void deactivate() { store.edit().remove(prefix + "active").apply(); }
}
