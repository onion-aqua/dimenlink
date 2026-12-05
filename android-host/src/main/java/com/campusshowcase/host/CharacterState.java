package com.campusshowcase.host;

import android.content.Context;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

final class CharacterState {
    static final int CHECKPOINT_ROUND = 10;

    private static final String OPEN = "<state_updates>";
    private static final String CLOSE = "</state_updates>";
    private static final String RULES = """
            六维状态是独立的心理倾向，和原有人格、记忆共同决定角色表现。好感、信任和亲密不能互相推导，压力越高代表负担越重。
            只根据本轮实际发生的事件提出变化。普通寒暄或依据不足时保持原状。每个维度每轮至多一次，只有重大事件使用 large。
            变化建议只含 dimension、direction（increase/decrease）和 magnitude（micro/small/medium/large），以及简短的 reason。
            先输出正常回复。有变化建议时，才在回复末尾另起一行输出 <state_updates>[{"dimension":"trust","direction":"increase","magnitude":"small","reason":"具体的本轮事件"}]</state_updates>。
            标签及其中的内容不会展示给用户。不要在回复正文中提及状态数值或变化指令。
            """;
    private static final String ENCOUNTER_RULES = """
            偶遇中的角色状态必须根据已完成的实际交流评估。普通寒暄、重复问候或证据不足时保持原状；若本轮发生了明确的信任建立、亲近、合作、互助、冲突或和解，给最相关的维度提出一次小幅变化，不要漏掉已经发生的进展。
            好感、信任、亲密与压力彼此独立，不要把同一事件自动套用到多个维度。每轮每个维度最多一条，只有重大事件使用 large。原因必须对应本轮具体对话或行动。
            使用偶遇回复格式：Beat 回复在最后一个 @END 之后写 STATE_UPDATES: [JSON数组]；JSON 回复把数组放在 stateUpdates 字段。没有变化时输出空数组。不要使用普通聊天的 XML 状态尾标，也不要在可见对白中提及状态值或更新格式。
            """;

    record Dimension(String key, String name, int initial, int polarity, int up, int down,
                     List<String> labels, List<String> descriptions) {
        String levelLabel(int value) { return "Lv." + level(value) + " " + labels.get(level(value) - 1); }
    }

    private static List<Dimension> definitions;

    static synchronized List<Dimension> dimensions(Context context) {
        if (definitions != null) return definitions;
        try (var input = context.getAssets().open("character_state.json")) {
            var data = new JSONArray(new String(CharacterCardFile.read(input, 65536), StandardCharsets.UTF_8));
            var result = new ArrayList<Dimension>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject row = data.getJSONObject(i);
                JSONArray icons = row.getJSONArray("icons");
                result.add(new Dimension(row.getString("key"), row.getString("name"),
                        row.getInt("initial"), row.getInt("polarity"), icons.getInt(0), icons.getInt(1),
                        strings(row.getJSONArray("labels")), strings(row.getJSONArray("descriptions"))));
            }
            definitions = List.copyOf(result);
            return definitions;
        } catch (Exception error) {
            throw new IllegalStateException("Missing character state definitions", error);
        }
    }

    private static List<String> strings(JSONArray items) throws Exception {
        var values = new ArrayList<String>();
        for (int i = 0; i < items.length(); i++) values.add(items.getString(i));
        return List.copyOf(values);
    }

    static int level(int value) { return Math.min(10, clamp(value) / 10 + 1); }

    private static int clamp(int value) { return Math.max(0, Math.min(100, value)); }

    static JSONObject initial(List<Dimension> dimensions, JSONObject persona) throws Exception {
        JSONObject extensions = persona.optJSONObject("extensions");
        JSONObject own = extensions == null ? null : extensions.optJSONObject(CharacterCardFile.NAMESPACE);
        return values(dimensions, own == null ? null : own.optJSONObject("initial_state"));
    }

    static JSONObject values(List<Dimension> dimensions, JSONObject source) throws Exception {
        var result = new JSONObject();
        for (Dimension dimension : dimensions) {
            Object saved = source == null ? null : source.opt(dimension.key);
            int value = saved instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue())
                    ? (int) Math.max(0, Math.min(100, number.doubleValue())) : dimension.initial;
            result.put(dimension.key, value);
        }
        return result;
    }

    static JSONObject snapshot(List<Dimension> dimensions, JSONObject branch, JSONArray history, JSONObject persona)
            throws Exception {
        for (int i = history.length() - 1; i >= 0; i--) {
            JSONObject saved = history.getJSONObject(i).optJSONObject("character_state");
            if (saved != null) return values(dimensions, saved);
        }
        JSONObject initial = branch.optJSONObject("initial_character_state");
        return initial == null ? initial(dimensions, persona) : values(dimensions, initial);
    }

    static JSONArray checkpoints(List<Dimension> dimensions, JSONArray history) throws Exception {
        var checkpoints = new JSONArray();
        String userTurn = null;
        int round = 0;
        for (int i = 0; i < history.length(); i++) {
            JSONObject message = history.getJSONObject(i);
            String role = message.optString("role");
            if ("user".equals(role)) userTurn = message.optString("turn_id");
            if (!"assistant".equals(role) || userTurn == null || userTurn.isEmpty()
                    || !userTurn.equals(message.optString("turn_id"))) continue;
            userTurn = null;
            if (++round != CHECKPOINT_ROUND) continue;
            JSONObject saved = message.optJSONObject("character_state");
            if (saved != null && dimensions.stream().allMatch(d -> saved.opt(d.key()) instanceof Number))
                checkpoints.put(new JSONObject().put("round", round).put("values", values(dimensions, saved)));
            break;
        }
        return checkpoints;
    }

    static String prompt(List<Dimension> dimensions, JSONObject values) {
        return describe(dimensions, values) + RULES;
    }

    static String encounterPrompt(List<Dimension> dimensions, JSONObject values) {
        return describe(dimensions, values) + ENCOUNTER_RULES;
    }

    private static String describe(List<Dimension> dimensions, JSONObject values) {
        var context = new StringBuilder("\n角色当前状态\n");
        for (Dimension dimension : dimensions) {
            int level = level(values.optInt(dimension.key, dimension.initial));
            context.append(dimension.key).append(" · ").append(dimension.name).append(" Lv.").append(level)
                    .append(" ").append(dimension.labels.get(level - 1)).append("。")
                    .append(dimension.descriptions.get(level - 1)).append("。\n");
        }
        return context.toString();
    }

    static JSONArray apply(List<Dimension> dimensions, JSONObject values, JSONArray suggestions,
                           String messageId, String createdAt) throws Exception {
        var applied = new JSONArray();
        if (suggestions == null) return applied;
        var seen = new HashSet<String>();
        for (int i = 0; i < suggestions.length(); i++) {
            JSONObject suggestion = suggestions.optJSONObject(i);
            String key = suggestion == null ? "" : suggestion.optString("dimension");
            Dimension dimension = dimensions.stream().filter(item -> item.key.equals(key)).findFirst().orElse(null);
            String direction = suggestion == null ? "" : suggestion.optString("direction");
            int step = suggestion == null ? -1 : switch (suggestion.optString("magnitude")) {
                case "none" -> 0;
                case "micro" -> 1;
                case "small" -> 3;
                case "medium" -> 6;
                case "large" -> 10;
                default -> -1;
            };
            Object explanation = suggestion == null ? null : suggestion.opt("reason");
            if (dimension == null || step < 0 || !List.of("increase", "decrease", "unchanged").contains(direction)
                    || !(explanation instanceof String reason) || reason.isBlank()) {
                Log.w("CharacterState", "Ignored invalid state suggestion");
                continue;
            }
            if (!seen.add(key) || step == 0 || "unchanged".equals(direction)) continue;
            int previous = values.getInt(key);
            int current = clamp(previous + ("increase".equals(direction) ? step : -step));
            if (previous == current) continue;
            values.put(key, current);
            applied.put(PhoneClient.object("dimension", key, "previous_value", previous, "current_value", current,
                    "applied_delta", current - previous, "previous_level", level(previous), "current_level", level(current),
                    "reason", reason.substring(0, reason.offsetByCodePoints(0, Math.min(240, reason.codePointCount(0, reason.length())))),
                    "message_id", messageId, "created_at", createdAt));
        }
        return applied;
    }

    static JSONArray applyRounds(List<Dimension> dimensions, JSONObject values, JSONArray suggestions,
                                 String messageId, String createdAt) throws Exception {
        var rounds = new LinkedHashMap<String, JSONArray>();
        for (int i = 0; suggestions != null && i < suggestions.length(); i++) {
            JSONObject suggestion = suggestions.optJSONObject(i);
            if (suggestion == null) continue;
            String turn = suggestion.optString("turnId", "");
            rounds.computeIfAbsent(turn, ignored -> new JSONArray()).put(suggestion);
        }
        var applied = new JSONArray();
        for (Map.Entry<String, JSONArray> round : rounds.entrySet()) {
            JSONArray changes = apply(dimensions, values, round.getValue(), messageId, createdAt);
            for (int i = 0; i < changes.length(); i++) applied.put(changes.get(i));
        }
        return applied;
    }

    static JSONArray forCharacter(JSONArray suggestions, String character, JSONArray acceptedRows) throws Exception {
        var acceptedTurns = new HashSet<String>();
        for (int i = 0; acceptedRows != null && i < acceptedRows.length(); i++) {
            JSONObject row = acceptedRows.optJSONObject(i);
            if (row == null || !("dialogue".equals(row.optString("type"))
                    || "action".equals(row.optString("type")))
                    || !character.equals(row.optString("speakerId"))) continue;
            acceptedTurns.add(row.optString("turnId"));
        }
        var result = new JSONArray();
        for (int i = 0; suggestions != null && i < suggestions.length(); i++) {
            JSONObject suggestion = suggestions.optJSONObject(i);
            if (suggestion == null) continue;
            String owner = suggestion.optString("characterId", "");
            if (!owner.isEmpty() && !character.equals(owner)) continue;
            if (!acceptedTurns.contains(suggestion.optString("turnId"))) continue;
            result.put(new JSONObject(suggestion.toString()));
        }
        return result;
    }

    static final class ReplyStream {
        private final StringBuilder buffer = new StringBuilder();
        private final StringBuilder visibleText = new StringBuilder();
        private Trailer trailer;

        private enum Trailer {
            STATE(OPEN, CLOSE),
            SPEECH(SpeechExpression.OPEN, SpeechExpression.CLOSE),
            BEHAVIOR(VideoCallPerformance.OPEN, VideoCallPerformance.CLOSE),
            LANGUAGES(ReplyLanguages.OPEN, ReplyLanguages.CLOSE),
            NARRATION("<narration>", "</narration>"),
            QUOTED_NARRATION("«|narration|»", "«|/narration|»"),
            PIPE_SPEECH("<|speech_cues|>", "<|/speech_cues|>"),
            PLACEHOLDER("<|...|>", "<|...|>"),
            END_OF_TEXT("<|endoftext|>", "<|endoftext|>"),
            FINAL_END("</final>", "</final>"),
            TASK("<agent_task>", "</agent_task>"),
            APPOINTMENT(AppointmentProposal.OPEN, AppointmentProposal.CLOSE),
            STICKER(ChatStickers.OPEN, ChatStickers.CLOSE);

            final String open, close;

            Trailer(String open, String close) {
                this.open = open;
                this.close = close;
            }
        }

        record Result(String text, JSONArray state, JSONArray cues, String goal, String ttsText,
                      String translationText, JSONObject behavior, JSONObject narration, JSONObject appointment,
                      String stickerId) {
            Result(String text, JSONArray state, JSONArray cues, String goal, String ttsText,
                   String translationText, JSONObject behavior, JSONObject narration) {
                this(text, state, cues, goal, ttsText, translationText, behavior, narration, null, "");
            }
        }

        void append(String chunk, PhoneProviders.Delta out) throws Exception {
            buffer.append(chunk);
            if (trailer != null) return;
            int start = buffer.length();
            for (Trailer candidate : Trailer.values()) {
                int offset = buffer.indexOf(candidate.open);
                if (offset >= 0 && offset < start) {
                    start = offset;
                    trailer = candidate;
                }
            }
            if (trailer != null) {
                publish(start, out);
                buffer.delete(0, trailer.open.length());
                return;
            }
            int tail = 0;
            for (Trailer candidate : Trailer.values()) {
                for (int length = Math.min(candidate.open.length() - 1, buffer.length()); length > tail; length--) {
                    if (candidate.open.startsWith(buffer.substring(buffer.length() - length))) {
                        tail = length;
                        break;
                    }
                }
            }
            publish(buffer.length() - tail, out);
        }

        private void publish(int count, PhoneProviders.Delta out) throws Exception {
            if (count > 0) {
                String text = buffer.substring(0, count);
                out.append(text);
                visibleText.append(text);
                buffer.delete(0, count);
            }
        }

        Result finish(PhoneProviders.Delta out) throws Exception {
            if (trailer == null) {
                // A bare '<' can be prose. Longer retained prefixes are interrupted metadata tags.
                if (buffer.length() == 1) publish(1, out);
                return new Result(visibleText.toString().trim(), null, null, null, "", "", null, null);
            }
            JSONArray state = null, cues = null;
            JSONObject languages = null, behavior = null, narration = null, appointment = null;
            String goal = null, stickerId = "";
            Trailer current = trailer;
            int start = 0;
            while (current != null) {
                int end = buffer.indexOf(current.close, start);
                int next = buffer.length();
                Trailer after = null;
                for (Trailer candidate : Trailer.values()) {
                    int offset = buffer.indexOf(candidate.open, end < 0 ? start : end + current.close.length());
                    if (offset >= 0 && offset < next) {
                        next = offset;
                        after = candidate;
                    }
                }
                if (current == Trailer.TASK && goal == null) goal = "";
                if (end >= 0) {
                    String data = buffer.substring(start, end);
                    try {
                        switch (current) {
                            case STATE -> state = new JSONArray(data);
                            case SPEECH, PIPE_SPEECH -> cues = new JSONArray(data);
                            case LANGUAGES -> languages = new JSONObject(data);
                            case BEHAVIOR -> behavior = new JSONObject(data);
                            case NARRATION, QUOTED_NARRATION -> narration = new JSONObject(data);
                            case APPOINTMENT -> appointment = AppointmentProposal.parse(data);
                            case STICKER -> stickerId = data.trim();
                            case TASK -> {
                                String requested = new JSONObject(data).getString("goal").trim();
                                if (requested.length() <= 4000) goal = requested;
                            }
                        }
                    } catch (org.json.JSONException ignored) {
                        // Usable dialogue and any other trailers survive malformed metadata.
                    }
                }
                current = after;
                if (after != null) start = next + after.open.length();
            }
            return new Result(visibleText.toString().trim(), state, cues, goal,
                    ReplyLanguages.text(languages, "tts_text"), ReplyLanguages.text(languages, "translation_text"),
                    behavior, narration, appointment, stickerId);
        }
    }
}
