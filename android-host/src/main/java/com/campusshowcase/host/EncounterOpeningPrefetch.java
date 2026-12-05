package com.campusshowcase.host;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class EncounterOpeningPrefetch {
    private static final long LIFETIME_MS = 120_000;

    record Scope(String world, String character, String scene, String outfit,
                 String activity, String scheduleWindow, String availability, String variant) {}

    static String scheduleWindow(LivingWorld.Presence actor) {
        return actor.scheduleVersion() + "/" + actor.startedAt() + "/" + actor.endsAt();
    }

    record Candidate(Scope scope, String snapshot, long expiresAt, Text text) {
        JSONObject take(Scope current, String version, long now, ReplyLanguages languages) throws JSONException {
            if (!scope.equals(current) || !snapshot.equals(version) || now >= expiresAt) return null;
            var line = new JSONObject().put("text", text.in(languages.reply()))
                    .put("emotionIntent", "neutral").put("emotionIntensity", "low").put("gazeIntent", "player");
            if (languages.separateSpeech()) line.put("ttsText", text.in(languages.tts()));
            if (!"none".equals(languages.translation()) && !languages.translation().equals(languages.reply()))
                line.put("translation", text.in(languages.translation()));
            return new JSONObject().put("lines", new JSONArray().put(line));
        }
    }

    record Text(String chinese, String japanese, String english) {
        String in(String language) {
            return switch (language) {
                case "ja" -> japanese;
                case "en" -> english;
                default -> chinese;
            };
        }
    }

    static Candidate prepare(Scope scope, JSONObject state, long now) {
        List<Text> options = switch (scope.character() + "/" + scope.activity()) {
            case "ssmk/training" -> List.of(
                    new Text("来啦？要不要看看我练习？", "来たんだ？ 練習、見てく？", "Hey! Want to watch me practice?"),
                    new Text("你来得正好。陪我聊一小会儿？", "ちょうどいいところに来たね。少し話さない？",
                            "Good timing. Want to talk for a minute?"));
            case "fktn/resting" -> List.of(
                    new Text("正好可以歇会儿。你也来放松的吗？", "ちょうど休憩中です。プロデューサーも一息つきに？",
                            "I'm taking a quick break. Are you here for one too?"),
                    new Text("啊，是你呀。今天过得怎么样？", "あ、プロデューサー。今日はどうでした？",
                            "Oh, it's you! How's your day going?"));
            case "trda/training" -> List.of(
                    new Text("你来了。有什么要商量的？", "来たか。何か相談か？", "There you are. Did you need to talk?"));
            default -> List.of();
        };
        var openings = state.optJSONArray("recentOpenings");
        for (Text option : options) {
            if (!recentlyUsed(openings, option))
                return new Candidate(scope, state.optString("openingRevision"), now + LIFETIME_MS, option);
        }
        return null;
    }

    private static boolean recentlyUsed(JSONArray rows, Text text) {
        for (int i = 0; rows != null && i < rows.length(); i++) {
            Object row = rows.opt(i);
            String spoken = row instanceof JSONObject item ? item.optString("text") : String.valueOf(row);
            if (spoken.contains(text.chinese()) || spoken.contains(text.japanese()) || spoken.contains(text.english()))
                return true;
        }
        return false;
    }

    private EncounterOpeningPrefetch() {}
}
