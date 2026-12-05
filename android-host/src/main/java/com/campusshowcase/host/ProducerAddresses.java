package com.campusshowcase.host;

import android.content.res.AssetManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ProducerAddresses {
    static final Terms NONE = new Terms(null, "", "");
    private final Map<String, Terms> characters = new HashMap<>();

    static ProducerAddresses load(AssetManager assets) {
        try (var input = assets.open("producer_addresses.json")) {
            return new ProducerAddresses(CharacterCardFile.object(CharacterCardFile.read(input, 65536)));
        } catch (Exception error) {
            throw new IllegalStateException("Producer address rules could not be loaded", error);
        }
    }

    ProducerAddresses(JSONObject table) throws JSONException {
        var pattern = Pattern.compile("(?:" + alternatives(table.getJSONArray("protected"))
                + ")|(" + alternatives(table.getJSONArray("aliases")) + ")");
        JSONObject rows = table.getJSONObject("characters");
        var ids = rows.keys();
        while (ids.hasNext()) {
            String id = ids.next();
            JSONArray forms = rows.getJSONArray(id);
            characters.put(id, new Terms(pattern, forms.getString(0), forms.getString(1)));
        }
    }

    private static String alternatives(JSONArray rows) throws JSONException {
        var patterns = new ArrayList<String>();
        for (int i = 0; i < rows.length(); i++) patterns.add(rows.getString(i));
        return String.join("|", patterns);
    }

    Terms forCharacter(String id) { return characters.getOrDefault(id, NONE); }

    record Terms(Pattern pattern, String chinese, String japanese) {
        private String title(String language) {
            return switch (language) {
                case "zh-CN" -> chinese;
                case "ja" -> japanese;
                case "en" -> "Producer";
                default -> "";
            };
        }

        String prompt(ReplyLanguages languages) {
            if (pattern == null) return "";
            String translation = title(languages.translation());
            return "\n角色称呼制作人的硬性规则。用职位称呼用户时，台词只用「" + title(languages.reply())
                    + "」，朗读稿只用「" + title(languages.tts()) + "」"
                    + (translation.isEmpty() ? "" : "，台词译文只用「" + translation + "」")
                    + "。按字面保留完整称呼和敬称，日语逐字使用指定假名。不要改成小P、P或其他敬称。"
                    + "角色卡、世界书、关注点和历史中的称呼示例以此为准。仅在需要称呼时使用。";
        }

        Rewrite rewrite(String source, String language) {
            String title = title(language);
            if (pattern == null || title.isEmpty()) return new Rewrite(source, source, List.of());
            var matcher = pattern.matcher(source);
            var corrected = new StringBuilder();
            var edits = new ArrayList<Edit>();
            int cursor = 0;
            while (matcher.find()) {
                if (matcher.group(1) == null || title.equals(matcher.group(1))) continue;
                corrected.append(source, cursor, matcher.start());
                edits.add(new Edit(matcher.start(), matcher.end(), corrected.length(), title.length()));
                corrected.append(title);
                cursor = matcher.end();
            }
            if (edits.isEmpty()) return new Rewrite(source, source, List.of());
            return new Rewrite(source, corrected.append(source, cursor, source.length()).toString(), edits);
        }

        String normalize(String text, String language) { return rewrite(text, language).text(); }
    }

    record Edit(int start, int end, int replacementStart, int replacementLength) {}

    record Rewrite(String source, String text, List<Edit> edits) {
        private int offset(int original) {
            int shift = 0;
            for (Edit edit : edits) {
                if (original < edit.start()) break;
                if (original < edit.end()) {
                    int within = (original - edit.start()) * edit.replacementLength() / (edit.end() - edit.start());
                    return edit.replacementStart() + within;
                }
                shift = edit.replacementStart() + edit.replacementLength() - edit.end();
            }
            return original + shift;
        }

        List<SpeechExpression.Span> remap(List<SpeechExpression.Span> spans) {
            if (edits.isEmpty()) return spans;
            var corrected = new ArrayList<SpeechExpression.Span>();
            for (var span : spans) {
                int start = offset(span.start()), end = offset(span.end());
                if (start < end) corrected.add(new SpeechExpression.Span(start, end, span.emotion(), span.delivery()));
            }
            return corrected;
        }

        void remapTimeline(JSONObject plan) throws JSONException {
            JSONArray events = plan.optJSONArray("sentence_timeline");
            if (edits.isEmpty() || events == null) return;
            for (int i = 0; i < events.length(); i++) {
                JSONObject event = events.getJSONObject(i);
                int position = source.offsetByCodePoints(0, event.getInt("source_start"));
                event.put("source_start", text.codePointCount(0, offset(position)));
            }
        }
    }
}
