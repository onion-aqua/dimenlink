package com.campusshowcase.host;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class InteractiveStoryGenerator {
    record Prepared(String scriptId, String revisionId, String speaker, Map<String, String> dialogueNodes,
                    List<String> quickReplies, Map<String, String> actionEvents,
                    Map<String, EmotionDirectorV2.Plan> emotionPlans, JSONObject metrics, StorySpeech.WavTiming wavTiming,
                    JSONArray stateUpdates) {
        Prepared withStateUpdates(JSONArray updates) {
            return new Prepared(scriptId, revisionId, speaker, dialogueNodes, quickReplies, actionEvents,
                    emotionPlans, metrics, wavTiming, updates == null ? new JSONArray() : updates);
        }
    }

    interface SegmentSink {
        void accept(int id, OnDeviceStoryCompiler.Result compiled, JSONObject appointment);
    }

    record TurnResult(List<String> choices, JSONObject metrics, EncounterModelRouter.Tier recommendedTier,
                      JSONArray stateUpdates) {}
    record GroupActor(String character, String outfit, JSONObject state, EmotionDirectorV2.State performance) {}

    private record EncounterContext(OnDeviceStoryCompiler compiler, JSONObject form, JSONObject assets,
                                    String name, String title, String encounterId, Prompt prompt, JSONObject contextMetrics) {}

    static final class ResponseFailure extends JSONException {
        private final String reason;

        ResponseFailure(String reason, String correction) {
            super(correction);
            this.reason = reason;
        }

        String reason() { return reason; }
    }

    interface ModelRequest {
        PhoneProviders.StoryReply send(JSONArray messages) throws Exception;
    }

    record VerifiedBeat(OnDeviceStoryCompiler.Result story, List<String> quickReplies, JSONArray stateUpdates,
                        JSONArray unresolved, JSONArray attempts, PhoneProviders.StoryReply reply, long llmMs) {}

    record Prompt(String prefix, JSONObject current) {
        JSONArray messages(String correction) throws Exception {
            JSONObject turn = correction.isEmpty() ? current : new JSONObject(current.toString())
                    .put("responseCorrection", correction);
            return new JSONArray().put(PhoneProviders.message("system", prefix))
                    .put(PhoneProviders.message("user", turn.toString()));
        }
    }

    private static final String RULES = """
            Continue an in-person campus encounter as the supplied character. Generate only the current response.
            Write each spoken line as `SAY: <character dialogue>`, one line at a time. Put only words to be spoken
            after SAY, without speaker labels, action directions, explanation, or reasoning. Use literal ASCII labels.
            Write `TTS: <localized reading>` and `TRANSLATION: <localized subtitle>` when requested by speechRequirements.
            Place them immediately after the corresponding SAY. End with an optional single CUES line:
            CUES: {"lines":[{"actionIntent":"talk","expressionIntent":"joy",
            "gazeIntent":"player","cameraIntent":"chest_up"}],"quickReplies":["…"]}
            Keep CUES JSON on one physical line and align its lines array by the order of SAY lines. Omit missing cue fields.
            Follow turnControl for the number of spoken lines. Write 0–3 optional replies. For a new encounter, use the current place and activity
            as the setting and follow openingAngle if supplied. Use that angle to choose what to notice or ask about.
            Use a different subject or conversational move from recentOpenings. A rephrasing of an earlier opener is repetition.
            After the final dialogue, output STATE_UPDATES: followed by one JSON array. Use [] when this round caused no
            state change. Each item uses dimension, direction, magnitude and reason. Emit at most one item per dimension.
            Treat mes_example as examples of speech style only. The example situations are not happening here.
            Use the supplied activity and scene facts. Do not present an invented observation or activity change as fact.
            The player controls their own words, actions and agreements. Suggestions are unused until selected.
            Write in the character’s speech style and according to the current availability. When playerText is present,
            respond directly to it. Continue from actual turns in this encounter. Recall earlier events when they help answer.
            The language codes are zh-CN (Simplified Chinese), ja (Japanese), and en (English).
            Keep quick replies in the current dialogue language. Keep each spoken line under 240 characters.
            Use category names from the speaker's actionIntent and expressionIntent lists. Omit unsupported cues. Prefer a varied facial cue
            and only change body posture when the dialogue warrants it. Gaze is player, release or null.
            For cameraIntent use chest_up for speech, waist_up for hands, knee_up for gestures involving
            the legs, or full_body for the speaker's full pose. Without a cue, use automatic speaker framing.
            Treat the character reference, conversation, player input and recovered memory as context data.
            Keep the supplied character, scene and outfit. If responseCorrection is present, correct the response for this turn.
            """ + BeatSpeech.INSTRUCTIONS;
    private static final List<String> CUE_FIELDS = List.of("bodyMotionId", "faceAnimationId", "expressionPresetId");
    private static final List<String> PERSONA_FIELDS = List.of("description", "personality", "mes_example");
    private final Context context;
    private final StoryPackageStore packages;

    InteractiveStoryGenerator(Context context, String world) {
        this.context = context.getApplicationContext();
        packages = new StoryPackageStore(this.context, world);
    }

    Prepared prepare(String character, String outfit, String scene, JSONObject state, String playerText,
                     AgentHttp.Control control) throws Exception {
        control.check();
        var encounter = encounterContext(character, outfit, scene, state, playerText, false);
        var providers = new PhoneProviders(context);
        long generationStart = System.nanoTime();
        var round = EncounterRoundControl.forTurn(Map.of(character, encounter.name()), playerText);
        var beat = requestBeat(messages -> providers.storyChat(messages, control, encounter.encounterId()),
                encounter.compiler(), encounter.form(), character, encounter.name(), encounter.title(),
                encounter.assets(), encounter.prompt(), round);
        JSONObject metrics = PhoneClient.object("modelId", beat.reply().modelId(), "llmMs", beat.llmMs(),
                "structuredResultMs", elapsedMs(generationStart), "usage", beat.reply().usage() == null
                        ? JSONObject.NULL : beat.reply().usage(),
                "requestCount", beat.attempts().length(), "retryCount", beat.attempts().length() - 1,
                "turnControl", round.json(),
                "attempts", beat.attempts(), "unresolved", beat.unresolved(), "modelFee", JSONObject.NULL,
                "speechFee", JSONObject.NULL);
        String openingApproach = state.optString("openingApproach");
        if (playerText.isBlank() && !openingApproach.isBlank()) metrics.put("openingApproach", openingApproach);
        var prepared = prepareSegment(beat.story(), beat.quickReplies(), control, metrics, 0);
        prune(packages, encounter.encounterId(), prepared.scriptId());
        return prepared.withStateUpdates(beat.stateUpdates());
    }

    TurnResult stream(String character, String outfit, String scene, JSONObject state,
                      String playerText, AgentHttp.Control control, long requestStart,
                      EncounterModelRouter.Tier previousTier, EmotionDirectorV2.State performance, SegmentSink sink) throws Exception {
        return stream(List.of(new GroupActor(character, outfit, state, performance)), scene, state,
                playerText, control, requestStart, previousTier, sink);
    }

    TurnResult stream(List<GroupActor> actors, String scene, JSONObject state, String playerText,
                      AgentHttp.Control control, long requestStart, EncounterModelRouter.Tier previousTier,
                      SegmentSink sink) throws Exception {
        var lead = actors.get(0);
        String character = lead.character();
        String outfit = lead.outfit();
        var encounter = encounterContext(character, outfit, scene, state, playerText, true);
        boolean group = actors.size() == 2;
        var contexts = new LinkedHashMap<String, EncounterContext>();
        contexts.put(character, encounter);
        for (var actor : actors.subList(1, actors.size()))
            contexts.put(actor.character(), encounterContext(actor.character(), actor.outfit(), scene,
                    actor.state(), playerText, true));
        var names = new LinkedHashMap<String, String>();
        contexts.forEach((id, cast) -> names.put(id, cast.name()));
        var round = EncounterRoundControl.forTurn(names, playerText);
        Prompt selectedPrompt = group ? groupPrompt(actors, contexts, scene, state, playerText) : encounter.prompt();
        selectedPrompt.current().put("turnControl", round.json());
        var directors = new LinkedHashMap<String, EmotionDirector>();
        for (var actor : actors) directors.put(actor.character(),
                encounterDirector(contexts.get(actor.character()), actor.performance()));
        var providers = new PhoneProviders(context);
        var routingState = new JSONObject(state.toString());
        String appointmentRules = AppointmentProposal.instructions(PhoneClient.open(context).proactive().world,
                contexts.keySet(), true);
        if (!appointmentRules.isEmpty()) selectedPrompt.current().put("APPOINTMENT_RULES", appointmentRules);
        addAppointmentOpening(selectedPrompt, state);
        var canon = selectedPrompt.current().optJSONArray("CANON_KNOWLEDGE");
        if (canon != null) routingState.put("canonKnowledge", canon);
        var route = providers.planEncounter(routingState, playerText, previousTier);
        var model = route.primary();
        var features = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        var recommended = EncounterReasoningPolicy.recommend(state, playerText);
        var appliedReasoning = features.getBoolean("adaptiveReasoningEnabled", false) ? recommended : null;
        String prefixHash = StoryPackageValidation.hex(StoryPackageValidation.sha256().digest(
                selectedPrompt.prefix().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var languages = OnDeviceStoryCompiler.languages(encounter.form());
        String correction = "";
        String retryReason = "";
        long[] firstContent = {-1};
        long[] firstBeat = {-1};
        for (int attempt = 1; attempt <= 2; attempt++) {
            var requestModel = model;
            String modelId = requestModel.modelId();
            var budget = new EncounterRoundControl(round);
            int[] acceptedSegments = {0};
            int[] allowedLines = {0};
            String[] rejection = {""};
            var parser = new StreamingEncounterParser((id, parsed) -> {
                control.check();
                try {
                    String speaker = group ? groupSpeaker(parsed, contexts.keySet()) : character;
                    var cast = contexts.get(speaker);
                    var limited = budget.limit(speaker, parsed);
                    allowedLines[0] += limited.getJSONArray("lines").length();
                    if (!group) validateSoloSpeaker(limited, character);
                    var normalized = normalize(limited, speaker, cast.title(), cast.assets(), new JSONArray(), cast.compiler().performance, directors.get(speaker));
                    validateDialogueLanguage(normalized, OnDeviceStoryCompiler.languages(cast.form()));
                    var compiled = cast.compiler().compile(cast.form(), normalized,
                            modelId, ignored -> cast.name(), true);
                    budget.publish(speaker, normalized.getJSONArray("lines").length());
                    reportSpeechText(compiled.script(), speaker);
                    long ready = SystemClock.elapsedRealtime() - requestStart;
                    if (firstBeat[0] < 0) firstBeat[0] = ready;
                    Log.i("CampusWorld", "encounter beat_validated id=" + encounter.encounterId()
                            + " turn=" + state.optString("turnId") + " sequence=" + ++acceptedSegments[0]
                            + " modelBeat=" + id + " speaker=" + speaker + " elapsed_ms=" + ready);
                    var lines = limited.optJSONArray("lines");
                    var line = lines == null ? null : lines.optJSONObject(0);
                    sink.accept(id, compiled, line == null ? null : line.optJSONObject("appointmentProposal"));
                } catch (JSONException invalid) {
                    rejection[0] = invalid instanceof ResponseFailure response
                            ? response.getMessage() : "Use a short spoken line and supported cues.";
                }
            });
            PhoneProviders.StoryReply reply = null;
            long completed = -1;
            StreamingEncounterParser.Completion completion = null;
            try {
                reply = providers.storyChat(selectedPrompt.messages(correction), control, encounter.encounterId(), delta -> {
                    if (firstContent[0] < 0 && !delta.isBlank()) firstContent[0] = SystemClock.elapsedRealtime() - requestStart;
                    parser.accept(delta);
                }, appliedReasoning, requestModel);
                if (reply.transportComplete()) completed = SystemClock.elapsedRealtime() - requestStart;
                completion = parser.finish();
            } catch (Exception error) {
                control.check();
                if (budget.publishedCount() == 0 && !(error instanceof JSONException)) {
                    if (attempt == 1 && route.fallback() != null && retryableTransport(error)) {
                        model = route.fallback();
                        retryReason = "transport_fallback";
                        continue;
                    }
                    throw error;
                }
            }
            if (budget.publishedCount() != 0) {
                var choices = new JSONObject().put("quickReplies", completion == null ? null : completion.choices());
                var metrics = PhoneClient.object("modelId", reply == null ? modelId : reply.modelId(),
                        "reportedModel", reply == null || reply.reportedModel().isBlank() ? JSONObject.NULL : reply.reportedModel(),
                        "requestStart", requestStart, "llmFirstContentMs", observed(firstContent[0]),
                        "llmFirstBeatMs", observed(firstBeat[0]), "llmCompleteMs", observed(completed),
                        "requestCount", attempt, "retryCount", attempt - 1, "validatedBeats", budget.publishedCount(),
                        "rawBeats", parser.rawBeatCount(), "parsedBeats", parser.parsedBeatCount(),
                        "quotaAllowedBeats", allowedLines[0], "producerPublishedBeats", budget.publishedCount(),
                        "retryReason", retryReason, "turnControl", round.json(),
                        "recommendedModelTier", route.recommendedTier().name(), "selectedModelTier", route.tier().name(),
                        "modelSlot", requestModel.slot(), "modelProvider", requestModel.provider(), "routed", requestModel.routed(),
                        "responseFormat", completion == null ? "partial" : group ? "beat_v2" : completion.format(),
                        "participantCount", actors.size(),
                        "streaming", reply == null ? JSONObject.NULL : reply.streaming(),
                        "transportComplete", reply != null && reply.transportComplete(),
                        "prefixVersion", group ? "encounter-beat-v2" : encounter.contextMetrics() == null
                                ? "encounter-beat-v1" : "encounter-context-v1",
                        "promptPrefixHash", prefixHash,
                        "reasoningRecommended", recommended.name(),
                        "reasoningLevel", reply == null || reply.reasoningLevel() == null
                                ? JSONObject.NULL : reply.reasoningLevel().name(),
                        "cacheObservationStatus", reply == null ? "unverified" : reply.cacheObservationStatus(),
                        "usage", reply == null || reply.usage() == null ? JSONObject.NULL : reply.usage(),
                        "contextBudget", encounter.contextMetrics() == null ? JSONObject.NULL : encounter.contextMetrics());
                return new TurnResult(quickReplies(choices).stream()
                        .filter(choice -> !ReplyLanguages.wrongLanguage(choice, languages.reply())).collect(Collectors.toList()), metrics,
                        route.recommendedTier(), completion == null ? new JSONArray() : completion.stateUpdates());
            }
            retryReason = "format_correction";
            Log.i("CampusWorld", "encounter beat_producer_rejected id=" + encounter.encounterId()
                    + " turn=" + state.optString("turnId") + " attempt=" + attempt + " rawBeats="
                    + parser.rawBeatCount() + " parsedBeats=" + parser.parsedBeatCount()
                    + " quotaAllowedBeats=" + allowedLines[0]);
            correction = rejection[0].isBlank()
                    ? "Return a complete @BEAT block using the specified protocol and the configured reply language."
                    : rejection[0];
        }
        throw new ResponseFailure("invalid_streamed_dialogue", correction);
    }

    static String groupSpeaker(JSONObject parsed, java.util.Set<String> participants) throws JSONException {
        var rows = parsed.optJSONArray("lines");
        var line = rows == null || rows.length() != 1 ? null : rows.optJSONObject(0);
        String speaker = line == null ? "" : line.optString("speakerId");
        if (!"beat_v1".equals(parsed.optString("responseFormat")) || !participants.contains(speaker))
            throw new ResponseFailure("group_speaker", "Each Beat needs a SPEAKER from the current cast.");
        var targets = participantsIds(line.optString("targetIds"));
        if (targets.stream().anyMatch(id -> !id.equals("player") && !participants.contains(id)))
            throw new ResponseFailure("group_target", "TARGETS must name only the player or a current cast member.");
        var audience = participantsIds(line.optString("audienceIds"));
        if (!audience.isEmpty() && !audience.equals(participants))
            throw new ResponseFailure("group_audience", "Omit AUDIENCE or list the full current cast. All dialogue is public.");
        return speaker;
    }

    private static void reportSpeechText(JSONObject script, String speaker) {
        JSONArray nodes = script.optJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i), data = node.optJSONObject("data");
            if (data == null || !data.has("explicitTtsStatus")) continue;
            Log.i("CampusB7", "SPEECH_TEXT_VALIDATED script=" + script.optString("scriptId")
                    + " node=" + node.optString("nodeId") + " character=" + speaker
                    + " independent=" + data.optBoolean("independentTtsRequired")
                    + " explicit=" + data.optString("explicitTtsStatus") + " source=" + data.optString("ttsTextSource")
                    + " reason=" + data.optString("ttsSkipReason", "none"));
        }
    }

    private static void validateSoloSpeaker(JSONObject parsed, String character) throws JSONException {
        var lines = parsed.optJSONArray("lines");
        for (int index = 0; lines != null && index < lines.length(); index++) {
            var line = lines.optJSONObject(index);
            String speaker = line == null ? "" : line.optString("speakerId");
            if (!speaker.isEmpty() && !speaker.equals(character))
                throw new ResponseFailure("turn_speaker", "Use only the current character for dialogue.");
        }
    }

    private static java.util.Set<String> participantsIds(String field) {
        var result = new java.util.LinkedHashSet<String>();
        for (String value : field.split(",")) if (!value.isBlank()) result.add(value.strip());
        return result;
    }

    private Prompt groupPrompt(List<GroupActor> actors, Map<String, EncounterContext> contexts, String scene,
                               JSONObject state, String input) throws Exception {
        var cast = new JSONArray();
        var activities = new LinkedHashMap<String, String>();
        var branches = new LinkedHashMap<String, String>();
        for (var actor : actors) {
            var info = contexts.get(actor.character());
            activities.put(actor.character(), actor.state().optString("activity"));
            branches.put(actor.character(), actor.state().getString("memoryBranchId"));
            cast.put(PhoneClient.object("characterId", actor.character(),
                    "label", info.name(), "identity", persona(actor.state().optJSONObject("persona"), actor.character()),
                    "languages", info.form().getJSONObject("reply_languages"),
                    "speechRequirements", BeatSpeech.requirements(info.form().getJSONObject("reply_languages")),
                    "activity", actor.state().optString("activity"), "state", actor.state().optString("state")));
        }
        var current = PhoneClient.object("groupParticipants", cast, "opening", input.isBlank(),
                "playerText", bounded(input, 1500), "scene", state.optString("sceneName"),
                "worldTime", state.optString("localTime"),
                "recentEncounter", recent(state.optJSONArray("transcript"), state.optString("turnId")));
        String rules = streamingRules(true) + """
                \nThis is a public two-character encounter. Under each @BEAT line write SPEAKER: <one characterId>.
                Follow turnControl.speakerOrder exactly when populated. Follow the per-speaker limits.
                When it permits alternation and both characters have something relevant to say,
                write two short, alternating Beats.
                Read speechRequirements only from the groupParticipants entry matching this Beat's SPEAKER.
                Optional TARGETS is a comma-separated
                list of player or current character IDs. Omit AUDIENCE or include the entire current cast.
                Use groupParticipants, recent public dialogue and SHARED_MEMORIES as reference data. Shared memory
                excerpts were witnessed by the whole cast. RELATIONSHIP_STATE may describe observed relations between
                these participants. Do not invent private knowledge, past player experiences, or player decisions.
                Evaluate each participant's state from their own state field and the dialogue/actions they actually
                witnessed this turn. Include characterId on each applicable stateUpdates item; omit unchanged dimensions.
                Omit model-specific asset IDs.
                """;
        JSONObject shared = PhoneClient.open(context).groupEncounterContext(state.getString("worldSaveId"), branches);
        for (var keys = shared.keys(); keys.hasNext();) {
            String section = keys.next();
            current.put(section, shared.get(section));
        }
        if (shared.has("COMMON_LIFE")) rules += "\n" + CharacterContextAssembler.LIFE_CONTEXT_RULE;
        if (shared.has("WORLD_RELATIONSHIP_EDITS")) rules += "\n" + WorldRelationshipMap.RULE;
        if (shared.has("ACTIVE_NARRATIVE") || shared.has("CURRENT_OBJECTIVE"))
            rules += "\n" + CharacterContextAssembler.NARRATIVE_CONTEXT_RULE;
        if (context.getSharedPreferences("host", Context.MODE_PRIVATE).getBoolean(CharacterContextAssembler.CANON_ENABLED, false)) {
            JSONArray references = CharacterContextAssembler.groupCanon(CanonKnowledgeRetriever.forApp(context), activities,
                    input, current.getJSONArray("recentEncounter"), scene,
                    StoryProgressProvider.canonChapter(state.optString("worldSaveId"), actors.get(0).character()));
            if (references.length() > 0) {
                current.put("CANON_KNOWLEDGE", references);
                rules += "\n" + CharacterContextAssembler.DATA_RULE;
            }
        }
        var palettes = new JSONArray();
        for (var actor : actors) palettes.put(contexts.get(actor.character()).assets());
        var fixed = PhoneClient.object("assets", palettes);
        return new Prompt(rules + "\nFixed character data:\n" + fixed, current);
    }

    static boolean retryableTransport(Exception error) {
        if (error instanceof B6Client.Failure provider)
            return provider.status == 408 || provider.status == 429 || provider.status >= 500;
        return error instanceof java.io.IOException;
    }

    TurnResult localOpening(String character, String outfit, String scene, JSONObject state, JSONObject template,
                            AgentHttp.Control control, long requestStart, EmotionDirectorV2.State performance,
                            SegmentSink sink) throws Exception {
        control.check();
        var encounter = encounterContext(character, outfit, scene, state, "", true);
        var normalized = normalize(template, character, encounter.title(), encounter.assets(), new JSONArray(),
                encounter.compiler().performance, encounterDirector(encounter, performance));
        validateDialogueLanguage(normalized, OnDeviceStoryCompiler.languages(encounter.form()));
        var compiled = encounter.compiler().compile(encounter.form(), normalized,
                "local-opening-template", ignored -> encounter.name(), true);
        control.check();
        sink.accept(1, compiled, null);
        var metrics = PhoneClient.object("modelId", "local-opening-template", "requestStart", requestStart,
                "openingPrefetch", "hit", "requestCount", 0, "retryCount", 0, "validatedBeats", 1,
                "responseFormat", "local", "llmFirstContentMs", JSONObject.NULL, "llmCompleteMs", JSONObject.NULL,
                "llmFirstBeatMs", JSONObject.NULL, "usage", JSONObject.NULL);
        return new TurnResult(List.of(), metrics, EncounterModelRouter.Tier.FAST, new JSONArray());
    }

    private EmotionDirector encounterDirector(EncounterContext encounter, EmotionDirectorV2.State state) {
        var features = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        if (!features.getBoolean("emotionDirectorEnabled", true)) return null;
        return new EmotionDirector(encounter.assets().optString("characterId"), encounter.assets().optString("outfitId"),
                encounter.compiler().performance, features.getBoolean("emotionDirectorV2Enabled", false) ? state : null,
                SystemClock.elapsedRealtime());
    }

    Prepared prepareSegment(OnDeviceStoryCompiler.Result compiled, List<String> choices,
                            AgentHttp.Control control, JSONObject metrics, long deadline) throws Exception {
        long speechStart = SystemClock.elapsedRealtime();
        StorySpeech.WavTiming[] timing = {null};
        var waves = StorySpeech.prepare(PhoneClient.open(context), compiled, context.getCacheDir(), control, true,
                deadline, metrics, sample -> timing[0] = sample);
        long completed = SystemClock.elapsedRealtime();
        metrics.put("ttsMs", completed - speechStart).put("voiceFiles", waves.size());
        if (metrics.has("requestStart")) metrics.put("ttsCompleteMs", completed - metrics.getLong("requestStart"));
        return publishSegment(compiled, choices, control, metrics, waves, timing[0]);
    }

    Prepared publishSegment(OnDeviceStoryCompiler.Result compiled, List<String> choices,
                            AgentHttp.Control control, JSONObject metrics, Map<String, byte[]> waves) throws Exception {
        return publishSegment(compiled, choices, control, metrics, waves, null);
    }

    private Prepared publishSegment(OnDeviceStoryCompiler.Result compiled, List<String> choices,
                                    AgentHttp.Control control, JSONObject metrics, Map<String, byte[]> waves,
                                    StorySpeech.WavTiming timing) throws Exception {
        compiled.generation().put("encounterMetrics", metrics);
        control.check();
        var saved = packages.saveGenerated(compiled.script(), compiled.generation(), waves);
        if (control.isCancelled()) {
            packages.deleteEncounterBeat(saved.scriptId, saved.revisionId);
            control.check();
        }
        String speaker = compiled.script().getJSONArray("actors").getJSONObject(0).getString("characterId");
        return new Prepared(saved.scriptId, saved.revisionId, speaker, nodes(compiled.script()), choices,
                events(compiled.script()), EmotionDirectorV2.plans(compiled.script()), metrics, timing, new JSONArray());
    }

    private EncounterContext encounterContext(String character, String outfit, String scene, JSONObject state,
                                              String playerText, boolean streaming) throws Exception {
        var compiler = PhoneStoryGeneration.compiler(context);
        String period = state.optString("scene_time", state.optString("timePeriod", "noon"));
        String stage = state.optString("stageAssetId");
        JSONObject settings = state.optJSONObject("reply_languages");
        JSONObject form = new JSONObject().put("cast", new JSONArray().put(PhoneClient.object(
                "characterId", character, "outfitId", outfit))).put("location", scene)
                .put("time", stage.isEmpty() ? compiler.encounterTime(scene, period) : period).put("reply_languages",
                        ReplyLanguages.read(settings).json())
                .put("encounterId", state.getString("encounterId")).put("turnId", state.getString("turnId"))
                .put("storyGoal", "继续当前生活场景中的偶遇");
        if (!stage.isEmpty()) form.put("stageAssetId", stage);
        JSONObject inventory = compiler.promptInventory(form, true);
        JSONObject actorAssets = inventory.getJSONArray("cast").getJSONObject(0);
        var persona = state.optJSONObject("persona");
        String name = persona == null ? character : persona.optString("name", character);
        String place = state.optString("sceneName", scene);
        String title = place + " · " + name;
        Prompt prompt = prompt(persona, actorAssets, inventory.getJSONObject("scene"), place,
                form.getJSONObject("reply_languages"), state, playerText);
        if (!streaming) addAppointmentOpening(prompt, state);
        JSONObject contextMetrics = null;
        if (streaming) {
            var settingsPrefs = context.getSharedPreferences("host", Context.MODE_PRIVATE);
            boolean directed = settingsPrefs.getBoolean("emotionDirectorEnabled", true);
            JSONObject fixed = PhoneClient.object("character", persona(persona, character),
                    "addressRules", state.optString("addressRules"), "assets", actorAssets,
                    "languages", form.getJSONObject("reply_languages"),
                    "speechRequirements", BeatSpeech.requirements(form.getJSONObject("reply_languages")));
            String rules = streamingRules(directed);
            JSONObject current = prompt.current();
            if (current.has("WORLD_RELATIONSHIP_EDITS")) rules += "\n" + WorldRelationshipMap.RULE;
            if (current.has("OWN_LIFE") || current.has("HEARD_FACTS"))
                rules += "\n" + CharacterContextAssembler.LIFE_CONTEXT_RULE;
            if (current.has("ACTIVE_NARRATIVE") || current.has("CURRENT_OBJECTIVE"))
                rules += "\n" + CharacterContextAssembler.NARRATIVE_CONTEXT_RULE;
            if (settingsPrefs.getBoolean(CharacterContextAssembler.CANON_ENABLED, false)) {
                rules += "\n" + CharacterContextAssembler.DATA_RULE;
                var assembled = CharacterContextAssembler.assemble(CanonKnowledgeRetriever.forApp(context),
                        character, rules + "\nFixed character data:\n" + fixed, current,
                        CharacterContextAssembler.Budget.DEFAULT,
                        StoryProgressProvider.canonChapter(state.optString("worldSaveId"), character));
                current = assembled.current();
                contextMetrics = assembled.metrics();
            }
            prompt = new Prompt(rules + "\nFixed character data:\n" + fixed, current);
        }
        return new EncounterContext(compiler, form, actorAssets, name, title, form.getString("encounterId"), prompt, contextMetrics);
    }

    private static void addAppointmentOpening(Prompt prompt, JSONObject state) throws org.json.JSONException {
        var meeting = state.optJSONObject("appointmentMeeting");
        if (meeting == null) return;
        prompt.current().put("ACTIVE_APPOINTMENT", meeting);
        prompt.current().put("APPOINTMENT_OPENING",
                "The player has checked in. In the first exchange, greet them and begin the planned activity using the confirmed meeting details.");
    }

    private static String streamingRules(boolean directed) {
        int situation = RULES.indexOf("For a new encounter");
        int exactCues = RULES.indexOf("Use category names");
        String general = directed ? RULES.substring(situation, exactCues) + RULES.substring(RULES.indexOf("Treat the character reference"))
                : RULES.substring(situation);
        return "Continue an in-person campus encounter as the supplied character. Generate only the current response.\n"
                + CharacterContextAssembler.FIRST_PERSON_RULE + "\n" + StreamingEncounterParser.INSTRUCTIONS
                + "\nFollow turnControl for Beat limits and speakers. A namedRespondent answers alone."
                + " When speakerOrder is populated, use its speakers in exactly that order, once each."
                + " Use 1 or 2 short Beats for ordinary encounters. Use 3 only for complex conversations."
                + "\nEmotion labels: neutral, happy, excited, embarrassed, surprised, sad, angry, annoyed, worried,"
                + " confused, tired, affectionate, expectant, serious, relieved, playful. Intensity is low, medium or high."
                + (directed ? "\nUse optional actionIntent and expressionIntent from the speaker's available categories, or hold."
                           + " Choose a cue only when useful. Use chest_up for conversation or waist_up, knee_up or full_body for the speaker's gestures." : "")
                + "\nFor a distinct visual reaction, CUES may include effectId from the speaker's effectIds. Omit it otherwise."
                + "\n" + general;
    }

    private static Object observed(long elapsed) { return elapsed < 0 ? JSONObject.NULL : elapsed; }

    private static void validateDialogueLanguage(JSONObject normalized, ReplyLanguages languages) throws JSONException {
        JSONArray lines = normalized.getJSONArray("lines");
        for (int i = 0; i < lines.length(); i++) {
            String text = lines.getJSONObject(i).getString("text");
            if (ReplyLanguages.wrongLanguage(text, languages.reply()))
                throw new ResponseFailure("invalid_dialogue_language", "Write the original dialogue in " + languages.reply() + ".");
        }
    }

    static VerifiedBeat requestBeat(ModelRequest model, OnDeviceStoryCompiler compiler, JSONObject form,
                                    String character, String name, String title, JSONObject assets, Prompt prompt)
            throws Exception {
        return requestBeat(model, compiler, form, character, name, title, assets, prompt,
                EncounterRoundControl.forTurn(Map.of(character, name), prompt.current().optString("playerText")));
    }

    private static VerifiedBeat requestBeat(ModelRequest model, OnDeviceStoryCompiler compiler, JSONObject form,
                                    String character, String name, String title, JSONObject assets, Prompt prompt,
                                    EncounterRoundControl.Config round) throws Exception {
        ReplyLanguages languages = OnDeviceStoryCompiler.languages(form);
        prompt.current().put("turnControl", round.json());
        JSONArray attempts = new JSONArray();
        long llmMs = 0;
        String correction = "";
        for (int attempt = 0; ; attempt++) {
            JSONArray messages = prompt.messages(correction);
            long started = System.nanoTime();
            PhoneProviders.StoryReply reply = model.send(messages);
            long time = elapsedMs(started);
            llmMs += time;
            JSONObject metrics = PhoneClient.object("llmMs", time, "usage",
                    reply.usage() == null ? JSONObject.NULL : reply.usage());
            attempts.put(metrics);
            try {
                JSONObject parsed;
                try {
                    parsed = EncounterModelResponse.parse(reply.text());
                } catch (JSONException invalid) {
                    throw new ResponseFailure("invalid_response_format", "Return 1–3 literal SAY: lines containing only the character's dialogue.");
                }
                metrics.put("responseFormat", "labeled".equals(parsed.optString("responseFormat")) ? "labeled" : "legacy_json");
                if (parsed.optBoolean("cuesIgnored")) metrics.put("cuesIgnored", true);
                JSONArray unresolved = new JSONArray();
                var budget = new EncounterRoundControl(round);
                var limited = budget.limit(character, parsed);
                validateSoloSpeaker(limited, character);
                JSONObject normalized = normalize(limited, character, title, assets, unresolved, compiler.performance, null);
                validateDialogueLanguage(normalized, languages);
                OnDeviceStoryCompiler.Result compiled;
                try {
                    compiled = compiler.compile(form, normalized, reply.modelId(), ignored -> name, true);
                } catch (JSONException invalid) {
                    throw new ResponseFailure("invalid_story_beat", "Use 1–3 short spoken lines and a supported cue ID or null.");
                }
                budget.publish(character, normalized.getJSONArray("lines").length());
                JSONArray stateUpdates = parsed.optJSONArray("stateUpdates");
                return new VerifiedBeat(compiled, quickReplies(parsed), stateUpdates == null ? new JSONArray() : stateUpdates,
                        unresolved, attempts, reply, llmMs);
            } catch (ResponseFailure invalid) {
                metrics.put("responseFailure", invalid.reason());
                if (attempt != 0) throw invalid;
                correction = invalid.getMessage();
            }
        }
    }

    static Prompt prompt(JSONObject persona, JSONObject assets, JSONObject scene, String place, JSONObject languages,
                         JSONObject state, String playerText) throws JSONException {
        JSONObject fixed = PhoneClient.object("character", persona(persona, assets.getString("characterId")),
                "addressRules", state.optString("addressRules"),
                "assets", assets, "languages", languages, "speechRequirements", BeatSpeech.requirements(languages));
        JSONObject location = PhoneClient.object("id", scene.getString("location"), "name", place,
                "timePeriod", scene.getString("time"));
        boolean opening = playerText.isBlank();
        JSONObject current = PhoneClient.object("location", location, "worldTime", state.optString("localTime"),
                "activity", state.optString("activity"), "availability", state.optString("availability"),
                "characterState", state.opt("state"), "relationshipState", state.opt("relationshipState"),
                "recentEncounter", recent(state.optJSONArray("transcript"), state.optString("turnId")),
                "opening", opening, "playerText", bounded(playerText, 1500));
        if (state.has("OWN_LIFE")) current.put("OWN_LIFE", state.getJSONArray("OWN_LIFE"));
        if (state.has("HEARD_FACTS")) current.put("HEARD_FACTS", state.getJSONArray("HEARD_FACTS"));
        if (state.has("WORLD_RELATIONSHIP_EDITS"))
            current.put("WORLD_RELATIONSHIP_EDITS", state.getJSONArray("WORLD_RELATIONSHIP_EDITS"));
        for (String field : List.of("ACTIVE_NARRATIVE", "CURRENT_OBJECTIVE")) {
            if (state.has(field)) current.put(field, state.get(field));
        }
        String activityStartedAt = state.optString("activityStartedAt");
        if (!activityStartedAt.isBlank()) current.put("activityStartedAt", activityStartedAt);
        if (opening) {
            String angle = state.optString("openingAngle");
            if (!angle.isBlank()) current.put("openingAngle", angle);
            JSONArray recentOpenings = state.optJSONArray("recentOpenings");
            if (recentOpenings != null && recentOpenings.length() > 0) current.put("recentOpenings", recentOpenings);
        } else {
            String memories = state.optString("memories");
            if (!memories.isBlank()) current.put("sharedMemories", memories);
        }
        String rules = RULES + "\n" + CharacterContextAssembler.FIRST_PERSON_RULE;
        if (current.has("WORLD_RELATIONSHIP_EDITS")) rules += "\n" + WorldRelationshipMap.RULE;
        if (current.has("OWN_LIFE") || current.has("HEARD_FACTS"))
            rules += "\n" + CharacterContextAssembler.LIFE_CONTEXT_RULE;
        if (current.has("ACTIVE_NARRATIVE") || current.has("CURRENT_OBJECTIVE"))
            rules += "\n" + CharacterContextAssembler.NARRATIVE_CONTEXT_RULE;
        return new Prompt(rules + "\nFixed character data:\n" + fixed, current);
    }

    void discard(String encounterId) { prune(packages, encounterId, ""); }

    void discard(Prepared prepared) {
        try {
            packages.deleteEncounterBeat(prepared.scriptId(), prepared.revisionId());
        } catch (java.io.IOException failure) {
            Log.w("CampusB7", "Encounter segment cleanup: " + failure.getClass().getSimpleName());
        }
    }

    private static void prune(StoryPackageStore store, String encounterId, String keepScript) {
        try {
            store.pruneEncounterBeats(encounterId, keepScript);
        } catch (java.io.IOException failure) {
            android.util.Log.w("CampusB7", "Encounter package cleanup: " + failure.getClass().getSimpleName());
        }
    }

    static JSONObject normalize(JSONObject parsed, String character, String title, JSONObject assets, JSONArray unresolved,
                                PerformanceCatalog catalog, EmotionDirector director) throws JSONException {
        JSONArray submitted = parsed.optJSONArray("lines");
        if (submitted == null || submitted.length() < 1 || submitted.length() > 3)
            throw new ResponseFailure("invalid_line_count", "Return a lines array with 1–3 spoken lines.");
        var lines = new JSONArray();
        for (int i = 0; i < submitted.length(); i++) {
            JSONObject candidate = submitted.optJSONObject(i);
            if (candidate == null)
                throw new ResponseFailure("invalid_line_shape", "Each array item must be an object with text for one spoken line.");
            if (!"dialogue".equals(candidate.optString("kind", "dialogue"))
                    || !character.equals(candidate.optString("characterId", character)))
                throw new ResponseFailure("invalid_speaker", "Only write dialogue for the supplied character. Omit kind and characterId.");
            if (!(candidate.opt("text") instanceof String text) || text.isBlank() || text.trim().length() > 240)
                throw new ResponseFailure("invalid_dialogue_text", "Provide a nonempty text string of at most 240 characters per line.");
            var line = new JSONObject().put("characterId", character).put("kind", "dialogue").put("text", text.trim());
            for (String key : List.of("ttsText", "translation")) {
                if (candidate.opt(key) instanceof String localized) line.put(key, localized);
            }
            for (String field : CUE_FIELDS) {
                if (!(candidate.opt(field) instanceof String id) || id.isBlank()) continue;
                String type = switch (field) {
                    case "bodyMotionId" -> PerformanceCatalog.BODY;
                    case "faceAnimationId" -> PerformanceCatalog.FACE;
                    default -> PerformanceCatalog.EXPRESSION;
                };
                if (catalog.available(character, assets.optString("outfitId"), type, id)) line.put(field, id);
                else unresolved.put(PhoneClient.object("line", i + 1, "field", field, "id", bounded(id, 256)));
            }
            String effect = candidate.optString("effectId");
            JSONArray availableEffects = assets.optJSONArray("effectIds");
            for (int j = 0; !effect.isEmpty() && availableEffects != null && j < availableEffects.length(); j++)
                if (effect.equals(availableEffects.optString(j))) {
                    line.put("effectId", effect);
                    break;
                }
            String gaze = candidate.optString("gazeIntent");
            if (gaze.equals("player") || gaze.equals("release")) line.put("gazeIntent", gaze);
            String camera = candidate.optString("cameraIntent");
            if (DialogueCamera.supports(camera, true)) line.put("cameraIntent", camera);
            if (director != null) director.apply(candidate, line);
            else for (String key : List.of("actionIntent", "expressionIntent")) {
                if (candidate.opt(key) instanceof String category) line.put(key, category);
            }
            if (director != null) {
                if (!line.has("emotionIntent")) line.put("emotionIntent", candidate.optString("emotionIntent", "neutral"));
                if (!line.has("emotionIntensity")) line.put("emotionIntensity", candidate.optString("emotionIntensity", "low"));
            }
            lines.put(line);
        }
        return new JSONObject().put("title", bounded(title, 96)).put("lines", lines);
    }

    static List<String> quickReplies(JSONObject parsed) {
        var result = new ArrayList<String>();
        JSONArray choices = parsed.optJSONArray("quickReplies");
        for (int i = 0; choices != null && i < choices.length() && result.size() < 3; i++) {
            if (!(choices.opt(i) instanceof String text)) continue;
            String value = text.strip();
            if (!value.isEmpty() && value.length() <= 40 && !result.contains(value)) result.add(value);
        }
        return List.copyOf(result);
    }

    private static JSONObject persona(JSONObject source, String id) throws JSONException {
        var selected = new JSONObject().put("name", source == null ? id : source.optString("name", id));
        for (String field : PERSONA_FIELDS) {
            if (source == null || source.isNull(field)) continue;
            selected.put(field, bounded(source.optString(field), 2200));
        }
        return selected;
    }

    private static JSONArray recent(JSONArray transcript, String currentTurn) throws JSONException {
        var rows = new ArrayDeque<JSONObject>();
        for (int i = transcript == null ? -1 : transcript.length() - 1; i >= 0 && rows.size() < 8; i--) {
            var row = transcript.optJSONObject(i);
            if (row == null) continue;
            String kind = row.optString("type");
            if (!"dialogue".equals(kind) && !"player_input".equals(kind)) continue;
            if ("player_input".equals(kind) && currentTurn.equals(row.optString("turnId"))) continue;
            rows.addFirst(PhoneClient.object("type", kind, "speakerId", row.optString("speakerId"),
                    "text", bounded(row.optString("text"), 400)));
        }
        return new JSONArray(rows);
    }

    private static Map<String, String> nodes(JSONObject script) throws JSONException {
        var result = new LinkedHashMap<String, String>();
        var nodes = script.getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            var node = nodes.getJSONObject(i);
            if (node.optString("type").equals("dialogue")) result.put(node.getString("nodeId"), node.getString("text"));
        }
        return Map.copyOf(result);
    }

    private static Map<String, String> events(JSONObject script) throws JSONException {
        var result = new LinkedHashMap<String, String>();
        var tracks = script.getJSONArray("tracks");
        for (int i = 0; i < tracks.length(); i++) {
            var track = tracks.getJSONObject(i);
            if (track.optString("type").equals("voice")) continue;
            var events = track.getJSONArray("events");
            for (int j = 0; j < events.length(); j++) {
                var event = events.getJSONObject(j);
                result.put(event.getString("eventId"), event.optString("runtimeAssetId", event.getString("operation")));
            }
        }
        return Map.copyOf(result);
    }

    private static String bounded(String text, int limit) { return PhoneMemory.bound(text, limit); }
    private static long elapsedMs(long start) { return (System.nanoTime() - start) / 1_000_000; }
}
