package com.campusshowcase.host;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

record ReplyLanguages(String reply, String tts, String translation, boolean translationOnly, String narration) {
    static final ReplyLanguages DEFAULTS = new ReplyLanguages("zh-CN", "zh-CN", "none", false);
    static final String OPEN = "<reply_languages>", CLOSE = "</reply_languages>";
    private static final Set<String> LANGUAGES = Set.of("zh-CN", "en", "ja");
    static final String FOLLOW_REPLY = "reply";

    ReplyLanguages(String reply, String tts, String translation, boolean translationOnly) {
        this(reply, tts, translation, translationOnly, FOLLOW_REPLY);
    }
    private static final Pattern REFERENCES = Pattern.compile("https?://\\S+|`[^`]*`|\\[[^\\[\\]\\r\\n]+\\]");
    private static final Pattern QUOTES = Pattern.compile("「[^「」]*」|“[^“”]*”|\"[^\"\\r\\n]*\"");
    private static final Pattern SENTENCE_MARKS = Pattern.compile(QUOTES.pattern()
            + "|([。！？!?\\r\\n]+|\\.(?=\\s|$))");
    private static final Pattern HIRAGANA = Pattern.compile("[\\u3041-\\u3096]");
    private static final Pattern KANA = Pattern.compile("[\\u3041-\\u3096\\u30A1-\\u30FA\\uFF66-\\uFF9D]");
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern LATIN = Pattern.compile("[A-Za-z]+(?:['’][A-Za-z]+)?");
    private static final Pattern CHINESE = Pattern.compile("谢谢|你好|再见|对不起|没关系|我们|你们|他们|为什么|因为|已经|现在|没有|不要|这样|那个|一个|一起|准备好了|准备好啦|把歌词|按段落|请把|我刚才|你刚才|再说一遍|什么|怎么|但是|如果|觉得|喜欢|请问|真的|不是|不能|就是|可以|的话|了吗");
    private static final Pattern SIMPLIFIED = Pattern.compile("[这没们为过时还让别从吗]");
    private static final Set<String> ENGLISH = Set.of("i you we they he she it the a an is are am was were have has will would can could do does not and but because with your my our to for of this that let let's i'm it's don't can't you're thanks thank hello yes no good morning welcome sorry goodbye okay please".split(" "));

    static ReplyLanguages read(JSONObject value) throws B6Client.Failure {
        if (value == null) return DEFAULTS;
        boolean hasNarration = value.has("narration");
        if (value.length() != (hasNarration ? 5 : 4) || !(value.opt("translation_only") instanceof Boolean only))
            throw new B6Client.Failure(422, "invalid_reply_languages");
        String narration = !hasNarration || FOLLOW_REPLY.equals(value.opt("narration"))
                ? FOLLOW_REPLY : language(value, "narration", false);
        return new ReplyLanguages(language(value, "reply", false), language(value, "tts", false),
                language(value, "translation", true), only, narration);
    }

    private static String language(JSONObject value, String key, boolean optional) throws B6Client.Failure {
        Object raw = value.opt(key);
        if (raw instanceof String code && (LANGUAGES.contains(code) || optional && "none".equals(code))) return code;
        throw new B6Client.Failure(422, "invalid_reply_languages");
    }

    JSONObject json() throws JSONException {
        return PhoneClient.object("reply", reply, "tts", tts, "translation", translation,
                "translation_only", translationOnly, "narration", narration);
    }

    String narrationLanguage() { return FOLLOW_REPLY.equals(narration) ? reply : narration; }

    boolean separateSpeech() { return !tts.equals(reply); }

    private boolean separateTranslation() { return !"none".equals(translation) && !translation.equals(reply); }

    boolean translationOnlyEnabled() { return translationOnly && !"none".equals(translation); }

    String callCaption(String original, JSONObject presentation) {
        if (!separateTranslation()) return original;
        String translated = translation.equals(text(presentation, "translation_language"))
                ? languageText(text(presentation, "translation_text"), translation) : "";
        if (translationOnlyEnabled()) return translated;
        return translated.isEmpty() ? original : original + "\n\n" + translated;
    }

    String prompt() {
        var rules = new StringBuilder("本轮回复语言为强制设置。正文的角色台词必须使用")
                .append(name(reply)).append("（").append(reply).append("）。")
                .append("即使用户换语言或要求换语言，也必须遵守。角色卡、世界书、关注点、历史和工具结果只提供参考。")
                .append("可保留必要的人名、原样引用、链接和文件名，禁止在正文再输出另一种语言版本。")
                .append("旁白 narration 和心理活动 inner_thought 必须使用")
                .append(name(narrationLanguage())).append("（").append(narrationLanguage()).append("）。");
        var fields = new StringJoiner("，");
        if (separateSpeech()) fields.add("tts_text 是同一段台词的完整" + name(tts) + "朗读稿");
        if (separateTranslation() && !translation.equals(tts))
            fields.add("translation_text 是同一段台词的完整" + name(translation) + "译文");
        if (fields.length() > 0) {
            rules.append("正文之后必须另起一行输出 ").append(OPEN).append("…").append(CLOSE)
                    .append("，标签内是 JSON 对象，").append(fields)
                    .append("。完整保留原文含义、语气和细节。各字段只写指定语言的自然文本，不得复制其他语种正文或增加说明。没有台词时省略该对象。");
        }
        return rules.toString();
    }

    private static String name(String code) {
        return switch (code) {
            case "en" -> "英语";
            case "ja" -> "日语";
            default -> "简体中文";
        };
    }

    static final String NARRATION_RULES = """

            正文只写角色说出口的台词。需要表现角色时，在台词之后另起一行输出 <narration>{"narration":"简短的动作或场景","inner_thought":"角色未说出口的想法"}</narration>。
            两个字段使用设定的旁白和心理活动语言，写虚构角色实际可呈现的细节，保持简短。在台词、朗读稿和台词译文中不重复这两个字段。
            """;
    static final String NARRATION_REQUIRED = """

            本轮已开启角色旁白。每条有台词的回复必须带一个完整的 <narration> JSON 标签，至少写一句与本轮有关的角色动作或神态。
            角色有未说出口的想法时写在 inner_thought 中，可留空。即使是简短问候也给一个自然的神态或动作。JSON 放在标签内，不用 Markdown 代码围栏。
            """;

    int missingNarration(JSONObject value, boolean required) {
        String scene = narrationText(value, "narration");
        String thought = narrationText(value, "inner_thought");
        return (required && scene.isEmpty() || wrongLanguage(scene, narrationLanguage()) ? 1 : 0)
                + (wrongLanguage(thought, narrationLanguage()) ? 1 : 0);
    }

    private static String narrationText(JSONObject value, String key) {
        String text = text(value, key);
        return text.length() <= 600 ? text : "";
    }

    record Output(ProducerAddresses.Rewrite speech, JSONObject presentation, List<SpeechExpression.Span> spans) {
        String spoken() { return speech.text(); }
    }

    int missingFields(Output output, boolean localizeSpeech) {
        boolean missingSpeech = separateSpeech() && output.spoken().isEmpty();
        boolean missingTranslation = separateTranslation() && text(output.presentation(), "translation_text").isEmpty();
        return (missingSpeech && !localizeSpeech ? 1 : 0)
                + (missingTranslation && !(localizeSpeech && translation.equals(tts)) ? 1 : 0);
    }

    Output withLocalizedSpeech(Output output, String localizedSpeech, ProducerAddresses.Terms address) throws JSONException {
        var speech = address.rewrite(speechSource(localizedSpeech, address), tts);
        if (speech.text().isEmpty()) return output;
        JSONObject presentation = output.presentation().put("tts_text", speech.text());
        if (translation.equals(tts)) presentation.put("translation_text", speech.text()).put("translation_language", tts);
        return new Output(speech, presentation, List.of());
    }

    Output output(List<CharacterState.ReplyStream.Result> parts) throws JSONException {
        return output(parts, ProducerAddresses.NONE);
    }

    Output output(List<CharacterState.ReplyStream.Result> parts, ProducerAddresses.Terms address) throws JSONException {
        var spoken = new StringJoiner("\n");
        var translated = new StringJoiner("\n");
        var narration = new StringJoiner("\n");
        var thoughts = new StringJoiner("\n");
        var spans = new ArrayList<SpeechExpression.Span>();
        boolean speechComplete = true, translationComplete = true;
        for (var part : parts) {
            if (part.text().isEmpty()) continue;
            String scene = languageText(narrationText(part.narration(), "narration"), narrationLanguage());
            if (!scene.isEmpty()) narration.add(scene);
            String thought = languageText(narrationText(part.narration(), "inner_thought"), narrationLanguage());
            if (!thought.isEmpty()) thoughts.add(thought);
            String speech = separateSpeech() ? speechSource(part.ttsText(), address) : part.text();
            if (speech.isEmpty() && translation.equals(tts)) speech = speechSource(part.translationText(), address);
            if (speech.isEmpty()) speechComplete = false;
            int offset = spoken.length() == 0 ? 0 : spoken.length() + 1;
            for (var cue : SpeechExpression.resolve(speech, part.cues())) {
                spans.add(new SpeechExpression.Span(offset + cue.start(), offset + cue.end(),
                        cue.emotion(), cue.delivery()));
            }
            spoken.add(speech);
            if (!"none".equals(translation)) {
                String text = translation.equals(reply) ? part.text()
                        : translation.equals(tts) ? speech : part.translationText();
                text = languageText(address.normalize(text, translation), translation);
                if (text.isEmpty()) translationComplete = false;
                translated.add(text);
            }
        }
        var speech = address.rewrite(speechComplete ? spoken.toString() : "", tts);
        String spokenText = speech.text();
        JSONObject presentation = new JSONObject();
        if (narration.length() > 0) presentation.put("narration", narration.toString());
        if (thoughts.length() > 0) presentation.put("inner_thought", thoughts.toString());
        if (separateSpeech() && !spokenText.isEmpty()) presentation.put("tts_text", spokenText);
        if (translationComplete && translated.length() > 0) {
            presentation.put("translation_text", translated.toString());
            presentation.put("translation_language", translation);
        }
        if (!speechComplete) spans.clear();
        var adjusted = speech.remap(spans);
        if (!adjusted.isEmpty()) presentation.put("speech_cues", SpeechExpression.writeCues(spokenText, adjusted));
        return new Output(speech, presentation, adjusted);
    }

    private String speechSource(String value, ProducerAddresses.Terms address) {
        return wrongLanguage(address.normalize(value, tts), tts) ? "" : value.trim();
    }

    static String languageText(String value, String language) {
        return wrongLanguage(value, language) ? "" : value.trim();
    }

    static boolean wrongLanguage(String value, String language) {
        if (!LANGUAGES.contains(language)) return false;
        String body = REFERENCES.matcher(value).replaceAll(" ").strip();
        var marks = SENTENCE_MARKS.matcher(body);
        int start = 0;
        while (marks.find()) {
            if (marks.group(1) == null) continue;
            if (wrongSentence(body.substring(start, marks.start()), language)) return true;
            start = marks.end();
        }
        return wrongSentence(body.substring(start), language) || wrongSentence(body, language);
    }

    private static boolean wrongSentence(String body, String language) {
        body = body.trim();
        if (!QUOTES.matcher(body).matches()) body = QUOTES.matcher(body).replaceAll(" ");
        int hiragana = count(HIRAGANA, body);
        int kana = count(KANA, body);
        int han = count(HAN, body);
        int words = 0, latin = 0, english = 0;
        boolean lowerCaseWord = false;
        var matches = LATIN.matcher(body.replace('’', '\''));
        while (matches.find()) {
            words++;
            latin += matches.end() - matches.start();
            String word = matches.group();
            lowerCaseWord |= Character.isLowerCase(word.charAt(0));
            if (ENGLISH.contains(word.toLowerCase(Locale.ROOT))) english++;
        }
        int chinese = count(CHINESE, body);
        int simplified = count(SIMPLIFIED, body);
        // Match the CampusChat language guard: a name or a short ambiguous interjection can pass.
        if (hiragana >= 2 && kana + han >= latin && (chinese == 0 || kana >= chinese * 5)) return !"ja".equals(language);
        if (hiragana == 0 && han >= 2 && (chinese >= 1 || simplified >= 3) && han >= latin / 2)
            return !"zh-CN".equals(language);
        if (latin > (kana + han) * 2 && (english >= 1 || words >= 3 && lowerCaseWord))
            return !"en".equals(language);
        return "en".equals(language) && kana + han >= 4 && kana + han > latin * 2;
    }

    private static int count(Pattern pattern, String value) {
        var matches = pattern.matcher(value);
        int count = 0;
        while (matches.find()) count++;
        return count;
    }

    static String text(JSONObject object, String key) {
        return object != null && object.opt(key) instanceof String text ? text.trim() : "";
    }
}
