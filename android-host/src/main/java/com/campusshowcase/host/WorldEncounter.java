package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;

final class WorldEncounter {
    private enum State { Preparing, Generating, Playing, WaitingForPlayer, Ending, Completed, Interrupted, Failed }

    private final Context context;
    private final LivingWorld world;
    private final SharedPreferences pending;
    private final PhoneClient phone;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.ExecutorService segments = Executors.newFixedThreadPool(2);
    private final Consumer<JSONObject> send;

    private WorldScenes.Group place;
    private WorldScope sceneScope;
    private final java.util.Set<String> settling = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private WorldScenes.Scene variant;
    private ZonedDateTime previewTime;
    private LivingWorld.SceneCapability scene;
    private String stageAssetId = "";
    private String conversationStageAssetId = "";
    private LivingWorld.Presence selected;
    private String narrativeLead = "";
    private java.util.Set<String> narrativeCast = java.util.Set.of();
    private String loaded = "", rosterRequest = "";
    private java.util.Set<String> loadedParticipants = java.util.Set.of();
    private boolean restored;
    private Session session;
    private EncounterOpeningPrefetch.Scope openingRequested;
    private EncounterOpeningPrefetch.Candidate openingCandidate;

    private static final class Session {
        final String id = UUID.randomUUID().toString();
        final String character, outfit, activity, world, scene, sceneName;
        final Instant started, activityStartedAt;
        final long startedElapsed = SystemClock.elapsedRealtime();
        final JSONObject rows = new JSONObject();
        JSONArray stateUpdates = new JSONArray();
        String branch = "", turn = "", beat = "", lastInput = "";
        final java.util.HashSet<String> acceptedInputs = new java.util.HashSet<>();
        final String availability;
        final String scheduleWindow;
        final WorldAppointments.Appointment meeting;
        int round;
        State state = State.Preparing;
        AgentHttp.Control control;
        InteractiveStoryGenerator.Prepared prepared;
        Segment playingSegment;
        JSONObject appointment;
        List<String> replies = List.of();
        boolean hasPresentation, firstDialogue;
        long generationStarted;
        Runnable timeout;
        StreamTurn stream;
        EncounterModelRouter.Tier previousTier;
        final EmotionDirectorV2.State performance = new EmotionDirectorV2.State();
        final List<LivingWorld.Presence> staged;
        final java.util.Map<String, EmotionDirectorV2.State> performances = new java.util.HashMap<>();
        List<GroupEncounterMemory.Participant> groupMemory = List.of();
        boolean partnerPresent = true;
        String rosterChangeRequest = "";

        Session(LivingWorld.Presence actor, List<LivingWorld.Presence> staged, String world, String sceneName, Instant started,
                WorldAppointments.Appointment meeting) {
            character = actor.characterId();
            outfit = actor.outfitId();
            activity = actor.activity();
            activityStartedAt = actor.startedAt();
            availability = actor.availability();
            scheduleWindow = EncounterOpeningPrefetch.scheduleWindow(actor);
            this.world = world;
            scene = actor.sceneId();
            this.sceneName = sceneName;
            this.started = started;
            this.staged = staged;
            this.meeting = meeting;
            performances.put(character, performance);
            for (var member : staged) performances.computeIfAbsent(member.characterId(), ignored -> new EmotionDirectorV2.State());
        }

        boolean group() { return staged.size() == 2; }
        Instant time() { return started.plusMillis(SystemClock.elapsedRealtime() - startedElapsed); }
        List<LivingWorld.Presence> present() { return partnerPresent ? staged : staged.subList(0, 1); }
    }

    private static final class StreamTurn {
        final AgentHttp.Control model;
        final AgentHttp.Control speech = new AgentHttp.Control();
        final ArrayDeque<Segment> pending = new ArrayDeque<>();
        final long started;
        final String epoch;
        int dispatched, published, completed, presented;
        boolean producerDone;
        String failure = "";
        long lastBeatEnded = -1;
        Runnable deadline;
        List<String> choices = List.of();
        JSONArray stateUpdates = new JSONArray();

        StreamTurn(AgentHttp.Control model, long started, String epoch) {
            this.model = model;
            this.started = started;
            this.epoch = epoch;
        }
    }

    private static final class Segment {
        final String beatId;
        final int sequence;
        boolean ready;
        InteractiveStoryGenerator.Prepared prepared;
        JSONObject appointment;
        volatile EncounterPcmStream pcm;
        StorySpeech.PcmLine pcmLine;

        Segment(StreamTurn turn, int modelId) {
            sequence = turn.dispatched + turn.pending.size() + 1;
            beatId = turn.epoch + "_" + modelId;
        }
    }

    WorldEncounter(Context context, Consumer<JSONObject> send) {
        this.context = context.getApplicationContext();
        this.send = packet -> {
            stamp(packet);
            send.accept(packet);
        };
        world = new LivingWorld(this.context);
        pending = this.context.getSharedPreferences("world_encounter_outbox", Context.MODE_PRIVATE);
        worker.execute(() -> EncounterPcmStream.prune(this.context.getExternalFilesDir(null)));
        phone = PhoneClient.open(this.context);
        for (String id : pending.getAll().keySet()) syncPending(id);
    }

    LivingWorld world() { return world; }

    boolean prepareScene(WorldScenes.Group place, WorldScenes.Scene variant) {
        return prepareScene(place, variant, null);
    }

    boolean prepareScene(WorldScenes.Group place, WorldScenes.Scene variant, ZonedDateTime previewTime) {
        return prepareScene(place, variant, "", java.util.Set.of(), previewTime);
    }

    boolean prepareScene(WorldScenes.Group place, WorldScenes.Scene variant, String lead, java.util.Set<String> cast) {
        return prepareScene(place, variant, lead, cast, null);
    }

    private boolean prepareScene(WorldScenes.Group place, WorldScenes.Scene variant, String lead,
                                 java.util.Set<String> cast, ZonedDateTime previewTime) {
        sceneScope = WorldScope.capture(context);
        this.place = place;
        this.variant = variant;
        this.previewTime = previewTime;
        narrativeLead = lead;
        narrativeCast = java.util.Set.copyOf(cast);
        var capability = world.scene(variant.id());
        scene = null;
        stageAssetId = "";
        conversationStageAssetId = "";
        if (capability == null || !capability.supportsEncounter()) return false;
        boolean explorable = capability.supportsExploration();
        stageAssetId = explorable ? WorldScenes.runtimeSceneId(context, variant)
                : capability.backgroundAssetId();
        if (stageAssetId.isEmpty()) return false;
        // Keep the real interior behind the cast so it can provide floor contact and occlusion.
        boolean useInterior = place.id().equals("classroom") || variant.slug().startsWith("adv_classroom-")
                || variant.slug().startsWith("adv_corridor-");
        String backdrop = explorable && !useInterior ? WorldScenes.runtimeBackgroundId(context, variant) : "";
        conversationStageAssetId = backdrop.isEmpty() ? stageAssetId : backdrop;
        scene = capability;
        selectDefault();
        return true;
    }

    boolean isActiveScene() { return scene != null; }

    void ready() {
        restored = true;
        refresh();
        prepareOpening();
        if (previewTime == null) advanceSceneWorld();
        armRefresh();
    }

    private final Runnable refreshScene = new Runnable() {
        @Override public void run() {
            if (scene == null) return;
            refresh();
            advanceSceneWorld();
            armRefresh();
        }
    };

    private void advanceSceneWorld() {
        var scope = sceneScope;
        LifeJob.advanceForeground(context, () -> {
            if (scene != null && restored && scope == sceneScope && scope.current(context)) refresh();
        });
    }

    private void armRefresh() {
        main.removeCallbacks(refreshScene);
        if (previewTime != null) return;
        Instant boundary = world.nextBoundary();
        if (boundary != null) main.postDelayed(refreshScene,
                Math.max(1, java.time.Duration.between(world.now(), boundary).toMillis()));
    }

    boolean stagedBackground() { return scene != null && stageAssetId.startsWith("background."); }

    void restore(JSONObject packet, AppTheme theme, boolean liquid) {
        if (scene == null) return;
        stamp(packet);
        rosterRequest = packet.optString("requestId");
        var fields = object("livingWorld", true, "liquidCaptions", liquid && theme.allGlassSurfaces,
                "darkCaptions", AppTheme.darkBackground(AppTheme.resolvedBackground(context, theme.background)),
                "glassMaterial", object("transparency", theme.settingsGlassTransparency, "blur", theme.settingsGlassBlur));
        if (stagedBackground()) put(fields, "encounterBackgroundId", stageAssetId.substring("background.".length()));
        if (selected != null) {
            put(fields, "encounterActorId", selected.characterId());
            put(fields, "encounterOutfitId", selected.outfitId());
        }
        var staged = stagedActors();
        if (staged.size() == 2) put(fields, "participants", rosterJson(staged));
        for (var keys = fields.keys(); keys.hasNext();) {
            String key = keys.next();
            put(packet, key, fields.opt(key));
        }
    }

    void receive(JSONObject packet) {
        if (scene == null || sceneScope == null || !sceneScope.current(context)) return;
        String type = packet.optString("type");
        if (!sceneScope.worldId().equals(packet.optString("worldId"))
                || sceneScope.epoch() != packet.optLong("worldRuntimeEpoch", -1)) return;
        switch (type) {
            case "encounterPresence" -> {
                if (!packet.optString("encounterId").isEmpty()) {
                    rosterChanged(packet);
                    return;
                }
                if (!rosterRequest.equals(packet.optString("requestId"))) return;
                rosterRequest = "";
                loaded = packet.optString("characterId");
                loadedParticipants = participantIds(packet.optJSONArray("participants"));
                if (selected != null && loadedParticipants.contains(selected.characterId()))
                    loaded = selected.characterId();
                if (restored) {
                    ui(packet.optString("error").isEmpty() ? "" : "actor_unavailable");
                    if (packet.optString("error").isEmpty()) prepareOpening();
                }
            }
            case "encounterActorTapped", "encounterTalk" -> {
                if (session == null && selected != null && loaded.equals(selected.characterId()) &&
                        (loaded.equals(packet.optString("characterId")) ||
                                loadedParticipants.contains(packet.optString("characterId")))) begin("");
            }
            case "encounterAppointment" -> {
                String id = packet.optString("appointmentId");
                if (session == null && selected != null && !id.isEmpty() && rosterRequest.isEmpty()
                        && loaded.equals(selected.characterId())) begin(id);
            }
            case "encounterChoose" -> choose(packet.optString("characterId"));
            case "encounterTogglePartner" -> togglePartner(packet);
            case "encounterResume" -> {
                if (session != null) {
                    ui("");
                    int after = session.id.equals(packet.optString("encounterId")) ? packet.optInt("receivedRows") : 0;
                    StoryHistoryBridge.resume(session.id, session.rows, after, send);
                } else refresh();
                armRefresh();
            }
            case "encounterSubmit" -> {
                if (session == null || !session.id.equals(packet.optString("encounterId"))
                        || session.state != State.WaitingForPlayer || !session.rosterChangeRequest.isEmpty()) return;
                String request = packet.optString("inputId");
                String input = packet.optString("text").strip();
                if (request.isEmpty() || input.isEmpty() || input.length() > 500 || !session.acceptedInputs.add(request)) return;
                generate(session, input, true);
            }
            case "encounterRetry" -> {
                if (session != null && session.state == State.Failed &&
                        session.id.equals(packet.optString("encounterId"))) generate(session, session.lastInput, false);
            }
            case "encounterStop" -> {
                if (session != null && session.id.equals(packet.optString("encounterId"))) end();
            }
            default -> receiveSession(type, packet);
        }
    }

    private void receiveSession(String type, JSONObject packet) {
        Session current = session;
        if (current == null || !current.id.equals(packet.optString("encounterId"))) return;
        if ("encounterEnded".equals(type)) {
            finish(current, State.Ending == current.state && "Completed".equals(packet.optString("playbackState")));
            return;
        }
        if ("encounterReady".equals(type) && current.state == State.Preparing) {
            disarm(current);
            if (packet.optString("error").isEmpty() && (!current.group()
                    || participants(current.staged).equals(participantIds(packet.optJSONArray("participants"))))) {
                if (current.meeting == null) generate(current, "", true);
                else checkIn(current);
            }
            else finish(current, false);
            return;
        }
        if ((current.state != State.Playing && current.state != State.Ending) ||
                !current.beat.equals(packet.optString("beatId")) || !current.turn.equals(packet.optString("turnId"))) return;
        if (type.startsWith("speechWav")) {
            var prepared = current.prepared;
            if (prepared == null || !prepared.speaker().equals(packet.optString("actorSlotId"))) return;
            long now = SystemClock.elapsedRealtime();
            var timing = prepared.wavTiming();
            if (timing != null) timing.observe(type, now);
            Log.i("CampusWorld", "WAV_DSP " + type + " beat=" + current.beat + " slot=" + prepared.speaker()
                    + " elapsed_ms=" + (now - current.generationStarted)
                    + " at_elapsed_ms=" + now
                    + " request_elapsed_ms=" + (timing == null ? "unavailable" : Long.toString(now - timing.started))
                    + " ready_frames=" + packet.optInt("speechReadyFrames")
                    + " consumed_frames=" + packet.optInt("speechConsumedFrames")
                    + " error=" + packet.optString("error", ""));
            return;
        }
        if (type.startsWith("speechStream")) {
            var segment = current.playingSegment;
            if (current.stream != null && segment != null && segment.pcm != null
                    && segment.pcm.id.equals(packet.optString("speechStreamId"))
                    && current.stream.epoch.equals(packet.optString("speechEpoch"))
                    && segment.pcmLine.speaker().equals(packet.optString("actorSlotId"))
                    && segment.pcmLine.node().equals(packet.optString("speechNodeId"))) {
                StorySpeech.recordPcmPlayback(segment.pcmLine, type, packet.optString("error"),
                        packet.optInt("speechUnderrunFrames"), SystemClock.elapsedRealtime());
                Log.i("CampusWorld", "PCM_DSP " + type + " stream=" + segment.pcm.id
                        + " beat=" + current.beat + " slot=" + segment.pcmLine.speaker()
                        + " elapsed_ms=" + (SystemClock.elapsedRealtime() - current.stream.started)
                        + " at_elapsed_ms=" + SystemClock.elapsedRealtime()
                        + " request_elapsed_ms=" + (SystemClock.elapsedRealtime() - segment.pcmLine.timing().started)
                        + " ready_frames=" + packet.optInt("speechReadyFrames")
                        + " consumed_frames=" + packet.optInt("speechConsumedFrames")
                        + " underrun_frames=" + packet.optInt("speechUnderrunFrames")
                        + " error=" + packet.optString("error", ""));
                if ("speechStreamFailed".equals(type)) segment.pcm.release();
            }
            return;
        }
        if ("encounterReceipt".equals(type)) receipt(current, packet);
        if ("encounterBeatEnded".equals(type) && current.state == State.Playing) {
            disarm(current);
            if (current.stream != null) {
                var run = current.stream;
                var played = current.prepared;
                closePcm(current.playingSegment);
                current.playingSegment = null;
                current.prepared = null;
                current.state = State.Generating;
                run.lastBeatEnded = SystemClock.elapsedRealtime();
                if ("Completed".equals(packet.optString("playbackState"))) run.completed++;
                else run.failure = "playback_failed";
                if (played != null) worker.execute(() -> new InteractiveStoryGenerator(context, current.world).discard(played));
                advance(current, run);
                if (current.state == State.Generating) ui("");
                return;
            }
            if ("Completed".equals(packet.optString("playbackState"))) {
                rememberStateUpdates(current, current.prepared.stateUpdates());
                current.state = State.WaitingForPlayer;
                current.replies = current.prepared.quickReplies();
                current.prepared = null;
                ui("");
            } else {
                Log.w("CampusWorld", "Encounter playback failed beat=" + current.beat + " reason=" + packet.optString("error"));
                current.prepared = null;
                current.state = State.WaitingForPlayer;
                current.replies = List.of();
                ui("playback_failed");
            }
        }
    }

    private void begin(String appointmentId) {
        String actor = selected.characterId();
        var staged = stagedActors();
        var meeting = appointmentId.isEmpty() ? null : selectedAppointment(staged);
        if (!appointmentId.isEmpty() && (meeting == null || !appointmentId.equals(meeting.id()))) {
            ui("appointment_unavailable");
            return;
        }
        if (!narrativeCast.isEmpty() && !participants(staged).equals(narrativeCast)) {
            ui("actor_unavailable");
            return;
        }
        var desired = staged.size() == 2 ? participants(staged) : java.util.Set.<String>of();
        if (!desired.equals(loadedParticipants)) {
            reportRoster();
            return;
        }
        var current = new Session(selected, staged, world.worldSaveId(), place.defaultScene().title(), world.now(), meeting);
        if (!world.reserve(staged, current.id, previewTime)) {
            selectDefault();
            reportRoster();
            return;
        }
        session = current;
        Log.i("CampusWorld", "encounter begin id=" + current.id + " character=" + actor + " scene=" + current.scene);
        ui("");
        var begin = object("version", 1, "type", "encounterBegin", "characterId", actor, "encounterId", current.id);
        if (!conversationStageAssetId.equals(stageAssetId))
            put(begin, "encounterBackgroundId", conversationStageAssetId.substring("background.".length()));
        if (current.group()) put(begin, "participants", rosterJson(current.staged));
        send.accept(begin);
        arm(current, 8000, () -> end());
    }

    private void checkIn(Session current) {
        var scope = sceneScope;
        worker.execute(() -> {
            boolean arrived = false;
            try {
                arrived = phone.proactive().checkIn(scope, current.meeting.id(), current.scene,
                        participants(current.staged), current.started);
            } catch (Exception error) {
                Log.w("CampusWorld", "Appointment check-in failed", error);
            }
            boolean checkedIn = arrived;
            if (checkedIn) LifeJob.appointmentsChanged(context);
            main.post(() -> {
                if (session != current || current.state != State.Preparing || !scope.current(context)) return;
                if (checkedIn) generate(current, "", true);
                else {
                    finish(current, false);
                    ui("appointment_unavailable");
                }
            });
        });
    }

    private void togglePartner(JSONObject packet) {
        var current = session;
        if (current == null || !current.id.equals(packet.optString("encounterId")) || !current.group()
                || current.state != State.WaitingForPlayer || !current.rosterChangeRequest.isEmpty()) return;
        var partner = current.staged.get(1);
        if (!partner.characterId().equals(packet.optString("characterId"))) return;
        var desired = current.partnerPresent ? current.staged.subList(0, 1) : current.staged;
        current.rosterChangeRequest = UUID.randomUUID().toString();
        current.replies = List.of();
        ui("");
        arm(current, 8000, this::end);
        send.accept(object("version", 1, "type", "encounterRoster", "encounterId", current.id,
                "requestId", current.rosterChangeRequest, "participants", rosterJson(desired)));
    }

    private void rosterChanged(JSONObject packet) {
        var current = session;
        if (current == null || !current.id.equals(packet.optString("encounterId")) || !current.group()
                || current.state != State.WaitingForPlayer || current.rosterChangeRequest.isEmpty()
                || !current.rosterChangeRequest.equals(packet.optString("requestId"))) return;
        disarm(current);
        current.rosterChangeRequest = "";
        if (!packet.optString("error").isEmpty()) {
            ui("roster_failed");
            return;
        }
        var desired = current.partnerPresent ? current.staged.subList(0, 1) : current.staged;
        if (!participants(desired).equals(rosterIds(packet.optJSONArray("participants")))) {
            end();
            return;
        }
        current.partnerPresent = !current.partnerPresent;
        String partner = current.staged.get(1).characterId();
        Instant at = current.time();
        current.groupMemory = current.groupMemory.stream().map(member -> {
            if (!partner.equals(member.characterId())) return member;
            var windows = new java.util.ArrayList<>(member.windows());
            if (current.partnerPresent) windows.add(new GroupEncounterMemory.Window(at, null));
            else {
                int last = windows.size() - 1;
                windows.set(last, new GroupEncounterMemory.Window(windows.get(last).joinedAt(), at));
            }
            return new GroupEncounterMemory.Participant(member.characterId(), member.branchId(), member.characterName(), windows);
        }).collect(Collectors.toList());
        persist(current);
        Log.i("CampusWorld", "encounter roster id=" + current.id + " present=" + participants(current.present()));
        ui("");
    }

    private void prepareOpening() {
        if (selected == null || variant == null || session != null || !selected.canTalk()
                || !loaded.equals(selected.characterId()) || !openingEnabled()) return;
        var scope = new EncounterOpeningPrefetch.Scope(world.worldSaveId(), selected.characterId(), selected.sceneId(),
                selected.outfitId(), selected.activity(), EncounterOpeningPrefetch.scheduleWindow(selected),
                selected.availability(), variant.slug());
        if (scope.equals(openingRequested)) return;
        openingRequested = scope;
        worker.execute(() -> {
            if (openingCandidate != null && scope.equals(openingCandidate.scope())
                    && SystemClock.elapsedRealtime() < openingCandidate.expiresAt()) return;
            openingCandidate = null;
            try {
                String branch = phone.existingEncounterBranch(scope.character(), scope.world());
                if (branch.isEmpty()) return;
                var state = phone.encounterContext(scope.character(), branch, scope.world(), scope.scene(), "");
                openingCandidate = EncounterOpeningPrefetch.prepare(scope, state, SystemClock.elapsedRealtime());
                if (openingCandidate != null) Log.i("CampusWorld", "encounter opening_prefetch_ready character=" + scope.character());
            } catch (Exception error) {
                Log.i("CampusWorld", "encounter opening_prefetch state=unavailable");
            }
        });
    }

    private boolean openingEnabled() {
        return context.getSharedPreferences("host", Context.MODE_PRIVATE).getBoolean("openingPrefetchEnabled", false);
    }

    private void generate(Session current, String input, boolean newTurn) {
        if (newTurn) {
            current.turn = "turn_" + ++current.round;
            current.lastInput = input;
        }
        clearStateUpdates(current, current.turn);
        current.state = State.Generating;
        current.generationStarted = SystemClock.elapsedRealtime();
        current.firstDialogue = false;
        current.beat = "beat_" + UUID.randomUUID();
        current.replies = List.of();
        if (newTurn && !input.isEmpty()) append(current, "player_input", "player", "input", input, null);
        var control = new AgentHttp.Control();
        current.control = control;
        var features = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        boolean incremental = features.getBoolean("encounterStreamingEnabled", true)
                && features.getBoolean("incrementalBeatProtocolEnabled", true)
                && features.getBoolean("incrementalPlaybackEnabled", true);
        var run = incremental ? new StreamTurn(control, current.generationStarted, current.beat) : null;
        current.stream = run;
        String turn = current.turn;
        String beat = current.beat;
        var present = current.present();
        var activeIds = participants(present);
        var transcript = new JSONArray();
        for (var keys = current.rows.keys(); keys.hasNext();) {
            var row = current.rows.optJSONObject(keys.next());
            if (row == null || current.group() && !stringIds(row.optJSONArray("audienceCharacterIds")).containsAll(activeIds)) continue;
            transcript.put(object("type", row.optString("type"), "speakerId", row.optString("speakerId"),
                    "text", row.optString("text"), "turnId", row.optString("turnId")));
        }
        var local = previewTime == null ? world.localTime() : previewTime;
        String slug = variant.slug();
        String period = slug.substring(slug.lastIndexOf('-') + 1);
        String stage = conversationStageAssetId;
        String existingBranch = current.branch;
        var existingGroup = current.groupMemory;
        var previousTier = current.previousTier;
        ui("");
        if (run == null) arm(current, 120000, () -> generationFailed(current, control, "deadline"));
        else {
            run.deadline = () -> {
                if (!active(current, run) || run.producerDone) return;
                run.model.cancel();
                finishProducer(current, run, null, "deadline");
            };
            main.postDelayed(run.deadline, 60000);
        }
        worker.execute(() -> {
            String phase = "context";
            try {
                control.check();
                String branch = existingBranch.isEmpty() ? phone.encounterBranch(current.character, current.world) : existingBranch;
                var prompt = phone.encounterContext(current.character, branch, current.world, current.scene, input);
                put(prompt, "turnId", turn);
                put(prompt, "beatId", beat);
                put(prompt, "encounterId", current.id);
                put(prompt, "localTime", local.toString());
                put(prompt, "sceneName", current.sceneName);
                put(prompt, "availability", current.availability);
                put(prompt, "scene_time", period);
                put(prompt, "stageAssetId", stage);
                put(prompt, "activity", current.activity);
                put(prompt, "activityStartedAt", current.activityStartedAt.toString());
                put(prompt, "transcript", transcript);
                if (current.meeting != null) put(prompt, "appointmentMeeting", object(
                        "title", current.meeting.title(), "start", current.meeting.start().atZone(current.meeting.timezone()).toString(),
                        "scene", current.sceneName, "playerCheckedIn", true));
                List<GroupEncounterMemory.Participant> members = existingGroup;
                var groupActors = new java.util.ArrayList<InteractiveStoryGenerator.GroupActor>();
                if (current.group()) {
                    groupActors.add(new InteractiveStoryGenerator.GroupActor(current.character, current.outfit, prompt, current.performance));
                    if (members.isEmpty()) {
                        var resolved = new java.util.ArrayList<GroupEncounterMemory.Participant>(2);
                        for (var member : current.staged)
                            resolved.add(phone.encounterParticipant(member.characterId(), current.started, current.world));
                        members = List.copyOf(resolved);
                    }
                    for (var member : present) {
                        if (member.characterId().equals(current.character)) continue;
                        var projection = members.stream().filter(item -> item.characterId().equals(member.characterId())).findFirst().orElseThrow();
                        var state = phone.encounterContext(member.characterId(), projection.branchId(),
                                current.world, current.scene, input);
                        for (String key : List.of("turnId", "encounterId", "localTime", "sceneName", "scene_time", "stageAssetId"))
                            put(state, key, prompt.opt(key));
                        put(state, "activity", member.activity());
                        put(state, "availability", member.availability());
                        groupActors.add(new InteractiveStoryGenerator.GroupActor(member.characterId(), member.outfitId(),
                                state, current.performances.get(member.characterId())));
                    }
                }
                var captured = members;
                main.post(() -> {
                    if (session == current && current.control == control) {
                        current.branch = branch;
                        current.groupMemory = captured;
                        if (current.rows.length() > 0) persist(current);
                    }
                });
                control.check();
                phase = "generation";
                var generator = new InteractiveStoryGenerator(context, current.world);
                if (run != null) {
                    InteractiveStoryGenerator.SegmentSink deliver = (id, compiled, appointment) -> {
                        long queued = SystemClock.elapsedRealtime();
                        main.post(() -> enqueue(current, run, id, compiled, appointment, queued));
                    };
                    InteractiveStoryGenerator.TurnResult result = null;
                    if (current.meeting == null && !current.group() && input.isEmpty() && openingEnabled() && openingCandidate != null) {
                        var scope = new EncounterOpeningPrefetch.Scope(current.world, current.character, current.scene,
                                current.outfit, current.activity, current.scheduleWindow, current.availability, slug);
                        var candidate = openingCandidate;
                        openingCandidate = null;
                        var script = candidate.take(scope, prompt.optString("openingRevision"), SystemClock.elapsedRealtime(),
                                ReplyLanguages.read(prompt.optJSONObject("reply_languages")));
                        if (script != null) result = generator.localOpening(current.character, current.outfit, current.scene,
                                prompt, script, control, run.started, current.performance, deliver);
                    }
                    if (result == null) result = present.size() > 1
                            ? generator.stream(groupActors, current.scene, prompt, input, control, run.started, previousTier, deliver)
                            : generator.stream(current.character, current.outfit, current.scene, prompt, input,
                                    control, run.started, previousTier, current.performance, deliver);
                    var finished = result;
                    main.post(() -> finishProducer(current, run, finished, ""));
                    return;
                }
                var result = generator.prepare(current.character, current.outfit,
                        current.scene, prompt, input, control);
                main.post(() -> {
                    if (session != current || current.control != control || current.state != State.Generating) {
                        generator.discard(result);
                        return;
                    }
                    disarm(current);
                    current.control = null;
                    current.prepared = result;
                    current.state = State.Playing;
                    Log.i("CampusWorld", "encounter beat=" + beat + " " + result.metrics());
                    ui("");
                    send.accept(object("version", 1, "type", "encounterPlay", "encounterId", current.id,
                            "turnId", turn, "text", current.lastInput, "beatId", beat,
                            "scriptId", result.scriptId(), "scriptRevisionId", result.revisionId()));
                    arm(current, 90000, () -> end());
                });
            } catch (Exception error) {
                String reason = phase + "/" + generationFailureReason(error);
                main.post(() -> {
                    if (run == null) generationFailed(current, control, reason);
                    else finishProducer(current, run, null, reason);
                });
            }
        });
    }

    private boolean active(Session current, StreamTurn run) {
        return session == current && current.stream == run
                && sceneScope != null && sceneScope.current(context)
                && (current.state == State.Generating || current.state == State.Playing);
    }

    private void enqueue(Session current, StreamTurn run, int id, OnDeviceStoryCompiler.Result compiled,
                         JSONObject appointment, long queued) {
        if (!active(current, run) || run.producerDone) return;
        var segment = new Segment(run, id);
        segment.appointment = appointment;
        run.pending.add(segment);
        long deadline = queued + (segment.sequence == 1 ? 8000 : 12000);
        segments.execute(() -> {
            var generator = new InteractiveStoryGenerator(context, current.world);
            try {
                run.speech.check();
                long started = SystemClock.elapsedRealtime();
                var metrics = object("requestStart", run.started, "sequence", segment.sequence,
                        "ttsQueueWaitMs", started - queued, "ttsFirstByteMs", JSONObject.NULL);
                var root = context.getExternalFilesDir(null);
                var cache = context.getCacheDir();
                var prefs = context.getSharedPreferences("host", Context.MODE_PRIVATE);
                var speechMode = SpeechTransportPolicy.mode(
                        prefs.getBoolean(SpeechTransportPolicy.ADAPTIVE_ENABLED, false),
                        prefs.getString(SpeechTransportPolicy.MODE, "AUTO"),
                        prefs.getBoolean(EncounterPcmStream.ENABLED, false));
                var line = id != 0 && root != null && started < deadline
                        ? StorySpeech.pcmLine(phone, compiled, cache, speechMode,
                                prefs.getBoolean(SpeechTransportPolicy.PREDICTIVE_ENABLED, false), metrics) : null;
                if (line == null) {
                    segmentReady(current, run, segment, generator, generator.prepareSegment(compiled, List.of(),
                            run.speech, metrics, id == 0 ? 0 : deadline));
                    return;
                }
                var pcm = new EncounterPcmStream(root);
                segment.pcmLine = line;
                segment.pcm = pcm;
                if (run.speech.isCancelled()) {
                    pcm.release();
                    return;
                }
                boolean[] published = {false};
                pcm.transfer(line, cache, deadline, () -> {
                    var request = line.request();
                    metrics.put("speechTransport", "PCM_STREAM").put("voiceFiles", 0)
                            .put("ttsProfile", object("provider", request.provider(), "model", request.model(),
                                    "voice", request.voice(), "language", line.language(),
                                    "configVersion", request.configVersion()))
                            .put("ttsFirstByteMs", SystemClock.elapsedRealtime() - run.started);
                    var prepared = generator.publishSegment(compiled, List.of(), run.speech, metrics, java.util.Map.of());
                    published[0] = true;
                    segmentReady(current, run, segment, generator, prepared);
                });
                if (!published[0] && !run.speech.isCancelled()) {
                    StorySpeech.recordPcmPlayback(line, "speechStreamFailed", "pcm_before_publish", 0,
                            SystemClock.elapsedRealtime());
                    pcm.release();
                    segment.pcm = null;
                    metrics.put("speechTransport", "SUBTITLE").put("speechFallback", "pcm_before_publish");
                    segmentReady(current, run, segment, generator,
                            generator.publishSegment(compiled, List.of(), run.speech, metrics, java.util.Map.of()));
                }
            } catch (Exception error) {
                main.post(() -> {
                    if (!active(current, run)) return;
                    segment.ready = true;
                    run.failure = "segment/" + generationFailureReason(error);
                    advance(current, run);
                });
            }
        });
    }

    private void segmentReady(Session current, StreamTurn run, Segment segment,
                              InteractiveStoryGenerator generator, InteractiveStoryGenerator.Prepared prepared) {
        main.post(() -> {
            if (!active(current, run)) {
                closePcm(segment);
                generator.discard(prepared);
                return;
            }
            segment.prepared = prepared;
            segment.ready = true;
            Log.i("CampusWorld", "encounter segment_ready id=" + current.id + " turn=" + current.turn
                    + " beat=" + segment.beatId + " elapsed_ms=" + (SystemClock.elapsedRealtime() - run.started)
                    + " " + prepared.metrics());
            advance(current, run);
        });
    }

    private void finishProducer(Session current, StreamTurn run, InteractiveStoryGenerator.TurnResult result, String failure) {
        if (!active(current, run) || run.producerDone) return;
        run.producerDone = true;
        main.removeCallbacks(run.deadline);
        if (!failure.isEmpty()) run.failure = failure;
        if (result != null) {
            run.choices = result.choices();
            run.stateUpdates = result.stateUpdates();
            current.previousTier = result.recommendedTier();
        }
        Log.i("CampusWorld", "encounter producer_end id=" + current.id + " turn=" + current.turn
                + " epoch=" + run.epoch + " " + (result == null ? object("error", failure) : result.metrics()));
        advance(current, run);
    }

    private void advance(Session current, StreamTurn run) {
        if (!active(current, run) || current.state == State.Playing) return;
        while (!run.pending.isEmpty() && run.pending.peek().ready) {
            var segment = run.pending.remove();
            run.dispatched++;
            if (segment.prepared == null) continue;
            current.prepared = segment.prepared;
            current.playingSegment = segment;
            current.appointment = segment.appointment;
            current.beat = segment.beatId;
            current.state = State.Playing;
            run.published++;
            Log.i("CampusWorld", "encounter segment_play id=" + current.id + " turn=" + current.turn + " beat="
                    + current.beat + " script=" + segment.prepared.scriptId() + " sequence=" + segment.sequence + " elapsed_ms="
                    + (SystemClock.elapsedRealtime() - run.started));
            ui("");
            var packet = object("version", 1, "type", "encounterPlay", "encounterId", current.id,
                    "turnId", current.turn, "text", current.lastInput, "beatId", current.beat,
                    "scriptId", segment.prepared.scriptId(),
                    "scriptRevisionId", segment.prepared.revisionId());
            if (current.group() || segment.pcm != null) put(packet, "characterId", segment.prepared.speaker());
            if (segment.pcm != null) {
                put(packet, "speechStreamId", segment.pcm.id);
                put(packet, "speechNodeId", segment.pcmLine.node());
                put(packet, "speechSampleRate", EncounterPcmStream.RATE);
                put(packet, "speechChannels", 1);
                put(packet, "speechEpoch", run.epoch);
                put(packet, "speechInitialBufferMs", segment.pcmLine.initialBufferMs());
            }
            send.accept(packet);
            arm(current, 90000, this::end);
            return;
        }
        if (!run.producerDone || !run.pending.isEmpty()) return;
        if (run.failure.isEmpty() && run.published > 0 && run.completed == run.published)
            rememberStateUpdates(current, run.stateUpdates);
        current.control = null;
        current.stream = null;
        boolean played = run.completed > 0 || current.firstDialogue;
        current.state = played || run.published > 0 ? State.WaitingForPlayer : State.Failed;
        current.replies = played ? run.choices : List.of();
        Log.i("CampusWorld", "encounter turn_end id=" + current.id + " turn=" + current.turn
                + " epoch=" + run.epoch + " " + object("fullTurnLatencyMs", SystemClock.elapsedRealtime() - run.started,
                "publishedBeats", run.published, "presentedDialogueBeats", run.presented,
                "completedBeats", run.completed, "failure", run.failure));
        ui(played ? "" : current.state == State.Failed ? "generation_failed" : "playback_failed");
    }

    private static String generationFailureReason(Exception error) {
        if (error instanceof InteractiveStoryGenerator.ResponseFailure invalid) return invalid.reason();
        if (error instanceof B6Client.Failure provider) return "http_" + provider.status;
        return error.getClass().getSimpleName();
    }

    private void generationFailed(Session current, AgentHttp.Control control, String reason) {
        if (session != current || current.control != control || current.state != State.Generating) return;
        Log.w("CampusWorld", "Encounter generation failed encounter=" + current.id + " turn=" + current.turn
                + " beat=" + current.beat + " reason=" + reason + " elapsed_ms="
                + (android.os.SystemClock.elapsedRealtime() - current.generationStarted));
        disarm(current);
        control.cancel();
        current.control = null;
        current.state = State.Failed;
        ui("generation_failed");
    }

    private void receipt(Session current, JSONObject packet) {
        String actor = packet.optString("characterId");
        if (current.prepared == null || !current.prepared.speaker().equals(actor)) return;
        if (current.group()) {
            var present = participants(current.present());
            if (!present.contains(actor) || !actor.equals(packet.optString("actorSlotId"))
                    || !present.equals(rosterIds(packet.optJSONArray("participants")))
                    || !present.equals(stringIds(packet.optJSONArray("audienceCharacterIds")))) return;
        }
        var performer = current.performances.get(actor);
        String node = packet.optString("nodeId");
        String text = current.prepared.dialogueNodes().get(node);
        if (text != null && text.equals(packet.optString("text"))) {
            current.hasPresentation = true;
            if (!current.firstDialogue) {
                current.firstDialogue = true;
                Log.i("CampusWorld", "encounter first_dialogue_ms=" + (android.os.SystemClock.elapsedRealtime()
                        - current.generationStarted) + " beat=" + current.beat);
            }
            if (current.stream != null) {
                long now = SystemClock.elapsedRealtime();
                Log.i("CampusWorld", "encounter subtitle id=" + current.id + " turn=" + current.turn + " beat=" + current.beat
                        + " " + object("unitySubtitleMs", now - current.stream.started, "interBeatGapMs",
                        current.stream.lastBeatEnded < 0 ? JSONObject.NULL : now - current.stream.lastBeatEnded));
            }
            if (append(current, "dialogue", actor, receiptId(current, node), text, null)) {
                if (current.stream != null) current.stream.presented++;
                performer.presented(current.prepared.emotionPlans().get(node), SystemClock.elapsedRealtime());
            }
            return;
        }
        String event = packet.optString("eventId");
        String action = current.prepared.actionEvents().get(event);
        if (action != null) {
            current.hasPresentation = true;
            String eventType = packet.optString("eventType");
            if (append(current, "action", actor, receiptId(current, event), action, eventType))
                performer.performed(EmotionDirectorV2.planForEvent(current.prepared.emotionPlans(), event),
                        eventType, action, SystemClock.elapsedRealtime());
        }
    }

    private static String receiptId(Session current, String id) {
        return current.stream == null ? id : current.beat + ":" + id;
    }

    private void clearStateUpdates(Session current, String turn) {
        if (turn.isEmpty()) return;
        var retained = new JSONArray();
        for (int i = 0; i < current.stateUpdates.length(); i++) {
            JSONObject update = current.stateUpdates.optJSONObject(i);
            if (update != null && !turn.equals(update.optString("turnId"))) retained.put(update);
        }
        current.stateUpdates = retained;
        if (!current.branch.isEmpty()) persist(current);
    }

    private void rememberStateUpdates(Session current, JSONArray suggestions) {
        clearStateUpdates(current, current.turn);
        if (suggestions == null) return;
        for (int i = 0; i < suggestions.length(); i++) {
            JSONObject suggestion = suggestions.optJSONObject(i);
            if (suggestion == null) continue;
            String actor = suggestion.optString("characterId");
            if (current.group()) {
                if (actor.isEmpty() && current.present().size() == 1)
                    actor = current.present().get(0).characterId();
                if (!participants(current.staged).contains(actor)) continue;
            } else actor = current.character;
            try {
                current.stateUpdates.put(new JSONObject(suggestion.toString())
                        .put("characterId", actor).put("turnId", current.turn));
            } catch (org.json.JSONException ignored) { }
        }
        if (!current.branch.isEmpty()) persist(current);
    }

    private boolean append(Session current, String type, String speaker, String node, String text, String eventType) {
        String key = current.turn + "/" + type + "/" + node;
        if (current.rows.has(key)) return false;
        var row = object("type", type, "speakerId", speaker, "turnId", current.turn,
                "nodeId", node, "text", text, "beatId", current.beat, "at", current.time().toString());
        if (eventType != null) put(row, "eventType", eventType);
        if (current.group()) put(row, "audienceCharacterIds", new JSONArray(participants(current.present())));
        if ("dialogue".equals(type) && current.appointment != null) {
            put(row, "appointmentProposal", current.appointment);
            current.appointment = null;
        }
        put(current.rows, key, row);
        StoryHistoryBridge.append(current.id, key, row, send);
        if (!current.branch.isEmpty()) persist(current);
        return true;
    }

    private void persist(Session current) {
        var rows = new JSONArray();
        for (var keys = current.rows.keys(); keys.hasNext();) rows.put(current.rows.opt(keys.next()));
        var record = object("id", current.id, "world", current.world, "branch", current.branch,
                "character", current.character, "scene", current.scene, "sceneName", current.sceneName,
                "startedAt", current.started.toString(), "endedAt", current.time().toString(),
                "rows", rows, "hasPresentation", current.hasPresentation);
        if (current.stateUpdates.length() > 0) put(record, "stateUpdates", current.stateUpdates);
        if (current.group()) {
            var members = new JSONArray();
            for (var participant : current.groupMemory) putParticipant(members, participant);
            put(record, "participants", members);
        }
        pending.edit().putString(current.id, record.toString()).commit();
    }

    private void syncPending(String id) {
        if (!settling.add(id)) return;
        worker.execute(() -> {
            try {
                String stored = pending.getString(id, null);
                if (stored == null) return;
                var record = new JSONObject(stored);
                if (record.optBoolean("hasPresentation", record.optBoolean("hasDialogue"))) {
                    long started = SystemClock.elapsedRealtime();
                    var group = record.optJSONArray("participants");
                    var accepted = record.getJSONArray("rows");
                    var stateUpdates = record.optJSONArray("stateUpdates");
                    var members = new java.util.ArrayList<GroupEncounterMemory.Participant>();
                    if (group == null) phone.commitEncounter(record.getString("character"), record.getString("branch"),
                            record.getString("world"), record.getString("id"), record.getString("scene"),
                            record.getString("sceneName"), record.getString("startedAt"), record.getString("endedAt"),
                            accepted, stateUpdates);
                    else {
                        for (int i = 0; i < group.length(); i++)
                            members.add(GroupEncounterMemory.Participant.read(group.getJSONObject(i)));
                        phone.commitGroupEncounter(record.getString("world"), record.getString("id"),
                                record.getString("scene"), record.getString("sceneName"), record.getString("startedAt"),
                                record.getString("endedAt"), List.copyOf(members), accepted, stateUpdates);
                    }
                    for (int i = 0; i < accepted.length(); i++) {
                        var row = accepted.getJSONObject(i);
                        var proposal = row.optJSONObject("appointmentProposal");
                        if (proposal == null) continue;
                        String speaker = row.getString("speakerId");
                        String branch = group == null ? record.getString("branch") : members.stream()
                                .filter(member -> member.characterId().equals(speaker))
                                .findFirst().orElseThrow().branchId();
                        var eligible = group == null ? java.util.Set.of(speaker)
                                : stringIds(row.optJSONArray("audienceCharacterIds"));
                        phone.proactive().recordProposal(speaker, branch, record.getString("world"), id, proposal, eligible);
                    }
                    Log.i("CampusWorld", "encounter memory saved id=" + id + " memoryCommitMs="
                            + (SystemClock.elapsedRealtime() - started));
                }
                pending.edit().remove(id).commit();
            } catch (Exception error) {
                Log.w("CampusWorld", "Encounter memory pending id=" + id);
            } finally {
                settling.remove(id);
            }
        });
    }

    boolean prepareWorldSwitch() {
        if (session != null) {
            end();
            return false;
        }
        boolean ready = true;
        String activeWorld = WorldScope.capture(context).worldId();
        for (String id : pending.getAll().keySet()) {
            String stored = pending.getString(id, null);
            if (stored == null) continue;
            try {
                if (!activeWorld.equals(new JSONObject(stored).getString("world"))) continue;
            } catch (org.json.JSONException malformed) {
                Log.w("CampusWorld", "Encounter memory pending id=" + id);
                ready = false;
                continue;
            }
            ready = false;
            syncPending(id);
        }
        return ready;
    }

    private void end() {
        Session current = session;
        if (current == null || current.state == State.Ending) return;
        disarm(current);
        cancel(current);
        current.state = State.Ending;
        ui("");
        send.accept(object("version", 1, "type", "encounterEnd", "encounterId", current.id));
        arm(current, 5000, () -> finish(current, false));
    }

    private void finish(Session current, boolean completed) {
        if (session != current) return;
        disarm(current);
        cancel(current);
        current.state = completed ? State.Completed : State.Interrupted;
        session = null;
        for (var member : current.staged) world.release(member.characterId(), current.id);
        Log.i("CampusWorld", "encounter end id=" + current.id + " state=" + current.state + " rows=" + current.rows.length());
        if (!current.branch.isEmpty() && current.rows.length() > 0) persist(current);
        syncPending(current.id);
        worker.execute(() -> {
            try { new InteractiveStoryGenerator(context, current.world).discard(current.id); }
            catch (Exception error) { Log.w("CampusWorld", "Encounter files retained id=" + current.id); }
        });
        if (scene != null) {
            selectDefault();
            reportRoster();
        }
    }

    private void cancel(Session current) {
        if (current.control != null) current.control.cancel();
        if (current.stream == null) return;
        main.removeCallbacks(current.stream.deadline);
        current.stream.speech.cancel();
        closePcm(current.playingSegment);
        for (var segment : current.stream.pending) closePcm(segment);
    }

    private static void closePcm(Segment segment) {
        if (segment != null && segment.pcm != null) segment.pcm.release();
    }

    void closeScene() {
        main.removeCallbacks(refreshScene);
        narrativeLead = "";
        narrativeCast = java.util.Set.of();
        scene = null;
        stageAssetId = "";
        conversationStageAssetId = "";
        place = null;
        variant = null;
        previewTime = null;
        selected = null;
        loaded = rosterRequest = "";
        loadedParticipants = java.util.Set.of();
        openingRequested = null;
        restored = false;
        if (session != null) finish(session, false);
        sceneScope = null;
    }

    private void stamp(JSONObject packet) {
        if (sceneScope == null) return;
        put(packet, "worldId", sceneScope.worldId());
        put(packet, "worldRuntimeEpoch", sceneScope.epoch());
    }


    void dispose() {
        closeScene();
        worker.shutdown();
        segments.shutdownNow();
    }

    private void choose(String character) {
        if (session != null || !rosterRequest.isEmpty()) return;
        var match = roster().stream().filter(item -> character.equals(item.characterId())
                && item.presentationAvailable()).findFirst().orElse(null);
        if (match == null || match.equals(selected)) return;
        selected = match;
        reportRoster();
    }

    void refresh() {
        if (!restored || scene == null || session != null || !rosterRequest.isEmpty()) return;
        selectDefault();
        reportRoster();
    }

    private WorldAppointments.Appointment appointmentForSelected() {
        if (scene == null || selected == null || !selected.canTalk()) return null;
        return world.activeAppointmentsAt(scene.sceneId(), world.now()).stream()
                .filter(value -> value.character().equals(selected.characterId()))
                .filter(value -> previewTime == null || value.active(previewTime.toInstant()))
                .findFirst().orElse(null);
    }

    private WorldAppointments.Appointment selectedAppointment(List<LivingWorld.Presence> staged) {
        var booking = appointmentForSelected();
        return booking != null && participants(staged).containsAll(booking.participants()) ? booking : null;
    }

    private List<LivingWorld.Presence> roster() {
        return scene == null ? List.of() : world.charactersInScene(scene.sceneId(), previewTime).stream()
                .filter(actor -> world.permitsEncounter(actor.characterId(), scene.sceneId(), false)).collect(Collectors.toList());
    }

    private void selectDefault() {
        var actors = roster();
        var before = selected;
        if (!narrativeLead.isEmpty()) {
            selected = actors.stream().filter(LivingWorld.Presence::presentationAvailable)
                    .filter(actor -> narrativeLead.equals(actor.characterId())).findFirst().orElse(null);
            return;
        }
        selected = actors.stream().filter(LivingWorld.Presence::presentationAvailable)
                .filter(actor -> "appointment".equals(actor.activity())).findFirst()
                .orElseGet(() -> actors.stream().filter(LivingWorld.Presence::presentationAvailable)
                        .filter(actor -> before != null && actor.characterId().equals(before.characterId()))
                        .findFirst().orElseGet(() -> actors.stream().filter(LivingWorld.Presence::presentationAvailable)
                                .findFirst().orElse(null)));
    }

    private void reportRoster() {
        String desired = selected == null ? "" : selected.characterId();
        var staged = stagedActors();
        var desiredGroup = staged.size() == 2 ? participants(staged) : java.util.Set.<String>of();
        if ((!desired.equals(loaded) || !desiredGroup.equals(loadedParticipants)) && rosterRequest.isEmpty()) {
            rosterRequest = UUID.randomUUID().toString();
            var packet = object("version", 1, "type", "encounterRoster", "requestId", rosterRequest);
            if (selected != null) {
                put(packet, "encounterActorId", desired);
                put(packet, "encounterOutfitId", selected.outfitId());
            }
            if (staged.size() == 2) put(packet, "participants", rosterJson(staged));
            send.accept(packet);
        }
        ui("");
    }

    private List<LivingWorld.Presence> stagedActors() {
        if (selected == null) return List.of();
        var booking = appointmentForSelected();
        if (booking != null && booking.participants().size() == 1) return List.of(selected);
        var preferences = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        if (scene == null || scene.maxVerifiedActors() < 2 || variant == null || !variant.slug().endsWith("-noon")
                || narrativeCast.isEmpty() && !preferences.getBoolean("multiActorEncounterEnabled", false)
                || !preferences.getBoolean("participantMemoryProjectionEnabled", true)
                || !preferences.getBoolean("encounterStreamingEnabled", true)
                || !preferences.getBoolean("incrementalBeatProtocolEnabled", true)
                || !preferences.getBoolean("incrementalPlaybackEnabled", true)
                || !selected.canTalk() || !world.permitsEncounter(selected.characterId(), scene.sceneId(), true))
            return List.of(selected);
        return roster().stream().filter(other -> other.canTalk() && !other.characterId().equals(selected.characterId()))
                .filter(other -> world.permitsEncounter(other.characterId(), scene.sceneId(), true))
                .filter(other -> booking == null || booking.participants().contains(other.characterId()))
                .filter(other -> narrativeCast.isEmpty() || narrativeCast.contains(other.characterId()))
                .findFirst().map(other -> List.of(selected, other)).orElseGet(() -> List.of(selected));
    }

    private static JSONArray rosterJson(List<LivingWorld.Presence> members) {
        var roster = new JSONArray();
        for (var member : members) roster.put(object("characterId", member.characterId(), "outfitId", member.outfitId(),
                "actorSlotId", member.characterId()));
        return roster;
    }

    private static java.util.Set<String> participants(List<LivingWorld.Presence> members) {
        var ids = new java.util.LinkedHashSet<String>();
        for (var member : members) ids.add(member.characterId());
        return ids;
    }

    private static java.util.Set<String> participantIds(JSONArray members) {
        var ids = rosterIds(members);
        return ids.size() == 2 ? ids : java.util.Set.of();
    }

    private static java.util.Set<String> rosterIds(JSONArray members) {
        var ids = new java.util.LinkedHashSet<String>();
        for (int i = 0; members != null && i < members.length(); i++) {
            JSONObject member = members.optJSONObject(i);
            if (member != null) ids.add(member.optString("characterId"));
        }
        return ids;
    }

    private static java.util.Set<String> stringIds(JSONArray members) {
        var ids = new java.util.LinkedHashSet<String>();
        for (int i = 0; members != null && i < members.length(); i++) ids.add(members.optString(i));
        return ids;
    }

    private static void putParticipant(JSONArray array, GroupEncounterMemory.Participant member) {
        try { array.put(member.json()); }
        catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private void ui(String error) {
        var actors = new JSONArray();
        var current = session;
        int activity = 0;
        boolean canJoin = false;
        WorldAppointments.Appointment meeting = null;
        if (current == null && scene != null) {
            var active = world.activeSimulationActivities(scene.sceneId(), previewTime);
            var staged = stagedActors();
            if (selected != null && selected.characterId().equals(loaded) && rosterRequest.isEmpty())
                meeting = selectedAppointment(staged);
            for (int index = 0; index < active.length(); index++) {
                var event = active.optJSONObject(index);
                if (event == null || WorldLifeText.activity(event) == 0) continue;
                activity = WorldLifeText.activity(event);
                canJoin = staged.size() == 2 && participants(staged).equals(
                        stringIds(event.optJSONArray("participantCharacterIds")));
                break;
            }
        }
        if (current == null) for (var actor : roster()) {
            actors.put(object("characterId", actor.characterId(), "activity", actor.activity(),
                    "presentable", actor.presentationAvailable(), "available", actor.canTalk()));
        }
        send.accept(object("version", 1, "type", "encounterUi",
                "state", current == null ? "Idle" : current.state.name(),
                "encounterId", current == null ? "" : current.id, "actors", actors,
                "activityLabel", activity, "canJoinActivity", canJoin,
                "appointmentId", meeting == null ? "" : meeting.id(),
                "appointmentTitle", meeting == null ? "" : meeting.title(),
                "characterId", current == null ? loaded : current.character,
                "partnerId", current != null && current.group() ? current.staged.get(1).characterId() : "",
                "partnerPresent", current != null && current.partnerPresent,
                "rosterChanging", current != null && !current.rosterChangeRequest.isEmpty(),
                "selecting", !rosterRequest.isEmpty(), "reason", error,
                "quickReplies", new JSONArray(current == null ? List.of() : current.replies)));
    }

    private void arm(Session current, long delay, Runnable action) {
        disarm(current);
        current.timeout = action;
        main.postDelayed(action, delay);
    }

    private void disarm(Session current) {
        if (current.timeout != null) main.removeCallbacks(current.timeout);
        current.timeout = null;
    }

    static JSONObject object(Object... args) {
        try { return PhoneClient.object(args); }
        catch (org.json.JSONException error) { throw new IllegalArgumentException(error); }
    }

    private static void put(JSONObject target, String key, Object value) {
        try { target.put(key, value); }
        catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }
}
