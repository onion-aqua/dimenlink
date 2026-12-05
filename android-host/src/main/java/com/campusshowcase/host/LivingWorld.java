package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class LivingWorld {
    private static final String TIMEZONE = "living_world_timezone";
    private static final String WORLD_SAVE = "living_world_save";
    private static final String VISIBILITY = "living_world_visibility";
    static final String DEFAULT_WORLD = "campus";
    static final String OFFSCREEN = "offscreen";
    static final String APPOINTMENT_ENABLED = "appointmentSystemEnabled";
    static final String APPOINTMENT_PROPOSAL_ENABLED = "appointmentProposalEnabled";
    static final String MULTI_APPOINTMENT_ENABLED = "multiAppointmentEnabled";
    private static final String DEFAULT_ZONE = "Asia/Tokyo";
    private static final long RESERVATION_SECONDS = 1800;
    private final SharedPreferences preferences;
    private final Context context;
    private final PhoneStore store;
    private final Schedules schedules;
    private final List<WorldScenes.Group> worldScenes;
    private final Map<String, SceneCapability> scenes;
    private final Map<String, String> aliases = new HashMap<>();
    private static final Map<String, Reservation> reservations = new java.util.concurrent.ConcurrentHashMap<>();
    private final WorldRegistry registry;

    record SceneCapability(String sceneId, String displayName, String worldMapNodeId,
                           String runtimeSceneType, String backgroundAssetId, List<String> supportedActivities,
                           List<String> supportedTimePeriods, List<String> actorSpawnPoints,
                           int maxVerifiedActors, boolean supportsExploration, boolean supportsEncounter,
                           String assetStatus) {}

    record Presence(String characterId, String sceneId, String activity, String availability, String interruptibility,
                    String outfitId, Instant startedAt, Instant endsAt, boolean presentationAvailable,
                    boolean reserved, String timezone, int scheduleVersion, int priority) {
        String presenceStatus() { return OFFSCREEN.equals(sceneId) ? OFFSCREEN : "present"; }
        boolean canTalk() { return !reserved && presentationAvailable && !"unavailable".equals(availability); }
    }

    record CallSetting(String place, String time, String backgroundId) {}

    record Placement(String sceneId, int weight) {}
    record Slot(LifeSchedule.Rule time, String availability, String interruptibility,
                int minDurationMinutes, int priority, List<Placement> locations) {}
    record CharacterPlan(String id, String outfit, int version, List<Slot> slots) {}
    record Schedules(String seed, List<CharacterPlan> characters) {}
    private record Candidate(CharacterPlan character, Slot slot, LifeSchedule.Occurrence occurrence) {}
    private record Reservation(String owner, Presence position, Instant started, Instant expires) {}

    private final CharacterContentManifest content;

    LivingWorld(Context context) {
        this(context, new PhoneStore(context));
    }

    LivingWorld(Context context, PhoneStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
        preferences = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        registry = new WorldRegistry(context, store);
        try {
            registry.initialize(configuredWorldSaveId(preferences), legacyZone());
        } catch (Exception error) {
            Log.e("LivingWorld", "Unable to read the world registry", error);
        }
        content = CharacterContentManifest.load(context);
        Schedules configured;
        Map<String, SceneCapability> capabilities;
        try {
            configured = schedules(readAsset(context, "world-schedules-v1.json"));
            capabilities = scenes(readAsset(context, "world-scene-capabilities-v1.json"), aliases);
        } catch (Exception error) {
            Log.e("LivingWorld", "Unable to load world schedule and scene assets", error);
            configured = new Schedules("campus-default", List.of());
            capabilities = new LinkedHashMap<>();
        }
        worldScenes = WorldScenes.read(context);
        for (var group : worldScenes) {
            String id = group.id();
            String canonical = aliases.getOrDefault(id, id);
            capabilities.putIfAbsent(canonical, new SceneCapability(canonical, group.defaultScene().title(), id,
                    "indexed_scene", "", List.of(), List.of(), List.of(), 0, false, false, "indexed"));
            for (var variant : group.variants()) aliases.putIfAbsent(variant.id(), canonical);
        }
        schedules = new Schedules(configured.seed(), configured.characters().stream()
                .filter(actor -> content.supports(actor.id(), "autonomousLife")).collect(Collectors.toList()));
        scenes = capabilities;
    }

    boolean permitsEncounter(String actor, String sceneId, boolean group) {
        return content.permitsEncounter(actor, sceneId, group);
    }

    boolean supportsCharacter(String actor, String capability) { return content.supports(actor, capability); }

    boolean permitsNarrative(String actor, String template) { return content.permitsNarrative(actor, template); }

    static JSONObject readAsset(Context context, String name) throws IOException, JSONException {
        try (var reader = new InputStreamReader(context.getAssets().open(name), StandardCharsets.UTF_8)) {
            var json = new StringBuilder();
            char[] buffer = new char[4096];
            for (int count; (count = reader.read(buffer)) != -1; ) json.append(buffer, 0, count);
            return new JSONObject(json.toString());
        }
    }

    String worldSaveId() { return worldSaveId(preferences); }
    static String worldSaveId(SharedPreferences preferences) {
        String configured = configuredWorldSaveId(preferences);
        return worldSaveId(configured, WorldClock.testTime(configured));
    }

    static String worldSaveId(String configured, Instant fixedTime) {
        return fixedTime == null ? configured : configured + ".debug";
    }

    private static String configuredWorldSaveId(SharedPreferences preferences) {
        return preferences.getString(WORLD_SAVE, DEFAULT_WORLD);
    }

    Instant now() {
        return now(configuredWorldSaveId(preferences));
    }
    Instant now(String worldId) {
        String id = clockWorld(worldId);
        return WorldClock.now(context, id, WorldRegistry.mapping(id, legacyZone()), Instant.now());
    }
    private ZoneId legacyZone() { return ZoneId.of(preferences.getString(TIMEZONE, DEFAULT_ZONE)); }
    ZoneId timezone() { return timezone(configuredWorldSaveId(preferences)); }
    ZoneId timezone(String worldId) { return WorldRegistry.mapping(clockWorld(worldId), legacyZone()).zone(); }
    void loadClock(String worldId) throws Exception { registry.initialize(clockWorld(worldId), legacyZone()); }
    private static String clockWorld(String worldId) {
        return worldId.endsWith(".debug") ? worldId.substring(0, worldId.length() - ".debug".length()) : worldId;
    }
    boolean appointmentEnabled() { return preferences.getBoolean(APPOINTMENT_ENABLED, true); }
    boolean appointmentProposalEnabled() { return appointmentEnabled() && preferences.getBoolean(APPOINTMENT_PROPOSAL_ENABLED, true); }
    boolean multiAppointmentEnabled() { return preferences.getBoolean(MULTI_APPOINTMENT_ENABLED, true); }
    Schedules simulationSchedules() { return schedules; }
    Map<String, SceneCapability> simulationScenes() { return scenes; }

    boolean canInheritAppointment(WorldAppointments.Appointment booking, ZoneId checkpointZone) {
        boolean group = booking.participants().size() > 1;
        for (String actor : booking.participants()) {
            if (!permitsEncounter(actor, booking.scene(), group)) return false;
            if (!appointmentTimeAvailable(actor, booking.start(), booking.end(), checkpointZone, true)) return false;
        }
        return true;
    }

    List<WorldSimulationRules.Block> simulationBlocks(Instant from, Instant to) throws Exception {
        var result = new ArrayList<WorldSimulationRules.Block>();
        String world = worldSaveId();
        if (appointmentEnabled()) for (var appointment : WorldAppointments.list(store, world)) {
            if (appointment.status() != WorldAppointments.Status.confirmed
                    && appointment.status() != WorldAppointments.Status.completed
                    && appointment.status() != WorldAppointments.Status.missed) continue;
            if (!from.isBefore(appointment.end()) || appointment.start().isAfter(to)) continue;
            JSONObject branch = store.get("branch", appointment.branchId());
            if (branch == null || !"active".equals(branch.optString("status"))) continue;
            String preferred = CharacterLife.preferredRoom(preferences, appointment.character());
            if (!preferred.isEmpty() && !preferred.equals(appointment.branchId())
                    && appointment.status() == WorldAppointments.Status.confirmed) continue;
            result.add(new WorldSimulationRules.Block(appointment.participants(), appointment.scene(),
                    appointment.start(), appointment.end()));
        }
        reservations.forEach((key, row) -> {
            if (key.startsWith(world + "/") && from.isBefore(row.expires) && !row.started.isAfter(to)) {
                var position = row.position;
                result.add(new WorldSimulationRules.Block(List.of(position.characterId()), position.sceneId(), row.started, row.expires));
            }
        });
        return result;
    }
    ZonedDateTime localTime() { return now().atZone(timezone()); }

    void setTimezone(ZoneId zone) {
        String id = configuredWorldSaveId(preferences);
        try {
            if (registry.find(id) != null) registry.setZone(id, zone);
            if (id.equals(DEFAULT_WORLD)) preferences.edit().putString(TIMEZONE, zone.getId()).apply();
        } catch (Exception error) {
            Log.e("LivingWorld", "Unable to save the world timezone", error);
        }
    }
    void setDebugTime(Instant fixedTime) {
        if (!BuildConfig.DEBUG) return;
        String source = configuredWorldSaveId(preferences);
        if (fixedTime != null && appointmentEnabled()) {
            try { WorldAppointments.seedTestAppointments(store, this, source, worldSaveId(source, fixedTime), fixedTime); }
            catch (Exception error) { Log.w("LivingWorld", "Unable to copy appointments into the test world", error); }
        }
        WorldClock.setTestTime(source, fixedTime);
    }
    String visibility() { return preferences.getString(VISIBILITY, "presence_hint"); }
    void setVisibility(String value) { preferences.edit().putString(VISIBILITY, value).apply(); }

    Instant nextBoundary() {
        if (worldSaveId().endsWith(".debug")) return null;
        Instant now = now();
        ZoneId zone = timezone();
        LocalDate today = now.atZone(zone).toLocalDate();
        Instant next = today.plusDays(1).atStartOfDay(zone).toInstant();
        for (var character : schedules.characters()) for (var slot : character.slots()) {
            for (var date : List.of(today.minusDays(1), today)) {
                if (!slot.time().matches(date)) continue;
                var occurrence = slot.time().on(character.id(), date, zone);
                for (var time : List.of(occurrence.starts().toInstant(), occurrence.ends().toInstant())) {
                    if (time.isAfter(now) && time.isBefore(next)) next = time;
                }
            }
        }
        for (var appointment : appointments()) {
            if (appointment.status() != WorldAppointments.Status.confirmed) continue;
            for (Instant boundary : List.of(appointment.start(), appointment.end()))
                if (boundary.isAfter(now) && boundary.isBefore(next)) next = boundary;
        }
        return next;
    }
    String timePeriod() {
        return timePeriod(localTime());
    }

    private static String timePeriod(ZonedDateTime localTime) {
        int hour = localTime.getHour();
        if (hour < 6 || hour >= 19) return "night";
        if (hour < 10) return "morning";
        if (hour < 16) return "noon";
        return "evening";
    }

    SceneCapability scene(String id) { return scenes.get(aliases.getOrDefault(id, id)); }

    CallSetting callSetting(String character, String worldId) {
        Instant at = now(worldId);
        ZoneId zone = timezone(worldId);
        String time = timePeriod(at.atZone(zone));
        Presence presence = worldState(worldId, at, zone, false).get(character);
        String place = presence == null ? OFFSCREEN : presence.sceneId();
        String background = callBackground(place, time);
        if (background.isEmpty())
            background = callBackground("night".equals(time) ? "dormitory" : "common_area", time);
        return new CallSetting(place, time, background);
    }

    private String callBackground(String place, String time) {
        var capability = scene(place);
        if (capability == null) return "";
        var variants = worldScenes.stream().flatMap(group -> group.variants().stream())
                .filter(variant -> capability.equals(scene(variant.id()))).collect(Collectors.toList());
        String background = WorldScenes.closestBackground(context, variants, time);
        if (!background.isEmpty()) return background;
        return WorldScenes.registeredBackground(context, capability.backgroundAssetId());
    }

    JSONArray activeSimulationActivities(String sceneId) {
        return activeSimulationActivities(sceneId, null);
    }

    JSONArray activeSimulationActivities(String sceneId, ZonedDateTime at) {
        if (!WorldSimulationEngine.enabled(preferences) || !preferences.getBoolean(WorldSimulationEngine.TIMELINE, true)
                || "hidden".equals(visibility())) return new JSONArray();
        try {
            return WorldSimulationEngine.readActive(store, worldSaveId(), sceneId, at == null ? now() : at.toInstant());
        } catch (Exception error) {
            Log.w("LivingWorld", "Unable to load active activities", error);
            return new JSONArray();
        }
    }

    JSONArray recentSimulationActivities(String actor) {
        if (!preferences.getBoolean(WorldSimulationEngine.TIMELINE, true) || "hidden".equals(visibility()))
            return new JSONArray();
        try {
            return WorldSimulationEngine.readTimeline(store, worldSaveId(), actor, 40);
        } catch (Exception error) {
            Log.w("LivingWorld", "Unable to load activity history", error);
            return new JSONArray();
        }
    }

    List<SceneCapability> appointmentScenes() {
        if (!appointmentEnabled()) return List.of();
        return scenes.values().stream().filter(scene -> scene.supportsEncounter() && scene.maxVerifiedActors() > 0)
                .sorted(Comparator.comparing(SceneCapability::sceneId)).collect(Collectors.toList());
    }

    boolean appointmentTimeAvailable(String character, Instant start, Instant end) {
        return appointmentTimeAvailable(character, start, end, timezone());
    }

    boolean appointmentTimeAvailable(String character, Instant start, Instant end, ZoneId zone) {
        return appointmentTimeAvailable(character, start, end, zone, false);
    }

    private boolean appointmentTimeAvailable(String character, Instant start, Instant end, ZoneId zone, boolean inherited) {
        for (CharacterPlan plan : schedules.characters()) {
            if (!plan.id().equals(character) || plan.outfit().isBlank()) continue;
            for (LocalDate day = start.atZone(zone).toLocalDate().minusDays(1);
                 !day.isAfter(end.atZone(zone).toLocalDate()); day = day.plusDays(1)) {
                for (Slot slot : plan.slots()) {
                    boolean protectedActivity = "low".equals(slot.interruptibility())
                            || slot.availability().equals("unavailable") && (inherited || slot.priority() >= 80)
                            || inherited && slot.priority() >= 80 && "none".equals(slot.interruptibility());
                    if (!protectedActivity || !slot.time().matches(day)) continue;
                    var occurrence = slot.time().on(character, day, zone);
                    if (occurrence.starts().toInstant().isBefore(end) && start.isBefore(occurrence.ends().toInstant())) return false;
                }
            }
            return true;
        }
        return false;
    }

    List<Presence> charactersInScene(String id) {
        return charactersInScene(id, null);
    }

    List<Presence> charactersInScene(String id, ZonedDateTime at) {
        SceneCapability scene = scene(id);
        String canonical = scene == null ? id : scene.sceneId();
        return populationAt(at).values().stream().filter(row -> row.sceneId().equals(canonical))
                .sorted(Comparator.comparing(row -> !"appointment".equals(row.activity()))).collect(Collectors.toList());
    }

    Presence character(String id) { return refreshWorldState().get(id); }

    Presence recentFinishedActivity(String id, Instant at) {
        var zone = timezone();
        var day = at.atZone(zone).toLocalDate();
        Instant latestEnd = at.minus(WorldEvents.TRANSITION_WINDOW);
        boolean found = false;
        for (var plan : schedules.characters()) {
            if (!plan.id().equals(id)) continue;
            for (var slot : plan.slots()) for (var date : List.of(day.minusDays(1), day)) {
                if (!slot.time().matches(date)) continue;
                var occurrence = slot.time().on(id, date, zone);
                Instant end = occurrence.ends().toInstant();
                if (end.isAfter(latestEnd) && !end.isAfter(at)) {
                    latestEnd = end;
                    found = true;
                }
            }
        }
        if (!found) return null;
        var previous = plan(schedules, scenes, configuredWorldSaveId(preferences), zone, latestEnd.minusNanos(1),
                Map.of()).get(id);
        return previous != null && latestEnd.equals(previous.endsAt()) ? previous : null;
    }

    synchronized boolean reserve(List<Presence> cast, String encounterId, ZonedDateTime at) {
        if (cast.isEmpty()) return false;
        var roster = populationAt(at);
        for (Presence member : cast) {
            Presence current = roster.get(member.characterId());
            if (current == null || !current.canTalk() || !current.sceneId().equals(member.sceneId())
                    || !current.outfitId().equals(member.outfitId())) return false;
        }
        if (at != null) return true;
        Instant started = now(), expires = Instant.now().plusSeconds(RESERVATION_SECONDS);
        for (Presence member : cast)
            reservations.put(reservationKey(member.characterId()),
                    new Reservation(encounterId, roster.get(member.characterId()), started, expires));
        return true;
    }

    synchronized void release(String characterId, String encounterId) {
        String key = reservationKey(characterId);
        var reservation = reservations.get(key);
        if (reservation != null && reservation.owner().equals(encounterId)) reservations.remove(key, reservation);
    }

    private String reservationKey(String character) { return worldSaveId() + "/" + character; }

    synchronized Map<String, Presence> refreshWorldState() {
        String worldId = worldSaveId();
        return worldState(worldId, now(worldId), timezone(worldId), true);
    }

    Map<String, Presence> populationAt(ZonedDateTime at) {
        return at == null ? refreshWorldState() : worldState(worldSaveId(), at.toInstant(), at.getZone(), false);
    }

    private Map<String, Presence> worldState(String worldId, Instant at, ZoneId zone, boolean persist) {
        Instant realTime = Instant.now();
        String world = clockWorld(worldId);
        boolean debugging = worldId.endsWith(".debug");
        var pinned = new HashMap<String, Presence>();
        var ordinaryPins = new HashMap<String, Presence>();
        var active = activeSlots(schedules, zone, at);
        if (persist) reservations.values().removeIf(lock -> !realTime.isBefore(lock.expires()));
        for (CharacterPlan schedule : schedules.characters()) {
            String character = schedule.id();
            Reservation lock = reservations.get(worldId + "/" + character);
            if (lock != null && !at.isBefore(lock.started()) && realTime.isBefore(lock.expires())) {
                Presence prior = lock.position();
                pinned.put(character, new Presence(character, prior.sceneId(), "in_story", "unavailable", "none",
                        prior.outfitId(), prior.startedAt(), prior.endsAt(), prior.presentationAvailable(), true, prior.timezone(),
                        prior.scheduleVersion(), prior.priority()));
            } else if (!debugging) {
                Presence prior = readPin(world, character);
                if (prior == null || !stablePlacement(prior, at, zone)) continue;
                var planned = active.stream().filter(row -> row.character().id().equals(character)).findFirst().orElse(null);
                if (prior.scheduleVersion() != schedule.version() || planned == null || planned.slot().priority() <= prior.priority())
                    ordinaryPins.put(character, prior);
            }
        }
        for (var appointment : appointments(worldId, at)) {
            if (!appointment.active(at) || appointment.participants().stream().anyMatch(pinned::containsKey)) continue;
            var scene = scene(appointment.scene());
            if (scene == null || appointment.participants().size() + occupied(scene.sceneId(), pinned)
                    > scene.maxVerifiedActors()) continue;
            var actors = schedules.characters().stream().filter(plan -> appointment.participants().contains(plan.id())
                    && !plan.outfit().isBlank()).collect(Collectors.toList());
            if (actors.size() != appointment.participants().size()) continue;
            for (var actor : actors) pinned.put(actor.id(), new Presence(actor.id(), scene.sceneId(), "appointment",
                    "available", "high", actor.outfit(), appointment.start(), appointment.end(), scene.supportsEncounter(),
                    false, zone.getId(), actor.version(), 90));
        }
        for (CharacterPlan plan : schedules.characters()) {
            Presence pin = ordinaryPins.get(plan.id());
            if (pin != null && !pinned.containsKey(plan.id()) && hasCapacity(pin.sceneId(), pinned, scenes)) pinned.put(plan.id(), pin);
        }
        var result = plan(schedules, scenes, world, zone, at, pinned, active);
        if (persist && !debugging) {
            for (Presence row : result.values()) {
                if (!row.reserved() && !pinned.containsKey(row.characterId()) && stablePlacement(row, at, zone))
                    preferences.edit().putString(pinKey(world, row.characterId()), pin(row)).apply();
            }
        }
        return result;
    }

    private List<WorldAppointments.Appointment> appointments() {
        String worldId = worldSaveId();
        return appointments(worldId, now(worldId));
    }

    boolean appointmentPresent(WorldAppointments.Appointment appointment, Instant at) {
        if (!appointment.active(at)) return false;
        var roster = worldState(appointment.worldId(), at, timezone(appointment.worldId()), false);
        return appointment.participants().stream().allMatch(actor -> {
            var position = roster.get(actor);
            return position != null && position.canTalk() && "appointment".equals(position.activity())
                    && appointment.scene().equals(position.sceneId()) && appointment.start().equals(position.startedAt())
                    && appointment.end().equals(position.endsAt())
                    && permitsEncounter(actor, appointment.scene(), false);
        });
    }

    boolean appointmentOnActiveRoute(WorldAppointments.Appointment appointment) throws Exception {
        String routeWorld = appointment.worldId();
        JSONObject branch = store.inWorld(routeWorld, () -> store.get("branch", appointment.branchId()));
        if (branch == null && routeWorld.endsWith(".debug")) {
            routeWorld = clockWorld(routeWorld);
            branch = store.inWorld(routeWorld, () -> store.get("branch", appointment.branchId()));
        }
        String preferred = CharacterLife.preferredRoom(preferences, appointment.character(), routeWorld);
        if (!preferred.isEmpty() && !preferred.equals(appointment.branchId())) return false;
        return branch != null && "active".equals(branch.optString("status"));
    }

    List<WorldAppointments.Appointment> activeAppointmentsAt(String scene, Instant at) {
        return appointments(worldSaveId(), at).stream().filter(booking -> booking.scene().equals(scene)
                && booking.active(at) && booking.playerArrivedAt() == null).collect(Collectors.toList());
    }

    private List<WorldAppointments.Appointment> appointments(String worldId, Instant at) {
        if (!appointmentEnabled()) return List.of();
        try {
            var result = new ArrayList<WorldAppointments.Appointment>();
            var occupiedBranches = new java.util.HashSet<String>();
            for (var appointment : WorldAppointments.list(store, worldId)) {
                if (appointment.status() != WorldAppointments.Status.confirmed || !at.isBefore(appointment.end())) continue;
                if (appointmentOnActiveRoute(appointment)
                        && (multiAppointmentEnabled() || occupiedBranches.add(appointment.branchId()))) result.add(appointment);
            }
            return result;
        } catch (Exception error) {
            Log.w("LivingWorld", "Unable to read appointments", error);
            return List.of();
        }
    }

    int confirmedAppointmentsAt(String scene) {
        return (int) appointments().stream().filter(item -> scene.equals(item.scene())).count();
    }

    Map<String, Integer> confirmedAppointmentsByScene(ZonedDateTime at) {
        var counts = new HashMap<String, Integer>();
        var records = at == null ? appointments() : appointments(worldSaveId(), at.toInstant());
        for (var appointment : records) counts.merge(appointment.scene(), 1, Integer::sum);
        return counts;
    }

    private static boolean hasCapacity(String scene, Map<String, Presence> occupied, Map<String, SceneCapability> capabilities) {
        var capability = capabilities.get(scene);
        return capability == null || capability.maxVerifiedActors() == 0
                || occupied(scene, occupied) < capability.maxVerifiedActors();
    }

    private static long occupied(String scene, Map<String, Presence> positions) {
        return positions.values().stream().filter(actor -> actor.sceneId().equals(scene)).count();
    }

    static boolean pinActive(Presence row, Instant at, ZoneId zone) {
        return zone.getId().equals(row.timezone()) && !at.isBefore(row.startedAt()) && at.isBefore(row.endsAt());
    }

    static boolean stablePlacement(Presence row, Instant at, ZoneId zone) {
        return !OFFSCREEN.equals(row.sceneId()) && pinActive(row, at, zone);
    }

    private static String pinKey(String world, String character) { return "living_world_pin:" + world + ":" + character; }

    static String pin(Presence row) {
        try {
            return new JSONObject().put("scene", row.sceneId()).put("activity", row.activity())
                    .put("availability", row.availability()).put("interruptibility", row.interruptibility())
                    .put("outfit", row.outfitId()).put("start", row.startedAt().toString())
                    .put("end", row.endsAt().toString()).put("zone", row.timezone())
                    .put("presentation", row.presentationAvailable()).put("version", row.scheduleVersion())
                    .put("priority", row.priority()).toString();
        } catch (JSONException error) { throw new IllegalStateException(error); }
    }

    private Presence readPin(String world, String character) {
        String json = preferences.getString(pinKey(world, character), "");
        if (json.isEmpty()) return null;
        try { return pinFrom(character, json); }
        catch (JSONException error) { return null; }
    }

    static Presence pinFrom(String character, String json) throws JSONException {
        JSONObject row = new JSONObject(json);
        return new Presence(character, row.getString("scene"), row.getString("activity"), row.getString("availability"),
                row.getString("interruptibility"), row.getString("outfit"), Instant.parse(row.getString("start")),
                Instant.parse(row.getString("end")), row.getBoolean("presentation"), false, row.getString("zone"),
                row.getInt("version"), row.getInt("priority"));
    }

    static Map<String, Presence> plan(Schedules schedules, Map<String, SceneCapability> scenes, String world,
                                     ZoneId zone, Instant at, Map<String, Presence> pinned) {
        return plan(schedules, scenes, world, zone, at, pinned, activeSlots(schedules, zone, at));
    }

    private static List<Candidate> activeSlots(Schedules schedules, ZoneId zone, Instant at) {
        var candidates = new ArrayList<Candidate>();
        LocalDate today = at.atZone(zone).toLocalDate();
        for (var character : schedules.characters()) {
            for (var slot : character.slots()) for (var date : List.of(today.minusDays(1), today)) {
                if (!slot.time().matches(date)) continue;
                var occurrence = slot.time().on(character.id(), date, zone);
                if (occurrence.contains(at)) candidates.add(new Candidate(character, slot, occurrence));
            }
        }
        candidates.sort(Comparator.comparingInt((Candidate row) -> row.slot().priority()).reversed()
                .thenComparing(row -> row.occurrence().starts())
                .thenComparing(row -> row.character().id()).thenComparing(row -> row.slot().time().id()));
        return candidates;
    }

    private static Map<String, Presence> plan(Schedules schedules, Map<String, SceneCapability> scenes, String world,
                                              ZoneId zone, Instant at, Map<String, Presence> pinned, List<Candidate> candidates) {
        var result = new LinkedHashMap<String, Presence>();
        result.putAll(pinned);
        var occupied = new HashMap<String, Integer>();
        for (Presence row : pinned.values()) occupied.merge(row.sceneId(), 1, Integer::sum);
        for (Candidate row : candidates) {
            String character = row.character().id();
            if (result.containsKey(character)) continue;
            var choices = row.slot().locations().stream().filter(choice -> {
                var capability = scenes.get(choice.sceneId());
                return capability == null || capability.maxVerifiedActors() == 0
                        || occupied.getOrDefault(choice.sceneId(), 0) < capability.maxVerifiedActors();
            }).collect(Collectors.toList());
            String location = pick(choices, world, character, row.occurrence().date().toString(), row.slot().time().id(),
                    Integer.toString(row.character().version()), schedules.seed());
            var scene = scenes.get(location);
            occupied.merge(location, 1, Integer::sum);
            result.put(character, new Presence(character, location, row.slot().time().activity(), row.slot().availability(),
                    row.slot().interruptibility(), row.character().outfit(), row.occurrence().starts().toInstant(),
                    row.occurrence().ends().toInstant(), scene != null && scene.supportsEncounter()
                    && scene.supportedActivities().contains(row.slot().time().activity()) && !row.character().outfit().isBlank(),
                    false, zone.getId(), row.character().version(), row.slot().priority()));
        }
        for (var character : schedules.characters()) result.putIfAbsent(character.id(), new Presence(character.id(),
                OFFSCREEN, "unavailable", "unavailable", "none", character.outfit(), at, at, false, false, zone.getId(),
                character.version(), 0));
        return result;
    }

    static String pick(List<Placement> choices, String... key) {
        int total = choices.stream().mapToInt(Placement::weight).sum();
        if (total <= 0) return OFFSCREEN;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.join("\n", key).getBytes(StandardCharsets.UTF_8));
            long value = ByteBuffer.wrap(digest).getLong();
            long point = Long.remainderUnsigned(value, total);
            for (Placement place : choices) {
                point -= place.weight();
                if (point < 0) return place.sceneId();
            }
            throw new IllegalStateException("World location weights are inconsistent");
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    static Schedules schedules(JSONObject json) throws Exception {
        var characters = new ArrayList<CharacterPlan>();
        JSONArray entries = json.getJSONArray("characters");
        for (int i = 0; i < entries.length(); i++) {
            JSONObject character = entries.getJSONObject(i);
            var slots = new ArrayList<Slot>();
            JSONArray rules = character.getJSONArray("slots");
            for (int j = 0; j < rules.length(); j++) {
                JSONObject rule = rules.getJSONObject(j);
                var locations = new ArrayList<Placement>();
                JSONObject weights = rule.getJSONObject("locations");
                var sceneIds = new java.util.TreeSet<String>();
                weights.keys().forEachRemaining(sceneIds::add);
                for (String scene : sceneIds) {
                    if (weights.getInt(scene) > 0) locations.add(new Placement(scene, weights.getInt(scene)));
                }
                String repeat = rule.getString("repeat");
                var weekdays = new ArrayList<Integer>();
                JSONArray days = rule.optJSONArray("days");
                for (int d = 0; days != null && d < days.length(); d++) weekdays.add(days.getInt(d));
                var time = new LifeSchedule.Rule(rule.getString("id"), LifeSchedule.Repeat.valueOf(repeat),
                        List.copyOf(weekdays), repeat.equals("YEARLY") ? MonthDay.parse("--" + rule.getString("date")) : null,
                        repeat.equals("ONCE") ? LocalDate.parse(rule.getString("date")) : null,
                        java.time.LocalTime.parse(rule.getString("start")), java.time.LocalTime.parse(rule.getString("end")),
                        rule.getString("activity"), !"unavailable".equals(rule.getString("availability")), 1,
                        rule.getString("source"), rule.getString("evidence"), 1);
                int minimum = rule.optInt("minDurationMinutes", 0);
                long window = java.time.Duration.between(time.start(), time.end()).toMinutes();
                if (window <= 0) window += 1440;
                if (minimum > window) throw new IllegalArgumentException("World slot is shorter than its minimum duration");
                slots.add(new Slot(time, rule.getString("availability"), rule.optString("interruptibility", "none"),
                        minimum, rule.optInt("priority", 0), List.copyOf(locations)));
            }
            characters.add(new CharacterPlan(character.getString("characterId"), character.getString("outfitId"),
                    character.getInt("scheduleVersion"), List.copyOf(slots)));
        }
        return new Schedules(json.getString("worldSeed"), List.copyOf(characters));
    }

    static Map<String, SceneCapability> scenes(JSONObject json, Map<String, String> aliases) throws JSONException {
        var result = new LinkedHashMap<String, SceneCapability>();
        JSONArray rows = json.getJSONArray("scenes");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String id = row.getString("sceneId"), mapId = row.optString("worldMapNodeId", id);
            result.put(id, new SceneCapability(id, row.getString("displayName"), mapId, row.getString("runtimeSceneType"),
                    row.optString("backgroundAssetId"), strings(row, "supportedActivities"), strings(row, "supportedTimePeriods"),
                    strings(row, "actorSpawnPoints"), row.optInt("maxVerifiedActors"), row.optBoolean("supportsExploration"),
                    row.optBoolean("supportsEncounter"), row.getString("assetStatus")));
            aliases.put(mapId, id);
            for (String alias : strings(row, "aliases")) aliases.put(alias, id);
        }
        return result;
    }

    private static List<String> strings(JSONObject row, String key) throws JSONException {
        JSONArray values = row.optJSONArray(key);
        if (values == null) return List.of();
        var result = new ArrayList<String>();
        for (int i = 0; i < values.length(); i++) result.add(values.getString(i));
        return List.copyOf(result);
    }
}
