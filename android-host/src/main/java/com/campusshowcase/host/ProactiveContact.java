package com.campusshowcase.host;

import android.content.Context;
import android.net.ConnectivityManager;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

final class ProactiveContact {
    private record Candidate(JSONObject event, LifeSchedule.Occurrence occurrence, long revision,
                             JSONArray prompt, ReplyLanguages languages, String world, WorldEvents.Event trigger) {}
    record Delivery(String owner, String branch, String id, String text, String world) {}

    private final Context context;
    private final PhoneClient phone;
    private final PhoneStore store;
    private final PhoneMemory memory;
    private final PhoneCards cards;
    private final PhoneProviders providers;
    private final List<CharacterState.Dimension> dimensions;
    final LivingWorld world;
    final CharacterLife life;

    ProactiveContact(Context context, PhoneClient phone, PhoneStore store, PhoneMemory memory,
                     PhoneCards cards, PhoneProviders providers, List<CharacterState.Dimension> dimensions) {
        this.context = context;
        this.phone = phone;
        this.store = store;
        this.memory = memory;
        this.cards = cards;
        this.providers = providers;
        this.dimensions = dimensions;
        life = new CharacterLife(context);
        world = new LivingWorld(context, store);
    }

    void scan(WorldScope scope, AgentHttp.Control control, BooleanSupplier stopped) throws Exception {
        scan(scope, control, stopped, context.getSystemService(ConnectivityManager.class).getActiveNetwork() != null);
    }

    void scan(WorldScope scope, AgentHttp.Control control, BooleanSupplier stopped, boolean online) throws Exception {
        if (!life.enabled() || !life.phoneMode() || !WorldRegistry.permitsProactive(context, scope.worldId())) return;
        store.inWorld(scope.worldId(), () -> {
            scanActive(scope, control, stopped, online);
            return null;
        });
    }

    private void scanActive(WorldScope scope, AgentHttp.Control control, BooleanSupplier stopped, boolean online) {
        var people = new ArrayList<>(ModelContacts.ALL);
        people.add(ModelContacts.ROBIN);
        for (var person : people) {
            if (stopped.getAsBoolean()) return;
            if (!life.allows(person.id)) continue;
            try {
                if (!life.quiet(Instant.now())) deliverPending(person.id, person.name, scope);
                if (!online) continue;
                Delivery delivery = contact(person.id, scope, control, stopped);
                if (delivery != null && !stopped.getAsBoolean()) deliverPending(person.id, person.name, scope);
            } catch (Exception failure) {
                android.util.Log.w("CharacterLife", "Contact evaluation failed for " + person.id, failure);
            }
        }
    }

    private void deliverPending(String owner, String name, WorldScope scope) throws Exception {
        synchronized (phone) {
            var rows = store.list(CharacterLife.EXECUTION, owner);
            for (int i = 0; i < rows.length(); i++) {
                var event = rows.getJSONObject(i);
                if (!"COMMITTED".equals(event.optString("status"))
                        || !scope.worldId().equals(event.optString("world"))) continue;
                var branch = activeBranch(owner);
                String id = event.getString("message_id"), room = event.getString("branch");
                var turn = store.get("turn", id);
                boolean visible = branch != null && room.equals(branch.optString("id"))
                        && turn != null && !turn.optBoolean("removed");
                Instant now = world.now(scope.worldId());
                if (visible && event.has("trigger")) {
                    var trigger = WorldEventLedger.event(event);
                    if (!trigger.appointmentId().isEmpty()) visible = triggerActive(trigger, now);
                }
                if (!scope.current(context)) return;
                boolean valid = visible;
                WorldScope.whenCurrent(context, scope, () -> {
                    LifeJob.deliverCommitted(context, store, name, event, valid, now);
                    return null;
                });
            }
        }
    }

    private Delivery contact(String owner, WorldScope scope, AgentHttp.Control control, BooleanSupplier stopped) throws Exception {
        Candidate request;
        synchronized (phone) {
            request = WorldScope.whenCurrent(context, scope, () -> stopped.getAsBoolean() ? null : prepare(owner, world.now()));
        }
        if (request == null) return null;
        if (stopped.getAsBoolean()) {
            synchronized (phone) { finish(request.event(), "PENDING", "interrupted", world.now(scope.worldId())); }
            return null;
        }
        LifeReply reply;
        try {
            reply = LifeReply.read(providers.agentChat(request.prompt(), control).text(), request.languages(),
                    phone.producerAddress(owner));
        } catch (Exception error) {
            synchronized (phone) {
                if (stopped.getAsBoolean()) {
                    finish(request.event(), "PENDING", "interrupted", world.now(scope.worldId()));
                    return null;
                }
                boolean retry = error instanceof B6Client.Failure failure
                        ? failure.status == 429 || failure.status >= 500 : error instanceof IOException;
                retry &= request.event().optInt("attempts") < 2;
                finish(request.event(), retry ? "PENDING" : "FAILED", retry ? "retry" : "generation", Instant.now());
            }
            return null;
        }
        synchronized (phone) {
            Instant now = world.now(scope.worldId());
            if (stopped.getAsBoolean()) {
                finish(request.event(), "PENDING", "interrupted", now);
                return null;
            }
            var result = WorldScope.whenCurrent(context, scope, () -> {
                request.event().put("model_returned_at", now.toString());
                return commit(request, reply, now);
            });
            if (result == null && !scope.current(context) && "GENERATING".equals(request.event().optString("status")))
                finish(request.event(), "PENDING", "interrupted", now);
            return result;
        }
    }

    private Candidate prepare(String owner, Instant time) throws Exception {
        JSONObject branch = activeBranch(owner);
        if (branch == null || ModelContacts.find(owner) == null) return null;
        String room = branch.getString("id");
        String worldId = world.worldSaveId();
        if (worldId.endsWith(".debug")) return null;
        boolean durable = life.eventDurabilityEnabled();
        if (!durable && (pendingWork(room) || !eligible(owner))) return null;
        var windows = LifeSchedule.current(owner, life.rules(owner, room, worldId), life.zone(owner), time);
        var occasion = windows.isEmpty() ? null : windows.get(0);
        JSONArray history = memory.history(branch);
        long revision = branch.getLong("revision");
        WorldEvents.Event trigger = worldEvent(owner, room, worldId, revision, history, time);
        if (trigger == null && life.worldContactEnabled()) trigger = WorldEvents.occasion(occasion);
        if (durable && trigger != null) observe(owner, room, worldId, revision, trigger, time);
        if (trigger == null && (occasion == null || !occasion.rule().available())) return null;
        if (durable && (pendingWork(room) || !eligible(owner)
                || context.getSystemService(ConnectivityManager.class).getActiveNetwork() == null)) return null;
        JSONObject last = history.optJSONObject(history.length() - 1);
        if (last != null && "PROACTIVE".equals(last.optString("source"))) return null;
        String key = trigger == null ? occasion.key() : trigger.key();
        String origin = trigger == null ? occasion.rule().id() : trigger.type().name();
        String subject = trigger == null ? occasion.rule().activity() : trigger.subject();
        JSONObject event = store.get(CharacterLife.EXECUTION, key);
        if (event != null && !WorldEventLedger.pending(event)) return null;
        var persona = cards.promptPersona(owner, worldId);
        var state = CharacterState.snapshot(dimensions, branch, history, persona);
        if (event == null) {
            event = WorldEventLedger.record(key, owner, room, worldId, origin, subject, time);
        }
        if (!room.equals(event.optString("branch")) || !worldId.equals(event.optString("world"))
                || event.optLong("branch_revision", revision) != revision) {
            finish(event, "CANCELLED", "changed", time);
            return null;
        }
        if (event.optInt("attempts") >= 2) {
            finish(event, "FAILED", "attempts", time);
            return null;
        }
        if (event.optInt("attempts") == 0) {
            double energy = state.optInt("energy", 50) / 100.0;
            double trust = state.optInt("trust", 50) / 100.0;
            double stress = state.optInt("stress", 50) / 100.0;
            double chance = trigger == null ? occasion.rule().probability() : switch (trigger.type()) {
                case APPOINTMENT_APPROACHING, APPOINTMENT_STARTED, APPOINTMENT_MISSED -> 1;
                case BIRTHDAY, HOLIDAY -> occasion.rule().probability();
                case LONG_TIME_NO_CONTACT -> energy >= .35 && trust >= .40 && stress <= .65 ? .30 : 0;
                default -> .5;
            };
            if (chance < 1) chance *= 0.55 + 0.45 * energy + 0.20 * trust - 0.20 * stress;
            double draw = trigger == null ? ThreadLocalRandom.current().nextDouble()
                    : Integer.toUnsignedLong(key.hashCode()) / 0x1.0p32;
            if (draw >= chance) {
                finish(event, "SUPPRESSED", "probability", time);
                return null;
            }
        }
        Instant retryAfter = Instant.parse(event.optString("updated_at", Instant.EPOCH.toString()));
        if ("PENDING".equals(event.optString("status")) && "retry".equals(event.optString("reason"))
                && time.isBefore(retryAfter.plus(Duration.ofMinutes(15)))) return null;
        var language = ReplyLanguages.read(store.get("reply_languages", owner));
        var background = PhoneClient.object("activity", subject,
                "schedule_source", trigger == null ? occasion.rule().source() : "LIVING_WORLD", "source_note",
                trigger == null ? occasion.rule().note() : trigger.type() == WorldEvents.Type.APPOINTMENT_MISSED
                        ? "你在约定地点等过玩家，结束时玩家未到场。用角色口吻简短询问情况，允许解释或改约。"
                        : trigger.type().name(),
                "scene", trigger == null ? "" : trigger.scene(),
                "real_time", time.atZone(ZoneId.systemDefault()).toString(),
                "world_time", time.atZone(trigger == null ? life.zone(owner) : world.timezone()).toString(), "available", true);
        JSONArray contextRows = new JSONArray(history.toString()).put(
                PhoneProviders.message("user", "应用提供的主动联系情境：" + background));
        JSONArray prompt = PhoneMemory.prompt(persona, contextRows, "",
                CharacterState.prompt(dimensions, state) + "\n" + LifeReply.INSTRUCTIONS
                        + memory.encounterContext(history, owner, worldId, subject)
                        + phone.producerAddress(owner).prompt(language),
                branch.optJSONObject("attention"), branch.optLong("seq") + 1, language,
                "", new WorldBooks(context, PhoneClient.SCOPE).activeBook());
        if (life.host.getBoolean(CharacterContextAssembler.CANON_ENABLED, false)) {
            var presence = world.character(owner);
            String scene = trigger != null ? trigger.scene() : presence == null ? "" : presence.sceneId();
            String activity = presence == null ? "" : presence.activity();
            CharacterContextAssembler.attachPhoneCanon(CanonKnowledgeRetriever.forApp(context), prompt,
                    owner, subject, scene, activity, StoryProgressProvider.canonChapter(worldId, owner));
        }
        CharacterContextAssembler.attachPhoneLife(prompt, phone.worldLifeContext(worldId, owner));
        CharacterContextAssembler.attachPhoneNarrative(prompt,
                phone.narrativeContext(worldId, Map.of(owner, branch.getString("id")), time));
        event.put("attempts", event.optInt("attempts") + 1);
        event.put("generation_requested_at", time.toString()).put("branch_revision", revision);
        if (trigger != null) WorldEventLedger.describe(event, trigger, world.timezone());
        else event.put("expires_at", occasion.ends().toInstant().toString());
        finish(event, "GENERATING", "", time);
        return new Candidate(event, occasion, revision, prompt, language, worldId, trigger);
    }

    private WorldEvents.Event worldEvent(String owner, String branch, String worldId, long revision,
                                         JSONArray history, Instant now) throws Exception {
        var events = new ArrayList<WorldEvents.Event>();
        boolean durable = life.eventDurabilityEnabled();
        if (world.appointmentEnabled()) {
            boolean upcomingSelected = false;
            for (var booking : WorldAppointments.list(store, worldId)) {
                if (!booking.branchId().equals(branch) || !booking.character().equals(owner)) continue;
                var current = WorldAppointments.refresh(store, world, booking, now);
                if (current.status() == WorldAppointments.Status.confirmed) {
                    if (upcomingSelected && !world.multiAppointmentEnabled()) continue;
                    upcomingSelected = true;
                }
                WorldEvents.Event reminder = WorldEvents.appointment(current, now);
                if (reminder != null) events.add(reminder);
            }
        }
        var position = world.character(owner);
        boolean available = position != null && !position.reserved() && !"unavailable".equals(position.availability());
        JSONArray recent = durable ? store.list(CharacterLife.EXECUTION, owner) : store.recent(CharacterLife.EXECUTION, owner, 8);
        for (int i = recent.length() - 1; i >= 0; i--) {
            JSONObject item = recent.getJSONObject(i);
            if (!worldId.equals(item.optString("world")) || !WorldEventLedger.pending(item)) continue;
            String expiration = item.optString("expires_at");
            if (!expiration.isEmpty() && !now.isBefore(Instant.parse(expiration))) {
                finish(item, "EXPIRED", "window", now);
                continue;
            }
            if (!branch.equals(item.optString("branch")) || item.optLong("branch_revision", revision) != revision
                    || !world.timezone().getId().equals(item.optString("world_timezone", world.timezone().getId()))) {
                if (durable) finish(item, "CANCELLED", "changed", now);
                continue;
            }
            if (!item.has("trigger")) continue;
            var event = WorldEventLedger.event(item);
            if (!now.isBefore(event.expires())) {
                finish(item, "EXPIRED", "window", now);
            } else if (!now.isBefore(event.begins()) && !triggerActive(event, now)) {
                if (durable) finish(item, "CANCELLED", "trigger", now);
            } else if (available && ordinaryContact(event.type()) && event.active(now)) {
                events.add(event);
            }
        }
        if (life.worldContactEnabled() && position != null && !position.reserved()) {
            String snapshotKey = worldId + "/" + owner;
            JSONObject checkpoint = store.get("world_event_position", snapshotKey);
            LivingWorld.Presence before = checkpoint == null ? null : LivingWorld.pinFrom(owner, checkpoint.toString());
            if (durable && (before == null || !before.endsAt().equals(position.startedAt()))) {
                var reconstructed = world.recentFinishedActivity(owner, now);
                if (reconstructed != null) before = reconstructed;
            }
            store.put("world_event_position", snapshotKey, worldId, new JSONObject(LivingWorld.pin(position)));
            events.addAll(WorldEvents.transition(worldId, branch, before, position, world.timezone(), now));
            for (int index = history.length() - 1; index >= 0; index--) {
                JSONObject row = history.getJSONObject(index);
                if (!EncounterMemory.isEvent(row) || !EncounterMemory.isInWorld(row, worldId) || row.optBoolean("deleted")) continue;
                Instant ended = Instant.parse(row.getString("ended_at"));
                WorldEvents.Event followup = WorldEvents.event(worldId, branch, owner, WorldEvents.Type.ENCOUNTER_FINISHED,
                        row.optString("summary"), row.optString("scene_id"), "", row.getString("encounter_id"),
                        ended.plus(Duration.ofMinutes(30)), ended.plus(Duration.ofHours(2)), world.timezone());
                if (followup.active(now)) events.add(followup);
            }
        }
        if (life.noContactEnabled()) {
            var noContact = WorldEvents.noContact(worldId, branch, owner, WorldEvents.lastInteraction(history, worldId),
                    life.noContactHours(owner), world.timezone(), now);
            if (noContact != null) events.add(noContact);
        }
        WorldEvents.Event chosen = null;
        for (var event : events) {
            if (durable) observe(owner, branch, worldId, revision, event, now);
            if (chosen == null && (!event.appointmentId().isEmpty() || available && ordinaryContact(event.type()))
                    && worldAllows(owner, event) && sendable(event)) chosen = event;
        }
        return chosen;
    }

    private static boolean ordinaryContact(WorldEvents.Type type) {
        return switch (type) {
            case FREE_TIME_STARTED, ACTIVITY_FINISHED, ENCOUNTER_FINISHED, LONG_TIME_NO_CONTACT -> true;
            default -> false;
        };
    }

    private void observe(String owner, String branch, String worldId, long revision, WorldEvents.Event event,
                         Instant now) throws Exception {
        if (store.get(CharacterLife.EXECUTION, event.key()) != null) return;
        var row = WorldEventLedger.record(event.key(), owner, branch, worldId, event.type().name(), event.subject(), now);
        row.put("branch_revision", revision);
        WorldEventLedger.describe(row, event, world.timezone());
        boolean contact = event.type() != WorldEvents.Type.ACTIVITY_STARTED && event.type() != WorldEvents.Type.LOCATION_CHANGED;
        finish(row, contact ? "PENDING" : "OBSERVED", "", now);
    }

    private boolean sendable(WorldEvents.Event event) throws Exception {
        JSONObject request = store.get(CharacterLife.EXECUTION, event.key());
        return request == null || WorldEventLedger.pending(request);
    }

    private Delivery commit(Candidate request, LifeReply reply, Instant time) throws Exception {
        JSONObject event = request.event();
        String owner = event.getString("character"), room = event.getString("branch");
        JSONObject branch = activeBranch(owner);
        var windows = LifeSchedule.current(owner, life.rules(owner, room, request.world()), life.zone(owner), time);
        boolean current = request.trigger() == null ? !windows.isEmpty() && request.occurrence().equals(windows.get(0))
                : triggerActive(request.trigger(), time) && worldAllows(owner, request.trigger())
                        && world.timezone().getId().equals(event.optString("world_timezone"));
        if (branch == null || !room.equals(branch.optString("id")) || branch.getLong("revision") != request.revision()
                || !world.worldSaveId().equals(request.world()) || pendingWork(room) || !current || !eligible(owner)
                || time.isBefore(Instant.parse(event.getString("generation_requested_at")))) {
            finish(event, "CANCELLED", "changed", time);
            return null;
        }
        if (!reply.send()) {
            finish(event, "SUPPRESSED", "model", time);
            return null;
        }
        JSONArray history = memory.history(branch);
        for (int i = history.length() - 1; i >= Math.max(0, history.length() - 24); i--) {
            JSONObject message = history.getJSONObject(i);
            if ("assistant".equals(message.optString("role")) && reply.text().equals(message.optString("content").strip())) {
                finish(event, "SUPPRESSED", "duplicate", time);
                return null;
            }
        }
        String id = event.getString("id"), created = time.toString();
        long sequence = branch.optLong("seq") + 1;
        var message = PhoneClient.object("id", id, "turn_id", id, "client_request_id", id, "role", "assistant",
                "ordinal", 0, "turn_seq", sequence, "created_at", created, "content", reply.text(),
                "source", "PROACTIVE", "schedule_rule_id", event.getString("rule"), "event_id", id);
        var presentation = new JSONObject();
        if (!reply.speech().isEmpty()) presentation.put("tts_text", reply.speech());
        if (!reply.translation().isEmpty()) presentation.put("translation_text", reply.translation())
                .put("translation_language", request.languages().translation());
        if (presentation.length() > 0) message.put("presentation", presentation);
        var messages = new JSONArray().put(message);
        var turn = PhoneClient.object("id", id, "character_id", owner, "branch_id", room, "turn_seq", sequence,
                "status", "completed", "created_at", created, "messages", messages, "events", new JSONArray(),
                "source", "PROACTIVE", "reply_languages", request.languages().json(), "speech_job_id", JSONObject.NULL,
                "elapsed_ms", Duration.between(Instant.parse(event.getString("updated_at")), time).toMillis(),
                "stages", new JSONArray().put(PhoneClient.object("kind", "llm", "status", "completed",
                        "data", PhoneClient.object("intent", reply.intent(), "schedule", event.getString("rule")))),
                "summary", PhoneMemory.excerpt(messages));
        String notified = request.languages().translationOnlyEnabled() ? reply.translation() : reply.text();
        store.transaction(() -> {
            if (store.get("turn", id) != null) return null;
            store.put("turn", id, room, turn);
            branch.put("seq", sequence).put("revision", branch.getLong("revision") + 1);
            memory.saveBranch(branch);
            event.put("sent_at", created).put("sent_at_real", Instant.now().toString()).put("message_id", id);
            event.put("committed_at", created).put("notification_text", notified)
                    .put("notification_state", "PENDING");
            finish(event, "COMMITTED", reply.intent(), time);
            return null;
        });
        return new Delivery(owner, room, id, notified, request.world());
    }

    private boolean triggerActive(WorldEvents.Event event, Instant time) throws Exception {
        if (!event.active(time)) return false;
        if (event.type() == WorldEvents.Type.LONG_TIME_NO_CONTACT) return life.noContactEnabled();
        if (event.appointmentId().isEmpty()) return life.worldContactEnabled();
        if (!world.appointmentEnabled()) return false;
        JSONObject row = store.get(WorldAppointments.KIND, event.appointmentId());
        if (row == null) return false;
        var appointment = WorldAppointments.Appointment.read(row);
        var current = WorldEvents.appointment(appointment, time);
        return current != null && current.key().equals(event.key());
    }

    private boolean worldAllows(String owner, WorldEvents.Event event) {
        if (event.type() == WorldEvents.Type.BIRTHDAY || event.type() == WorldEvents.Type.HOLIDAY) return true;
        var position = world.character(owner);
        if (position == null || position.reserved() || "unavailable".equals(position.availability())) return false;
        return switch (event.type()) {
            case LONG_TIME_NO_CONTACT -> "available".equals(position.availability());
            case APPOINTMENT_STARTED -> "appointment".equals(position.activity()) && event.scene().equals(position.sceneId());
            case FREE_TIME_STARTED -> Set.of("free_time", "resting").contains(position.activity())
                    && position.startedAt().equals(event.begins());
            default -> true;
        };
    }

    WorldAppointments.Appointment appointment(String owner) throws Exception {
        var appointments = appointments(owner);
        return appointments.isEmpty() ? null : appointments.get(0);
    }

    List<WorldAppointments.Appointment> appointments(String owner) throws Exception {
        synchronized (phone) {
            if (!world.appointmentEnabled()) return List.of();
            var result = WorldAppointments.confirmed(store, world, world.worldSaveId(), activeRoom(owner), world.now());
            return !world.multiAppointmentEnabled() && result.size() > 1 ? result.subList(0, 1) : result;
        }
    }

    void confirmAppointment(String owner, String branch, String title, String sceneId, Instant start, Instant end) throws Exception {
        editAppointment(owner, branch, "", title, sceneId, start, end);
    }

    void whenAppointmentCurrent(WorldScope scope, PhoneStore.Operation<Boolean> operation) throws Exception {
        synchronized (phone) {
            if (WorldScope.whenCurrent(context, scope, operation) == null)
                throw new IllegalStateException("world_changed");
        }
    }

    boolean checkIn(WorldScope scope, String id, String scene, Set<String> present, Instant at) throws Exception {
        synchronized (phone) {
            return Boolean.TRUE.equals(WorldScope.whenCurrent(context, scope,
                    () -> world.appointmentEnabled()
                            && WorldAppointments.checkIn(store, world, scope.worldId(), id, scene, present, at)));
        }
    }

    void editAppointment(String owner, String branch, String id, String title, String sceneId, Instant start,
                         Instant end) throws Exception {
        synchronized (phone) {
            if (!world.appointmentEnabled()) throw new IllegalStateException("appointment_disabled");
            if (!activeRoom(owner).equals(branch)) throw PhoneClient.missing();
            var scene = world.scene(sceneId);
            if (scene == null) throw new IllegalArgumentException("appointment_conflict");
            var current = id.isEmpty() ? null : ownedAppointment(owner, id);
            if (!id.isEmpty() && (current == null || current.status() != WorldAppointments.Status.confirmed))
                throw PhoneClient.missing();
            var value = current == null
                    ? new WorldAppointments.Appointment(PhoneClient.uuid(), world.worldSaveId(), branch, owner, title,
                            scene.sceneId(), start, end, world.timezone(), WorldAppointments.Status.confirmed)
                    : current.confirm(title, scene.sceneId(), start, end, world.timezone());
            saveConfirmed(value, scene, false);
        }
    }

    void cancelAppointment(String owner, String branch) throws Exception {
        synchronized (phone) {
            if (!activeRoom(owner).equals(branch)) throw PhoneClient.missing();
            var appointment = WorldAppointments.current(store, world, world.worldSaveId(), branch, world.now());
            if (appointment != null) {
                WorldAppointments.save(store, appointment.withStatus(WorldAppointments.Status.cancelled));
                LifeJob.appointmentsChanged(context);
            }
        }
    }

    void cancelAppointment(String owner, String branch, String id) throws Exception {
        synchronized (phone) {
            if (!activeRoom(owner).equals(branch)) throw PhoneClient.missing();
            var appointment = ownedAppointment(owner, id);
            if (appointment == null) throw PhoneClient.missing();
            if (appointment.status() == WorldAppointments.Status.confirmed) {
                WorldAppointments.save(store, appointment.withStatus(WorldAppointments.Status.cancelled));
                LifeJob.appointmentsChanged(context);
            }
        }
    }

    WorldAppointments.Appointment recordProposal(String owner, String branch, String worldId, String sourceId,
                                                 JSONObject proposal, Set<String> eligibleParticipants) throws Exception {
        return recordAppointment(owner, branch, worldId, sourceId, proposal, eligibleParticipants, false);
    }

    WorldAppointments.Appointment recordChatAppointment(String owner, String branch, String worldId, String sourceId,
                                                         JSONObject proposal) throws Exception {
        return recordAppointment(owner, branch, worldId, sourceId, proposal, Set.of(owner),
                AppointmentProposal.AGREEMENT.equals(proposal.optString("actionType")));
    }

    private WorldAppointments.Appointment recordAppointment(String owner, String branch, String worldId, String sourceId,
                                                              JSONObject proposal, Set<String> eligibleParticipants,
                                                              boolean agreed) throws Exception {
        synchronized (phone) {
            if (!world.appointmentProposalEnabled() || sourceId.isBlank()) return null;
            return store.inWorld(worldId,
                    () -> saveProposal(owner, branch, worldId, sourceId, proposal, eligibleParticipants, agreed));
        }
    }

    private WorldAppointments.Appointment saveProposal(String owner, String branch, String worldId, String sourceId,
                                                        JSONObject proposal, Set<String> eligibleParticipants,
                                                        boolean agreed) throws Exception {
        if (!activeRoom(owner).equals(branch)) return null;
        world.loadClock(worldId);
        Instant now = world.now(worldId);
        String id = String.join("/", worldId, branch, owner, sourceId);
        var previous = store.get(WorldAppointments.KIND, id);
        if (previous != null) return WorldAppointments.refresh(store, world, WorldAppointments.Appointment.read(previous), now);
        var participants = new java.util.LinkedHashSet<String>();
        var actors = proposal.optJSONArray("participantCharacterIds");
        if (actors == null) return null;
        for (int i = 0; i < actors.length(); i++) {
            String actor = actors.optString(i);
            if (ModelContacts.find(actor) == null || !eligibleParticipants.contains(actor) || !participants.add(actor)) return null;
        }
        var scene = world.scene(proposal.optString("sceneId"));
        String title = proposal.optString("title").strip();
        if (!participants.contains(owner) || scene == null || !scene.supportsEncounter() || title.isBlank()
                || participants.size() > scene.maxVerifiedActors()
                || participants.stream().anyMatch(actor -> !world.permitsEncounter(actor, scene.sceneId(), participants.size() > 1)))
            return null;
        try {
            ZoneId zone = ZoneId.of(proposal.getString("timezone"));
            Instant start = proposalTime(proposal.getString("startAt"), zone);
            String rawEnd = proposal.optString("endAt");
            Instant end = rawEnd.isBlank() ? start.plus(Duration.ofMinutes(AppointmentProposal.DEFAULT_WAIT_MINUTES))
                    : proposalTime(rawEnd, zone);
            if (!start.isAfter(now) || !end.isAfter(start)
                    || Duration.between(start, end).compareTo(Duration.ofDays(1)) > 0) return null;
            var value = new WorldAppointments.Appointment(id, worldId, branch, owner, title, scene.sceneId(), start,
                    end, zone, WorldAppointments.Status.proposed, List.copyOf(participants), sourceId,
                    proposal.optString("reason"), 1);
            if (agreed) {
                for (var prior : WorldAppointments.list(store, worldId)) {
                    if (!prior.branchId().equals(branch) || !prior.scene().equals(value.scene())
                            || !prior.start().equals(start) || !prior.participants().equals(value.participants())) continue;
                    if (prior.status() == WorldAppointments.Status.confirmed) return prior;
                    if (prior.status() == WorldAppointments.Status.proposed && proposalSourceVisible(prior)) {
                        value = prior;
                        break;
                    }
                }
                var confirmed = value.confirm(title, scene.sceneId(), start, end, world.timezone(worldId));
                if (saveConfirmed(confirmed, scene, true)) return confirmed;
            }
            if (!agreed && !availableAtAppointment(value)) return null;
            WorldAppointments.save(store, value);
            return value;
        } catch (java.time.DateTimeException | org.json.JSONException invalid) {
            return null;
        }
    }

    private static Instant proposalTime(String raw, ZoneId zone) {
        try {
            return java.time.OffsetDateTime.parse(raw).toInstant();
        } catch (java.time.format.DateTimeParseException localTime) {
            var parsed = java.time.LocalDateTime.parse(raw);
            var offsets = zone.getRules().getValidOffsets(parsed);
            if (offsets.size() != 1) throw new java.time.DateTimeException("appointment_time");
            return parsed.toInstant(offsets.get(0));
        }
    }

    WorldAppointments.Appointment getProposal(String owner, String id) throws Exception {
        synchronized (phone) {
            var appointment = ownedAppointment(owner, id);
            return appointment == null || appointment.sourceMessageId().isEmpty() ? null : appointment;
        }
    }

    List<WorldAppointments.Appointment> proposalsForBranch(String owner, String branch) throws Exception {
        synchronized (phone) {
            if (!world.appointmentProposalEnabled()) return List.of();
            var result = new ArrayList<WorldAppointments.Appointment>();
            for (var row : WorldAppointments.list(store, world.worldSaveId())) {
                if (!row.character().equals(owner) || !row.branchId().equals(branch) || row.sourceMessageId().isEmpty())
                    continue;
                result.add(WorldAppointments.refresh(store, world, row, world.now()));
            }
            return result;
        }
    }

    WorldAppointments.Appointment confirmProposal(String owner, String id, String title, String sceneId,
                                                   Instant start, Instant end) throws Exception {
        synchronized (phone) {
            if (!world.appointmentProposalEnabled()) throw new IllegalStateException("appointment_disabled");
            var proposal = getProposal(owner, id);
            if (proposal == null) throw PhoneClient.missing();
            if (proposal.status() == WorldAppointments.Status.confirmed) return proposal;
            if (proposal.status() != WorldAppointments.Status.proposed || !proposalSourceVisible(proposal))
                throw PhoneClient.missing();
            var scene = world.scene(sceneId);
            if (scene == null) throw new IllegalArgumentException("appointment_conflict");
            var value = proposal.confirm(title.strip(), scene.sceneId(), start, end, world.timezone());
            saveConfirmed(value, scene, false);
            return value;
        }
    }

    void rejectProposal(String owner, String id) throws Exception {
        synchronized (phone) {
            var proposal = getProposal(owner, id);
            if (proposal == null) throw PhoneClient.missing();
            if (proposal.status() == WorldAppointments.Status.proposed)
                WorldAppointments.save(store, proposal.withStatus(WorldAppointments.Status.cancelled));
        }
    }

    private WorldAppointments.Appointment ownedAppointment(String owner, String id) throws Exception {
        var row = store.get(WorldAppointments.KIND, id);
        if (row == null) return null;
        var appointment = WorldAppointments.Appointment.read(row);
        if (!appointment.character().equals(owner) || !appointment.worldId().equals(world.worldSaveId())
                || !appointment.branchId().equals(activeRoom(owner))) return null;
        return WorldAppointments.refresh(store, world, appointment, world.now());
    }

    private boolean proposalSourceVisible(WorldAppointments.Appointment proposal) throws Exception {
        var history = memory.history(memory.branch(proposal.branchId()));
        String source = proposal.sourceMessageId();
        for (int i = history.length() - 1; i >= 0; i--) {
            var row = history.getJSONObject(i);
            if (row.optBoolean("deleted") || !EncounterMemory.isInWorld(row, proposal.worldId())) continue;
            if ("assistant".equals(row.optString("role")) && source.equals(row.optString("id"))) return true;
            if (EncounterMemory.isEvent(row) && source.equals(row.optString("encounter_id"))) return true;
        }
        return false;
    }

    private boolean availableAtAppointment(WorldAppointments.Appointment value) {
        ZoneId zone = world.timezone(value.worldId());
        return value.participants().stream().allMatch(actor ->
                world.permitsEncounter(actor, value.scene(), value.participants().size() > 1)
                        && world.appointmentTimeAvailable(actor, value.start(), value.end(), zone));
    }

    private boolean saveConfirmed(WorldAppointments.Appointment value, LivingWorld.SceneCapability scene,
                                  boolean keepProposalOnConflict) throws Exception {
        boolean saved = store.inWorld(value.worldId(), () -> store.transaction(() -> {
            boolean multiple = world.multiAppointmentEnabled();
            var existing = WorldAppointments.list(store, value.worldId());
            if (!multiple) existing.removeIf(row -> row.branchId().equals(value.branchId()));
            Instant now = world.now(value.worldId());
            try {
                if (!scene.supportsEncounter() || !availableAtAppointment(value))
                    throw new IllegalArgumentException("appointment_conflict");
                WorldAppointments.validate(value, existing, scene.maxVerifiedActors(), now);
            } catch (IllegalArgumentException conflict) {
                if (keepProposalOnConflict) return false;
                throw conflict;
            }
            if (WorldCheckpoint.automaticEnabled(WorldScope.settings(context))) {
                String branch = value.branchId();
                var point = memory.narrativeAnchor(branch, value.worldId());
                var anchor = new WorldCheckpoint.Anchor(branch, "", "", value.id(),
                        NarrativeAnchors.nextSequence(store, value.worldId(), branch) - 1, point);
                new WorldCheckpoint(context, store).milestone(value.worldId(), now, WorldCheckpoint.BEFORE_APPOINTMENT, List.of(anchor));
            }
            if (!multiple) WorldAppointments.cancelConfirmed(store, value.worldId(), value.branchId());
            WorldAppointments.save(store, value);
            return true;
        }));
        if (saved) LifeJob.appointmentsChanged(context);
        return saved;
    }

    private boolean eligible(String owner) throws Exception {
        Instant time = Instant.now();
        if (!life.allows(owner) || life.quiet(time) || !providers.hasChat()) return false;
        return LifeSchedule.allows(deliveries(null), time, ZoneId.systemDefault(), life.daily(), Duration.ofMinutes(life.gap()))
                && LifeSchedule.allows(deliveries(owner), time, life.zone(owner), life.roleDaily(owner),
                        Duration.ofMinutes(life.roleGap(owner)));
    }

    private List<Instant> deliveries(String owner) throws Exception {
        JSONArray items = store.listAcrossWorlds(CharacterLife.EXECUTION, owner);
        var sent = new ArrayList<Instant>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (WorldEventLedger.committed(item)) sent.add(Instant.parse(item.has("sent_at_real")
                    ? item.getString("sent_at_real") : item.getString("sent_at")));
        }
        return sent;
    }

    private JSONObject activeBranch(String id) throws Exception {
        String preferred = CharacterLife.preferredRoom(life.host, id, store.world());
        var rows = store.list("branch", id);
        JSONObject first = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject branch = rows.getJSONObject(i);
            if (!"active".equals(branch.optString("status"))) continue;
            if (first == null) first = branch;
            if (preferred.equals(branch.optString("id"))) return branch;
        }
        return first;
    }

    String activeRoom(String id) throws Exception {
        synchronized (phone) {
            JSONObject branch = activeBranch(id);
            return branch == null ? "" : branch.getString("id");
        }
    }

    private boolean pendingWork(String room) throws Exception {
        JSONArray turns = store.list("turn", room);
        for (int i = 0; i < turns.length(); i++)
            if (PhoneClient.pending(turns.getJSONObject(i))) return true;
        return false;
    }

    private void finish(JSONObject event, String status, String reason, Instant time) throws Exception {
        event.put("status", status).put("reason", reason).put("updated_at", time.toString());
        store.put(CharacterLife.EXECUTION, event.getString("key"), event.getString("character"), event);
    }

    JSONObject destination(String owner, String room, String message) throws Exception {
        return destination(owner, room, message, WorldScope.capture(context).worldId());
    }

    JSONObject destination(String owner, String room, String message, String notificationWorld) throws Exception {
        var scope = WorldScope.capture(context);
        if (!notificationWorld.isBlank() && !notificationWorld.equals(scope.worldId())) return null;
        synchronized (phone) {
            return WorldScope.whenCurrent(context, scope, () -> store.inWorld(scope.worldId(), () -> {
                JSONObject event = notificationEvent(owner, room, message, scope.worldId());
                if (event == null) return null;
                JSONObject branch = memory.branch(room);
                if (!event.has("notification_opened_at")) {
                    event.put("notification_opened_at", Instant.now().toString());
                    store.put(CharacterLife.EXECUTION, event.getString("key"), owner, event);
                }
                return branch;
            }));
        }
    }

    boolean hasDestination(String owner, String room, String message, String worldId) throws Exception {
        if (worldId.isBlank()) return false;
        synchronized (phone) {
            return store.inWorld(worldId, () -> notificationEvent(owner, room, message, worldId) != null
                    && store.get("branch", room) != null);
        }
    }

    private JSONObject notificationEvent(String owner, String room, String message, String worldId) throws Exception {
        JSONObject turn = store.get("turn", message);
        if (turn == null || turn.optBoolean("removed")) return null;
        JSONArray records = store.list(CharacterLife.EXECUTION, owner);
        for (int i = records.length() - 1; i >= 0; i--) {
            var event = records.getJSONObject(i);
            if (message.equals(event.optString("message_id")) && room.equals(event.optString("branch")) &&
                    worldId.equals(event.optString("world", worldId))) return event;
        }
        return null;
    }

    JSONArray recent(String owner) throws Exception {
        synchronized (phone) {
            JSONArray all = store.list(CharacterLife.EXECUTION, owner);
            var result = new JSONArray();
            for (int i = all.length() - 1; i >= 0 && result.length() < 8; i--) {
                var item = all.getJSONObject(i);
                if (!"OBSERVED".equals(item.optString("status"))) result.put(item);
            }
            return result;
        }
    }
}
