package com.campusshowcase.host;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class EncounterRoundControl {
    private static final int DEFAULT_MAX = 3;
    private static final int CASE_INSENSITIVE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern ONE_BEAT = Pattern.compile(
            "(?:只|仅|就)(?:回答|回复|说|讲|答|回|用)?\\s*(?:一|1)\\s*句"
                    + "|(?:^|[。！!？?；;])\\s*(?:请|麻烦)?\\s*(?:用(?:一|1)句|(?:回答|回复|说)(?:一|1)句)"
                    + "|(?:in|just|only)\\s+(?:one|a single|1)\\s+sentence\\b"
                    + "|(?:一言|一文)(?:だけ|で)", CASE_INSENSITIVE);
    private static final Pattern LINE_REQUEST = Pattern.compile("(?:回答|回复|说|讲|答|回|用)\\s*(?:一|1)\\s*句|(?:一|1)句话(?:回答|说完|说明)");
    private static final Pattern ONE_EACH = Pattern.compile(
            "(?:每人|各自?|都)(?:回答|回复|说|讲)?\\s*(?:一|1)句|\\bone sentence each\\b", CASE_INSENSITIVE);
    private static final Pattern FIRST = Pattern.compile("先|首先|まず|\\bfirst\\b", CASE_INSENSITIVE);
    private static final Pattern NEXT = Pattern.compile("再|然后|接着|随后|次に|その後|\\b(?:then|next)\\b", CASE_INSENSITIVE);
    private static final Pattern SPEAK = Pattern.compile(
            "回答|回复|回应|答复|说|讲|接(?:一|1|下|话)|答え|返事|話|言っ|\\b(?:answer|reply|speak|respond|say)\\b",
            CASE_INSENSITIVE);
    private static final Pattern NO_FOLLOWUP = Pattern.compile(
            "(?:其他人|别人|另一位|另一个人|其余人|另一人)[^，。！？\\r\\n]{0,8}(?:不许|不要|不用|别|不得)"
                    + "[^，。！？\\r\\n]{0,8}(?:插话|接话|说话|回复|回答)"
                    + "|\\b(?:nobody|no one) else (?:should |may |can )?(?:answer|reply|speak|respond)\\b",
            CASE_INSENSITIVE);
    private static final Map<String, List<String>> ADDRESS_NAMES = Map.ofEntries(
            Map.entry("amao", List.of("麻央", "Mao")),
            Map.entry("atbm", List.of("燕", "Tsubame")),
            Map.entry("fktn", List.of("琴音", "Kotone")),
            Map.entry("hmsz", List.of("美铃", "美鈴", "Misuzu")),
            Map.entry("hrnm", List.of("莉波", "姫崎莉波", "Rinami")),
            Map.entry("hski", List.of("咲季", "Saki")),
            Map.entry("hume", List.of("佑芽", "Ume")),
            Map.entry("jsna", List.of("星南", "Sena")),
            Map.entry("kcna", List.of("千奈", "倉本千奈", "China")),
            Map.entry("kllj", List.of("莉莉亚", "莉莉亞", "リーリヤ", "Lilja")),
            Map.entry("nasr", List.of("亚纱里", "亞紗里", "亜紗里", "あさり", "Asari")),
            Map.entry("shro", List.of("广", "広", "篠澤広", "Hiro")),
            Map.entry("ssmk", List.of("清夏", "紫云清夏", "紫雲清夏", "Sumika")),
            Map.entry("trda", List.of("舞蹈教练", "教练", "舞蹈教練", "教練", "ダンストレーナー", "トレーナー", "ダンスコーチ", "dance coach", "coach")),
            Map.entry("ttmr", List.of("手毬", "手鞠", "Temari")));

    record Config(int maxBeats, Map<String, Integer> allowedSpeakers, boolean allowFollowups, String namedRespondent,
                  List<String> speakerOrder, boolean singleSentence) {
        JSONObject json() throws JSONException {
            return new JSONObject().put("maxBeats", maxBeats).put("maxBeatsBySpeaker", new JSONObject(allowedSpeakers))
                    .put("allowFollowups", allowFollowups).put("namedRespondent",
                            namedRespondent.isEmpty() ? JSONObject.NULL : namedRespondent)
                    .put("speakerOrder", new JSONArray(speakerOrder)).put("singleSentence", singleSentence);
        }
    }

    static Config forTurn(Map<String, String> cast, String input) {
        var aliases = new LinkedHashMap<String, List<String>>();
        var named = new ArrayList<String>();
        for (var actor : cast.entrySet()) {
            var names = new ArrayList<>(ADDRESS_NAMES.getOrDefault(actor.getKey(), List.of()));
            names.add(actor.getKey());
            if (!actor.getValue().isBlank()) names.add(actor.getValue());
            aliases.put(actor.getKey(), names);
            if (explicitlyAddressed(input, names)) named.add(actor.getKey());
        }
        if (named.isEmpty() && NO_FOLLOWUP.matcher(input).find()) {
            var addressee = speakerIn(input.split("[，,。；;！？!?\\r\\n]", 2)[0], aliases);
            if (!addressee.isEmpty()) named.add(addressee);
        }
        String respondent = named.size() == 1 ? named.get(0) : "";
        List<String> order = respondent.isEmpty() ? requestedOrder(input, aliases) : List.of();
        boolean oneEach = respondent.isEmpty() && ONE_EACH.matcher(input).find();
        boolean one = named.size() <= 1 && (ONE_BEAT.matcher(input).find()
                || !respondent.isEmpty() && LINE_REQUEST.matcher(input).find());
        int max = !order.isEmpty() ? order.size() : oneEach ? cast.size() : one ? 1 : DEFAULT_MAX;
        var allowed = new LinkedHashMap<String, Integer>();
        for (String actor : cast.keySet()) {
            if (respondent.isEmpty() || respondent.equals(actor))
                allowed.put(actor, oneEach || !order.isEmpty() ? 1 : max);
        }
        boolean singleSentence = one || oneEach || !order.isEmpty() && LINE_REQUEST.matcher(input).find();
        return new Config(max, Map.copyOf(allowed), max > 1 && allowed.size() > 1, respondent, order, singleSentence);
    }

    private static List<String> requestedOrder(String input, Map<String, List<String>> aliases) {
        if (aliases.size() != 2) return List.of();
        var first = FIRST.matcher(input);
        if (!first.find()) return List.of();
        var next = NEXT.matcher(input);
        if (!next.find(first.end())) return List.of();
        String left = input.substring(0, next.start());
        String right = input.substring(next.end()).split("[。；;！？!?\\r\\n]", 2)[0];
        String opener = speakerIn(left, aliases);
        String responder = speakerIn(right, aliases);
        if (responder.isEmpty()) {
            int comma = Math.max(left.lastIndexOf('，'), left.lastIndexOf(','));
            if (comma > first.end()) {
                responder = speakerIn(left.substring(comma + 1) + right, aliases);
                opener = speakerIn(left.substring(0, comma), aliases);
            }
        }
        return opener.isEmpty() || responder.isEmpty() || opener.equals(responder)
                ? List.of() : List.of(opener, responder);
    }

    private static String speakerIn(String clause, Map<String, List<String>> aliases) {
        if (!SPEAK.matcher(clause).find()) return "";
        String selected = "";
        for (var actor : aliases.entrySet()) {
            boolean present = actor.getValue().stream().anyMatch(name -> Pattern.compile(
                    "(?<![a-z0-9])" + Pattern.quote(name) + "(?![a-z0-9])", CASE_INSENSITIVE).matcher(clause).find());
            if (!present) continue;
            if (!selected.isEmpty()) return "";
            selected = actor.getKey();
        }
        return selected;
    }

    private static boolean explicitlyAddressed(String input, List<String> names) {
        for (String name : names) {
            String label = Pattern.quote(name);
            var directive = Pattern.compile("(?:只(?:请|让|要|由)?|仅(?:请|由)?)\\s*@?" + label
                    + "[^，。；！？,.!?;\\r\\n]{0,10}(?:回答|回复|说|讲|答)"
                    + "|\\b(?:only|just)\\s+(?:ask |have |let )?(?:the )?@?" + label
                    + "\\b\\s+(?:should |can |will |may |to )?(?:answer|reply|speak|respond|say)\\b"
                    + "|" + label + "(?:さん)?(?:だけ|のみ)(?:が|に|は)?\\s*(?:答|返事|返答|話)", CASE_INSENSITIVE);
            if (directive.matcher(input).find()) return true;
        }
        return false;
    }

    private final Config config;
    private final Map<String, Integer> published = new LinkedHashMap<>();
    private int total;

    EncounterRoundControl(Config config) { this.config = config; }

    private int remaining(String speaker) {
        if (!config.allowFollowups() && !published.isEmpty() && !published.containsKey(speaker)) return 0;
        return Math.min(config.maxBeats() - total,
                config.allowedSpeakers().getOrDefault(speaker, 0) - published.getOrDefault(speaker, 0));
    }

    JSONObject limit(String speaker, JSONObject parsed) throws JSONException {
        if (!config.allowedSpeakers().containsKey(speaker))
            throw new InteractiveStoryGenerator.ResponseFailure("turn_speaker",
                    "Use only the turnControl speakers: " + config.allowedSpeakers().keySet() + ".");
        int available = remaining(speaker);
        if (available <= 0)
            throw new InteractiveStoryGenerator.ResponseFailure("turn_beat_limit", "Follow the turnControl Beat limits.");
        validateOrder(speaker);
        var lines = parsed.optJSONArray("lines");
        if (lines == null || !config.singleSentence() && lines.length() <= available) return parsed;
        var accepted = new JSONArray();
        for (int i = 0; i < Math.min(lines.length(), available); i++) {
            var line = lines.optJSONObject(i);
            accepted.put(config.singleSentence() && line != null ? oneSentence(line) : lines.get(i));
        }
        return new JSONObject(parsed.toString()).put("lines", accepted);
    }

    private static JSONObject oneSentence(JSONObject original) throws JSONException {
        var line = new JSONObject(original.toString());
        int displayedCount = SpeechExpression.split(line.optString("text"), 0, true).size();
        for (String field : List.of("text", "ttsText", "translation")) {
            if (!(line.opt(field) instanceof String text) || text.isBlank()) continue;
            var sentences = SpeechExpression.split(text, 0, true);
            if (sentences.size() != displayedCount && Math.max(sentences.size(), displayedCount) > 1)
                throw new InteractiveStoryGenerator.ResponseFailure("turn_sentence_limit",
                        "Return one matching sentence in the dialogue, speech and translation.");
            if (sentences.size() > 1) line.put(field, sentences.get(0).text());
        }
        return line;
    }

    void publish(String speaker, int count) throws JSONException {
        if (count <= 0 || count > remaining(speaker))
            throw new InteractiveStoryGenerator.ResponseFailure("turn_beat_limit", "Follow the turnControl Beat limits.");
        validateOrder(speaker);
        total += count;
        published.merge(speaker, count, Integer::sum);
    }

    int publishedCount() { return total; }

    private void validateOrder(String speaker) throws JSONException {
        if (!config.speakerOrder().isEmpty() && !config.speakerOrder().get(total).equals(speaker))
            throw new InteractiveStoryGenerator.ResponseFailure("turn_speaker_order",
                    "Follow turnControl.speakerOrder exactly. The next speaker is " + config.speakerOrder().get(total) + ".");
    }
}
