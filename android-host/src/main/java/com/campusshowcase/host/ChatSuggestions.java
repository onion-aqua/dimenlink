package com.campusshowcase.host;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class ChatSuggestions {
    private ChatSuggestions() {}

    record Context(String replyId, String dialogue) {}

    static Context recent(JSONArray history) {
        var lines = new ArrayList<String>();
        String replyId = "";
        boolean includesUser = false;
        int remaining = 2000;
        var messages = ChatTimeline.ordered(history);
        for (int i = messages.size() - 1; i >= 0 && lines.size() < 8 && remaining > 0; i--) {
            JSONObject item = messages.get(i);
            if (item.optBoolean("deleted")) continue;
            String role = item.optString("role");
            if (!role.equals("user") && !role.equals("assistant")) continue;
            String line = item.optString("content").strip();
            JSONObject face = item.optJSONObject("presentation");
            if (face != null) line = Conversation.display(line, face).strip();
            if (line.isEmpty()) continue;
            ChatForward forward = ChatForward.read(face);
            if (role.equals("user")) includesUser = true;
            else if (replyId.isEmpty()) replyId = item.optString("id");
            int end = Math.min(line.length(), remaining);
            if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end--;
            String speaker = forward == null ? role
                    : "forwarded excerpt from " + forward.conversation() + " (original author " + forward.author() + ")";
            lines.add(speaker + ": " + line.substring(0, end));
            remaining -= end + 1;
        }
        if (replyId.isEmpty() || !includesUser) return null;
        Collections.reverse(lines);
        return new Context(replyId, String.join("\n", lines));
    }

    static List<String> topics(B6Client client, Context recent, String language) throws Exception {
        JSONObject request = new JSONObject().put("action", "topics").put("text", recent.dialogue())
                .put("language", language);
        return topics(client.json("/v1/message-assist", request, 130000).getString("text"));
    }

    static List<String> topics(String text) throws JSONException {
        int start = text.indexOf('['), end = text.lastIndexOf(']');
        if (start < 0 || end <= start) return List.of();
        var values = new JSONArray(text.substring(start, end + 1));
        if (values.length() != 3) return List.of();
        var choices = new ArrayList<String>(3);
        for (int i = 0; i < values.length(); i++) {
            if (!(values.get(i) instanceof String choice)) return List.of();
            choice = choice.replaceAll("\\s+", " ").strip();
            if (choice.isEmpty() || choice.codePointCount(0, choice.length()) > 42 || choices.contains(choice))
                return List.of();
            choices.add(choice);
        }
        return List.copyOf(choices);
    }

    static String topicInstruction(String language) {
        return "Based on the conversation supplied as data, suggest three distinct short messages the user could send. "
                + "Use one natural follow-up, one related question, and one way to change the subject. "
                + "Use language " + language + ". Keep Chinese or Japanese phrases under 12 characters and other phrases under 5 words. "
                + "Output only a JSON array of exactly three strings.";
    }
}
