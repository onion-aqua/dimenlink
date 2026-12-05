package com.campusshowcase.host;

import android.content.Context;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

final class AutonomousNarrative {
    static final String ENABLED = "paidAutonomousNarrativeEnabled";
    static final String RECORD = "autonomous_narrative_candidate";
    private static final Duration FRESHNESS = Duration.ofMinutes(5);

    record Limits(int global, int perActor, int input, int output, int cooldownMinutes) {
        static Limits load(android.content.SharedPreferences settings) {
            return new Limits(
                    clamp(settings.getInt("autonomousNarrativeDailyRequests", 2), 0, 12),
                    clamp(settings.getInt("autonomousNarrativeRoleRequests", 1), 0, 6),
                    clamp(settings.getInt("autonomousNarrativeInputBudget", 1024), 512, 4096),
                    clamp(settings.getInt("autonomousNarrativeOutputBudget", 256), 64, 1024),
                    clamp(settings.getInt("autonomousNarrativeCooldownMinutes", 180), 15, 1440));
        }

        private static int clamp(int value, int low, int high) {
            return Math.max(low, Math.min(high, value));
        }
    }

    static synchronized void consider(Context context, WorldScope scope, JSONArray completed, Instant now,
                                      AgentHttp.Control control, BooleanSupplier stopped) {
        if (completed.length() == 0 || stopped.getAsBoolean()) return;
        var preferences = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        boolean structured = NarrativeDirector.enabled(preferences) && preferences.getBoolean(NarrativePlan.ENABLED, false);
        boolean basic = preferences.getBoolean(ENABLED, false);
        if (!structured && !basic) return;
        var providers = new PhoneProviders(context);
        if (!providers.hasChat() || context.getSystemService(android.net.ConnectivityManager.class).getActiveNetwork() == null)
            return;
        Limits limits = Limits.load(preferences);
        try (var store = new PhoneStore(context)) {
            for (int index = completed.length() - 1; index >= 0 && !stopped.getAsBoolean(); index--) {
                JSONObject event = completed.getJSONObject(index);
                if (!eligible(event, now)) continue;
                String world = event.getString("worldId");
                if (!world.equals(scope.worldId()) || !scope.current(context)) continue;
                var facts = PhoneClient.object("activityType", event.getString("activityType"),
                        "sceneId", event.getString("sceneId"), "participants", event.getJSONArray("participantCharacterIds"));
                JSONObject opportunity = structured ? store.inWorld(world, () ->
                        NarrativeDirector.opportunityForFact(store, world, event.getString("eventId"), now)) : null;
                if (opportunity == null && !basic) continue;
                var request = opportunity == null ? new JSONArray().put(PhoneProviders.message("system",
                        "Draft a possible future NPC scene in Simplified Chinese. Return one JSON object with title and premise."
                        + " It is an unplayed idea. Use only the given characters and scene. Keep it under 100 characters."))
                        .put(PhoneProviders.message("user", facts.toString())) : NarrativePlan.request(opportunity);
                if (request.toString().getBytes(StandardCharsets.UTF_8).length > limits.input()) continue;
                String id = event.getString("eventId");
                var row = WorldScope.whenCurrent(context, scope, () -> store.inWorld(world,
                        () -> store.transaction(() -> reserve(store, event, Instant.now(), limits))));
                if (row == null) continue;
                try {
                    if (stopped.getAsBoolean()) {
                        row.put("status", "INTERRUPTED");
                    } else {
                        var reply = providers.autonomousChat(request, control, limits.output());
                        if (reply.usage() != null) row.put("usage", reply.usage());
                        if (!stopped.getAsBoolean()) {
                            var draft = PhoneStoryGeneration.modelObject(reply.text());
                            if (opportunity == null && validDraft(draft)) {
                                propose(row, draft);
                            } else if (opportunity != null) {
                                var current = store.inWorld(world, () -> NarrativeDirector.opportunityForFact(store, world, id, now));
                                var plan = current == null ? null : NarrativePlan.validate(draft, current);
                                if (plan != null) {
                                    propose(row, plan);
                                    row.put("plan", plan);
                                }
                            }
                        }
                        if ("REQUESTED".equals(row.optString("status"))) row.put("status", "DISCARDED");
                    }
                } catch (Exception error) {
                    row.put("status", stopped.getAsBoolean() ? "INTERRUPTED" : "FAILED");
                    Log.i("CampusWorld", "Autonomous narrative request failed: " + error.getClass().getSimpleName());
                }
                var committed = WorldScope.whenCurrent(context, scope, () -> store.inWorld(world, () -> store.transaction(() -> {
                    if (stopped.getAsBoolean()) return null;
                    var plan = row.optJSONObject("plan");
                    if (plan != null && !NarrativeDirector.decorateOpportunity(store, world, plan, now)) {
                        row.remove("plan");
                        row.remove("title");
                        row.remove("premise");
                        row.put("status", "DISCARDED");
                    }
                    store.put(RECORD, id, row.getString("budgetDay"), row);
                    return true;
                })));
                if (committed == null) {
                    row.remove("plan");
                    row.remove("title");
                    row.remove("premise");
                    row.put("status", "INTERRUPTED");
                    store.inWorld(world, () -> {
                        store.put(RECORD, id, row.getString("budgetDay"), row);
                        return null;
                    });
                }
                break;
            }
        } catch (Exception error) {
            Log.w("CampusWorld", "Could not prepare autonomous narrative", error);
        }
    }

    private static void propose(JSONObject row, JSONObject draft) throws Exception {
        row.put("status", "PROPOSED").put("title", draft.getString("title").strip())
                .put("premise", draft.getString("premise").strip());
    }

    static boolean eligible(JSONObject event, Instant now) throws Exception {
        if (!"SIMULATED_EVENT".equals(event.optString("source")) || !"COMPLETED".equals(event.optString("status"))
                || !"joint_training".equals(event.optString("activityType")) || event.optBoolean("playerParticipated")
                || event.getString("worldId").endsWith(".debug") || actors(event).size() != 2) return false;
        Instant ends = Instant.parse(event.getString("endAtUtc"));
        return !ends.isAfter(now) && ends.isAfter(now.minus(FRESHNESS));
    }

    static boolean validDraft(JSONObject draft) {
        return draft.length() == 2 && draft.opt("title") instanceof String title
                && draft.opt("premise") instanceof String premise
                && !title.isBlank() && title.length() <= 40 && !premise.isBlank() && premise.length() <= 140;
    }

    private static JSONObject reserve(PhoneStore store, JSONObject event, Instant now, Limits limits) throws Exception {
        String id = event.getString("eventId");
        if (store.get(RECORD, id) != null) return null;
        var date = now.atZone(ZoneOffset.UTC).toLocalDate();
        String today = date.toString();
        var entries = store.listAcrossWorlds(RECORD, today);
        var previous = store.listAcrossWorlds(RECORD, date.minusDays(1).toString());
        var actors = actors(event);
        if (!withinBudget(entries, previous, actors, now, limits)) return null;
        var row = PhoneClient.object("eventId", id, "worldId", event.getString("worldId"), "source", "NARRATIVE_CANDIDATE",
                "status", "REQUESTED", "budgetDay", today, "requestAtUtc", now.toString(),
                "participantCharacterIds", new JSONArray(actors), "maxOutputTokens", limits.output(), "ttsRequests", 0);
        store.put(RECORD, id, today, row);
        var history = store.list(RECORD, null);
        String oldest = date.minusDays(30).toString();
        for (int i = 0; i < history.length(); i++) {
            var prior = history.getJSONObject(i);
            if (prior.getString("budgetDay").compareTo(oldest) < 0) store.remove(RECORD, prior.getString("eventId"));
        }
        return row;
    }

    static boolean withinBudget(JSONArray today, JSONArray yesterday, List<String> actors, Instant now, Limits limits)
            throws Exception {
        if (today.length() >= limits.global()) return false;
        Instant cooldown = now.minus(Duration.ofMinutes(limits.cooldownMinutes()));
        for (String actor : actors) {
            int used = 0;
            for (int i = 0; i < today.length(); i++) {
                var row = today.getJSONObject(i);
                if (!actors(row).contains(actor)) continue;
                if (Instant.parse(row.getString("requestAtUtc")).isAfter(cooldown)) return false;
                used++;
            }
            if (used >= limits.perActor()) return false;
            for (int i = 0; i < yesterday.length(); i++) {
                var row = yesterday.getJSONObject(i);
                if (actors(row).contains(actor) && Instant.parse(row.getString("requestAtUtc")).isAfter(cooldown))
                    return false;
            }
        }
        return true;
    }

    private static List<String> actors(JSONObject event) throws Exception {
        var values = event.getJSONArray("participantCharacterIds");
        var actors = new ArrayList<String>(values.length());
        for (int i = 0; i < values.length(); i++) actors.add(values.getString(i));
        return actors;
    }

    private AutonomousNarrative() {}
}
