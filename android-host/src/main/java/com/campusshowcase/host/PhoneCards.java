package com.campusshowcase.host;

import android.content.res.AssetManager;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

final class PhoneCards {
    private final PhoneStore store;
    private final File files;
    private final AssetManager assets;
    private final TtsTagPreferences speechPreferences;

    PhoneCards(PhoneStore store, File files, AssetManager assets) {
        this.store = store;
        this.files = files;
        this.assets = assets;
        speechPreferences = TtsTagPreferences.load(assets);
    }

    byte[] request(Uri path, String method, byte[] body) throws Exception {
        var parts = path.getPathSegments();
        String id = parts.size() > 2 ? parts.get(2) : "";
        String action = parts.size() > 3 ? parts.get(3) : "";
        if (id.isEmpty()) {
            if (method.equals("GET")) {
                int offset = PhoneClient.number(path, "offset", 0);
                int limit = PhoneClient.number(path, "limit", 30);
                JSONArray cards = store.list("card", null), output = new JSONArray();
                for (int i = cards.length() - 1 - offset; i >= 0 && output.length() < limit; i--)
                    output.put(cards.getJSONObject(i));
                return PhoneClient.bytes(PhoneClient.object("items", output, "next_offset",
                        offset + output.length() < cards.length() ? offset + output.length() : JSONObject.NULL));
            }
            return PhoneClient.bytes(save(null, parse(body)));
        }
        if (id.equals("import")) {
            var file = parse(body);
            if (action.equals("preview")) {
                var summary = summary(file);
                JSONObject extension = own(file.document);
                boolean privateMemory = extension.has("memory_tree") || extension.has("memory_encryption");
                var source = file.source;
                return PhoneClient.bytes(summary.put("source_format", source).put("has_memory_extension", privateMemory)
                        .put("warnings", new JSONArray()).put("memory_transfer_supported", false));
            }
            if (action.equals("confirm")) return PhoneClient.bytes(save(null, file));
            throw PhoneClient.missing();
        }

        var card = lookup(id);
        if (action.equals("duplicate") && method.equals("POST"))
            return PhoneClient.bytes(save(null, new Imported(load(card), cover(card), "v3")));
        if (method.equals("DELETE") && action.isEmpty()) {
            if (store.list("branch", card.getString("instance_id")).length() > 0)
                throw new B6Client.Failure(409, "character_has_conversations");
            store.remove("card", id);
            cleanup(card);
            return new byte[0];
        }
        if (action.equals("cover")) {
            if (method.equals("PUT")) {
                checkRevision(card, path);
                byte[] image = CharacterCardFile.cover(body);
                return PhoneClient.bytes(save(card, new Imported(load(card), image, "v3")));
            }
            byte[] image = cover(card);
            if (image == null) throw new B6Client.Failure(404, "card_cover_missing");
            return image;
        }
        if (action.equals("export")) {
            boolean png = "png".equals(path.getQueryParameter("format"));
            if (path.getQueryParameter("mode") != null && !"template".equals(path.getQueryParameter("mode")))
                throw new B6Client.Failure(409, "card_memory_transfer_unavailable");
            JSONObject document = load(card);
            JSONObject owned = own(document);
            owned.put("origin_card_id", card.optString("origin", id));
            owned.put("extension_version", "2.0.0");
            JSONObject data = document.getJSONObject("data");
            JSONObject extensions = data.optJSONObject("extensions");
            if (extensions == null) {
                extensions = new JSONObject();
                data.put("extensions", extensions);
            }
            extensions.put(CharacterCardFile.NAMESPACE, owned);
            stripSecrets(document);
            byte[] image = png ? cover(card) : null;
            if (png && image == null) throw new B6Client.Failure(409, "card_cover_missing");
            var export = new CharacterCardFile(document, image);
            byte[] bytes = png && !"false".equals(path.getQueryParameter("v2_fallback"))
                    ? export.payload(legacy(document)) : export.payload();
            if (parts.size() > 4 && parts.get(4).equals("estimate"))
                return PhoneClient.bytes(PhoneClient.object("bytes", bytes.length, "within_limit", true,
                        "mode", "template", "format", png ? "png" : "json", "limit_bytes", CharacterCardFile.FILE_LIMIT));
            return bytes;
        }
        if (method.equals("PATCH")) {
            checkRevision(card, path);
            return PhoneClient.bytes(save(card, parse(body)));
        }
        return PhoneClient.bytes(card.put("card", load(card)));
    }

    private record Imported(JSONObject document, byte[] cover, String source) {}

    private Imported parse(byte[] body) throws Exception {
        if (body == null || body.length == 0) throw new B6Client.Failure(422, "invalid_character_card");
        if (body.length > CharacterCardFile.FILE_LIMIT)
            throw new B6Client.Failure(413, "character_card_too_large");
        try {
            var file = CharacterCardFile.parse(body);
            JSONObject data = file.document.getJSONObject("data");
            String name = data.getString("name").trim();
            String version = data.optString("character_version", "1.0");
            if (name.isEmpty() || name.length() > 200 || version.isEmpty() || version.length() > 100)
                throw new B6Client.Failure(422, "invalid_character_card");
            data.put("name", name).put("character_version", version);
            return new Imported(file.document, file.cover, file.source);
        } catch (Exception error) {
            throw new B6Client.Failure(422, "invalid_character_card");
        }
    }

    private JSONObject lookup(String id) throws Exception {
        JSONObject card = store.get("card", id);
        if (card == null) throw PhoneClient.missing();
        return card;
    }

    JSONObject load(JSONObject card) throws Exception {
        try (var in = new FileInputStream(new File(files, card.getString("file") + ".json"))) {
            return CharacterCardFile.object(CharacterCardFile.read(in, CharacterCardFile.JSON_LIMIT));
        }
    }

    String modelId(JSONObject card) throws Exception {
        String stored = card.optString("model_id", "").trim();
        if (card.has("model_id") && (stored.isEmpty() || ModelContacts.find(stored) != null)) return stored;
        JSONObject data = load(card).getJSONObject("data");
        return ModelContacts.modelIdFor(data);
    }

    String modelForInstance(String instance) throws Exception {
        var builtIn = ModelContacts.find(instance);
        if (builtIn != null) return builtIn.modelId;
        JSONArray rows = store.list("card", instance);
        return rows.length() == 0 ? "" : modelId(rows.getJSONObject(0));
    }

    JSONObject persona(String instance) throws Exception {
        JSONArray rows = store.list("card", instance);
        if (rows.length() > 0) return load(rows.getJSONObject(0)).getJSONObject("data");
        JSONObject data = builtInPersona(instance);
        String preference = speechPreferences.forCharacter(instance);
        if (!preference.isEmpty()) data.put(TtsTagPreferences.PERSONA_FIELD, preference);
        return data;
    }

    JSONObject promptPersona(String instance, String world) throws Exception {
        var data = persona(instance);
        var extensions = data.optJSONObject("extensions");
        var app = extensions == null ? null : extensions.optJSONObject("com.dimenlink.agent");
        var opening = app == null ? null : app.optJSONObject("opening_persona");
        if (opening == null) return data;
        app.remove("opening_persona");
        if (StoryProgressProvider.canonChapter(world, instance) >= opening.getInt("before_canon_chapter")) return data;
        for (String field : java.util.List.of("description", "personality", "mes_example", "post_history_instructions"))
            if (opening.has(field)) data.put(field, opening.getString(field));
        var book = data.optJSONObject("character_book");
        var entries = book == null ? null : book.optJSONArray("entries");
        var lore = opening.optJSONObject("lore");
        if (entries != null && lore != null) {
            for (int i = 0; i < entries.length(); i++) {
                var entry = entries.getJSONObject(i);
                String name = entry.optString("name");
                if (lore.has(name)) entry.put("content", lore.getString(name));
            }
        }
        return data;
    }

    private JSONObject builtInPersona(String instance) throws Exception {
        var person = ModelContacts.find(instance);
        if (person == null) throw PhoneClient.missing();
        if (person == ModelContacts.ROBIN)
            return PhoneClient.object("name", person.name, "description", "校园角色。只根据已提供的设定与对话行动。");
        try (var input = assets.open("builtin_cards/" + person.id + ".json")) {
            return CharacterCardFile.object(CharacterCardFile.read(input, CharacterCardFile.JSON_LIMIT))
                    .getJSONObject("data");
        } catch (java.io.FileNotFoundException missing) {
            return PhoneClient.object("name", person.name, "description", "");
        }
    }

    JSONObject defaultVoices(String instance) throws Exception {
        String model = modelForInstance(instance);
        return model.isEmpty() ? new JSONObject()
                : CharacterVoicePage.profiles(builtInPersona(model).optJSONObject("extensions"));
    }

    JSONObject effectiveVoices(String instance) throws Exception {
        JSONObject profiles = defaultVoices(instance);
        JSONObject overrides = voices(instance, null, null);
        for (var keys = overrides.keys(); keys.hasNext();) {
            String provider = keys.next();
            profiles.put(provider, overrides.get(provider));
        }
        return profiles;
    }

    JSONObject voices(String instance, String provider, String voice) throws Exception {
        JSONArray rows = store.list("card", instance);
        if (rows.length() == 0) {
            if (ModelContacts.find(instance) == null) throw PhoneClient.missing();
            JSONObject profiles = store.get("voice", instance);
            if (profiles == null) profiles = new JSONObject();
            if (provider != null) {
                setVoice(profiles, provider, voice);
                store.put("voice", instance, "", profiles);
            }
            return profiles;
        }
        JSONObject card = rows.getJSONObject(0);
        JSONObject document = load(card);
        JSONObject data = document.getJSONObject("data");
        JSONObject profiles = CharacterVoicePage.profiles(data.optJSONObject("extensions"));
        if (provider != null) {
            setVoice(profiles, provider, voice);
            CharacterVoicePage.writeProfiles(data, profiles);
            save(card, new Imported(document, null, card.optString("source_format", "v3")));
        }
        return profiles;
    }

    private static void setVoice(JSONObject profiles, String provider, String voice) throws Exception {
        if (voice.isEmpty()) profiles.remove(provider);
        else profiles.put(provider, voice);
    }

    private byte[] cover(JSONObject card) throws Exception {
        if (!card.optBoolean("has_cover")) return null;
        try (var in = new FileInputStream(new File(files, card.getString("file") + ".png"))) {
            return CharacterCardFile.read(in, CharacterCardFile.FILE_LIMIT);
        }
    }

    private void checkRevision(JSONObject card, Uri path) throws Exception {
        if (PhoneClient.number(path, "expected_revision", -1) != card.getInt("revision"))
            throw new B6Client.Failure(409, "revision_conflict");
    }

    private JSONObject summary(Imported file) throws Exception {
        JSONObject data = file.document.getJSONObject("data");
        var book = data.optJSONObject("character_book");
        return PhoneClient.object("name", data.getString("name"), "description", data.optString("description"),
                "nickname", data.optString("nickname"), "creator", data.optString("creator"),
                "character_version", data.optString("character_version", "1.0"),
                "lorebook_entries", book == null ? 0 : book.optJSONArray("entries") == null ? 0 : book.getJSONArray("entries").length(),
                "has_cover", file.cover != null);
    }

    private JSONObject save(JSONObject existing, Imported draft) throws Exception {
        String now = Instant.now().toString(), version = UUID.randomUUID().toString();
        String id = existing == null ? UUID.randomUUID().toString() : existing.getString("id");
        String instance = existing == null ? UUID.randomUUID().toString() : existing.getString("instance_id");
        byte[] image = draft.cover != null ? draft.cover : existing == null ? null : cover(existing);
        JSONObject own = own(draft.document);
        String origin = existing == null ? own.optString("origin_card_id", id) : existing.optString("origin", id);
        String modelId = ModelContacts.modelIdFor(draft.document.getJSONObject("data"),
                existing == null ? "" : existing.optString("model_id", ""));
        for (String key : new String[]{"memory_tree", "memory_encryption", "export_metadata", "instance_portable_id"}) own.remove(key);
        stripSecrets(draft.document);
        var info = summary(draft).put("id", id).put("instance_id", instance).put("file", version).put("origin", origin)
                .put("has_cover", image != null).put("source_format", draft.source)
                .put("created_at", existing == null ? now : existing.getString("created_at")).put("updated_at", now)
                .put("revision", existing == null ? 0 : existing.getInt("revision") + 1);
        info.put("model_id", modelId);
        try {
            byte[] json = PhoneClient.bytes(draft.document);
            if (json.length > CharacterCardFile.JSON_LIMIT) throw new B6Client.Failure(413, "character_card_too_large");
            write(version + ".json", json);
            if (image != null) write(version + ".png", image);
            store.put("card", id, instance, info);
        } catch (Exception ex) {
            cleanup(info);
            throw ex;
        }
        if (existing != null) cleanup(existing);
        return info.put("card", draft.document);
    }

    private void write(String name, byte[] bytes) throws IOException {
        try (var out = new FileOutputStream(new File(files, name))) { out.write(bytes); }
    }

    private void cleanup(JSONObject card) {
        String file = card.optString("file");
        new File(files, file + ".json").delete();
        new File(files, file + ".png").delete();
    }

    static JSONObject own(JSONObject document) {
        var data = document.optJSONObject("data");
        var extensions = data == null ? null : data.optJSONObject("extensions");
        var value = extensions == null ? null : extensions.optJSONObject(CharacterCardFile.NAMESPACE);
        return value == null ? new JSONObject() : value;
    }

    private static void stripSecrets(Object value) {
        if (value instanceof JSONObject map) {
            for (var keys = map.keys(); keys.hasNext();) {
                String key = keys.next();
                String flat = key.toLowerCase(java.util.Locale.ROOT).replace("_", "").replace("-", "");
                if (flat.equals("apikey") || flat.equals("providerapikey") || flat.equals("providertoken")
                        || flat.equals("accesstoken") || flat.equals("provideraccesstoken")) keys.remove();
                else stripSecrets(map.opt(key));
            }
        } else if (value instanceof JSONArray list) {
            for (int i = 0; i < list.length(); i++) stripSecrets(list.opt(i));
        }
    }

    static JSONObject legacy(JSONObject document) throws Exception {
        JSONObject data = document.getJSONObject("data"), legacy = new JSONObject();
        for (String key : new String[]{"name", "description", "personality", "scenario", "first_mes", "mes_example",
                "creator_notes", "system_prompt", "post_history_instructions", "creator", "character_version",
                "alternate_greetings", "tags", "extensions", "character_book"}) {
            if (data.has(key)) legacy.put(key, data.get(key));
            else legacy.put(key, key.equals("extensions") ? new JSONObject()
                    : key.equals("tags") || key.equals("alternate_greetings") ? new JSONArray() : "");
        }
        if (!data.has("character_book")) legacy.remove("character_book");
        else {
            JSONObject book = new JSONObject(data.getJSONObject("character_book").toString());
            JSONArray entries = book.optJSONArray("entries");
            for (int i = 0; entries != null && i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null) continue;
                if (entry.optBoolean("use_regex")) entry.put("enabled", false);
                entry.remove("use_regex");
                if (entry.opt("id") instanceof String) entry.remove("id");
            }
            legacy.put("character_book", book);
        }
        return PhoneClient.object("spec", "chara_card_v2", "spec_version", "2.0", "data", legacy);
    }
}

