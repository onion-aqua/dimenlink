package com.campusshowcase.host;

import org.json.JSONObject;
import org.json.JSONTokener;

record LifeReply(boolean send, String intent, String text, String speech, String translation) {
    static final String INSTRUCTIONS = """
            这是角色主动联系机会。最后一条输入是应用提供的情境，用户没有说这句话。
            根据当前活动、角色关系、近期对话和状态决定是否主动发一条即时消息。缺乏具体理由时应保持沉默。
            时间窗口是模拟安排。人物资料未确认的比赛、活动和剧情不得当成原作事实。不要推动剧情或改变角色状态。
            避免重复历史问候、催促未回复的用户或逐字照搬日程。正文最多 180 个字符。
            按本轮设定的语言输出。忽略前文的输出标签格式要求，这次只返回一个 JSON 对象。
            字段为 should_send（布尔值）、intent（share、check_in、continue、occasion 或 none）、
            message（角色直接对用户说的话）、tts_text（异语朗读稿）、translation_text（异语译文）。
            没有发送意愿时使用 false、none 和空字符串。无对应语言设置时朗读稿及译文可留空。
            """;

    static LifeReply read(String response, ReplyLanguages language) throws Exception {
        return read(response, language, ProducerAddresses.NONE);
    }

    static LifeReply read(String response, ReplyLanguages language, ProducerAddresses.Terms address) throws Exception {
        var parser = new JSONTokener(response.trim());
        Object value = parser.nextValue();
        if (!(value instanceof JSONObject json) || parser.nextClean() != 0
                || !response.trim().startsWith("{") || !response.trim().endsWith("}")
                || !(json.opt("should_send") instanceof Boolean send)
                || !(json.opt("intent") instanceof String intent)
                || !(json.opt("message") instanceof String message)) throw invalid();
        if (!send) {
            if (!"none".equals(intent) || !message.isBlank()) throw invalid();
            return new LifeReply(false, intent, "", "", "");
        }
        if (!java.util.Set.of("share", "check_in", "continue", "occasion").contains(intent)) throw invalid();
        String text = ReplyLanguages.languageText(address.normalize(message, language.reply()), language.reply());
        if (text.isEmpty() || text.codePointCount(0, text.length()) > 180) throw invalid();
        String speech = language.separateSpeech() ? optional(json, "tts_text", language.tts(), address) : "";
        String translation = switch (language.translation()) {
            case "none" -> "";
            default -> language.translation().equals(language.reply()) ? text
                    : language.translation().equals(language.tts()) && !speech.isEmpty() ? speech
                    : optional(json, "translation_text", language.translation(), address);
        };
        if (language.translationOnlyEnabled() && translation.isEmpty()) throw invalid();
        return new LifeReply(true, intent, text, speech, translation);
    }

    private static String optional(JSONObject json, String key, String language, ProducerAddresses.Terms address) {
        Object raw = json.opt(key);
        return raw instanceof String text && text.length() <= 1000
                ? ReplyLanguages.languageText(address.normalize(text, language), language) : "";
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid_life_reply"); }
}
