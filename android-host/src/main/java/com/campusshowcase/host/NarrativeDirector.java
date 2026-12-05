package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;

final class NarrativeDirector {
    static final String ENABLED = "dynamicNarrativeDirectorEnabled";
    static final String OPPORTUNITIES_ENABLED = "narrativeOpportunityEnabled";
    static final String ARCS_ENABLED = "storyArcEnabled";
    static final String CHOICES_ENABLED = "narrativeChoiceEnabled";
    static final String CROSS_CHANNEL = "narrativeCrossChannelEnabled";
    static final String OPPORTUNITY_KIND = "narrative_opportunity";
    static final String ARC_KIND = "narrative_arc";
    static final String TRANSITION_KIND = "narrative_transition";
    private static final int RECENT_FACTS = 160, RECENT_ARCS = 40, RECENT_OPPORTUNITIES = 80;
    private static final Duration BOOKING_LIMIT = Duration.ofDays(7);

    enum Status { CANDIDATE, VALIDATED, AVAILABLE, ACTIVATED, IN_PROGRESS, RESOLVED, REJECTED, EXPIRED,
        CANCELLED, INTERRUPTED, FAILED }

    static boolean enabled(Context context) { return enabled(settings(context)); }
    static boolean enabled(SharedPreferences preferences) {
        return preferences.getBoolean(ENABLED, true) && preferences.getBoolean(ARCS_ENABLED, true);
    }

    static void observe(Context context, PhoneStore store, LivingWorld world, Instant now) throws Exception {
        if (!enabled(context) || !settings(context).getBoolean(OPPORTUNITIES_ENABLED, true)) return;
        var config = NarrativeTemplates.load(context);
        String worldId = world.worldSaveId();
        var facts = facts(store, worldId, now.minus(config.trainingWindow()), now);
        var training = new LinkedHashMap<List<String>, List<JSONObject>>();
        var opportunities = new ArrayList<Offer>();
        boolean extended = settings(context).getBoolean("expandedNarrativeTemplatesEnabled", true);
        for (var fact : facts) {
            var actors = people(fact);
            if (actors.size() != 2) continue;
            String scene = fact.getString("sceneId");
            if (!verifiedScene(world, scene, actors)) continue;
            switch (fact.getString("activityType")) {
                case "joint_training" -> training.computeIfAbsent(actors, key -> new ArrayList<>()).add(fact);
                case "help_peer" -> {
                    if (actors.contains(fact.optString("helperCharacterId"))) opportunities.add(new Offer(
                            NarrativeTemplates.HELP, actors, "", "", scene, List.of(fact.getString("eventId")),
                            Instant.parse(fact.getString("endAtUtc")), ""));
                }
                case "conversation" -> {
                    if (extended) opportunities.add(new Offer(NarrativeTemplates.COOPERATION, actors, "", "", scene,
                            List.of(fact.getString("eventId")), Instant.parse(fact.getString("endAtUtc")), ""));
                }
                case "shared_meal" -> {
                    if (extended && world.scene(scene).supportedActivities().contains("eating"))
                        opportunities.add(new Offer(NarrativeTemplates.MEAL, actors, "", "", scene,
                                List.of(fact.getString("eventId")), Instant.parse(fact.getString("endAtUtc")), ""));
                }
                default -> { }
            }
        }
        for (var pair : training.entrySet()) {
            var entries = pair.getValue();
            if (entries.size() < config.trainingFacts()) continue;
            var recent = entries.subList(entries.size() - config.trainingFacts(), entries.size());
            var latest = recent.get(recent.size() - 1);
            var sources = new ArrayList<String>();
            for (var item : recent) sources.add(item.getString("eventId"));
            opportunities.add(new Offer(NarrativeTemplates.TRAINING, pair.getKey(), "", "",
                    latest.getString("sceneId"), sources, Instant.parse(latest.getString("endAtUtc")), ""));
        }
        JSONArray bookings = world.appointmentEnabled() ? store.recent(WorldAppointments.KIND, worldId, RECENT_OPPORTUNITIES)
                : new JSONArray();
        for (int index = 0; index < bookings.length(); index++) {
            var stored = WorldAppointments.Appointment.read(bookings.getJSONObject(index));
            if (stored.status() != WorldAppointments.Status.confirmed && stored.status() != WorldAppointments.Status.missed
                    || stored.end().isAfter(now) || !stored.end().isAfter(now.minus(Duration.ofDays(2)))
                    || !activeRoute(store, settings(context), stored.character(), stored.branchId())) continue;
            var appointment = WorldAppointments.refresh(store, world, stored, now);
            if (appointment.status() == WorldAppointments.Status.missed) opportunities.add(new Offer(
                    NarrativeTemplates.MISSED, appointment.participants().stream().sorted().collect(Collectors.toList()), appointment.character(),
                    appointment.branchId(), appointment.scene(), List.of(appointment.id()), appointment.end(), appointment.id()));
        }
        opportunities.sort(Comparator.comparing(Offer::at).reversed().thenComparing(Offer::template));
        for (var offer : opportunities) recordOffer(store, world, config, offer, now);
        expireOffers(store, worldId, now);
        advanceArcs(store, worldId, config, facts, now);
    }

    private record Offer(String template, List<String> actors, String owner, String branch, String scene,
                         List<String> sources, Instant at, String missedBooking) {}

    private static List<JSONObject> facts(PhoneStore store, String world, Instant from, Instant now) throws Exception {
        var known = new ArrayList<JSONObject>();
        var rows = store.recent(WorldSimulationEngine.EVENT_KIND, world, RECENT_FACTS);
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            String type = row.optString("activityType");
            if (!List.of("joint_training", "help_peer", "shared_meal", "conversation").contains(type) || !world.equals(row.optString("worldId"))
                    || !"COMPLETED".equals(row.optString("status")) || !"SIMULATED_EVENT".equals(row.optString("source"))
                    || row.optBoolean("playerParticipated")) continue;
            Instant at = Instant.parse(row.getString("endAtUtc"));
            if (at.isBefore(from) || at.isAfter(now)) continue;
            List<String> actors = WorldSimulationRules.strings(row.getJSONArray("participantCharacterIds"));
            if (actors.size() != 2 || actors.get(0).equals(actors.get(1))) continue;
            boolean projected = true;
            for (String actor : actors) {
                if (ModelContacts.find(actor) == null
                        || store.get(WorldSimulationEngine.PROJECTION_KIND, row.getString("eventId") + "/" + actor) == null)
                    projected = false;
            }
            if (projected) known.add(row);
        }
        known.sort(Comparator.comparing((JSONObject row) -> row.optString("endAtUtc"))
                .thenComparing(row -> row.optString("eventId")));
        return known;
    }

    private static void recordOffer(PhoneStore store, LivingWorld world, NarrativeTemplates.Config config,
                                    Offer offer, Instant now) throws Exception {
        if (offer.actors().stream().anyMatch(actor -> !world.permitsNarrative(actor, offer.template()))) return;
        var template = config.templates().get(offer.template());
        Instant expiry = offer.at().plus(template.expiry());
        if (!expiry.isAfter(now)) return;
        String worldId = world.worldSaveId();
        String id = opportunityId(worldId, config.version(), template.id(), offer.actors(), offer.sources(), offer.branch());
        if (store.get(OPPORTUNITY_KIND, id) != null) return;
        var recent = store.recent(OPPORTUNITY_KIND, worldId, RECENT_OPPORTUNITIES);
        int daily = 0;
        for (int i = 0; i < recent.length(); i++) {
            var other = recent.getJSONObject(i);
            Instant created = Instant.parse(other.getString("createdAtUtc"));
            if (created.atZone(world.timezone()).toLocalDate().equals(now.atZone(world.timezone()).toLocalDate())) daily++;
            if (template.id().equals(other.getString("templateId")) && offer.actors().equals(people(other))
                    && offer.branch().equals(other.optString("branchId"))
                    && created.plus(template.cooldown()).isAfter(now)) return;
        }
        if (daily >= config.dailyLimit()) return;
        Instant suggested = NarrativeTemplates.TRAINING.equals(template.id())
                ? trainingTime(world, offer.actors(), now, expiry) : null;
        if (NarrativeTemplates.TRAINING.equals(template.id()) && suggested == null) return;
        JSONObject row = PhoneClient.object("opportunityId", id, "arcId", id, "worldId", worldId,
                "templateId", template.id(), "type", template.type(), "title", template.title(), "premise", template.premise(),
                "participants", new JSONArray(offer.actors()), "sourceFactIds", new JSONArray(offer.sources()),
                "sceneId", offer.scene(), "ownerId", offer.owner(), "branchId", offer.branch(),
                "scope", offer.branch().isEmpty() ? "WORLD" : "BRANCH", "priority", template.priority(),
                "ruleVersion", config.version(), "createdAtUtc", now.toString(), "expiresAtUtc", expiry.toString(),
                "missedAppointmentId", offer.missedBooking(), "nodes", storedNodes(template), "revision", 1);
        if (suggested != null) row.put("suggestedStartAtUtc", suggested.toString())
                .put("suggestedEndAtUtc", suggested.plus(Duration.ofMinutes(30)).toString());
        assign(row, Status.AVAILABLE, "invitation");
        for (Status state : List.of(Status.CANDIDATE, Status.VALIDATED, Status.AVAILABLE))
            recordTransition(store, row, id + "/observe/" + state, state, now, "");
        store.put(OPPORTUNITY_KIND, id, worldId, row);
    }

    static String opportunityId(String world, int rule, String template, List<String> actors,
                                List<String> sources, String branch) {
        return String.join("|", world, "narrative-v" + rule, template, String.join("+", actors.stream().sorted().collect(Collectors.toList())),
                String.join("+", sources.stream().sorted().collect(Collectors.toList())), branch);
    }

    private static Instant trainingTime(LivingWorld world, List<String> actors, Instant now, Instant expires) {
        Instant first = now.plusSeconds(1800);
        for (Instant at = first; at.isBefore(expires); at = at.plusSeconds(3600)) {
            Instant end = at.plusSeconds(1800);
            int hour = at.atZone(world.timezone()).getHour();
            Instant start = at;
            if (hour >= 8 && hour < 21 && actors.stream().allMatch(actor -> world.appointmentTimeAvailable(actor, start, end)))
                return at;
        }
        return null;
    }

    static JSONArray list(PhoneStore store, String world, String actor, String branch, Instant now) throws Exception {
        if (actor.isEmpty() || branch.isEmpty() || !validRoute(store, actor, branch)) return new JSONArray();
        var results = new LinkedHashMap<String, JSONObject>();
        var arcs = store.recent(ARC_KIND, branchOwner(world, branch), RECENT_ARCS);
        for (int i = arcs.length() - 1; i >= 0; i--) {
            var row = arcs.getJSONObject(i);
            if (actor.equals(row.getString("ownerId"))) {
                projectTime(row, now);
                results.put(row.getString("arcId"), row);
            }
        }
        var offers = store.recent(OPPORTUNITY_KIND, world, RECENT_OPPORTUNITIES);
        for (int i = offers.length() - 1; i >= 0; i--) {
            var row = offers.getJSONObject(i);
            if (status(row) != Status.AVAILABLE || !people(row).contains(actor) || !now.isBefore(deadline(row))
                    || !visibleScope(row, actor, branch) || !sourceStillValid(store, row)) continue;
            if (!results.containsKey(row.getString("arcId"))) {
                row.put("ownerId", actor).put("branchId", branch);
                results.put(row.getString("arcId"), row);
            }
        }
        return new JSONArray(results.values());
    }

    static JSONArray list(PhoneStore store, String world, Map<String, String> actorBranches, Instant now) throws Exception {
        var unique = new LinkedHashMap<String, JSONObject>();
        for (var actor : actorBranches.keySet().stream().sorted().collect(Collectors.toList())) {
            var rows = list(store, world, actor, actorBranches.get(actor), now);
            for (int i = 0; i < rows.length(); i++) {
                var row = rows.getJSONObject(i);
                if (actorBranches.size() > 1 && (!actorBranches.keySet().containsAll(people(row))
                        || actorBranches.size() != people(row).size())) continue;
                var earlier = unique.get(row.getString("arcId"));
                if (earlier == null || Status.AVAILABLE.name().equals(earlier.getString("status")))
                    unique.put(row.getString("arcId"), row);
            }
        }
        return new JSONArray(unique.values());
    }

    static JSONObject context(PhoneStore store, String world, Map<String, String> actorBranches, Instant now) throws Exception {
        var active = new JSONArray();
        String objective = "";
        JSONArray rows = list(store, world, actorBranches, now);
        for (int i = 0; i < rows.length() && active.length() < 3; i++) {
            var row = rows.getJSONObject(i);
            Status status = status(row);
            if (terminal(status) || actorBranches.size() > 1 && "BRANCH".equals(row.getString("scope"))
                    && (!NarrativeTemplates.TRAINING.equals(row.getString("templateId")) || !row.has("appointmentId")))
                continue;
            if (objective.isEmpty()) objective = row.getString("objective");
            active.put(PhoneClient.object("arcId", row.getString("arcId"), "eventId", row.getString("eventId"),
                    "title", row.getString("title"), "status", status.name(), "objective", row.getString("objective"),
                    "stage", row.getString("stage"), "participants", row.getJSONArray("participants")));
        }
        return PhoneClient.object("ACTIVE_NARRATIVE", active, "CURRENT_OBJECTIVE", objective);
    }

    static JSONObject opportunityForFact(PhoneStore store, String world, String factId, Instant now) throws Exception {
        var rows = store.recent(OPPORTUNITY_KIND, world, RECENT_OPPORTUNITIES);
        for (int i = rows.length() - 1; i >= 0; i--) {
            var row = rows.getJSONObject(i);
            if (status(row) == Status.AVAILABLE && "WORLD".equals(row.getString("scope")) && now.isBefore(deadline(row))
                    && WorldSimulationRules.strings(row.getJSONArray("sourceFactIds")).contains(factId)
                    && !claimed(store, row.getString("arcId"))) return row;
        }
        return null;
    }

    static boolean decorateOpportunity(PhoneStore store, String world, JSONObject plan, Instant now) throws Exception {
        String id = plan.optString("opportunityId");
        var opportunity = store.get(OPPORTUNITY_KIND, id);
        if (opportunity == null || status(opportunity) != Status.AVAILABLE || !world.equals(opportunity.getString("worldId"))
                || !"WORLD".equals(opportunity.getString("scope")) || !now.isBefore(deadline(opportunity))
                || claimed(store, id)
                || plan.optInt("schemaVersion") != 1 || !opportunity.getString("templateId").equals(plan.optString("templateId"))
                || !people(opportunity).equals(people(plan))
                || !WorldSimulationRules.strings(opportunity.getJSONArray("sourceFactIds")).stream().sorted().collect(Collectors.toList())
                .equals(WorldSimulationRules.strings(plan.getJSONArray("sourceFactIds")).stream().sorted().collect(Collectors.toList()))) return false;
        opportunity.put("plannedTitle", plan.getString("title")).put("plannedPremise", plan.getString("premise"));
        store.put(OPPORTUNITY_KIND, id, world, opportunity);
        return true;
    }

    private static boolean claimed(PhoneStore store, String arcId) throws Exception {
        var rows = store.recent(ARC_KIND, null, RECENT_OPPORTUNITIES);
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            if (arcId.equals(row.optString("arcId")) && status(row) != Status.AVAILABLE) return true;
        }
        return false;
    }

    static JSONObject choose(Context context, PhoneStore store, LivingWorld world, String arcId, String actor,
                             String branch, String choiceId, String scene, Instant start, Instant end, Instant now) throws Exception {
        if (!enabled(context) || !settings(context).getBoolean(CHOICES_ENABLED, true))
            throw new IllegalStateException("narrative_choices_disabled");
        String worldId = world.worldSaveId();
        return store.transaction(() -> {
            if (!activeRoute(store, settings(context), actor, branch)) throw PhoneClient.missing();
            String id = branchArc(arcId, branch);
            JSONObject row = store.get(ARC_KIND, id);
            JSONObject initialState = null;
            if (row == null) {
                row = store.get(OPPORTUNITY_KIND, arcId);
                if (row == null || !worldId.equals(row.getString("worldId")) || !people(row).contains(actor)
                        || !visibleScope(row, actor, branch) || !sourceStillValid(store, row)) throw PhoneClient.missing();
                row.put("ownerId", actor).put("branchId", branch).put("scope", "BRANCH");
                initialState = new JSONObject(row.toString());
            }
            if (!worldId.equals(row.getString("worldId")) || !actor.equals(row.getString("ownerId"))) throw PhoneClient.missing();
            String transitionId = id + "/choice/" + choiceId;
            JSONObject previous = store.get(TRANSITION_KIND, transitionId);
            if (previous != null) {
                if (previous.has("invalidatedAtBranchRevision")) throw new IllegalArgumentException("narrative_choice_stale");
                return projectTime(row, now);
            }
            if ((!row.has("appointmentRecovery") && !now.isBefore(deadline(row))) || terminal(status(row)))
                throw new IllegalStateException("narrative_choice_expired");
            NarrativeTemplates.Action action = choice(row, choiceId);
            String node = row.getString("stage");
            boolean training = NarrativeTemplates.TRAINING.equals(row.getString("templateId"));
            if (action != NarrativeTemplates.Action.LATER && action != NarrativeTemplates.Action.ENTER
                    && WorldCheckpoint.automaticEnabled(settings(context))) {
                JSONObject point = new PhoneMemory(store).narrativeAnchor(branch, worldId);
                var anchor = new WorldCheckpoint.Anchor(branch, arcId, transitionId, "",
                        NarrativeAnchors.nextSequence(store, worldId, branch), point);
                new WorldCheckpoint(context, store).milestone(worldId, now, WorldCheckpoint.BEFORE_CHOICE, List.of(anchor));
            }
            switch (action) {
                case LATER -> transition(row, Status.AVAILABLE, node);
                case DECLINE -> {
                    cancelBooking(store, row);
                    row.remove("appointmentRecovery");
                    transition(row, Status.REJECTED, "resolution");
                }
                case ACCEPT -> {
                    if (training) book(store, world, row, scene, start, end, now);
                    else transition(row, Status.ACTIVATED, "followup");
                }
                case MODIFY -> book(store, world, row, scene, start, end, now);
                case ENTER -> {
                    var booking = booking(store, row);
                    if (booking == null || !booking.active(now) || !booking.scene().equals(scene))
                        throw new IllegalStateException("narrative_appointment_not_active");
                    transition(row, Status.IN_PROGRESS, "encounter");
                }
                case EXPLAIN -> {
                    row.put("explainAfterSeq", store.get("branch", branch).optLong("seq"));
                    transition(row, Status.IN_PROGRESS, "discussion");
                }
                case CONTINUE -> {
                    if ("discussion".equals(node) && row.has("discussionReceiptId")) {
                        var receipt = store.get("turn", row.getString("discussionReceiptId"));
                        if (receipt == null || receipt.optBoolean("removed") || !visibleCompletedChat(receipt))
                            throw new IllegalStateException("narrative_chat_missing");
                        setResolution(row, now, row.getString("discussionReceiptId"), "COMPLETED_CHAT");
                    } else transition(row, Status.IN_PROGRESS, node);
                }
            }
            row.put("chosenAtUtc", now.toString());
            store.put(ARC_KIND, id, branchOwner(worldId, branch), row);
            recordBranchTransition(store, row, transitionId, now, action.name(), initialState);
            if (status(row) == Status.RESOLVED)
                checkpointCompletion(context, store, worldId, now, List.of(row), row.getString("receiptId"), transitionId);
            return row;
        });
    }

    private static void book(PhoneStore store, LivingWorld world, JSONObject row, String sceneId, Instant start,
                             Instant end, Instant now) throws Exception {
        var scene = world.scene(sceneId);
        List<String> actors = people(row);
        if (!world.appointmentEnabled() || scene == null || !scene.supportsEncounter() || start == null || end == null
                || !end.isAfter(start) || start.isAfter(now.plus(BOOKING_LIMIT))
                || Duration.between(start, end).compareTo(Duration.ofDays(1)) > 0
                || actors.stream().anyMatch(actor -> !world.appointmentTimeAvailable(actor, start, end)))
            throw new IllegalArgumentException("appointment_conflict");
        if (NarrativeTemplates.TRAINING.equals(row.getString("templateId")) && !scene.supportedActivities().contains("training"))
            throw new IllegalArgumentException("appointment_training_scene");
        String worldId = row.getString("worldId"), branch = row.getString("branchId"), arcId = row.getString("arcId");
        String bookingId = "narrative-booking|" + branchArc(arcId, branch);
        JSONObject stored = store.get(WorldAppointments.KIND, bookingId);
        var existing = stored == null ? null : WorldAppointments.Appointment.read(stored);
        var value = existing == null
                ? new WorldAppointments.Appointment(bookingId, worldId, branch, row.getString("ownerId"), row.getString("title"),
                        scene.sceneId(), start, end, world.timezone(), WorldAppointments.Status.confirmed, actors, "", "", 1)
                : existing.confirm(row.getString("title"), scene.sceneId(), start, end, world.timezone());
        var appointments = WorldAppointments.list(store, worldId);
        if (!world.multiAppointmentEnabled() && appointments.stream().anyMatch(other -> other.branchId().equals(branch)
                && other.status() == WorldAppointments.Status.confirmed && !other.id().equals(bookingId) && other.end().isAfter(now)))
            throw new IllegalArgumentException("appointment_branch_already_booked");
        WorldAppointments.validate(value, appointments, scene.maxVerifiedActors(), now);
        WorldAppointments.save(store, value);
        row.remove("appointmentRecovery");
        row.put("appointmentId", value.id()).put("sceneId", value.scene()).put("startAtUtc", value.start().toString())
                .put("endAtUtc", value.end().toString()).put("expiresAtUtc", value.end().toString());
        transition(row, Status.ACTIVATED, "booking");
    }

    static List<JSONObject> onEncounter(PhoneStore store, String world, String scene, Instant endedAt,
                                        Map<String, String> actorBranches, JSONArray acceptedRows, String receiptId) throws Exception {
        var resolved = new ArrayList<JSONObject>();
        if (acceptedRows.length() == 0 || receiptId.isBlank()) return resolved;
        var shared = store.get(GroupEncounterMemory.RECORD, receiptId);
        var single = shared == null ? store.get("turn", receiptId) : null;
        if (shared == null && single == null || shared != null && (!world.equals(shared.optString("worldSaveId"))
                || !scene.equals(shared.optString("sceneId")))) return resolved;
        for (var participant : actorBranches.entrySet()) {
            var arcs = store.recent(ARC_KIND, branchOwner(world, participant.getValue()), RECENT_ARCS);
            for (int i = 0; i < arcs.length(); i++) {
                var row = arcs.getJSONObject(i);
                if (!participant.getKey().equals(row.getString("ownerId")) || terminal(status(row))
                        || !people(row).stream().allMatch(actorBranches::containsKey)) continue;
                if (completeEncounter(store, row, scene, endedAt, acceptedRows, shared != null, receiptId)) resolved.add(row);
            }
        }
        return resolved;
    }

    static void checkpointCompletion(Context context, PhoneStore store, String world, Instant at,
                                     List<JSONObject> resolved, String receiptId, String choiceTransition) throws Exception {
        if (context == null || resolved.isEmpty() || !WorldCheckpoint.automaticEnabled(settings(context))) return;
        var links = new ArrayList<WorldCheckpoint.Anchor>();
        for (JSONObject row : resolved) {
            String branch = row.getString("branchId"), arc = row.getString("arcId");
            String id = choiceTransition.isEmpty() ? branchArc(arc, branch) + "/receipt/" + receiptId + "/" + row.getInt("revision")
                    : choiceTransition;
            var transition = store.get(TRANSITION_KIND, id);
            links.add(new WorldCheckpoint.Anchor(branch, arc, id, row.optString("appointmentId"),
                    transition.getLong("logicalSequence"), transition.getJSONObject("anchor")));
        }
        try {
            new WorldCheckpoint(context, store).milestone(world, at, WorldCheckpoint.AFTER_COMPLETION, links);
        } catch (WorldCheckpoint.AutomaticUnavailable unavailable) {
            android.util.Log.i("CampusWorld", unavailable.getMessage());
        }
    }

    private static boolean completeEncounter(PhoneStore store, JSONObject row, String scene, Instant endedAt,
                                               JSONArray receipts, boolean group, String receiptId) throws Exception {
        String node = row.getString("stage");
        if (!List.of("booking", "encounter", "followup").contains(node)) return false;
        if (List.of(NarrativeTemplates.MEAL, NarrativeTemplates.COOPERATION).contains(row.getString("templateId"))) return false;
        if ("followup".equals(node)) {
            if (status(row) != Status.IN_PROGRESS || !scene.equals(row.getString("sceneId"))
                    || !endedAt.isBefore(deadline(row)) || !group) return false;
        } else {
            var booking = booking(store, row);
            if (booking == null || booking.status() != WorldAppointments.Status.completed || !scene.equals(booking.scene())
                    || endedAt.isBefore(booking.start())
                    || group && !spokenWithin(receipts, people(row), booking.start(), booking.end())) return false;
        }
        if (group && !spokenWithin(receipts, people(row), Instant.parse(row.getString("chosenAtUtc")), endedAt.plusNanos(1)))
            return false;
        resolve(store, row, endedAt, receiptId, "PRESENTED_EVENT");
        return true;
    }

    static void onChat(PhoneStore store, String world, String actor, String branch, String turnId, Instant at) throws Exception {
        var turn = store.get("turn", turnId);
        if (turn == null || !branch.equals(turn.optString("branch_id")) || !"completed".equals(turn.optString("status"))
                || turn.optBoolean("removed") || !visibleCompletedChat(turn)) return;
        var arcs = store.recent(ARC_KIND, branchOwner(world, branch), RECENT_ARCS);
        for (int i = 0; i < arcs.length(); i++) {
            var row = arcs.getJSONObject(i);
            if (actor.equals(row.getString("ownerId")) && "discussion".equals(row.getString("stage"))
                    && status(row) == Status.IN_PROGRESS && at.isBefore(deadline(row))
                    && turn.optLong("turn_seq") > row.optLong("explainAfterSeq")) {
                row.put("discussionReceiptId", turnId).put("discussionObservedAtUtc", at.toString());
                String id = branchArc(row.getString("arcId"), branch);
                store.put(ARC_KIND, id, branchOwner(world, branch), row);
                recordBranchTransition(store, row, id + "/discussion/" + turnId + "/" + row.getInt("revision"),
                        at, "CHAT_EVIDENCE", null);
            }
        }
    }

    private static void advanceArcs(PhoneStore store, String world, NarrativeTemplates.Config config,
                                    List<JSONObject> facts, Instant now) throws Exception {
        var arcs = store.recent(ARC_KIND, null, RECENT_OPPORTUNITIES);
        for (int i = 0; i < arcs.length(); i++) {
            var row = arcs.getJSONObject(i);
            if (!world.equals(row.getString("worldId")) || terminal(status(row))) continue;
            String arc = row.getString("arcId"), branch = row.getString("branchId");
            String id = branchArc(arc, branch);
            if (row.has("appointmentRecovery")) continue;
            if (!now.isBefore(deadline(row))) {
                transition(row, Status.EXPIRED, "resolution");
                store.put(ARC_KIND, id, branchOwner(world, branch), row);
                recordBranchTransition(store, row, id + "/expired/" + row.getInt("revision"), now, "DEADLINE", null);
                continue;
            }
            if (!"followup".equals(row.getString("stage"))) continue;
            var template = config.templates().get(row.getString("templateId"));
            if (template == null || template.followupActivity().isEmpty()) continue;
            Instant chosen = Instant.parse(row.getString("chosenAtUtc"));
            var sources = WorldSimulationRules.strings(row.getJSONArray("sourceFactIds"));
            for (var fact : facts) {
                if (!template.followupActivity().equals(fact.getString("activityType"))
                        || !people(row).equals(people(fact)) || sources.contains(fact.getString("eventId"))
                        || Instant.parse(fact.getString("startAtUtc")).isBefore(chosen)) continue;
                if (NarrativeTemplates.MEAL.equals(template.id()) && !row.getString("sceneId").equals(fact.getString("sceneId")))
                    continue;
                Instant completed = Instant.parse(fact.getString("endAtUtc"));
                if (completed.isBefore(deadline(row)))
                    resolve(store, row, completed, fact.getString("eventId"), "SIMULATED_EVENT");
                break;
            }
        }
    }

    private static void expireOffers(PhoneStore store, String world, Instant now) throws Exception {
        var offers = store.recent(OPPORTUNITY_KIND, world, RECENT_OPPORTUNITIES);
        for (int i = 0; i < offers.length(); i++) {
            var row = offers.getJSONObject(i);
            if (status(row) != Status.AVAILABLE || now.isBefore(deadline(row))) continue;
            transition(row, Status.EXPIRED, "resolution");
            String id = row.getString("opportunityId");
            store.put(OPPORTUNITY_KIND, id, world, row);
            recordTransition(store, row, id + "/expired", Status.EXPIRED, now, "DEADLINE");
        }
    }

    private static boolean sourceStillValid(PhoneStore store, JSONObject row) throws Exception {
        String missed = row.optString("missedAppointmentId");
        if (missed.isEmpty()) return true;
        JSONObject source = store.get(WorldAppointments.KIND, missed);
        return source != null && WorldAppointments.Status.missed.name().equals(source.optString("status"));
    }

    static boolean visibleCompletedChat(JSONObject turn) {
        JSONArray messages = turn.optJSONArray("messages");
        if (messages == null) return false;
        boolean player = false, assistant = false;
        int through = turn.optInt("through_ordinal", messages.length() - 1);
        for (int i = 0; i < messages.length() && i <= through; i++) {
            var row = messages.optJSONObject(i);
            if (row == null || row.optString("content").isBlank()) continue;
            player |= "user".equals(row.optString("role"));
            assistant |= "assistant".equals(row.optString("role"));
        }
        return player && assistant;
    }

    static void onRewind(PhoneStore store, String world, JSONObject route, JSONObject target, long boundary,
                         boolean precise, LivingWorld livingWorld, Instant now) throws Exception {
        String branch = route.getString("id"), owner = branchOwner(world, branch);
        var replay = NarrativeAnchors.rewind(store, world, route, target, boundary, precise);
        var arcs = store.list(ARC_KIND, owner);
        var retainedAppointments = new HashSet<String>();
        var restored = new LinkedHashMap<JSONObject, JSONObject>();
        for (int i = 0; i < arcs.length(); i++) {
            var row = arcs.getJSONObject(i);
            String arc = row.getString("arcId"), id = branchArc(arc, branch);
            var history = replay.get(arc);
            if (precise && history != null) {
                if (!history.discarded()) {
                    retainedAppointments.add(row.optString("appointmentId"));
                    continue;
                }
                JSONObject last = history.retained();
                JSONObject state = last == null ? history.first().optJSONObject("initialState") : last.getJSONObject("stateAfter");
                if (state == null) {
                    cancelOnRewind(store, row, id, owner, now);
                    continue;
                }
                state.put("revision", row.getInt("revision") + 1).put("rollbackMode", "ANCHORED")
                        .put("restoredTransitionId", last == null ? JSONObject.NULL : last.getString("transitionId"));
                assign(state, status(state), state.getString("stage"));
                JSONObject appointment = last == null ? null : last.optJSONObject("appointmentAfter");
                if (appointment != null && WorldAppointments.Status.confirmed.name().equals(appointment.optString("status"))) {
                    var current = booking(store, row);
                    var past = WorldAppointments.Appointment.read(appointment);
                    if (current != null && current.status() == WorldAppointments.Status.confirmed && current.sameSlot(past))
                        retainedAppointments.add(current.id());
                }
                restored.put(state, appointment);
                continue;
            }
            if (terminal(status(row)) && status(row) != Status.RESOLVED) continue;
            if (status(row) == Status.RESOLVED && stillVisible(store, row)) continue;
            if (history != null) NarrativeAnchors.invalidateArc(store, world, branch, arc, route.getLong("revision"));
            cancelOnRewind(store, row, id, owner, now);
        }
        WorldAppointments.cancelBranch(store, world, branch, retainedAppointments);
        for (var item : restored.entrySet()) {
            JSONObject state = item.getKey(), appointment = item.getValue();
            if (appointment != null && WorldAppointments.Status.confirmed.name().equals(appointment.optString("status")))
                restoreBooking(store, livingWorld, state, WorldAppointments.Appointment.read(appointment), now);
            else if (status(state) != Status.RESOLVED && !state.has("appointmentId")) {
                var existing = store.get(WorldAppointments.KIND, "narrative-booking|" + branchArc(state.getString("arcId"), branch));
                if (existing != null) {
                    var historical = WorldAppointments.Appointment.read(existing);
                    if (historical.status() == WorldAppointments.Status.completed
                            || historical.status() == WorldAppointments.Status.missed)
                        WorldAppointments.save(store, historical.withStatus(WorldAppointments.Status.cancelled));
                }
            }
            store.put(ARC_KIND, branchArc(state.getString("arcId"), branch), owner, state);
        }
    }

    private static void cancelOnRewind(PhoneStore store, JSONObject row, String id, String owner, Instant now)
            throws Exception {
        cancelBooking(store, row);
        transition(row, Status.CANCELLED, "resolution");
        row.put("rollbackMode", "CONSERVATIVE");
        store.put(ARC_KIND, id, owner, row);
        recordTransition(store, row, id + "/rewind/" + row.getInt("revision"), Status.CANCELLED, now, "REWIND");
    }

    private static void restoreBooking(PhoneStore store, LivingWorld world, JSONObject state,
                                       WorldAppointments.Appointment previous, Instant now) throws Exception {
        var current = booking(store, state);
        int revision = current == null ? previous.revision() : current.revision();
        String issue = "";
        if (!previous.start().isAfter(now)) issue = "TIME_PASSED";
        else if (world == null || !world.appointmentEnabled() || !previous.worldId().equals(world.worldSaveId())
                || !previous.branchId().equals(state.getString("branchId"))
                || !previous.participants().equals(people(state))
                || previous.participants().stream().anyMatch(actor -> ModelContacts.find(actor) == null
                        || !world.appointmentTimeAvailable(actor, previous.start(), previous.end())))
            issue = "PARTICIPANT_OR_SCHEDULE";
        else {
            var scene = world.scene(previous.scene());
            var appointments = WorldAppointments.list(store, previous.worldId());
            if (scene == null || !scene.supportsEncounter()
                    || NarrativeTemplates.TRAINING.equals(state.getString("templateId"))
                    && !scene.supportedActivities().contains("training")) issue = "SCENE_UNAVAILABLE";
            else if (!world.multiAppointmentEnabled() && appointments.stream().anyMatch(other ->
                    other.branchId().equals(previous.branchId()) && other.status() == WorldAppointments.Status.confirmed
                            && !other.id().equals(previous.id()) && other.end().isAfter(now))) issue = "BRANCH_BOOKED";
            else try {
                WorldAppointments.validate(previous, appointments, scene.maxVerifiedActors(), now);
            } catch (IllegalArgumentException conflict) {
                issue = conflict.getMessage();
            }
        }
        if (issue.isEmpty()) {
            if (current == null || current.status() != WorldAppointments.Status.confirmed || !previous.sameSlot(current))
                WorldAppointments.save(store, previous.withoutReminders(revision));
        } else {
            var historical = previous.withStatus("TIME_PASSED".equals(issue) ? WorldAppointments.Status.expired
                    : WorldAppointments.Status.cancelled);
            WorldAppointments.save(store, historical.withoutReminders(revision));
            state.put("appointmentRecovery", issue);
            assign(state, Status.ACTIVATED, "booking");
        }
    }

    private static boolean stillVisible(PhoneStore store, JSONObject row) throws Exception {
        String receipt = row.optString("receiptId");
        if (receipt.isBlank()) return false;
        var exact = store.get("turn", receipt);
        if (exact != null && !exact.optBoolean("removed"))
            return !"COMPLETED_CHAT".equals(row.optString("resolutionSource")) || visibleCompletedChat(exact);
        var turns = store.list("turn", row.getString("branchId"));
        for (int i = 0; i < turns.length(); i++) {
            var turn = turns.getJSONObject(i);
            if (turn.optBoolean("removed")) continue;
            var messages = turn.getJSONArray("messages");
            int through = turn.optInt("through_ordinal", messages.length() - 1);
            for (int j = 0; j < messages.length() && j <= through; j++)
                if (receipt.equals(messages.getJSONObject(j).optString("group_event_id"))) return true;
        }
        return false;
    }

    private static boolean spokenWithin(JSONArray receipts, List<String> actors, Instant start, Instant end) throws Exception {
        var spoken = new HashSet<String>();
        for (int i = 0; i < receipts.length(); i++) {
            var row = receipts.getJSONObject(i);
            String speaker = row.optString("speakerId"), at = row.optString("at");
            if (!actors.contains(speaker) || at.isBlank() || !"dialogue".equals(row.optString("type"))) continue;
            Instant time = Instant.parse(at);
            if (!time.isBefore(start) && time.isBefore(end)) spoken.add(speaker);
        }
        return spoken.containsAll(actors);
    }

    private static void resolve(PhoneStore store, JSONObject row, Instant at, String receiptId, String source) throws Exception {
        setResolution(row, at, receiptId, source);
        String id = branchArc(row.getString("arcId"), row.getString("branchId"));
        store.put(ARC_KIND, id, branchOwner(row.getString("worldId"), row.getString("branchId")), row);
        recordBranchTransition(store, row, id + "/receipt/" + receiptId + "/" + row.getInt("revision"), at, source, null);
    }

    private static void setResolution(JSONObject row, Instant at, String receiptId, String source) throws Exception {
        transition(row, Status.RESOLVED, "resolution");
        row.put("receiptId", receiptId).put("resolutionSource", source).put("resolvedAtUtc", at.toString());
    }

    private static JSONObject storedNodes(NarrativeTemplates.Template template) throws Exception {
        var stored = new JSONObject();
        for (var item : template.nodes().entrySet())
            stored.put(item.getKey(), PhoneClient.object("type", item.getValue().type(), "objective", item.getValue().objective(),
                    "actions", new JSONArray(item.getValue().actions()), "next", new JSONArray(item.getValue().next())));
        return stored;
    }

    private static void transition(JSONObject row, Status status, String node) throws Exception {
        JSONObject current = row.getJSONObject("nodes").getJSONObject(row.getString("stage"));
        if (!node.equals(row.getString("stage")) && !WorldSimulationRules.strings(current.getJSONArray("next")).contains(node))
            throw new IllegalStateException("narrative_unreachable_node");
        row.put("revision", row.getInt("revision") + 1);
        assign(row, status, node);
    }

    private static void assign(JSONObject row, Status status, String node) throws Exception {
        JSONObject definition = row.getJSONObject("nodes").getJSONObject(node);
        int revision = row.getInt("revision");
        String arc = row.getString("arcId");
        var options = new JSONArray();
        if (!terminal(status)) for (String action : WorldSimulationRules.strings(definition.getJSONArray("actions"))) {
            if (row.has("appointmentRecovery") && "ENTER".equals(action)) continue;
            options.put(PhoneClient.object("choiceId", arc + "/" + revision + "/" + action, "action", action));
        }
        row.put("stage", node).put("status", status.name()).put("objective", definition.getString("objective"))
                .put("eventId", arc + "/" + node).put("choices", options);
    }

    private static NarrativeTemplates.Action choice(JSONObject row, String choiceId) throws Exception {
        var choices = row.getJSONArray("choices");
        for (int i = 0; i < choices.length(); i++) {
            var option = choices.getJSONObject(i);
            if (choiceId.equals(option.getString("choiceId"))) return NarrativeTemplates.Action.valueOf(option.getString("action"));
        }
        throw new IllegalArgumentException("narrative_choice_stale");
    }

    private static void recordTransition(PhoneStore store, JSONObject row, String key, Status status, Instant at, String reason)
            throws Exception {
        store.put(TRANSITION_KIND, key, row.getString("worldId"), transitionRecord(row, key, status, at, reason));
    }

    private static void recordBranchTransition(PhoneStore store, JSONObject row, String key, Instant at, String reason,
                                               JSONObject initialState) throws Exception {
        NarrativeAnchors.save(store, row, transitionRecord(row, key, status(row), at, reason), initialState);
    }

    private static JSONObject transitionRecord(JSONObject row, String key, Status status, Instant at, String reason)
            throws Exception {
        return PhoneClient.object("transitionId", key, "arcId", row.getString("arcId"),
                "worldId", row.getString("worldId"), "branchId", row.optString("branchId"), "status", status.name(),
                "narrativeNodeId", row.getString("stage"), "eventId", row.getString("eventId"),
                "revision", row.getInt("revision"), "atUtc", at.toString(), "reason", reason);
    }

    private static JSONObject projectTime(JSONObject row, Instant now) throws Exception {
        if (!row.has("appointmentRecovery") && !terminal(status(row)) && !now.isBefore(deadline(row)))
            assign(row, Status.EXPIRED, "resolution");
        return row;
    }

    private static Status status(JSONObject row) throws Exception { return Status.valueOf(row.getString("status")); }

    private static boolean terminal(Status status) {
        return switch (status) {
            case RESOLVED, REJECTED, EXPIRED, CANCELLED, INTERRUPTED, FAILED -> true;
            default -> false;
        };
    }

    private static Instant deadline(JSONObject row) throws Exception { return Instant.parse(row.getString("expiresAtUtc")); }

    private static List<String> people(JSONObject row) throws Exception {
        JSONArray people = row.optJSONArray("participants");
        return WorldSimulationRules.strings(people == null ? row.getJSONArray("participantCharacterIds") : people).stream()
                .sorted().collect(Collectors.toList());
    }

    private static boolean visibleScope(JSONObject row, String actor, String branch) {
        return row.optString("branchId").isEmpty()
                || branch.equals(row.optString("branchId")) && actor.equals(row.optString("ownerId"));
    }

    private static boolean verifiedScene(LivingWorld world, String sceneId, List<String> actors) {
        var scene = world.scene(sceneId);
        return scene != null && scene.supportsEncounter() && scene.maxVerifiedActors() >= actors.size()
                && actors.stream().allMatch(actor -> world.permitsEncounter(actor, scene.sceneId(), actors.size() > 1));
    }

    private static WorldAppointments.Appointment booking(PhoneStore store, JSONObject row) throws Exception {
        String id = row.optString("appointmentId");
        JSONObject stored = id.isEmpty() ? null : store.get(WorldAppointments.KIND, id);
        return stored == null ? null : WorldAppointments.Appointment.read(stored);
    }

    static boolean ownsBooking(PhoneStore store, WorldAppointments.Appointment appointment) throws Exception {
        if (!appointment.id().startsWith("narrative-booking|")) return false;
        var arc = store.get(ARC_KIND, appointment.id().substring("narrative-booking|".length()));
        return arc != null && appointment.worldId().equals(arc.optString("worldId"))
                && appointment.id().equals(arc.optString("appointmentId"));
    }

    private static void cancelBooking(PhoneStore store, JSONObject row) throws Exception {
        var appointment = booking(store, row);
        if (appointment != null && appointment.status() == WorldAppointments.Status.confirmed)
            WorldAppointments.save(store, appointment.withStatus(WorldAppointments.Status.cancelled));
    }

    private static boolean validRoute(PhoneStore store, String actor, String id) throws Exception {
        JSONObject row = store.get("branch", id);
        return row != null && actor.equals(row.optString("character_id")) && "active".equals(row.optString("status"));
    }

    private static boolean activeRoute(PhoneStore store, SharedPreferences preferences, String actor, String id) throws Exception {
        if (!validRoute(store, actor, id)) return false;
        String selected = CharacterLife.preferredRoom(preferences, actor);
        if (!selected.isEmpty()) return selected.equals(id);
        JSONArray branches = store.list("branch", actor);
        for (int i = 0; i < branches.length(); i++) {
            var row = branches.getJSONObject(i);
            if ("active".equals(row.optString("status"))) return id.equals(row.optString("id"));
        }
        return false;
    }

    private static SharedPreferences settings(Context context) { return context.getSharedPreferences("host", Context.MODE_PRIVATE); }
    static String branchOwner(String world, String branch) { return world + "|" + branch; }
    private static String branchArc(String arc, String branch) { return arc + "|branch|" + branch; }
    private NarrativeDirector() {}
}
