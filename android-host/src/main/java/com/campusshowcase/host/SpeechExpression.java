package com.campusshowcase.host;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class SpeechExpression {
    static final String OPEN = "<speech_cues>";
    static final String CLOSE = "</speech_cues>";
    private static final Set<String> EMOTIONS = Set.of(
            "happy", "sad", "angry", "relaxed", "calm", "curious", "worried", "hopeful", "excited",
            "confident", "shy", "surprised", "empathetic", "friendly", "grateful", "relieved",
            "nervous", "sarcastic", "neutral");
    private static final Map<String, String> DIRECTIONS = Map.of("whisper", "whispering", "emphasis", "emphasis",
            "soft", "soft tone", "fast", "fast", "slow", "slow speech", "stress", "stress", "forceful", "forceful");
    private static final Set<String> S2_MODELS = Set.of("s2-pro", "s2.1-pro", "s2.1-pro-free");
    private static final Pattern MARKUP = Pattern.compile(
            "(?i)</?[a-z][^<>\\r\\n]*>|https?://[^\\s<>）)]+|\\]\\([^\\r\\n)]*\\)|"
                    + "\\[(?:" + String.join("|", EMOTIONS) + "|" + String.join("|", DIRECTIONS.keySet())
                    + "|" + String.join("|", DIRECTIONS.values()) + ")\\]");
    private static final String PAUSES = ",.!?;:，。！？；：、…’'-";
    static final String RULES = """
            正常输出角色台词。需要声音表演时，为朗读内容选择可选的情绪和说话方式。日常语气可省略提示。创作关注点用于理解本轮场景。遵循当前输出格式。
            需要语音提示时，在台词末尾另起一行输出 <speech_cues>[{"quote":"朗读稿短句","occurrence":1,"delivery":"soft"}]</speech_cues>。有独立朗读稿时 quote 只引用 tts_text，否则引用可见台词。quote 必须逐字匹配，occurrence 从 1 起算。最多 16 条，emotion 和 delivery 可各自省略，提示范围不要重叠。语音提示与状态更新分别使用各自的标签。只输出工具请求时省略语音提示。不要在任何台词文本中插入语音标签。
            emotion 可选 happy, sad, angry, relaxed, calm, curious, worried, hopeful, excited, confident, shy, surprised, empathetic, friendly, grateful, relieved, nervous, sarcastic, neutral。
            delivery 可选 whisper, emphasis, soft, fast, slow, stress, forceful。
            """;

    // Offsets in persisted Android messages are UTF-16 indices, as used by String.substring.
    record Span(int start, int end, String emotion, String delivery) {}

    record Segment(String text, int start) {
        int end() { return start + text.length(); }
    }

    static List<Span> resolve(String text, JSONArray cues) {
        var spans = new ArrayList<Span>();
        for (int i = 0; cues != null && i < Math.min(16, cues.length()); i++) {
            JSONObject cue = cues.optJSONObject(i);
            if (cue == null || !(cue.opt("quote") instanceof String quote) || quote.isBlank()) continue;
            Object occurrence = cue.opt("occurrence");
            // The quote must occur at least once and every non-overlapping match consumes its length.
            int count = occurrence == null ? 1 : occurrence instanceof Integer value ? value : 0;
            if (count < 1 || count > text.length() / quote.length()) continue;
            int start = -quote.length();
            for (int found = 0; found < count; found++) {
                start = text.indexOf(quote, start + quote.length());
                if (start == -1) break;
            }
            if (start >= 0) add(spans, start, start + quote.length(), cue);
        }
        return ordered(spans);
    }

    static List<Span> readSpans(JSONArray stored) {
        var spans = new ArrayList<Span>();
        for (int i = 0; stored != null && i < stored.length(); i++) {
            JSONObject span = stored.optJSONObject(i);
            if (span == null) continue;
            int start = span.optInt("start", -1), end = span.optInt("end", -1);
            if (start >= 0 && end > start) add(spans, start, end, span);
        }
        return ordered(spans);
    }

    private static void add(List<Span> spans, int start, int end, JSONObject cue) {
        String emotion = cue.optString("emotion");
        String delivery = cue.optString("delivery");
        if (!EMOTIONS.contains(emotion)) emotion = "";
        if (!DIRECTIONS.containsKey(delivery)) delivery = "";
        if (!emotion.isEmpty() || !delivery.isEmpty()) spans.add(new Span(start, end, emotion, delivery));
    }

    private static List<Span> ordered(List<Span> spans) {
        spans.sort(Comparator.comparingInt(Span::start).thenComparingInt(Span::end));
        var result = new ArrayList<Span>();
        int end = 0;
        for (Span span : spans) {
            if (span.start() < end) continue;
            result.add(span);
            end = span.end();
        }
        return result;
    }

    static JSONArray writeSpans(List<Span> spans) throws JSONException {
        var result = new JSONArray();
        for (Span span : spans) {
            result.put(new JSONObject().put("start", span.start()).put("end", span.end())
                    .put("emotion", span.emotion()).put("delivery", span.delivery()));
        }
        return result;
    }

    static JSONArray writeCues(String spoken, List<Span> spans) throws JSONException {
        var result = new JSONArray();
        for (Span span : spans) {
            var cue = new JSONObject().put("start", spoken.codePointCount(0, span.start()))
                    .put("end", spoken.codePointCount(0, span.end()));
            if (!span.emotion().isEmpty()) cue.put("emotion", span.emotion());
            if (!span.delivery().isEmpty()) cue.put("delivery", span.delivery());
            result.put(cue);
        }
        return result;
    }

    static List<Span> messageSpans(JSONObject message, String spoken) {
        JSONObject presentation = message.optJSONObject("presentation");
        JSONArray cues = presentation == null ? null : presentation.optJSONArray("speech_cues");
        if (cues == null) return readSpans(message.optJSONArray("speech_spans"));
        var spans = new ArrayList<Span>();
        int length = spoken.codePointCount(0, spoken.length());
        for (Span cue : readSpans(cues)) {
            if (cue.end() <= length) {
                spans.add(new Span(spoken.offsetByCodePoints(0, cue.start()), spoken.offsetByCodePoints(0, cue.end()),
                        cue.emotion(), cue.delivery()));
            }
        }
        return spans;
    }

    static String spokenText(JSONObject message) {
        String text = ReplyLanguages.text(message.optJSONObject("presentation"), "tts_text");
        return text.isEmpty() ? message.optString("content") : text;
    }

    static List<Span> project(List<Span> spans, Segment segment) {
        var result = new ArrayList<Span>();
        for (Span span : spans) {
            int start = Math.max(span.start(), segment.start());
            int end = Math.min(span.end(), segment.end());
            if (start < end) result.add(new Span(start - segment.start(), end - segment.start(),
                    span.emotion(), span.delivery()));
        }
        return result;
    }

    static final int LIMIT = 600;
    static final int START_BUFFER = 3;
    private static final String SENTENCE_MARKS = "。！？!?．";
    private static final String CLOSING_MARKS = "」』”’）)]】》〉\"'";

    static int firstEnd(String text) {
        return text.offsetByCodePoints(0, Math.min(LIMIT, text.codePointCount(0, text.length())));
    }

    static List<Segment> split(String text, int offset, boolean sentences) {
        var result = new ArrayList<Segment>();
        int start = offset, count = 0;
        for (int pos = offset; pos < text.length();) {
            int ch = text.codePointAt(pos);
            pos += Character.charCount(ch);
            count++;
            boolean boundary = sentences && sentenceEnd(text, pos, ch);
            if (boundary && ch != '\n' && ch != '\r') {
                while (pos < text.length() && count < LIMIT) {
                    int mark = text.codePointAt(pos);
                    if (SENTENCE_MARKS.indexOf(mark) < 0 && CLOSING_MARKS.indexOf(mark) < 0 && mark != '.') break;
                    pos += Character.charCount(mark);
                    count++;
                }
            }
            if (boundary || count == LIMIT || pos == text.length()) {
                Segment segment = trimmed(text, start, pos);
                if (!segment.text().isEmpty() && (!sentences || !render(segment.text(), List.of(), "", "").isEmpty()))
                    result.add(segment);
                start = pos;
                count = 0;
            }
        }
        return result;
    }

    private static boolean sentenceEnd(String text, int next, int mark) {
        if (SENTENCE_MARKS.indexOf(mark) >= 0 || mark == '\n' || mark == '\r') return true;
        if (mark != '.') return false;
        return next == text.length() || space(text.charAt(next)) || CLOSING_MARKS.indexOf(text.charAt(next)) >= 0;
    }

    static Segment trimmed(String text, int start, int end) {
        while (start < end && space(text.charAt(start))) start++;
        while (end > start && space(text.charAt(end - 1))) end--;
        return new Segment(text.substring(start, end), start);
    }

    private static boolean space(char ch) {
        return Character.isWhitespace(ch) || Character.isSpaceChar(ch) || ch == '\u0085';
    }

    static Segment sourceSegment(String content, String text, JSONObject request) {
        if (text.isBlank() || text.codePointCount(0, text.length()) > LIMIT) return null;
        int offset;
        if (request.has("source_start")) {
            int start = request.optInt("source_start", -1);
            if (start < 0 || start > content.codePointCount(0, content.length())) return null;
            offset = content.offsetByCodePoints(0, start);
        } else {
            offset = content.indexOf(text);
        }
        return offset < 0 || !content.startsWith(text, offset) ? null : new Segment(text, offset);
    }

    static String render(String text, List<Span> spans, String provider, String model) {
        // Remove markup without changing the cue offsets into the original dialogue.
        var masked = new StringBuilder(text);
        var markup = MARKUP.matcher(text);
        while (markup.find()) {
            for (int index = markup.start(); index < markup.end(); index++) masked.setCharAt(index, '\0');
        }
        String source = masked.toString();
        String spoken = clean(source, 0, source.length()).strip();
        if (spoken.codePoints().noneMatch(Character::isLetterOrDigit)) return "";
        if ("soniox".equals(provider) && PhoneProviders.SONIOX_MODEL.equals(model))
            return soniox(spoken, text.length(), spans);
        if (!"fish".equals(provider) || spans.isEmpty()) return spoken;
        String name = model.trim().toLowerCase(Locale.ROOT);
        boolean drama = "drama-3".equals(name);
        if (!drama && !S2_MODELS.contains(name)) return spoken;
        var out = new StringBuilder();
        int offset = 0;
        for (Span span : spans) {
            if (span.start() < offset || span.end() > text.length()) continue;
            String segment = clean(source, span.start(), span.end());
            if (segment.codePoints().noneMatch(Character::isLetterOrDigit)) continue;
            String delivery = span.delivery();
            if (drama) {
                if (!DIRECTIONS.containsKey(delivery)) continue;
                out.append(clean(source, offset, span.start())).append('<').append(delivery).append('>')
                        .append(segment).append("</").append(delivery).append('>');
            } else {
                boolean emotion = EMOTIONS.contains(span.emotion()), direction = DIRECTIONS.containsKey(delivery);
                if (!emotion && !direction) continue;
                out.append(clean(source, offset, span.start()));
                if (emotion) out.append('[').append(span.emotion()).append(']');
                if (direction) out.append('[').append(DIRECTIONS.get(delivery)).append(']');
                out.append(segment);
                if (clean(source, span.end(), source.length()).codePoints().anyMatch(Character::isLetterOrDigit))
                    out.append("[neutral]");
            }
            offset = span.end();
        }
        return out.append(clean(source, offset, source.length())).toString().strip();
    }

    private static String soniox(String spoken, int textLength, List<Span> spans) {
        if (spans.size() != 1 || spans.get(0).start() != 0 || spans.get(0).end() != textLength) return spoken;
        Span span = spans.get(0);
        String emotion = switch (span.emotion()) {
            case "happy", "sad", "angry", "calm", "curious", "excited", "surprised", "relieved",
                    "nervous", "sarcastic" -> span.emotion();
            case "shy" -> "hesitantly";
            case "worried" -> "nervous";
            case "friendly", "empathetic", "grateful" -> "warm";
            default -> "";
        };
        String delivery = switch (span.delivery()) {
            case "whisper" -> "whispering";
            case "soft" -> "softly";
            case "fast" -> "quickly";
            case "slow" -> "slowly";
            default -> "";
        };
        String emotionTag = emotion.isEmpty() ? "" : "[" + emotion + "] ";
        String deliveryTag = delivery.isEmpty() ? "" : "[" + delivery + "] ";
        return emotionTag + deliveryTag + spoken;
    }

    private static String clean(String text, int start, int end) {
        var result = new StringBuilder();
        for (int i = start; i < end; ) {
            int point = text.codePointAt(i);
            i += Character.charCount(point);
            int type = Character.getType(point);
            if (Character.isLetterOrDigit(point) || PAUSES.indexOf(point) >= 0 || point == '\n'
                    || ((type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK)
                        && !(point >= 0xfe00 && point <= 0xfe0f || point >= 0xe0100 && point <= 0xe01ef))) {
                result.appendCodePoint(point);
            } else if (Character.isWhitespace(point) || Character.isSpaceChar(point)) {
                result.append(' ');
            }
        }
        return result.toString();
    }
}
