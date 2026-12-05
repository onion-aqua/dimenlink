package com.campusshowcase.host;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class CanonKnowledgeRetriever {
    private static final String ASSET = "canon-knowledge-v1.json";
    private static final Set<String> NON_TOPICS = Set.of("hi", "hello", "hey", "thanks", "you", "what", "the", "and",
            "how", "are", "is", "it", "can", "did", "we", "你好", "早上好", "早安", "晚上好", "谢谢", "嗨", "哈喽",
            "こんにちは", "おはよう", "こんばんは", "ありがとう", "안녕", "안녕하세요", "감사합니다");
    private static final Pattern RUNS = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final List<String> RELATION_TOPICS = List.of("关系", "相处", "熟吗", "朋友", "関係", "仲",
            "친구", "관계", "relationship", "get along", "friends");
    private static volatile CanonKnowledgeRetriever packaged;

    record Query(String characterId, String input, String recentTopic, String sceneId, String activity,
                 Set<String> relatedCharacters, int storyProgress) {}

    record Hit(Entry entry, double score) {
        String id() { return entry.id(); }

        boolean shareable(List<Query> participants) {
            return !"private".equals(entry.scope()) && participants.stream().allMatch(entry::visible);
        }

        JSONObject reference() throws JSONException {
            return new JSONObject().put("id", entry.id()).put("category", entry.category())
                    .put("title", entry.title()).put("content", entry.content()).put("sourceId", entry.sourceId())
                    .put("sourceLocator", entry.sourceLocator()).put("sourceType", entry.sourceType())
                    .put("confidence", entry.confidence()).put("conflictGroup", entry.conflictGroup());
        }
    }

    private record Entry(String id, String category, String title, String content, String sourceId, Object sourceLocator,
                         String sourceType, String confidence, String scope, List<String> subjects, List<String> knownBy,
                         List<String> related, List<String> scenes, List<String> activities, List<String> keywords,
                         String conflictGroup, int spoilerLevel, int minProgress, Map<String, Integer> terms, int length) {
        boolean visible(Query query) {
            if (query.storyProgress() < minProgress || spoilerLevel > 0 && minProgress <= 0) return false;
            return switch (scope) {
                case "global" -> subjects.isEmpty() || subjects.contains(query.characterId());
                case "character_known", "private" -> knownBy.contains(query.characterId());
                default -> false;
            };
        }
    }

    private final List<Entry> entries;
    private final Map<String, Integer> documentFrequency = new HashMap<>();
    private final double averageLength;

    CanonKnowledgeRetriever(JSONObject index) {
        var all = new ArrayList<Entry>();
        JSONArray rows = index.optInt("schemaVersion") == 1 ? index.optJSONArray("entries") : null;
        for (int i = 0; rows != null && i < rows.length(); i++) {
            var row = rows.optJSONObject(i);
            if (row == null) continue;
            var entry = read(row);
            if (entry != null) all.add(entry);
        }
        entries = List.copyOf(all);
        int total = 0;
        for (Entry entry : entries) {
            total += entry.length();
            for (String term : entry.terms().keySet()) documentFrequency.merge(term, 1, Integer::sum);
        }
        averageLength = Math.max(1, (double)total / Math.max(1, entries.size()));
    }

    static CanonKnowledgeRetriever forApp(Context context) {
        var result = packaged;
        if (result != null) return result;
        synchronized (CanonKnowledgeRetriever.class) {
            if (packaged != null) return packaged;
            try (var input = context.getAssets().open(ASSET)) {
                packaged = new CanonKnowledgeRetriever(new JSONObject(
                        new String(CharacterCardFile.read(input, 2 * 1024 * 1024), StandardCharsets.UTF_8)));
            } catch (IOException | JSONException error) {
                Log.w("CampusWorld", "Canon knowledge index unavailable", error);
                packaged = new CanonKnowledgeRetriever(new JSONObject());
            }
            return packaged;
        }
    }

    List<Hit> search(Query query, int limit) {
        if (limit <= 0 || entries.isEmpty()) return List.of();
        String input = normalize(query.input()), recent = normalize(query.recentTopic());
        var inputTerms = terms(input);
        var recentTerms = terms(recent);
        boolean relationQuestion = RELATION_TOPICS.stream().anyMatch(term -> containsKeyword(input, term));
        boolean onlyGreeting = NON_TOPICS.contains(input.strip().replaceAll("[\\p{P}\\p{S}]+$", ""));
        if (onlyGreeting || inputTerms.isEmpty() && recentTerms.isEmpty() && query.relatedCharacters().isEmpty())
            return List.of();
        var hits = new ArrayList<Hit>();
        for (Entry entry : entries) {
            if (!entry.visible(query)) continue;
            boolean relation = !query.relatedCharacters().isEmpty()
                    && entry.related().stream().anyMatch(query.relatedCharacters()::contains);
            double inputMatch = score(entry, inputTerms);
            double recentMatch = score(entry, recentTerms);
            boolean keywordMatch = entry.keywords().stream().anyMatch(keyword -> containsKeyword(input, keyword));
            boolean topicMatch = entry.keywords().stream().anyMatch(keyword -> containsKeyword(recent, keyword));
            if (!relation && !keywordMatch && inputMatch == 0 && !topicMatch && recentMatch < 1.4) continue;
            double relevance = inputMatch + .35 * recentMatch + (keywordMatch ? 2.2 : 0) + (topicMatch ? .4 : 0);
            boolean relationship = "character_relationship".equals(entry.category());
            if (relation) relevance += relationship ? 3.5 : 1;
            else if (relationship && relationQuestion && keywordMatch) relevance += 2;
            if (entry.scenes().contains(query.sceneId())) relevance += .7;
            if (entry.activities().contains(query.activity())) relevance += .7;
            hits.add(new Hit(entry, relevance * quality(entry.sourceType(), entry.confidence())));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed().thenComparing(hit -> hit.entry().id()));
        return List.copyOf(hits.subList(0, Math.min(limit, hits.size())));
    }

    List<String> visibleRelationshipSummaries(String character, int progress) {
        var viewer = new Query(character, "", "", "", "", Set.of(), progress);
        return entries.stream().filter(entry -> "character_relationship".equals(entry.category()))
                .filter(entry -> !"private".equals(entry.scope()) && entry.subjects().contains(character)
                        && entry.visible(viewer))
                .map(Entry::content).distinct().limit(2).collect(Collectors.toList());
    }

    private double score(Entry entry, Map<String, Integer> terms) {
        double score = 0;
        double lengthFactor = 1.2 * (.25 + .75 * entry.length() / averageLength);
        for (String term : terms.keySet()) {
            int count = entry.terms().getOrDefault(term, 0);
            if (count == 0) continue;
            int frequency = documentFrequency.get(term);
            double idf = Math.log1p((entries.size() - frequency + .5) / (frequency + .5));
            score += idf * count * 2.2 / (count + lengthFactor);
        }
        return score;
    }

    private static Entry read(JSONObject row) {
        String id = row.optString("id"), title = row.optString("title"), content = row.optString("content");
        String sourceId = row.optString("sourceId"), sourceType = row.optString("sourceType"),
                confidence = row.optString("confidence");
        if (id.isBlank() || title.isBlank() || content.isBlank() || sourceId.isBlank() || quality(sourceType, confidence) == 0)
            return null;
        var keywords = strings(row.optJSONArray("keywords")).stream().map(CanonKnowledgeRetriever::normalize).collect(Collectors.toList());
        var activities = strings(row.optJSONArray("activityTags"));
        var vocabulary = terms(normalize(title + " " + String.join(" ", keywords) + " "
                + String.join(" ", activities) + " " + content));
        return new Entry(id, row.optString("category"), title, content, sourceId, row.opt("sourceLocator"), sourceType,
                confidence, row.optString("knowledgeScope"), strings(row.optJSONArray("characterIds")),
                strings(row.optJSONArray("knownBy")), strings(row.optJSONArray("relatedCharacters")),
                strings(row.optJSONArray("sceneIds")), activities, keywords,
                row.isNull("conflictGroup") ? null : row.optString("conflictGroup"), row.optInt("spoilerLevel"),
                row.optInt("minStoryProgress"), vocabulary, vocabulary.values().stream().mapToInt(Integer::intValue).sum());
    }

    private static double quality(String sourceType, String confidence) {
        if (confidence.equals("unknown") || confidence.equals("unverified")) return 0;
        return switch (sourceType) {
            case "canon_explicit" -> 1.2;
            case "corpus_summary" -> 1.0;
            case "character_card" -> .9;
            case "inferred", "gameplay_authored" -> .6;
            default -> 0;
        };
    }

    private static String normalize(String text) {
        return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static boolean containsKeyword(String text, String keyword) {
        if (keyword.length() < 2 || NON_TOPICS.contains(keyword)) return false;
        if (keyword.codePoints().anyMatch(CanonKnowledgeRetriever::eastAsian)) return text.contains(keyword);
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(keyword) + "(?![\\p{L}\\p{N}])")
                .matcher(text).find();
    }

    private static Map<String, Integer> terms(String text) {
        var counts = new HashMap<String, Integer>();
        var matcher = RUNS.matcher(text);
        while (matcher.find()) {
            int[] characters = matcher.group().codePoints().toArray();
            for (int start = 0; start < characters.length;) {
                boolean asian = eastAsian(characters[start]);
                int end = start + 1;
                while (end < characters.length && eastAsian(characters[end]) == asian) end++;
                if (asian) {
                    for (int i = start; i + 1 < end; i++) add(counts, new String(characters, i, 2));
                } else if (end - start >= 2) add(counts, new String(characters, start, end - start));
                start = end;
            }
        }
        return counts;
    }

    private static void add(Map<String, Integer> counts, String term) {
        if (!NON_TOPICS.contains(term)) counts.merge(term, 1, Integer::sum);
    }

    private static boolean eastAsian(int character) {
        return switch (Character.UnicodeScript.of(character)) {
            case HAN, HIRAGANA, KATAKANA, HANGUL -> true;
            default -> false;
        };
    }

    static List<String> strings(JSONArray values) {
        var result = new ArrayList<String>();
        for (int i = 0; values != null && i < values.length(); i++)
            if (values.opt(i) instanceof String text && !text.isBlank()) result.add(text);
        return List.copyOf(result);
    }
}
