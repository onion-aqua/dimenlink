package com.campusshowcase.host;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class EncounterMemory {
    static final String MESSAGE_TYPE = "world_encounter_summary";
    static final String RECORD = "world_encounter_transcript";
    private static final Set<String> COMMON_TERMS = Set.of("什么", "怎麽", "怎么", "怎么样", "我们", "你们", "刚才",
            "上次", "之前", "以前", "当时", "今天", "现在", "这里", "出来", "一下", "见面", "聊了", "聊过",
            "想问", "记得", "事情", "这个", "那个", "what", "how", "the", "and", "you", "your", "remember", "last", "time");
    private static final Pattern RECALL = Pattern.compile("上次|以前|先前|之前.{0,8}(聊|说|见|提|约)|刚才.{0,8}(聊|说|见|提|约)|"
            + "还记得|记得.{0,8}(我们|聊|说|见)|この前|前回|さっき.{0,12}(話|言)|覚えて|"
            + "\\b(?:remember|last time|previously|earlier|our last)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern KATAKANA = Pattern.compile("[\\p{IsKatakana}ー]{2,}");
    static final String ANNOTATION_RULE = """
            Extract an evidence-backed topic and up to three durable memory excerpts from this completed offline encounter.
            Return JSON {"topic":{"turnId":"…","nodeId":"…","quote":"…"},"facts":[{"turnId":"…","nodeId":"…","quote":"…"}]}.
            Use exact contiguous quoted text from a supplied player_input or dialogue row. The topic should be a short
            subject phrase within the dialogue, without a full sentence or punctuation. A fact is a useful explicit
            statement or accepted preference whose source can be shown. Do not promote a question, suggestion,
            intended future action, role-play instruction, or an unconfirmed agreement to fact. Omit an item if uncertain.
            """;

    static boolean isEvent(JSONObject row) {
        return MESSAGE_TYPE.equals(row.optString("message_type"));
    }

    static boolean isInWorld(JSONObject row, String world) {
        return !isEvent(row) || world.equals(row.optString("world_save_id"));
    }

    static boolean isVisibleEncounter(JSONObject card, String character, String world) {
        return isEvent(card) && !card.optBoolean("deleted") && isInWorld(card, world)
                && character.equals(card.optString("character_id"));
    }

    static String firstDialogue(JSONArray rows, String character) {
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !"dialogue".equals(row.optString("type")) || !character.equals(row.optString("speakerId"))) continue;
            String text = row.optString("text").strip();
            if (!text.isEmpty()) return PhoneMemory.bound(text, 120);
        }
        return "";
    }

    static boolean requestsRecall(String text) { return RECALL.matcher(text).find(); }

    static JSONArray chatLines(JSONObject record) throws Exception {
        var lines = new JSONArray();
        if (record == null) return lines;
        var names = new java.util.HashMap<String, String>();
        JSONArray participants = record.optJSONArray("participants");
        for (int i = 0; participants != null && i < participants.length(); i++) {
            JSONObject member = participants.getJSONObject(i);
            names.put(member.getString("characterId"), member.getString("characterName"));
        }
        JSONArray rows = record.optJSONArray("rows");
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String type = row.optString("type"), text = row.optString("text"), speaker = row.optString("speakerId");
            if ((!type.equals("dialogue") && !type.equals("player_input")) || text.isBlank()) continue;
            lines.put(PhoneClient.object("type", type, "speakerId", speaker, "speakerName",
                    names.getOrDefault(speaker, ""), "text", text));
        }
        return lines;
    }

    static Set<String> relevantTerms(String text) {
        var terms = PhoneMemory.terms(text);
        terms.removeAll(COMMON_TERMS);
        var katakana = KATAKANA.matcher(PhoneMemory.bound(text, 1600));
        while (katakana.find()) terms.add(katakana.group());
        return terms;
    }

    private static int matches(Set<String> query, String source) {
        if (query.isEmpty()) return 0;
        String text = source.toLowerCase(Locale.ROOT);
        int score = 0;
        for (String term : query) if (text.contains(term)) score++;
        return score;
    }

    record SearchResult(int score, JSONObject context) {}
    private record SearchLine(int index, int score, JSONObject source) {}

    static SearchResult compactRecall(JSONObject card, JSONObject record, Set<String> query, boolean recall) throws Exception {
        JSONArray transcript = record.optJSONArray("rows");
        if (transcript == null) return null;
        var excerpts = new ArrayList<SearchLine>();
        for (int i = 0; i < transcript.length(); i++) {
            JSONObject row = transcript.getJSONObject(i);
            String type = row.optString("type");
            if (type.equals("player_input") || type.equals("dialogue"))
                excerpts.add(new SearchLine(i, matches(query, row.optString("text")), row));
        }
        if (excerpts.isEmpty()) return null;
        excerpts.sort(Comparator.comparingInt(SearchLine::score).reversed().thenComparingInt(SearchLine::index));
        int score = excerpts.get(0).score();
        JSONObject annotation = record.optJSONObject("annotation");
        JSONObject topic = annotation == null ? null : annotation.optJSONObject("topic");
        if (topic != null) score += 2 * matches(query, topic.optString("quote"));
        if (score == 0 && !recall) return null;

        var evidence = new JSONArray();
        var selected = new ArrayList<SearchLine>();
        var primary = excerpts.get(0);
        selected.add(primary);
        if ("player_input".equals(primary.source().optString("type"))) {
            excerpts.stream().filter(line -> line.index() > primary.index()
                    && "dialogue".equals(line.source().optString("type"))
                    && primary.source().optString("turnId").equals(line.source().optString("turnId")))
                    .min(Comparator.comparingInt(SearchLine::index)).ifPresent(selected::add);
        }
        if (selected.size() == 1 && excerpts.size() > 1 && (recall || excerpts.get(1).score() > 0))
            selected.add(excerpts.get(1));
        selected.sort(Comparator.comparingInt(SearchLine::index));
        for (var line : selected) {
            JSONObject source = line.source();
            evidence.put(PhoneClient.object("speakerId", source.optString("speakerId"), "turnId", source.optString("turnId"),
                    "nodeId", source.optString("nodeId"), "text", PhoneMemory.bound(source.optString("text"), 180)));
        }
        var context = PhoneClient.object("scene", card.optString("scene_name"), "startedAt", card.optString("started_at"),
                "summary", PhoneMemory.bound(card.optString("summary"), 140), "evidence", evidence);
        return new SearchResult(score, context);
    }

    static String key(String world, String branch, String encounter) {
        return "world-encounter." + world + "." + branch + "." + encounter;
    }

    static JSONArray committed(JSONArray rows, String character) throws Exception {
        var result = new JSONArray();
        var seen = new HashSet<String>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String type = row.optString("type"), speaker = row.optString("speakerId");
            String turn = row.optString("turnId"), node = row.optString("nodeId");
            String content = row.optString("text").strip();
            if (type.equals("player_input")) speaker = "player";
            else if ((!type.equals("dialogue") && !type.equals("action")) || !character.equals(speaker)) continue;
            if (turn.isEmpty() || node.isEmpty() || content.isEmpty() || !seen.add(turn + "/" + type + "/" + node)) continue;
            result.put(PhoneClient.object("type", type, "speakerId", speaker, "turnId", turn, "nodeId", node, "text", content));
        }
        for (int i = 0; i < result.length(); i++) {
            if (!result.getJSONObject(i).getString("type").equals("player_input")) return result;
        }
        return new JSONArray();
    }

    static JSONObject card(String id, String world, String branch, String encounter, String character, String characterName,
                           String scene, String sceneName, String startedAt, String endedAt, long sequence, JSONArray rows)
            throws Exception {
        return card(id, world, branch, encounter, character, characterName, scene, sceneName, startedAt, endedAt,
                sequence, rows, null, null);
    }

    static JSONObject card(String id, String world, String branch, String encounter, String character, String characterName,
                           String scene, String sceneName, String startedAt, String endedAt, long sequence, JSONArray rows,
                           JSONObject characterState, JSONArray stateChanges) throws Exception {
        var replies = new HashSet<String>();
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.getJSONObject(index);
            if (row.getString("type").equals("dialogue")) replies.add(row.getString("turnId"));
        }
        String summary = "你在" + sceneName + "遇见了" + characterName + "。";
        if (replies.size() == 1) summary += "你们简短交谈。";
        else if (replies.size() > 1) summary += "你们交谈了 " + replies.size() + " 轮。";
        String title = sceneName + "偶遇";
        var card = PhoneClient.object("id", id, "turn_id", id, "turn_seq", sequence, "ordinal", 0, "role", "system",
                "message_type", MESSAGE_TYPE, "created_at", endedAt, "content", summary, "title", title,
                "world_save_id", world, "memory_branch_id", branch, "encounter_id", encounter, "character_id", character,
                "scene_id", scene, "scene_name", sceneName, "started_at", startedAt, "ended_at", endedAt,
                "summary", summary, "memory_status", "committed", "display_as_bubble", false);
        if (characterState != null) card.put("character_state", new JSONObject(characterState.toString()));
        if (stateChanges != null) card.put("state_changes", new JSONArray(stateChanges.toString()));
        return card;
    }

    static String contextEntry(JSONObject event, JSONArray rows) throws Exception {
        var result = new StringBuilder(event.optString("content"));
        if (rows == null) return result.toString();
        for (int i = Math.max(0, rows.length() - 12); i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String label = switch (row.getString("type")) {
                case "player_input" -> "玩家当时说";
                case "action" -> "角色实际动作";
                default -> "角色当时说";
            };
            result.append('\n').append(label);
            if (event.has("group_event_id") && !"player_input".equals(row.getString("type")))
                result.append("（").append(row.getString("speakerId")).append("）");
            result.append('：').append(PhoneMemory.bound(row.getString("text"), 240));
        }
        return result.toString();
    }

    static JSONObject annotation(JSONObject candidate, JSONArray committed) throws Exception {
        var result = new JSONObject();
        JSONObject topic = evidence(candidate.optJSONObject("topic"), committed, 24);
        if (topic != null && topic.getString("quote").matches("[\\p{L}\\p{N} _·-]+")) result.put("topic", topic);
        var facts = new JSONArray();
        var seen = new HashSet<String>();
        JSONArray requested = candidate.optJSONArray("facts");
        for (int i = 0; requested != null && i < requested.length() && facts.length() < 3; i++) {
            JSONObject fact = evidence(requested.optJSONObject(i), committed, 100);
            if (fact != null && seen.add(fact.getString("quote"))) facts.put(fact);
        }
        if (facts.length() > 0) result.put("facts", facts);
        return result;
    }

    private static JSONObject evidence(JSONObject candidate, JSONArray committed, int maximum) throws Exception {
        if (candidate == null || !(candidate.opt("quote") instanceof String text)) return null;
        String quote = text.strip();
        String turn = candidate.optString("turnId"), node = candidate.optString("nodeId");
        if (quote.isEmpty() || quote.length() > maximum || turn.isEmpty() || node.isEmpty()) return null;
        for (int i = 0; i < committed.length(); i++) {
            JSONObject source = committed.getJSONObject(i);
            String type = source.getString("type");
            if ((!type.equals("dialogue") && !type.equals("player_input"))
                    || !turn.equals(source.getString("turnId")) || !node.equals(source.getString("nodeId"))) continue;
            if (source.getString("text").contains(quote)) return PhoneClient.object("turnId", turn, "nodeId", node,
                    "quote", quote, "speakerId", source.getString("speakerId"));
        }
        return null;
    }
}
