package com.campusshowcase.host;

import android.content.Context;
import java.util.function.Function;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

final class PhoneStoryGeneration {
    private static final String INSTRUCTIONS = """
            Write an original playable story in the requested language. Return one JSON object.
            Shape: {"title":"…","lines":[{"kind":"dialogue","characterId":"…","text":"…","ttsText":null,
            "translation":null,"actionIntent":null,"expressionIntent":null,"effectId":null,
            "cameraIntent":null,"cameraSide":null,"cameraPitch":null,"propAction":null,
            "enterActorIds":[],"exitActorIds":[]}]}.
            Use the selected location, time, cast and outfits. Give every selected character spoken dialogue.
            If request.lengthBudget is present, write between minLines and maxLines total lines, including
            narration and inner thoughts. Aim for the middle of the minSeconds–maxSeconds playback range.
            Estimate each line from its longer reading or spoken version at about 3 English words per second
            or 8–9 Chinese/Japanese characters per second, with a 1.2–8 second line duration, plus a brief
            pause between lines. Develop important exchanges to meet the target through substance and variation.
            If no length budget is present, write 6–10 concise dialogue lines.
            Before writing, plan a hook, a cause-and-effect sequence and a payoff. Early actions and clues
            should explain what happens later. Let the characters make choices and react to their consequences.
            Use any specified narrative tone, structure, emotional curve, ending, conflict and stakes. Treat
            the intensity labels as creative preferences, with omitted settings left to your judgment.
            Keep the cast recognizable from the available persona excerpts. Character preferences for this story
            are fictional scene context. Use each actor's public goal and deeper motivation to shape choices,
            and the relationship request to guide how the actors respond. Prior to a believable discovery or
            disclosure, a secret can influence the owner and their inner thoughts only. Show reactions before
            other characters act on the new information. Keep relationship developments within this story.
            Language codes are zh-CN (Simplified Chinese), en (English), and ja (Japanese).
            Use languages.reply for the title and spoken dialogue text, regardless of synopsis language.
            If languages.tts differs from reply, provide a complete equivalent ttsText in that language for each dialogue.
            If languages.translation differs from reply and is not none, provide a complete equivalent
            translation in that language for each dialogue. Keep all texts faithful to the same line.
            Use short narration and, where useful, a named character's inner_thought as separate optional lines.
            Their text uses languages.narration, with reply meaning the dialogue language. Narration uses a null
            characterId. Inner thoughts use the selected character's ID. Omit translation, ttsText and cues for these lines.
            A character joins the scene on their first line unless they enter earlier. Put selected character IDs
            in enterActorIds when they arrive before this line, and in exitActorIds when they depart after it.
            Use these lists on narration as well when it describes an arrival or departure. Keep listeners on stage
            between turns. Mark departures when the story moves on without a character, and mark later returns.
            On a change of posture select one actionIntent from this actor's catalog. Choose one
            expressionIntent at an emotional turn. The phone selects the clip variants and a matching
            face from original scenes. Omit either field to sustain the performance. Use hold to
            explicitly sustain the face instead of using the original paired face.
            Use effectId from that speaker's effectIds for a distinct visual reaction, such as sudden
            surprise, affection or tears. Omit it in ordinary dialogue.
            When the story calls for a character to handle an object, use an ID from that actor's propActions
            on their line. Start with phone_take_out, use phone_check to look at or operate the screen,
            phone_show to show it to someone, phone_call for a call, and phone_put_away to pocket it.
            A held prop stays in the actor's hand on later lines. Use microphone_hold and microphone_lower
            if the actor has those actions and the story calls for a microphone. Leave propAction empty
            during ordinary dialogue. A prop action sets the body pose so the hands match the object.
            On a dialogue line set cameraIntent when the framing changes. Use face_closeup for a small
            facial reaction, chest_up for conversation, waist_up for hands, knee_up for movement,
            full_body for the speaker's full pose. cameraSide can be
            front, left_45 or right_45 from the actor's perspective. cameraPitch can be natural, high or low.
            Combine side and pitch with the shot when motivated. Hold the shot across related lines.
            The stage is a 3D location. Write lines and reactions that fit that location, without
            changing camera coordinates or guessing a resource ID, character, or outfit.
            """;

    static OnDeviceStoryCompiler compiler(Context context) throws Exception {
        var assets = context.getAssets();
        try (var stream = assets.open("story-handheld.json");
             var direction = assets.open("canon-director-v1.json")) {
            var catalog = CharacterCardFile.object(CharacterCardFile.read(stream, 128 * 1024));
            var canon = new CanonDirector(CharacterCardFile.object(CharacterCardFile.read(direction, 16 * 1024)));
            return new OnDeviceStoryCompiler(PerformanceCatalog.load(assets),
                    new VideoCallPerformance(VideoCallPerformance.readCatalog(assets)), catalog.getJSONObject("actions"), canon);
        }
    }

    static OnDeviceStoryCompiler.Result generate(PhoneProviders providers, OnDeviceStoryCompiler compiler,
                                                  JSONObject request, Function<String, String> characterName) throws Exception {
        return generate(providers, compiler, request, characterName, new AgentHttp.Control());
    }

    static OnDeviceStoryCompiler.Result generate(PhoneProviders providers, OnDeviceStoryCompiler compiler,
                                                  JSONObject request, Function<String, String> characterName,
                                                  AgentHttp.Control control) throws Exception {
        return generate(providers, compiler, request, characterName, id -> "", control);
    }

    static OnDeviceStoryCompiler.Result generate(PhoneProviders providers, OnDeviceStoryCompiler compiler,
                                                  JSONObject request, Function<String, String> characterName,
                                                  Function<String, String> persona, AgentHttp.Control control)
            throws Exception {
        return generate(providers, compiler, request, characterName, persona, control, null);
    }

    static OnDeviceStoryCompiler.Result generate(PhoneProviders providers, OnDeviceStoryCompiler compiler,
                                                  JSONObject request, Function<String, String> characterName,
                                                  Function<String, String> persona, AgentHttp.Control control,
                                                  RollingStory rolling) throws Exception {
        return generate(providers, compiler, request, characterName, persona, control, rolling, new JSONArray());
    }

    static OnDeviceStoryCompiler.Result generate(PhoneProviders providers, OnDeviceStoryCompiler compiler,
                                                  JSONObject request, Function<String, String> characterName,
                                                  Function<String, String> persona, AgentHttp.Control control,
                                                  RollingStory rolling, JSONArray relationships) throws Exception {
        control.check();
        var input = promptInput(compiler, request, characterName, persona);
        if (relationships.length() > 0) input.put("WORLD_RELATIONSHIP_EDITS", relationships);
        var length = OnDeviceStoryCompiler.Length.read(request);
        var budget = input.getJSONObject("request").optJSONObject("lengthBudget");
        for (int attempt = 0; ; attempt++) {
            var messages = writingMessages(input, rolling != null);
            try {
                StoryLineStream stream = null;
                if (rolling != null) {
                    String modelId = providers.storyModelId();
                    stream = new StoryLineStream((draft, planned) -> {
                        OnDeviceStoryCompiler.Result prefix;
                        try { prefix = compiler.compilePrefix(request, draft, modelId, characterName); }
                        catch (JSONException | IllegalArgumentException invalidPrefix) { return; }
                        int target = budget != null && (planned < budget.optInt("minLines") ||
                                planned > budget.optInt("maxLines")) ? 0 : planned;
                        rolling.offer(prefix, target, false);
                    });
                }
                var reply = providers.generatedStoryChat(messages, control, length == null ? 0 : length.claudeOutputTokens, stream);
                control.check();
                if (rolling != null)
                    android.util.Log.i("CampusB7", "STORY_ROLLING_TEXT_DONE ms=" + rolling.elapsedMs() +
                            " streaming=" + reply.streaming());
                return compiler.compile(request, modelObject(reply.text()), reply.modelId(), characterName);
            } catch (JSONException | IllegalArgumentException error) {
                if (attempt != 0 || rolling != null && !rolling.resetBeforePlayback()) throw error;
                input.put("correction", error.getMessage());
            }
        }
    }

    static JSONObject promptInput(OnDeviceStoryCompiler compiler, JSONObject request,
                                  Function<String, String> characterName, Function<String, String> persona)
            throws JSONException {
        var writingRequest = compiler.promptRequest(request);
        var inventory = compiler.promptInventory(request);
        var cast = inventory.getJSONArray("cast");
        for (int i = 0; i < cast.length(); i++) {
            var actor = cast.getJSONObject(i);
            String id = actor.getString("characterId");
            actor.put("name", characterName.apply(id));
            String description = persona.apply(id);
            if (description != null && !description.isBlank()) actor.put("persona", PhoneMemory.bound(description, 1500));
        }
        var input = new JSONObject().put("request", writingRequest).put("assetCatalog", inventory)
                .put("languages", writingRequest.getJSONObject("languages"));
        if (compiler.director != null) input.put("canonDirector", compiler.director.forCast(cast.length()));
        return input;
    }

    static JSONArray writingMessages(JSONObject input, boolean rolling) throws Exception {
        String instructions = INSTRUCTIONS;
        if (input.has("WORLD_RELATIONSHIP_EDITS")) instructions += "\n" + WorldRelationshipMap.RULE;
        if (input.has("canonDirector")) instructions += "\n" + CanonDirector.INSTRUCTIONS;
        if (rolling) instructions += """
                Write title first, then the integer lineCount, then lines, in that order.
                Plan the exact line count and ending before emitting the opening. Set lineCount to the total.
                """;
        return new JSONArray().put(PhoneProviders.message("system", instructions))
                .put(PhoneProviders.message("user", input.toString()));
    }

    static JSONObject modelObject(String text) throws JSONException {
        text = text.trim();
        if (text.startsWith("```") && text.endsWith("```") && text.indexOf('\n') > 0)
            text = text.substring(text.indexOf('\n') + 1, text.length() - 3).trim();
        var parser = new JSONTokener(text);
        Object decoded = parser.nextValue();
        if (!(decoded instanceof JSONObject object) || parser.nextClean() != 0)
            throw new JSONException("Return only the specified JSON object.");
        return object;
    }

    private PhoneStoryGeneration() {}
}
