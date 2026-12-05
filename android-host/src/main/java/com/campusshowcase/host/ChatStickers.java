package com.campusshowcase.host;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

final class ChatStickers {
    static final String OPEN = "<sticker>", CLOSE = "</sticker>";
    static final String AI = "ai";
    private static ChatStickers shared;

    record Sticker(String id, String pack, String label, String character) {
        String asset() { return "stickers/" + id + ".webp"; }

        JSONObject presentation(boolean standalone) throws org.json.JSONException {
            var data = new JSONObject().put("kind", "sticker").put("stickerId", id);
            if (standalone) data.put("displayText", "[表情] " + label);
            return data;
        }
    }

    record Pack(String id, String name, List<Sticker> stickers) {}

    private final Map<String, Sticker> entries = new LinkedHashMap<>();
    private final List<Pack> packs = new ArrayList<>();

    static synchronized ChatStickers load(Context context) {
        if (shared == null) shared = new ChatStickers(context.getApplicationContext());
        return shared;
    }

    private ChatStickers(Context context) {
        try {
            var document = LivingWorld.readAsset(context, "stickers/catalog.json");
            var series = document.getJSONArray("packs");
            for (int i = 0; i < series.length(); i++) {
                var pack = series.getJSONObject(i);
                String id = pack.getString("id");
                var grid = pack.getJSONArray("stickers");
                var stickers = new ArrayList<Sticker>();
                for (int j = 0; j < grid.length(); j++) {
                    var row = grid.getJSONObject(j);
                    var sticker = new Sticker(id + "/" + row.getString("key"), id, row.getString("label"),
                            row.optString("character"));
                    stickers.add(sticker);
                    entries.put(sticker.id(), sticker);
                }
                if (!stickers.isEmpty()) packs.add(new Pack(id, pack.getString("name"), List.copyOf(stickers)));
            }
        } catch (IOException | org.json.JSONException error) {
            Log.e("ChatStickers", "Unable to load sticker catalog", error);
        }
    }

    List<Pack> packs() { return List.copyOf(packs); }

    Sticker find(String id) { return entries.get(id); }

    Sticker select(String owner, String id) {
        Sticker sticker = find(id);
        return sticker != null && (owner.equals(sticker.pack()) || AI.equals(sticker.pack())) ? sticker : null;
    }

    String replyRules(String owner) {
        var available = new StringBuilder();
        for (Sticker sticker : entries.values()) {
            if (!owner.equals(sticker.pack()) && !AI.equals(sticker.pack())) continue;
            available.append(sticker.id()).append(' ').append(sticker.label());
            if (!sticker.character().isEmpty()) available.append(' ').append(sticker.character());
            available.append('\n');
        }
        return available.length() == 0 ? "" : "\n私聊可以随回复发送一张表情。优先用自己的系列，"
                + "话题涉及 AI 娘或用户点名时可用 AI 娘系列。只在自然贴合情境或用户要求时发送。"
                + "台词之后可附 <sticker>准确ID</sticker>。从下列列表选一个，标签无需出现在台词或朗读稿。\n"
                + available;
    }
}
