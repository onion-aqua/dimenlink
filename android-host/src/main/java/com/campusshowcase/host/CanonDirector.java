package com.campusshowcase.host;

import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Line-anchored direction for full, including incrementally published, generated stories. */
final class CanonDirector {
    static final String INSTRUCTIONS = """
            Direct the scene with the applicable original performance patterns in canonDirector.patterns.
            Use a few patterns where the story calls for them. Treat the samples as staging references.
            Never copy dialogue, camera coordinates or asset IDs from a sample.
            An optional direction object on each line has this shape:
            {"pattern":"listed ID","shotId":"shot_1","framing":"waist_up","focus":"cast ID",
             "partner":null,"lookAt":null,"reaction":null,"pauseAfterMs":0}.
            Use a new shotId when showing a different framing or focus. To hold the current physical
            camera across several lines, repeat its shotId on consecutive lines and omit framing,
            focus and partner on continuations. This also works when the speaker changes.
            focus defaults to the current speaker. When using LISTENER_REACTION on a dialogue line,
            explicitly put the silent listener's different cast ID in focus while the original speaker
            stays in characterId. For example, characterId=A and direction.focus=B shows B hearing A.
            Assign this to the line the listener hears, before their reply. Set direction.reaction to
            {"actor":"listener ID","expressionIntent":"one of that actor's expressionIntent values",
            "actionIntent":null} to play a small independent reaction. If used, actionIntent must
            come from the listener's catalog. Reaction belongs to a present actor other than the speaker.
            In direction use the usual story framings plus environment and two_shot. For environment
            keep existing dialogue, including its speaker and optional speech. For two_shot specify a
            distinct partner who is already present, and use a cast of exactly two.
            Establish both actors before a shared shot with enterActorIds if needed.
            For dialogue, lookAt can be another present cast ID or producer. Depict the producer's
            offscreen words as brief narration with a null characterId when needed.
            pauseAfterMs is optional, in milliseconds after the line resolves, at most 1400.
            On directed lines choose camera within direction. Omit direction to use ordinary speaker framing.
            Physical-contact choreography requires paired clips, so use the non-contact response listed
            for CONTACT_ACTION_REVERSE. Do not stage unbound contact, props or body actions.
            """;

    record Shot(String id, String framing, String focus, String partner) {}
    record Direction(String pattern, Shot shot, String lookAt, JSONObject reaction, int pauseMs) {}

    private final JSONObject corpus;
    CanonDirector(JSONObject corpus) { this.corpus = corpus; }

    JSONObject forCast(int count) throws JSONException {
        var applicable = new JSONArray();
        var patterns = corpus.getJSONArray("patterns");
        for (int i = 0; i < patterns.length(); i++) {
            var pattern = patterns.getJSONObject(i);
            if (count >= pattern.getInt("minActors")) applicable.put(pattern);
        }
        return new JSONObject().put("version", corpus.getString("version")).put("patterns", applicable);
    }

    static Direction line(JSONObject data, Shot prior, String speaker, Set<String> present, Set<String> patterns,
                          int castSize) {
        if (data == null) return null;
        String pattern = data.optString("pattern");
        if (!patterns.contains(pattern)) return null;
        String id = data.optString("shotId");
        Shot shot = null;
        if (prior != null && prior.id.equals(id)) shot = prior;
        else if (id.matches("[A-Za-z0-9_-]{1,32}")) {
            String framing = data.optString("framing");
            String focus = data.isNull("focus") ? speaker : data.optString("focus");
            String partner = data.optString("partner");
            if ("environment".equals(framing)) shot = new Shot(id, framing, present.contains(focus) ? focus : speaker, "");
            else if (present.contains(focus)) {
                if (DialogueCamera.STORY.contains(framing)) shot = new Shot(id, framing, focus, "");
                else if ("two_shot".equals(framing) && castSize == 2)
                    shot = present.contains(partner) && !partner.equals(focus)
                            ? new Shot(id, framing, focus, partner) : new Shot(id, "waist_up", focus, "");
            }
        }
        if (shot != null && !shot.framing.equals("environment") &&
                (!present.contains(shot.focus) || !shot.partner.isEmpty() && !present.contains(shot.partner))) shot = null;
        String lookAt = data.optString("lookAt");
        if (speaker == null || lookAt.equals(speaker) || !lookAt.equals("producer") && !present.contains(lookAt)) lookAt = "";
        JSONObject reaction = data.optJSONObject("reaction");
        if (reaction != null && (!present.contains(reaction.optString("actor")) ||
                reaction.optString("actor").equals(speaker))) reaction = null;
        return new Direction(pattern, shot, lookAt, reaction, Math.max(0, Math.min(1400, data.optInt("pauseAfterMs"))));
    }
}
