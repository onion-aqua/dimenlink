package com.campusshowcase.host;

import android.content.res.AssetManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class VideoCallPerformance {
    static final String CALL_TYPE = "video";
    static final String OPEN = "<behavior>", CLOSE = "</behavior>";
    static final String START = "start", MIDDLE = "middle", END = "end";
    static final String SENTENCE_TIMELINE = "sentence_timeline";
    static final String EFFECT = "effect";
    static final String FACE_ANIMATION = "faceAnimationId";
    private static final String NO_EFFECT = "none";
    private static final int MAX_SENTENCES = 16;
    private static final int MAX_NAMED_CUES = 3;
    private static final Pattern REQUEST = Pattern.compile(
            "请|给我|来个|来一个|来点|想看|能不能|能否|可以|让我看|做个|做一个|一下|切换|触发|"
                    + "\\b(?:please|show|make|use|try|can you|could you|let me see)\\b|見せ|して|ください");
    private static final Pattern NEGATION = Pattern.compile("别|不要|不用|无需|禁止|\\b(?:don't|do not|avoid|without)\\b|しない|やめ");
    static final List<String> TRACKS = List.of("expression", "action", "gaze", EFFECT, FACE_ANIMATION, "cameraIntent");
    private final JSONObject catalog;
    private final PerformanceCatalog performance;

    VideoCallPerformance(JSONObject catalog) { this(catalog, null); }

    VideoCallPerformance(JSONObject catalog, PerformanceCatalog performance) {
        this.catalog = catalog;
        this.performance = performance;
    }

    static VideoCallPerformance load(AssetManager assets) {
        try {
            PerformanceCatalog performance;
            try {
                performance = PerformanceCatalog.load(assets);
            } catch (java.io.FileNotFoundException missing) {
                performance = null;
            }
            return new VideoCallPerformance(readCatalog(assets), performance);
        } catch (Exception error) {
            throw new IllegalStateException("Cannot load video call animation catalog", error);
        }
    }

    static JSONObject readCatalog(AssetManager assets) throws Exception {
        try (var input = assets.open("video_call_catalog.json")) {
            return CharacterCardFile.object(CharacterCardFile.read(input, 512 * 1024));
        }
    }

    String prompt(String character, JSONArray recentActions) throws org.json.JSONException {
        return prompt(character, "", recentActions);
    }

    String prompt(String character, String outfit, JSONArray recentActions) throws org.json.JSONException {
        String families = performance == null || outfit.isEmpty() ? "" : performance.families(character, outfit);
        var result = new StringBuilder("\n视频通话表现规则：先写完整台词，再结合对方的上一句和角色态度安排第一句及后续语义转折。"
                + "开场按语气选轻表情，安慰、请求、恍然大悟或说到笑点时再选对应手势。手势会自行收尾，连续几句同一情绪时延续表情。"
                + "最外层字段对应第一句。后续只在语义发生变化的句子记录需要切换的通道。自然收尾时按最后一句选择表情和视线。"
                + "quote 逐字引用该句开头几个字或词；有 tts_text 时引用朗读稿，否则引用台词正文。"
                + "occurrence 是 quote 在同一稿件中从 1 开始的出现次数。按朗读顺序填写，最多 16 项。"
                + "日常回应优先用合适的轻微表情。对方明确要求做出某个可用表情，或语境明显符合特效表情时，选中对应表情。台词后另起一行输出 ")
                .append(OPEN).append(families.isEmpty()
                        ? "{\"expression\":\"smile\",\"action\":\"idle\",\"gaze\":\"user\","
                            + "\"sentence_timeline\":[{\"quote\":\"第二句开头\",\"occurrence\":1,\"expression\":\"happy\"}]}"
                        : "{\"expression\":\"intent:类别\",\"gaze\":\"user\","
                            + "\"sentence_timeline\":[{\"quote\":\"第二句开头\",\"occurrence\":1,\"action\":\"intent:类别\"}]}")
                .append(CLOSE).append("。只写发生变化的字段，按下方可用范围填写。gaze 可为 user 或 none。")
                .append(" 通话镜头 cameraIntent 可用于首句和 sentence_timeline：贴近表情用 face_closeup，")
                .append("日常对话用 chest_up，展示手势或衣着用 waist_up。沿用镜头时省略，避免每句话都切换。");
        if (!families.isEmpty()) {
            var palette = performance.palette(character, outfit);
            return result.append("\n通常填写 intent:类别，程序会在当前服装下挑选变体。没有相应动作时省略 action。")
                    .append("需要原作同拍面部时，将 faceAnimationId 填为 pair。单独使用面部动画时填 intent:类别，填 none 结束动画。")
                    .append("优先用 expression 选择表情。明确指定表情时可用本轮提供的候选 ID。")
                    .append("需要特效时可在 effect 填对应的情绪类别或下列 ID。省略延续，填 none 清除。")
                    .append("\naction 可用类别 ").append(palette.getJSONArray("actionIntent"))
                    .append("\nexpression 和 faceAnimationId 可用类别 ").append(palette.getJSONArray("expressionIntent"))
                    .append("\neffect 可用 ID ").append(effectIds(character))
                    .append("\n类别含义 ").append(families).toString();
        }

        result.append("\n当前角色表情与动作资源索引\n表情：neutral（默认）");
        appendEntries(result, expressions(character));
        result.append("\n动作：idle（待机）");
        JSONArray choices = availableActions(character, recentActions);
        var intents = new java.util.TreeSet<String>();
        for (int i = 0; choices != null && i < choices.length(); i++) {
            JSONArray tags = choices.optJSONObject(i).optJSONArray("intents");
            for (int j = 0; tags != null && j < tags.length(); j++) intents.add("intent:" + tags.optString(j));
        }
        if (intents.isEmpty()) appendEntries(result, choices);
        else result.append("\n结合对话语境和你要说的台词，action 可填写匹配的动作意图，程序会检索当前角色。")
                .append("日常语句没有明确手势时，第一句可用 idle，后续省略 action。同一轮优先选择一两个语义最明确的动作。可检索意图：")
                .append(String.join("、", intents));
        JSONArray effects = effects(character);
        if (effects != null && effects.length() > 0) {
            result.append("\neffect 只填写下方列出的 ID，根据说明选择符合当前语义的特效。可以与 expression 和 action 同时使用。")
                    .append("外层 effect 对应第一句，后续可以在 sentence_timeline 只填写 effect。")
                    .append("省略或填 null 表示继续当前效果，填 none 清除当前效果。")
                    .append("\n当前角色可用的通话特效");
            for (int i = 0; i < effects.length(); i++) {
                var entry = effects.optJSONObject(i);
                if (entry != null)
                    result.append("\n- ").append(entry.optString("id")).append(" · ")
                            .append(entry.optString("label")).append(" · ").append(entry.optString("guide"));
            }
        }
        return result.toString();
    }

    String namedCueHints(String character, String outfit, String userText) {
        if (outfit.isEmpty()) return "";
        var selected = new java.util.LinkedHashSet<String>();
        for (String clause : userText.toLowerCase(Locale.ROOT).split("[。！？；，;!?\\n]+")) {
            clause = clause.strip();
            if (clause.isEmpty() || NEGATION.matcher(clause).find()) continue;
            boolean requested = REQUEST.matcher(clause).find();
            var matches = new ArrayList<NamedCue>();
            collectNamedCues(matches, expressions(character), "expression", "name", clause, requested);
            collectNamedCues(matches, effects(character), EFFECT, "label", clause, requested);
            matches.sort(Comparator.comparingInt(NamedCue::length).reversed().thenComparingInt(NamedCue::start));
            var usedSpans = new ArrayList<NamedCue>();
            for (NamedCue match : matches) {
                if (usedSpans.stream().anyMatch(other -> match.start < other.start + other.length
                        && other.start < match.start + match.length)) continue;
                usedSpans.add(match);
                selected.add(match.field + "=" + match.id + "（" + match.label + "）");
                if (selected.size() == MAX_NAMED_CUES) break;
            }
            if (selected.size() == MAX_NAMED_CUES) break;
        }
        return selected.isEmpty() ? "" : "\n这轮明确指定的可用演出候选 " + String.join("、", selected);
    }

    private record NamedCue(String field, String id, String label, int start, int length) {}

    private static void collectNamedCues(List<NamedCue> matches, JSONArray entries, String field, String labelKey,
                                         String clause, boolean requested) {
        for (int i = 0; entries != null && i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) continue;
            String id = entry.optString("id"), label = entry.optString(labelKey);
            var names = new ArrayList<>(List.of(id, label.toLowerCase(Locale.ROOT)));
            names.addAll(switch (id) {
                case "starry" -> List.of("星星眼", "星形瞳孔", "starry eyes", "star eyes", "星目");
                case "heart_eyes" -> List.of("心形眼", "爱心眼", "心形瞳孔", "heart eyes", "ハート目");
                case "panicked" -> List.of("黑脸", "吓得脸黑");
                case "gleaming" -> List.of("瞳孔发光", "眼睛闪光");
                case "crying" -> List.of("哭一下", "哭脸", "哭的表情", "crying face", "泣き顔");
                case "tears_left" -> List.of("左眼流泪", "左边流泪", "左眼的眼泪", "left eye tears", "左目だけ涙");
                case "tears_right" -> List.of("右眼流泪", "右边流泪", "右眼的眼泪", "right eye tears", "右目だけ涙");
                case "tears" -> List.of("落泪", "流泪", "掉眼泪", "tear drop");
                case "hearts" -> List.of("爱心气泡", "粉色爱心气泡");
                case "flowers" -> List.of("庆祝小花特效", "小花特效", "花朵气泡");
                default -> List.of();
            });
            for (String name : names) {
                if (name.isEmpty()) continue;
                int at = requested ? clause.indexOf(name) : clause.equals(name) ? 0 : -1;
                if (at >= 0) matches.add(new NamedCue(field, id, label, at, name.length()));
            }
        }
    }

    private JSONArray expressions(String character) {
        if (actions(character) == null) return null;
        JSONArray common = catalog.optJSONArray("expressions");
        JSONObject byCharacter = catalog.optJSONObject("character_expressions");
        JSONArray special = byCharacter == null ? null : byCharacter.optJSONArray(character);
        if (special == null) return common;
        var choices = new JSONArray();
        for (int i = 0; common != null && i < common.length(); i++) choices.put(common.optJSONObject(i));
        for (int i = 0; i < special.length(); i++) choices.put(special.optJSONObject(i));
        return choices;
    }

    private JSONArray actions(String character) {
        var characters = catalog.optJSONObject("characters");
        return characters == null ? null : characters.optJSONArray(character);
    }

    private JSONArray effects(String character) {
        JSONObject byCharacter = catalog.optJSONObject("effects");
        return byCharacter != null ? byCharacter.optJSONArray(character) : null;
    }

    JSONArray effectIds(String character) {
        var ids = new JSONArray();
        var effects = effects(character);
        for (int i = 0; effects != null && i < effects.length(); i++)
            ids.put(effects.optJSONObject(i).optString("id"));
        return ids;
    }

    boolean supportsEffect(String character, String id) {
        return validated(id, effects(character), null) != null;
    }

    private JSONArray availableActions(String character, JSONArray recentActions) {
        var choices = actions(character);
        if (choices == null || recentActions == null || recentActions.length() == 0) return choices;
        var recent = new java.util.HashSet<String>();
        for (int i = 0; i < recentActions.length(); i++) recent.add(recentActions.optString(i));
        var available = new JSONArray();
        for (int i = 0; i < choices.length(); i++) {
            var action = choices.optJSONObject(i);
            if (action != null && !recent.contains(action.optString("id"))) available.put(action);
        }
        return available;
    }

    private static void appendEntries(StringBuilder result, JSONArray entries) {
        for (int i = 0; entries != null && i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) continue;
            result.append("\n- ").append(entry.optString("id")).append(" · ").append(entry.optString("name"))
                    .append(" · ").append(entry.optString("description"));
        }
    }

    JSONObject validate(String character, JSONObject value, JSONArray recentActions) throws Exception {
        return validate(character, value, "", recentActions);
    }

    JSONObject validate(String character, JSONObject value, String speech, JSONArray recentActions) throws Exception {
        return validate(character, "", value, speech, recentActions);
    }

    JSONObject validate(String character, String outfit, JSONObject value, String speech, JSONArray recentActions) throws Exception {
        if (value == null) value = new JSONObject();
        JSONArray faces = expressions(character);
        JSONArray choices = availableActions(character, recentActions);
        JSONArray effects = effects(character);
        String expression = findExpression(character, outfit, value.optString("expression"), faces, "neutral");
        var used = new HashSet<String>();
        for (int i = 0; recentActions != null && i < recentActions.length(); i++)
            remember(used, recentActions.optString(i));
        String action = findAction(character, outfit, value.optString("action"), choices, used, "idle", value.optString(FACE_ANIMATION));
        if (!"idle".equals(action)) remember(used, action);
        String gaze = "none".equals(value.optString("gaze")) ? "none" : "user";
        JSONObject plan = PhoneClient.object("expression", expression, "action", action, "gaze", gaze);
        String camera = value.optString("cameraIntent");
        if (DialogueCamera.CALL.contains(camera)) plan.put("cameraIntent", camera);
        String face = findFace(character, outfit, value.optString(FACE_ANIMATION), action);
        if (!face.isEmpty()) plan.put(FACE_ANIMATION, face);
        String effect = findEffect(outfit, value.optString(EFFECT), effects);
        if (effect != null) plan.put(EFFECT, effect);

        var timeline = new JSONArray();
        var current = new JSONObject(plan.toString());
        JSONArray sentences = value.optJSONArray(SENTENCE_TIMELINE);
        if (sentences != null) {
            var anchors = new TreeMap<Integer, List<JSONObject>>();
            for (int i = 0; i < Math.min(sentences.length(), MAX_SENTENCES); i++) {
                JSONObject event = sentences.optJSONObject(i);
                if (event == null) continue;
                int start = sentenceStart(speech, event);
                if (start <= 0) continue;
                int offset = speech.codePointCount(0, start);
                anchors.computeIfAbsent(offset, ignored -> new ArrayList<>()).add(event);
            }
            for (var anchor : anchors.entrySet()) {
                var change = new JSONObject().put("source_start", anchor.getKey());
                for (JSONObject event : anchor.getValue())
                    collectChanges(character, outfit, change, event, current, faces, choices, effects, used);
                for (JSONObject event : anchor.getValue()) collectFace(character, outfit, change, event, current);
                if (change.length() == 1) continue;
                timeline.put(change);
                advance(current, change, used);
            }
            if (timeline.length() > 0) plan.put(SENTENCE_TIMELINE, timeline);
            return plan;
        }
        JSONArray input = value.optJSONArray("timeline");
        for (String phase : List.of(MIDDLE, END)) {
            for (int i = 0; input != null && i < input.length(); i++) {
                JSONObject event = input.optJSONObject(i);
                if (event == null || !phase.equals(event.optString("at"))) continue;
                var change = new JSONObject().put("at", phase);
                collectChanges(character, outfit, change, event, current, faces, choices, effects, used);
                collectFace(character, outfit, change, event, current);
                if (change.length() == 1) continue;
                timeline.put(change);
                advance(current, change, used);
                break;
            }
        }
        if (timeline.length() > 0) plan.put("timeline", timeline);
        return plan;
    }

    private void collectChanges(String character, String outfit, JSONObject change, JSONObject event, JSONObject current,
                                JSONArray faces, JSONArray actions, JSONArray effects, Set<String> used)
            throws Exception {
        for (String track : TRACKS) {
            if (change.has(track) || !(event.opt(track) instanceof String value)) continue;
            String next = switch (track) {
                case "expression" -> findExpression(character, outfit, value, faces, null);
                case "action" -> "idle".equals(value) ? value : findAction(character, outfit, value, actions, used, null, event.optString(FACE_ANIMATION));
                case "gaze" -> "none".equals(value) || "user".equals(value) ? value : null;
                case "cameraIntent" -> DialogueCamera.CALL.contains(value) ? value : null;
                case EFFECT -> findEffect(outfit, value, effects);
                default -> null;
            };
            if (next != null && !next.equals(current.optString(track, NO_EFFECT))) change.put(track, next);
        }
    }

    private void collectFace(String character, String outfit, JSONObject change, JSONObject event, JSONObject current)
            throws Exception {
        if (change.has(FACE_ANIMATION) || !(event.opt(FACE_ANIMATION) instanceof String value)) return;
        String next = findFace(character, outfit, value, change.optString("action", current.optString("action")));
        if (!next.isEmpty() && !next.equals(current.optString(FACE_ANIMATION, NO_EFFECT)))
            change.put(FACE_ANIMATION, next);
    }

    private void advance(JSONObject current, JSONObject changes, Set<String> used) throws Exception {
        for (String track : TRACKS) if (changes.has(track)) current.put(track, changes.getString(track));
        if (changes.has("action") && !"idle".equals(changes.getString("action")))
            remember(used, changes.getString("action"));
    }

    private String findEffect(String outfit, String requested, JSONArray effects) {
        if (effects == null || effects.length() == 0) return null;
        String direct = NO_EFFECT.equals(requested) ? requested : validated(requested, effects, null);
        if (direct != null || performance == null || outfit.isEmpty() || !requested.startsWith("intent:"))
            return direct;
        for (int i = 0; i < effects.length(); i++) {
            JSONObject effect = effects.optJSONObject(i);
            if (effect != null && performance.hasEffectFamily(effect.optString("id"), family(requested)))
                return effect.optString("id");
        }
        return null;
    }

    private static int sentenceStart(String text, JSONObject event) {
        if (!(event.opt("quote") instanceof String quote) || quote.isBlank()) return -1;
        Object occurrence = event.opt("occurrence");
        int count = occurrence == null ? 1 : occurrence instanceof Integer value ? value : 0;
        if (count < 1 || count > text.length() / quote.length()) return -1;
        int start = -quote.length();
        for (int i = 0; i < count; i++) {
            start = text.indexOf(quote, start + quote.length());
            if (start < 0) return -1;
        }
        while (start > 0) {
            char previous = text.charAt(start - 1);
            if ("「『“‘（(".indexOf(previous) >= 0
                    || previous == '"' && text.substring(0, start - 1).chars().filter(c -> c == '"').count() % 2 == 0)
                start--;
            else break;
        }
        for (int i = start - 1; i >= 0; i--) {
            char previous = text.charAt(i);
            if (previous == '\n' || previous == '\r') return start;
            if (Character.isWhitespace(previous) || Character.isSpaceChar(previous)
                    || "」』”’）)\"".indexOf(previous) >= 0) continue;
            return "。！？!?．.…".indexOf(previous) >= 0 ? start : -1;
        }
        return -1;
    }

    static int nextSpeechEnd(String spoken, int start, JSONObject plan) {
        int limit = spoken.offsetByCodePoints(start,
                Math.min(SpeechExpression.LIMIT, spoken.codePointCount(start, spoken.length())));
        var timeline = plan == null ? null : plan.optJSONArray(SENTENCE_TIMELINE);
        int length = spoken.codePointCount(0, spoken.length());
        for (int i = 0; timeline != null && i < timeline.length(); i++) {
            var event = timeline.optJSONObject(i);
            int offset = event == null ? -1 : event.optInt("source_start", -1);
            if (offset < 1 || offset >= length) continue;
            int end = spoken.offsetByCodePoints(0, offset);
            if (start < end && end < limit && !spoken.substring(start, end).isBlank()) return end;
        }
        return limit;
    }

    static int firstSpeechEnd(String spoken, JSONObject plan) {
        return nextSpeechEnd(spoken, 0, plan);
    }

    static List<SpeechExpression.Segment> speechSegments(String spoken, int offset, JSONObject plan) {
        var sentences = SpeechExpression.split(spoken, offset, true);
        if (plan == null || plan.optJSONArray(SENTENCE_TIMELINE) == null) return sentences;
        var segments = new ArrayList<SpeechExpression.Segment>();
        for (var sentence : sentences) {
            int start = sentence.start();
            while (start < sentence.end()) {
                int end = Math.min(sentence.end(), nextSpeechEnd(spoken, start, plan));
                var segment = SpeechExpression.trimmed(spoken, start, end);
                if (!segment.text().isEmpty()) segments.add(segment);
                start = end;
            }
        }
        return segments;
    }

    private static final java.util.regex.Pattern SENTENCE_END = java.util.regex.Pattern.compile(
            "[。！？!?]+[」』”’）)\"]*|\\.(?=\\s|$)|\\n");

    static int firstCallSpeechEnd(String spoken, JSONObject plan) {
        int end = firstSpeechEnd(spoken, plan);
        if (plan != null && plan.optJSONArray(SENTENCE_TIMELINE) == null
                && plan.optJSONArray("timeline") != null && plan.optJSONArray("timeline").length() > 0) {
            // Legacy middle/end events use the progress of this entire clip.
            return end;
        }
        var boundary = SENTENCE_END.matcher(spoken);
        if (boundary.find() && boundary.end() < end && !spoken.substring(0, boundary.start()).isBlank()) {
            return boundary.end();
        }
        return end;
    }

    private String findAction(String character, String outfit, String requested, JSONArray entries, Set<String> used,
                              String fallback, String requestedFace) {
        if (requested.isEmpty() || "idle".equals(requested) || used.contains(requested)) return fallback;
        String direct = validated(requested, entries, null);
        if (direct != null) return direct;
        String intent = family(requested);
        if (performance != null && !outfit.isEmpty()) {
            if (performance.available(character, outfit, "body_motion", requested))
                return used.contains(performance.sourceId(requested)) ? fallback : requested;
            String bound = performance.assetForSource(character, outfit, "body_motion", requested);
            if (!bound.isEmpty()) return used.contains(bound) ? fallback : bound;
            String faceFamily = requestedFace.startsWith("intent:") || "pair".equals(requestedFace) ? family(requestedFace) : "";
            String selected = performance.pick(character, outfit, "body_motion", intent, used, faceFamily);
            if (!selected.isEmpty()) return selected;
        }
        for (int i = 0; entries != null && i < entries.length(); i++) {
            JSONObject option = entries.optJSONObject(i);
            if (option == null || used.contains(option.optString("id"))) continue;
            JSONArray tags = option.optJSONArray("intents");
            for (int j = 0; tags != null && j < tags.length(); j++) {
                if (intent.equals(tags.optString(j))) return option.optString("id");
            }
        }
        return fallback;
    }

    private String findFace(String character, String outfit, String requested, String action) {
        if (requested.isEmpty() || performance == null || outfit.isEmpty()) return "";
        if (NO_EFFECT.equals(requested) || performance.available(character, outfit, "face_motion", requested))
            return requested;
        String bound = performance.assetForSource(character, outfit, "face_motion", requested);
        if (!bound.isEmpty()) return bound;
        boolean pair = "pair".equals(requested);
        if (pair && (action.isEmpty() || "idle".equals(action))) return "";
        return performance.pick(character, outfit, "face_motion", pair ? "" : family(requested), List.of(), action);
    }

    private String findExpression(String character, String outfit, String requested, JSONArray entries, String fallback) {
        if ("neutral".equals(requested)) return requested;
        String direct = validated(requested, entries, null);
        if (direct != null) return direct;
        if (performance == null || outfit.isEmpty() || !requested.startsWith("intent:")) return fallback;
        String selected = performance.pick(character, outfit, "expression", family(requested), List.of(), "");
        String source = performance.sourceId(selected);
        return "neutral".equals(source) ? source : validated(source, entries, fallback);
    }

    private void remember(Set<String> used, String action) {
        if (action.isEmpty()) return;
        used.add(action);
        String source = performance == null ? "" : performance.sourceId(action);
        if (!source.isEmpty()) used.add(source);
    }

    private static String family(String requested) {
        return requested.startsWith("intent:") ? requested.substring("intent:".length()) : requested;
    }

    private static String validated(String requested, JSONArray entries, String fallback) {
        for (int i = 0; entries != null && i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry != null && requested.equals(entry.optString("id"))) return requested;
        }
        return fallback;
    }
}
