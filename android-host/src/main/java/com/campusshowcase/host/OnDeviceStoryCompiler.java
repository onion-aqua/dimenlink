package com.campusshowcase.host;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class OnDeviceStoryCompiler {
    private record Scene(String id, String time, String runtimeId) {
        boolean backdrop() { return runtimeId.startsWith("background."); }
        JSONObject binding() throws JSONException {
            return backdrop() ? new JSONObject().put("backgroundSourceId", runtimeId.substring("background.".length()))
                    : new JSONObject().put("runtimeSceneId", runtimeId);
        }
    }
    private record Actor(String characterId, String outfitId) { }
    private record Request(List<Actor> cast, Scene scene, ReplyLanguages languages, String synopsis,
                           Length length, JSONObject narrative, JSONArray castSettings) {
        JSONObject details() throws JSONException {
            var details = new JSONObject().put("language", languages.reply()).put("languages", languages.json())
                    .put("storyGoal", synopsis).put("cast", castSettings).put("location", scene.id).put("time", scene.time);
            if (length != null) details.put("length", length.id);
            if (narrative.length() > 0) details.put("narrative", narrative);
            return details;
        }
    }
    private record Cue(String field, String type, String operation) { }
    private record Caption(String display, JSONObject data, int durationMs) { }
    private record Handheld(String id, String kind, boolean release, int durationMs) { }
    private static final int ENTRANCE_MS = 1400, EXIT_MS = 1550;
    record Result(JSONObject script, JSONObject generation, ReplyLanguages languages) { }

    static final class LengthMismatch extends JSONException {
        LengthMismatch(String message) { super(message); }
    }

    enum Length {
        SHORT("short", 6, 10, 20, 40, 4, 3500),
        STANDARD("standard", 11, 16, 40, 75, 4, 5500),
        LONG("long", 17, 24, 75, 120, 6, 8000);

        private final String id;
        private final int minLines, maxLines, minSeconds, maxSeconds, timingTolerance;
        final int claudeOutputTokens;

        Length(String id, int minLines, int maxLines, int minSeconds, int maxSeconds,
               int timingTolerance, int claudeOutputTokens) {
            this.id = id;
            this.minLines = minLines;
            this.maxLines = maxLines;
            this.minSeconds = minSeconds;
            this.maxSeconds = maxSeconds;
            this.timingTolerance = timingTolerance;
            this.claudeOutputTokens = claudeOutputTokens;
        }

        static Length read(JSONObject form) throws JSONException {
            if (form.isNull("length")) return null;
            return switch (form.getString("length")) {
                case "short" -> SHORT;
                case "standard" -> STANDARD;
                case "long" -> LONG;
                default -> throw new JSONException("Unknown story length.");
            };
        }

        JSONObject promptBudget(int actors) throws JSONException {
            return new JSONObject().put("minLines", Math.max(minLines, actors)).put("maxLines", maxLines)
                    .put("minSeconds", minSeconds).put("maxSeconds", maxSeconds);
        }

        void requireLines(int lines, int actors) throws LengthMismatch {
            int minimum = Math.max(minLines, actors);
            if (lines < minimum || lines > maxLines)
                throw new LengthMismatch("The draft had " + lines + " lines. Return " + minimum + "–" + maxLines
                        + " total lines, including dialogue, narration and inner thoughts.");
        }

        void requireTime(double seconds) throws LengthMismatch {
            if (seconds < minSeconds - timingTolerance || seconds > maxSeconds + timingTolerance) {
                String repair = seconds < minSeconds ? "Develop the important exchanges with concrete reactions"
                        : "Condense the dialogue and narration while preserving the complete dramatic arc";
                throw new LengthMismatch("The draft's estimated running time was " + Math.round(seconds)
                        + " seconds. Target " + minSeconds + "–" + maxSeconds + " seconds. " + repair + ".");
            }
        }
    }

    private static final List<Scene> SCENES = List.of(
            new Scene("classroom", "noon", "scene.ClassroomNoon"),
            new Scene("classroom", "evening", "scene.ClassroomEvening"),
            new Scene("classroom", "night", "scene.ClassroomNight"),
            new Scene("academy", "noon", "scene.adv_toschool-00-00-noon"),
            new Scene("academy", "evening", "scene.adv_toschool-00-00-evening"),
            new Scene("academy", "night", "scene.adv_toschool-00-00-night"),
            new Scene("courtyard", "noon", "scene.adv_courtyard-00-00-noon"),
            new Scene("courtyard", "evening", "scene.adv_courtyard-00-00-evening"),
            new Scene("dormitory", "noon", "scene.adv_dormitory-00-00-noon"),
            new Scene("dormitory", "night", "scene.adv_dormitory-00-00-night"),
            new Scene("river", "noon", "scene.adv_riverbed-00-00-noon"),
            new Scene("river", "morning", "scene.adv_riverbed-00-00-morning"),
            new Scene("river", "evening", "scene.adv_riverbed-00-00-evening"),
            new Scene("river", "night", "scene.adv_riverbed-00-00-night"),
            new Scene("dance", "noon", "scene.lesson_danceroom-00-00-noon"),
            new Scene("hall", "noon", "scene.live_all001-00-noon")
    );
    private static final List<Cue> CUES = List.of(
            new Cue("bodyMotionId", "body_motion", "actormotion"),
            new Cue("faceAnimationId", "face_motion", "actorfacialmotion"),
            new Cue("expressionPresetId", "expression", "expression")
    );
    private static final Scene SCHOOL_GROUND = new Scene("school_ground", "noon", "scene.adv_ground-00-00-noon");
    private static final Scene DANCE_ROOM = new Scene("dance_room", "noon", "scene.lesson_danceroom-00-00-noon");
    private static final double STAGE_ACTOR_SPACING = 1.25;
    private final JSONObject registry;
    final PerformanceCatalog performance;
    private final VideoCallPerformance effects;
    private final JSONObject handheldActions;

    OnDeviceStoryCompiler(JSONObject registry) {
        this(new PerformanceCatalog(registry, new JSONObject()));
    }

    OnDeviceStoryCompiler(PerformanceCatalog performance) {
        this(performance, new VideoCallPerformance(new JSONObject()));
    }

    OnDeviceStoryCompiler(PerformanceCatalog performance, VideoCallPerformance effects) {
        this(performance, effects, new JSONObject());
    }

    OnDeviceStoryCompiler(PerformanceCatalog performance, VideoCallPerformance effects, JSONObject handheldActions) {
        this(performance, effects, handheldActions, null);
    }

    final CanonDirector director;

    OnDeviceStoryCompiler(PerformanceCatalog performance, VideoCallPerformance effects, JSONObject handheldActions,
                          CanonDirector director) {
        this.performance = performance;
        this.registry = performance.registry;
        this.effects = effects;
        this.handheldActions = handheldActions;
        this.director = director;
    }

    JSONObject options(Function<String, String> characterName, Function<String, String> sceneName,
                       Function<String, String> timeName) throws JSONException {
        var outfitsByRole = new java.util.TreeMap<String, JSONArray>();
        for (String id : performance.characterBindingIds) {
            JSONObject asset = registry.getJSONObject(id);
            if (!"character".equals(asset.optString("type"))) continue;
            String character = asset.getString("sourceAssetId");
            JSONArray outfits = asset.getJSONArray("outfitIds");
            for (int i = 0; i < outfits.length(); i++) {
                String outfit = outfits.getString(i);
                if (id.equals("character." + outfit) && matches(asset, "character", new Actor(character, outfit)))
                    outfitsByRole.computeIfAbsent(character, key -> new JSONArray())
                            .put(new JSONObject().put("id", outfit));
            }
        }
        var characters = new JSONArray();
        for (var entry : outfitsByRole.entrySet()) {
            String id = entry.getKey();
            characters.put(new JSONObject().put("id", id).put("name", name(characterName, id))
                    .put("outfits", entry.getValue()));
        }
        var scenes = new JSONArray();
        var timesByPlace = new java.util.LinkedHashMap<String, JSONArray>();
        for (Scene scene : SCENES)
            if (sceneAvailable(scene))
                timesByPlace.computeIfAbsent(scene.id, key -> new JSONArray())
                        .put(new JSONObject().put("id", scene.time).put("name", timeName.apply(scene.time)));
        for (var entry : timesByPlace.entrySet())
            scenes.put(new JSONObject().put("id", entry.getKey()).put("name", sceneName.apply(entry.getKey()))
                    .put("times", entry.getValue()));
        return new JSONObject().put("characters", characters).put("scenes", scenes);
    }

    JSONObject promptInventory(JSONObject form) throws JSONException {
        return promptInventory(form, false);
    }

    JSONObject promptInventory(JSONObject form, boolean encounter) throws JSONException {
        Request request = readRequest(form, encounter);
        var cast = new JSONArray();
        for (Actor actor : request.cast) {
            var entry = performance.palette(actor.characterId, actor.outfitId)
                    .put("effectIds", effects.effectIds(actor.characterId));
            if (!encounter) {
                var available = new JSONArray();
                for (var actions = handheldActions.keys(); actions.hasNext(); ) {
                    String action = actions.next();
                    if (handheld(action, actor) != null) available.put(action);
                }
                entry.put("propActions", available);
            }
            cast.put(entry);
        }
        Scene scene = request.scene;
        var shots = new JSONArray(encounter ? DialogueCamera.ENCOUNTER : DialogueCamera.STORY);
        var inventory = new JSONObject().put("cameraIntents", shots);
        if (!encounter) inventory.put("cameraSides", new JSONArray(DialogueCamera.SIDES))
                .put("cameraPitches", new JSONArray(DialogueCamera.PITCHES));
        return inventory.put("cast", cast).put("scene", scene.binding().put("location", scene.id)
                .put("time", scene.time));
    }

    JSONObject promptRequest(JSONObject form) throws JSONException {
        Request request = readRequest(form, false);
        var details = request.details();
        if (request.length != null) details.put("lengthBudget", request.length.promptBudget(request.cast.size()));
        if (request.narrative.length() > 0) details.put("narrative", StoryNarrative.prompt(request.narrative));
        return details;
    }

    private void resolveIntents(JSONObject line, Actor actor, List<String> bodies, List<String> faces)
            throws JSONException {
        String action = line.optString("actionIntent"), expression = line.optString("expressionIntent");
        String body = line.isNull("bodyMotionId") ? "" : line.optString("bodyMotionId");
        if (line.isNull("bodyMotionId") && !action.isBlank() && !action.equals("hold")) {
            String counterpart = line.isNull("expressionIntent") ? "pair" : expression;
            if (!line.isNull("faceAnimationId") || !line.isNull("expressionPresetId") || "hold".equals(counterpart)) counterpart = "";
            body = performance.pickForLine(actor.characterId, actor.outfitId, PerformanceCatalog.BODY, action, bodies, counterpart);
            if (!body.isEmpty()) line.put("bodyMotionId", body);
        }
        if (!line.isNull("faceAnimationId") || !line.isNull("expressionPresetId") || expression.equals("hold")) return;
        if (line.isNull("expressionIntent")) expression = "";
        String face = performance.pickForLine(actor.characterId, actor.outfitId, PerformanceCatalog.FACE, expression, faces, body);
        if (!face.isEmpty()) line.put("faceAnimationId", face);
        else if (!expression.isEmpty()) {
            String preset = performance.pick(actor.characterId, actor.outfitId, PerformanceCatalog.EXPRESSION, expression, List.of(), "");
            if (!preset.isEmpty()) line.put("expressionPresetId", preset);
        }
    }

    Result compile(JSONObject form, JSONObject modelOutput, String modelId, Function<String, String> characterName)
            throws JSONException {
        return compile(form, modelOutput, modelId, characterName, false);
    }

    Result compile(JSONObject form, JSONObject modelOutput, String modelId, Function<String, String> characterName,
                   boolean encounter) throws JSONException {
        return compile(form, modelOutput, modelId, characterName, encounter, false);
    }

    Result compilePrefix(JSONObject form, JSONObject modelOutput, String modelId, Function<String, String> characterName)
            throws JSONException {
        return compile(form, modelOutput, modelId, characterName, false, true);
    }

    private Result compile(JSONObject form, JSONObject modelOutput, String modelId, Function<String, String> characterName,
                           boolean encounter, boolean prefix) throws JSONException {
        Request request = readRequest(form, encounter);
        String title = requiredText(modelOutput, "title", 96);
        JSONArray lines = modelOutput.getJSONArray("lines");
        int maximum = encounter ? 3 : 24;
        if (prefix) {
            if (lines.length() == 0 || lines.length() > maximum) throw new JSONException("Invalid story prefix length.");
        } else if (request.length != null) request.length.requireLines(lines.length(), request.cast.size());
        else if (lines.length() < request.cast.size() || lines.length() > maximum)
            throw new JSONException("Story must contain between " + request.cast.size() + " and " + maximum + " lines.");
        var cast = new java.util.LinkedHashMap<String, Actor>();
        var actors = new JSONArray();
        int castSize = request.cast.size();
        int frontRowSize = encounter || castSize <= 3 ? castSize : castSize / 2;
        double spacing = encounter ? .8 : STAGE_ACTOR_SPACING;
        for (int i = 0; i < castSize; i++) {
            Actor actor = request.cast.get(i);
            cast.put(actor.characterId, actor);
            boolean backRow = i >= frontRowSize;
            int rowIndex = backRow ? i - frontRowSize : i;
            int rowSize = backRow ? castSize - frontRowSize : frontRowSize;
            double x = (rowIndex - (rowSize - 1) / 2.0) * spacing;
            double z = backRow ? -.2 - spacing : -.2;
            if (frontRowSize * 2 == castSize) x += (backRow ? .25 : -.25) * spacing;
            if (!encounter && castSize == 3) z -= .12 * Math.abs(x);
            actors.put(new JSONObject().put("slotId", actor.characterId).put("characterId", actor.characterId)
                    .put("outfitId", actor.outfitId).put("initialState", transform(x, 0, z,
                            0, -Math.signum(x) * 18, 0)));
        }
        var tracks = new JSONArray();
        Scene scene = request.scene;
        if (!encounter) addStageCamera(tracks);

        var speaking = new HashSet<String>();
        var onStage = new HashSet<String>();
        var heldProps = new HashMap<String, String>();
        var recentBodies = new java.util.HashMap<String, List<String>>();
        var recentFaces = new java.util.HashMap<String, List<String>>();
        var nodes = new JSONArray();
        var allowedPatterns = new HashSet<String>();
        var usedPatterns = new java.util.LinkedHashSet<String>();
        if (!encounter && director != null) {
            var patterns = director.forCast(castSize).getJSONArray("patterns");
            for (int i = 0; i < patterns.length(); i++) allowedPatterns.add(patterns.getJSONObject(i).getString("id"));
        }
        CanonDirector.Shot previousShot = null;
        int timeMs = encounter ? 150 : 450;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.getJSONObject(i);
            String kind = line.isNull("kind") ? "dialogue" : requiredText(line, "kind", 20);
            if (!Set.of("dialogue", "narration", "inner_thought").contains(kind))
                throw new JSONException("Unsupported story line kind: " + kind);
            boolean dialogue = "dialogue".equals(kind);
            if (encounter && !dialogue) throw new JSONException("An encounter beat contains only spoken dialogue.");
            String character = line.isNull("characterId") && "narration".equals(kind)
                    ? null : requiredText(line, "characterId", 64);
            Actor actor = cast.get(character);
            if (character != null && actor == null)
                throw new JSONException("Story line uses an actor outside the selected cast: " + character);
            if (dialogue) speaking.add(character);
            if (dialogue && (line.has("actionIntent") || line.has("expressionIntent"))) {
                line = new JSONObject(line.toString());
                resolveIntents(line, actor, recentBodies.computeIfAbsent(character, k -> new ArrayList<>()),
                        recentFaces.computeIfAbsent(character, k -> new ArrayList<>()));
            }
            Handheld prop = encounter || actor == null ? null :
                    resolveHandheld(line.optString("propAction"), actor, heldProps.get(character));
            boolean hasPropPose = prop != null || heldProps.containsKey(character);
            String nodeId = "line_" + (i + 1);
            var arrivals = encounter ? List.<String>of() : stageActors(line.optJSONArray("enterActorIds"), cast);
            var entering = new java.util.LinkedHashSet<>(arrivals);
            if (!encounter && character != null) entering.add(character);
            entering.removeAll(onStage);
            onStage.addAll(entering);
            if (!entering.isEmpty()) {
                addStageTransitions(tracks, entering, nodeId, "story_enter", timeMs, ENTRANCE_MS);
                timeMs += ENTRANCE_MS;
            }
            String next = i + 1 == lines.length() ? "generated:end" : "line_" + (i + 2);
            Caption caption = caption(line, kind, request.languages, encounter);
            if (encounter && line.has("emotionIntent")) caption.data
                    .put("emotionIntent", line.getString("emotionIntent"))
                    .put("emotionIntensity", line.getString("emotionIntensity"));
            JSONObject emotion = encounter ? line.optJSONObject(EmotionDirectorV2.METADATA) : null;
            if (emotion != null) caption.data.put(EmotionDirectorV2.METADATA, emotion);
            int durationMs = caption.durationMs;
            if (dialogue && request.length != null) {
                String spoken = caption.data.getString("ttsText");
                durationMs = Math.max(durationMs, readingTime(spoken, request.languages.tts()));
            }
            if (prop != null) {
                durationMs = Math.max(durationMs, prop.durationMs);
                addHandheld(tracks, prop, character, nodeId, timeMs);
                if (prop.release) heldProps.remove(character);
                else heldProps.put(character, prop.kind);
            }
            var node = new JSONObject().put("nodeId", nodeId).put("type", dialogue ? "dialogue" : "narration")
                    .put("text", caption.display).put("data", caption.data).put("nextNodeId", next).put("branchScope", "root")
                    .put("sourceTimeSeconds", timeMs / 1000.0).put("durationSeconds", durationMs / 1000.0);
            if (dialogue || "inner_thought".equals(kind))
                node.put("speakerSlotId", character).put("originalSpeakerName", name(characterName, character));
            nodes.put(node);
            for (Cue cue : CUES) {
                if (hasPropPose && PerformanceCatalog.BODY.equals(cue.type)) continue;
                if (line.isNull(cue.field)) continue;
                String assetId = requiredText(line, cue.field, 256);
                if (actor == null) throw new JSONException("Select a character for " + cue.field + " on " + kind + ".");
                if (!matches(registry.optJSONObject(assetId), cue.type, actor))
                    throw new JSONException(cue.field + " " + assetId + " is unavailable for " + character + "/" + actor.outfitId);
                if (PerformanceCatalog.BODY.equals(cue.type))
                    PerformanceCatalog.remember(recentBodies.computeIfAbsent(character, k -> new ArrayList<>()), assetId);
                if (PerformanceCatalog.FACE.equals(cue.type))
                    PerformanceCatalog.remember(recentFaces.computeIfAbsent(character, k -> new ArrayList<>()), assetId);
                String eventId = cue.type + ":" + nodeId;
                JSONObject action = event(eventId, cue.operation, assetId, timeMs / 1000.0)
                        .put("durationSeconds", durationMs / 1000.0).put("loop", false)
                        .put("data", new JSONObject().put("dialogueAnchorNodeId", nodeId));
                if (emotion != null && (cue.type.equals("body_motion") || cue.type.equals("face_motion")))
                    action.put("transitionSeconds", emotion.getInt("transitionMs") / 1000.0);
                if (emotion != null && cue.type.equals("expression"))
                    action.getJSONObject("data").put(EmotionDirectorV2.METADATA, emotion);
                tracks.put(track(eventId, cue.type, character, action));
            }
            String effect = dialogue ? line.optString("effectId", "") : "";
            if (!effect.isEmpty() && effects.supportsEffect(character, effect)) {
                String effectEvent = "effect:" + nodeId;
                JSONObject cue = new JSONObject().put("eventId", effectEvent).put("operation", "story_effect").put("branchScope", "root")
                        .put("startSeconds", timeMs / 1000.0)
                        .put("durationSeconds", Math.min(durationMs, "exclamation".equals(effect) ? 1100 : 3400) / 1000.0)
                        .put("data", new JSONObject().put("effectId", effect).put("dialogueAnchorNodeId", nodeId));
                tracks.put(track(effectEvent, "actor_behavior", character, cue));
            }
            var direction = allowedPatterns.isEmpty() ? null : CanonDirector.line(line.optJSONObject("direction"),
                    previousShot, character, onStage, allowedPatterns, castSize);
            previousShot = direction == null ? null : direction.shot();
            int pauseMs = 0;
            if (direction != null) {
                usedPatterns.add(direction.pattern());
                addDirection(tracks, direction, cast, character, nodeId, timeMs, durationMs);
                pauseMs = direction.pauseMs();
                if (pauseMs > 0) caption.data.put("directorPauseAfterMs", pauseMs);
            }
            if (dialogue && previousShot == null)
                dialogueFraming(tracks, line, character, nodeId, timeMs, durationMs, encounter, hasPropPose, prop);
            timeMs += durationMs + (encounter ? 40 : 240) + pauseMs;
            if (!encounter) {
                var exiting = stageActors(line.optJSONArray("exitActorIds"), cast).stream()
                        .filter(onStage::remove).collect(Collectors.toList());
                if (!exiting.isEmpty()) {
                    exiting.forEach(heldProps::remove);
                    addStageTransitions(tracks, exiting, nodeId, "story_exit", timeMs, EXIT_MS);
                    timeMs += EXIT_MS;
                }
            }
        }
        if (!prefix && !speaking.equals(cast.keySet()))
            throw new JSONException("Every selected actor must speak at least once.");
        double duration = (timeMs + (encounter ? 0 : 500)) / 1000.0;
        if (!prefix && request.length != null) request.length.requireTime(duration);
        nodes.put(new JSONObject().put("nodeId", "generated:end").put("type", "end")
                .put("branchScope", "root").put("sourceTimeSeconds", duration));

        String scriptId = identifier(encounter ? "generated_encounter_" : "generated_");
        JSONObject provenance = new JSONObject().put("generationId", identifier("gen_"))
                .put("modelId", modelId).put("providerKind", "android_chat_llm")
                .put("generatedAt", Instant.now().toString());
        if (!allowedPatterns.isEmpty()) provenance.put("canonDirector",
                new JSONObject().put("version", "1.0").put("patterns", new JSONArray(usedPatterns)));
        JSONObject generation = new JSONObject(provenance.toString()).put("scriptId", scriptId)
                .put("revisionId", identifier("rev_")).put("sourceEvidence", new JSONArray())
                .put("request", request.details())
                .put("timing", new JSONObject().put("durationSeconds", duration));
        if (request.length != null)
            generation.getJSONObject("timing").put("estimatedDurationSeconds", duration);
        JSONObject script = new JSONObject().put("schemaVersion", "1.0.0").put("scriptId", scriptId)
                .put("title", title).put("sourceKind", "generated").put("generation", provenance)
                .put("source", new JSONObject().put("type", "generated"))
                .put("scene", scene.binding())
                .put("actors", actors).put("entryNodeId", "line_1").put("nodes", nodes)
                .put("choices", new JSONArray()).put("edges", new JSONArray()).put("tracks", tracks);
        if (encounter) generation.put("encounterId", requiredText(form, "encounterId", 96))
                .put("turnId", requiredText(form, "turnId", 96));
        return new Result(script, generation, request.languages);
    }

    String encounterTime(String sceneId, String period) throws JSONException {
        if (SCHOOL_GROUND.id.equals(sceneId) && sceneAvailable(SCHOOL_GROUND)) return SCHOOL_GROUND.time;
        if (DANCE_ROOM.id.equals(sceneId) && sceneAvailable(DANCE_ROOM)) return DANCE_ROOM.time;
        return SCENES.stream().filter(scene -> scene.id.equals(sceneId) && sceneAvailable(scene))
                .map(Scene::time).min(java.util.Comparator.comparingInt(time -> time.equals(period) ? 0 : time.equals("noon") ? 1 : 2))
                .orElseThrow(() -> new JSONException("Encounter scene unavailable: " + sceneId));
    }

    static ReplyLanguages languages(JSONObject form) throws JSONException {
        String key = form.has("reply_languages") ? "reply_languages" : "languages";
        if (form.has(key)) {
            try {
                return ReplyLanguages.read(form.getJSONObject(key));
            } catch (B6Client.Failure error) {
                throw new JSONException("Invalid story language settings.");
            }
        }
        if (form.isNull("language")) return ReplyLanguages.DEFAULTS;
        String legacy = requiredText(form, "language", 20);
        String language = switch (legacy) {
            case "en", "en-US" -> "en";
            case "ja", "ja-JP" -> "ja";
            case "zh-CN" -> "zh-CN";
            default -> throw new JSONException("Story language is unavailable: " + legacy);
        };
        return new ReplyLanguages(language, language, "none", false);
    }

    private static Caption caption(JSONObject line, String kind, ReplyLanguages settings, boolean encounter) throws JSONException {
        boolean dialogue = "dialogue".equals(kind);
        String language = dialogue ? settings.reply() : settings.narrationLanguage();
        String original = languageText(line, "text", language, 240);
        var data = new JSONObject().put("kind", kind).put("originalText", original).put("language", language);
        int duration = readingTime(original, language);
        if (!dialogue) return new Caption(original, data, duration);

        String spoken = original;
        if (encounter) {
            var speech = BeatSpeech.select(line, original, settings);
            spoken = speech.text();
            speech.writeMetadata(data);
            data.put("configuredTranslationLanguage", settings.translation());
        } else if (settings.separateSpeech()) {
            String field = line.isNull("ttsText") && settings.tts().equals(settings.translation()) ? "translation" : "ttsText";
            spoken = languageText(line, field, settings.tts(), 600);
        }
        data.put("ttsText", spoken).put("ttsLanguage", settings.tts());
        if ("none".equals(settings.translation())) return new Caption(original, data, duration);

        String translation = settings.translation();
        String translated;
        if (translation.equals(language)) translated = original;
        else if (translation.equals(settings.tts()) && !spoken.isEmpty()) translated = spoken;
        else translated = encounter ? optionalLanguageText(line, "translation", translation)
                : languageText(line, "translation", translation, 600);
        if (translated.isEmpty()) return new Caption(original, data, duration);
        data.put("translation", translated).put("translationLanguage", translation);
        var presentation = new JSONObject().put("translation_text", translated).put("translation_language", translation);
        String displayed = settings.callCaption(original, presentation);
        int translatedDuration = readingTime(translated, translation);
        duration = settings.translationOnlyEnabled() ? translatedDuration : Math.max(duration, translatedDuration);
        return new Caption(displayed, data, duration);
    }

    JSONObject sceneBinding(JSONObject form) throws JSONException {
        return readRequest(form, false).scene.binding();
    }

    private Request readRequest(JSONObject form, boolean encounter) throws JSONException {
        JSONArray selected = form.getJSONArray("cast");
        if (selected.length() < 1 || selected.length() > 8)
            throw new JSONException("Select between 1 and 8 story actors.");
        var cast = new ArrayList<Actor>();
        var castSettings = new JSONArray();
        var seen = new HashSet<String>();
        for (int i = 0; i < selected.length(); i++) {
            JSONObject row = selected.getJSONObject(i);
            var actor = new Actor(requiredText(row, "characterId", 64), requiredText(row, "outfitId", 64));
            JSONObject asset = registry.optJSONObject("character." + actor.outfitId);
            if (!seen.add(actor.characterId) || !matches(asset, "character", actor)
                    || !actor.characterId.equals(asset.optString("sourceAssetId")))
                throw new JSONException("Invalid character and outfit: " + actor.characterId + "/" + actor.outfitId);
            cast.add(actor);
            if (!encounter) {
                var settings = new JSONObject().put("characterId", actor.characterId).put("outfitId", actor.outfitId);
                StoryNarrative.copyActorFields(row, settings);
                castSettings.put(settings);
            }
        }
        String location = requiredText(form, "location", 64);
        String time = requiredText(form, "time", 64);
        Scene scene = null;
        if (encounter && form.has("stageAssetId")) {
            var selectedScene = new Scene(location, time, requiredText(form, "stageAssetId", 256));
            if (sceneAvailable(selectedScene)) scene = selectedScene;
        } else {
            scene = SCENES.stream().filter(item -> item.id.equals(location) && item.time.equals(time)
                    && sceneAvailable(item)).findFirst().orElse(null);
            if (encounter && SCHOOL_GROUND.id.equals(location) && SCHOOL_GROUND.time.equals(time)
                    && sceneAvailable(SCHOOL_GROUND)) scene = SCHOOL_GROUND;
            if (encounter && DANCE_ROOM.id.equals(location) && DANCE_ROOM.time.equals(time)
                    && sceneAvailable(DANCE_ROOM)) scene = DANCE_ROOM;
        }
        if (scene == null) throw new JSONException("Scene is unavailable: " + location + "/" + time);
        return new Request(cast, scene, languages(form), requiredText(form, "storyGoal", 1200),
                encounter ? null : Length.read(form), encounter ? new JSONObject() : StoryNarrative.read(form),
                encounter ? selected : castSettings);
    }

    private boolean sceneAvailable(Scene scene) {
        JSONObject row = registry.optJSONObject(scene.runtimeId());
        String type = scene.backdrop() ? "background" : "scene";
        return row != null && scene.runtimeId().startsWith(type + ".") && type.equals(row.optString("type"));
    }

    private static boolean matches(JSONObject asset, String type, Actor actor) {
        return asset != null && type.equals(asset.optString("type"))
                && contains(asset.optJSONArray("characterIds"), actor.characterId)
                && contains(asset.optJSONArray("outfitIds"), actor.outfitId);
    }

    private static boolean contains(JSONArray values, String expected) {
        for (int i = 0; values != null && i < values.length(); i++)
            if (expected.equals(values.optString(i))) return true;
        return false;
    }

    private JSONObject event(String eventId, String operation, String assetId, double start) throws JSONException {
        return new JSONObject().put("eventId", eventId).put("operation", operation).put("branchScope", "root")
                .put("runtimeAssetId", assetId).put("sourceAssetId", registry.getJSONObject(assetId).getString("sourceAssetId"))
                .put("startSeconds", start);
    }

    private void addStageCamera(JSONArray tracks) throws JSONException {
        JSONObject camera = registry.optJSONObject("camera.inline");
        if (camera == null || !"camera".equals(camera.optString("type"))) return;
        JSONObject settings = new JSONObject().put("transform", transform(0, 1.34, 2.1, 5, 180, 0))
                .put("focalLength", 46);
        tracks.put(track("stage:camera", "camera", null,
                event("stage:camera", "camerasetting", "camera.inline", 0)
                        .put("data", new JSONObject().put("setting", settings))));
    }

    private static List<String> stageActors(JSONArray ids, java.util.Map<String, Actor> cast) {
        var result = new ArrayList<String>();
        if (ids != null) for (int i = 0; i < ids.length(); i++) {
            String id = ids.optString(i);
            if (cast.containsKey(id)) result.add(id);
        }
        return result;
    }

    private static void addStageTransitions(JSONArray tracks, Iterable<String> actors, String node,
                                            String operation, int startMs, int durationMs) throws JSONException {
        for (String actor : actors) {
            String id = operation + ":" + node + ":" + actor;
            tracks.put(track(id, "actor_behavior", actor, new JSONObject().put("eventId", id)
                    .put("operation", operation).put("branchScope", "root").put("startSeconds", startMs / 1000.0)
                    .put("durationSeconds", durationMs / 1000.0)
                    .put("data", new JSONObject().put("dialogueAnchorNodeId", node))));
        }
    }

    private Handheld handheld(String id, Actor actor) {
        JSONObject action = handheldActions.optJSONObject(id);
        if (action == null) return null;
        JSONArray outfits = action.optJSONArray("outfits");
        for (int i = 0; i < outfits.length(); i++)
            if (actor.outfitId.equals(outfits.optString(i)))
                return new Handheld(id, action.optString("kind"), action.optBoolean("release"),
                        (int) Math.ceil(action.optDouble("duration") * 1000));
        return null;
    }

    private Handheld resolveHandheld(String id, Actor actor, String held) {
        Handheld action = handheld(id, actor);
        if (action == null) return null;
        if (action.release && !action.kind.equals(held)) return null;
        if (action.kind.equals("phone")) {
            if (!action.kind.equals(held) && !action.release) return handheld("phone_take_out", actor);
            if (id.equals("phone_take_out") && action.kind.equals(held)) return handheld("phone_check", actor);
        }
        return action;
    }

    private static void addHandheld(JSONArray tracks, Handheld prop, String actor, String node, int startMs)
            throws JSONException {
        String id = "prop:" + node;
        var cue = new JSONObject().put("eventId", id).put("operation", "story_handheld")
                .put("branchScope", "root").put("startSeconds", startMs / 1000.0)
                .put("durationSeconds", prop.durationMs / 1000.0)
                .put("data", new JSONObject().put("dialogueAnchorNodeId", node).put("propAction", prop.id));
        tracks.put(track(id, "actor_behavior", actor, cue));
    }

    private void dialogueFraming(JSONArray tracks, JSONObject line, String actor, String node, int start, int duration,
                                boolean encounter, boolean hasPropPose, Handheld prop)
            throws JSONException {
        double seconds = start / 1000.0;
        String gaze = line.optString("gazeIntent");
        if (encounter && (gaze.equals("player") || gaze.equals("release"))) {
            String id = "gaze:" + node;
            var data = new JSONObject().put("dialogueAnchorNodeId", node);
            if (gaze.equals("player")) data.put("stagePointId", "stage_center");
            else data.put("stop", true);
            tracks.put(track(id, "actor_behavior", actor, new JSONObject().put("eventId", id)
                    .put("operation", "story_gaze").put("branchScope", "root").put("startSeconds", seconds)
                    .put("durationSeconds", duration / 1000.0).put("data", data)));
        }
        String camera = line.optString("cameraIntent");
        String side = line.optString("cameraSide"), pitch = line.optString("cameraPitch");
        boolean widerPropShot = prop != null && (prop.id.equals("phone_take_out") || prop.id.equals("phone_put_away") ||
                prop.id.equals("phone_show") || prop.kind.equals("microphone"));
        if (hasPropPose && (camera.isEmpty() || camera.equals("face_closeup") || camera.equals("chest_up") ||
                widerPropShot && camera.equals("waist_up")))
            camera = widerPropShot ? "knee_up" : "waist_up";
        if (!encounter && camera.isEmpty() && (DialogueCamera.SIDES.contains(side) || DialogueCamera.PITCHES.contains(pitch)))
            camera = "chest_up";
        if (DialogueCamera.supports(camera, encounter) && registry.has("camera.inline")) {
            String id = "camera:" + node;
            var setting = new JSONObject().put("transform", transform(0, 1.34, 2.1, 5, 180, 0))
                    .put("focalLength", 46);
            var data = new JSONObject().put("dialogueAnchorNodeId", node).put("targetActorSlotId", actor)
                    .put("cameraIntent", camera).put("setting", setting);
            if (encounter) data.put("encounterFraming", camera);
            else {
                if (DialogueCamera.SIDES.contains(side)) data.put("cameraSide", side);
                if (DialogueCamera.PITCHES.contains(pitch)) data.put("cameraPitch", pitch);
            }
            tracks.put(track(id, "camera", null, event(id, "camerasetting", "camera.inline", seconds)
                    .put("durationSeconds", duration / 1000.0).put("data", data)));
        }
    }

    private void addDirection(JSONArray tracks, CanonDirector.Direction direction, java.util.Map<String, Actor> cast,
                              String speaker, String node, int start, int duration) throws JSONException {
        double seconds = start / 1000.0;
        var shot = direction.shot();
        if (shot != null && registry.has("camera.inline")) {
            String id = "camera:" + node;
            var data = new JSONObject().put("dialogueAnchorNodeId", node).put("directorShotId", shot.id())
                    .put("directorPatternId", direction.pattern()).put("cameraIntent", shot.framing())
                    .put("targetActorSlotId", shot.focus()).put("secondaryActorSlotId", shot.partner())
                    .put("speakerSlotId", speaker);
            tracks.put(track(id, "camera", null, event(id, "camerasetting", "camera.inline", seconds)
                    .put("durationSeconds", duration / 1000.0).put("data", data)));
        }
        if (!direction.lookAt().isEmpty()) {
            String id = "gaze:" + node;
            var data = new JSONObject().put("dialogueAnchorNodeId", node);
            if (direction.lookAt().equals("producer")) data.put("stagePointId", "stage_center");
            else data.put("targetActorSlotId", direction.lookAt());
            tracks.put(track(id, "actor_behavior", speaker, new JSONObject().put("eventId", id)
                    .put("operation", "story_gaze").put("branchScope", "root").put("startSeconds", seconds)
                    .put("durationSeconds", duration / 1000.0).put("data", data)));
        }
        var reaction = direction.reaction();
        if (reaction == null) return;
        var listener = cast.get(reaction.getString("actor"));
        var performanceLine = new JSONObject();
        if (!reaction.isNull("actionIntent")) performanceLine.put("actionIntent", reaction.getString("actionIntent"));
        if (!reaction.isNull("expressionIntent")) performanceLine.put("expressionIntent", reaction.getString("expressionIntent"));
        resolveIntents(performanceLine, listener, List.of(), List.of());
        for (Cue cue : CUES) {
            String assetId = performanceLine.optString(cue.field);
            if (assetId.isEmpty()) continue;
            String id = "react:" + cue.type + ":" + node;
            var data = new JSONObject().put("dialogueAnchorNodeId", node).put("directorReaction", true);
            tracks.put(track(id, cue.type, listener.characterId, event(id, cue.operation, assetId, seconds)
                    .put("durationSeconds", Math.min(duration / 1000.0, 1.6)).put("loop", false).put("data", data)));
        }
    }

    private static JSONObject track(String id, String type, String actor, JSONObject event) throws JSONException {
        return new JSONObject().put("trackId", id).put("type", type).put("actorSlotId", actor)
                .put("events", new JSONArray().put(event));
    }

    private static JSONObject transform(double x, double y, double z, double pitch, double yaw, double roll)
            throws JSONException {
        return new JSONObject().put("position", vector(x, y, z)).put("rotation", vector(pitch, yaw, roll));
    }

    private static JSONObject vector(double x, double y, double z) throws JSONException {
        return new JSONObject().put("x", x).put("y", y).put("z", z);
    }

    private static int readingTime(String text, String language) {
        boolean english = "en".equals(language);
        int units = english ? text.split("\\s+").length : text.codePointCount(0, text.length());
        double unitsPerSecond = english ? 3.0 : 8.5;
        return (int) Math.max(1200, Math.min(8000, Math.round(1000 * units / unitsPerSecond)));
    }

    private static String requiredText(JSONObject object, String key, int maximum) throws JSONException {
        Object value = object.opt(key);
        if (value instanceof String text) {
            String clean = text.trim();
            if (!clean.isEmpty() && clean.length() <= maximum) return clean;
        }
        throw new JSONException("Missing or invalid " + key + ".");
    }

    private static String languageText(JSONObject object, String key, String language, int maximum) throws JSONException {
        String text = ReplyLanguages.languageText(requiredText(object, key, maximum), language);
        if (text.isEmpty()) throw new JSONException(key + " must use " + language + ".");
        return text;
    }

    private static String optionalLanguageText(JSONObject object, String key, String language) {
        Object value = object.opt(key);
        return value instanceof String text && text.length() <= 600 && !"@SAME".equals(text.strip())
                ? ReplyLanguages.languageText(text, language) : "";
    }

    private static String identifier(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "");
    }

    private static String name(Function<String, String> lookup, String id) {
        String label = lookup.apply(id);
        return label == null || label.isBlank() ? id : label;
    }
}
