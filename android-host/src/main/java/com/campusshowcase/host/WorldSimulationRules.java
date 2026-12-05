package com.campusshowcase.host;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;

final class WorldSimulationRules {
    record SocialRule(String type, List<String> first, List<String> second, String sceneActivity,
                      Duration duration, Duration cooldown, int chance, boolean allowConditional) {}
    record Config(int version, Duration offlineDetail, int dailyLimit, Map<String, String> activityTypes,
                  Map<String, Integer> tendencies, List<SocialRule> social) {
        Config withDailyLimit(int limit) {
            return new Config(version, offlineDetail, limit, activityTypes, tendencies, social);
        }
        static Config read(JSONObject json) throws Exception {
            var types = new HashMap<String, String>();
            var typeRows = json.getJSONObject("activityTypes");
            for (var keys = typeRows.keys(); keys.hasNext();) {
                String key = keys.next();
                types.put(key, typeRows.getString(key));
            }
            var tendencies = new HashMap<String, Integer>();
            var tendencyRows = json.getJSONObject("socialTendencies");
            for (var keys = tendencyRows.keys(); keys.hasNext();) {
                String key = keys.next();
                tendencies.put(key, tendencyRows.getInt(key));
            }
            var rules = new ArrayList<SocialRule>();
            var social = json.getJSONArray("socialRules");
            for (int index = 0; index < social.length(); index++) {
                var row = social.getJSONObject(index);
                rules.add(new SocialRule(row.getString("type"), strings(row.getJSONArray("first")),
                        strings(row.getJSONArray("second")), row.getString("sceneActivity"),
                        Duration.ofMinutes(row.getInt("minutes")), Duration.ofMinutes(row.getInt("cooldownMinutes")),
                        row.getInt("chancePercent"), row.getBoolean("allowConditional")));
            }
            return new Config(json.getInt("version"), Duration.ofHours(json.getInt("offlineDetailHours")),
                    json.getInt("socialDailyLimit"), types, tendencies, rules);
        }
    }

    record Block(List<String> actors, String scene, Instant start, Instant end) {
        boolean overlaps(String actor, Instant from, Instant until) {
            return actors.contains(actor) && from.isBefore(end) && start.isBefore(until);
        }
    }

    record Event(String id, String type, List<String> actors, String scene, Instant start, Instant end,
                 String sourceId, String helper) {
        boolean social() { return actors.size() > 1; }
        JSONObject json(String world, int version, String status) throws Exception {
            var presence = new JSONArray();
            for (String actor : actors) presence.put(PhoneClient.object("characterId", actor,
                    "startAtUtc", start.toString(), "endAtUtc", end.toString()));
            return PhoneClient.object("eventId", id, "worldId", world, "activityType", type, "sceneId", scene,
                    "startAtUtc", start.toString(), "endAtUtc", end.toString(),
                    "participantCharacterIds", new JSONArray(actors), "presence", presence,
                    "source", "SIMULATED_EVENT", "status", status, "playerParticipated", false,
                    "visibility", "PARTICIPANTS", "playerVisibility", publiclyObservable() ? "PUBLIC" : "PARTICIPANTS",
                    "ruleVersion", version, "scheduleSourceId", sourceId,
                    "helperCharacterId", helper, "generationMode", "RULE_ONLY");
        }
        private boolean publiclyObservable() {
            if (LivingWorld.OFFSCREEN.equals(scene)) return false;
            return switch (type) {
                case "study", "training", "joint_training", "meal", "shared_meal" -> true;
                default -> false;
            };
        }
        static Event read(JSONObject row) throws Exception {
            return new Event(row.getString("eventId"), row.getString("activityType"),
                    strings(row.getJSONArray("participantCharacterIds")), row.getString("sceneId"),
                    Instant.parse(row.getString("startAtUtc")), Instant.parse(row.getString("endAtUtc")),
                    row.getString("scheduleSourceId"), row.optString("helperCharacterId"));
        }
    }

    record Plan(List<Event> completed, List<Event> active, int conflicts, int socialCandidates) {}
    private record Scheduled(String actor, String type, String availability, String interruptibility, int version,
                             LifeSchedule.Occurrence occurrence) {}
    private record Placed(Scheduled slot, String scene, Instant start, Instant end) {}

    static Plan plan(Config config, LivingWorld.Schedules schedules, Map<String, LivingWorld.SceneCapability> scenes,
                     String world, ZoneId zone, Instant from, Instant now, boolean routine, boolean social,
                     List<Block> blocks, List<Event> recentSocial) {
        var boundaries = new TreeSet<Instant>();
        var slots = new ArrayList<Scheduled>();
        var first = from.atZone(zone).toLocalDate().minusDays(1);
        var last = now.atZone(zone).toLocalDate().plusDays(1);
        for (var actor : schedules.characters()) for (var slot : actor.slots()) {
            var time = slot.time();
            String type = config.activityTypes.getOrDefault(time.id(), config.activityTypes.get(time.activity()));
            for (var day = first; !day.isAfter(last); day = day.plusDays(1)) {
                if (!time.matches(day)) continue;
                var occurrence = time.on(actor.id(), day, zone);
                boundaries.add(occurrence.starts().toInstant());
                boundaries.add(occurrence.ends().toInstant());
                if (type != null && occurrence.ends().toInstant().isAfter(from) && !occurrence.starts().toInstant().isAfter(now))
                    slots.add(new Scheduled(actor.id(), type, slot.availability(), slot.interruptibility(), actor.version(), occurrence));
            }
        }
        var positions = new HashMap<Instant, Map<String, LivingWorld.Presence>>();
        for (var block : blocks) {
            boundaries.add(block.start());
            boundaries.add(block.end());
        }
        var placed = new ArrayList<Placed>();
        int conflicts = 0;
        for (Scheduled slot : slots) {
            Instant start = slot.occurrence.starts().toInstant(), end = slot.occurrence.ends().toInstant();
            if (!end.isAfter(start) || blocks.stream().anyMatch(block -> block.overlaps(slot.actor, start, end))) {
                conflicts++;
                continue;
            }
            String location = null;
            boolean accepted = true;
            for (Instant boundary : boundaries.subSet(start, true, end, false)) {
                var roster = positions.computeIfAbsent(boundary,
                        at -> LivingWorld.plan(schedules, scenes, world, zone, at, pinned(blocks, zone, at)));
                var actual = roster.get(slot.actor);
                if (actual == null || !actual.startedAt().equals(start) || !actual.endsAt().equals(end)
                        || !actual.activity().equals(slot.occurrence.rule().activity())
                        || location != null && !location.equals(actual.sceneId())) {
                    accepted = false;
                    break;
                }
                location = actual.sceneId();
            }
            if (accepted && location != null) placed.add(new Placed(slot, location, start, end));
            else conflicts++;
        }
        var events = new ArrayList<Event>();
        if (routine) for (Placed item : placed) {
            String source = item.slot.occurrence.key() + "/s" + item.slot.version;
            events.add(event(config, schedules.seed(), world, zone, item.slot.type, List.of(item.slot.actor),
                    item.scene, item.start, item.end, source, ""));
        }
        var shared = social ? social(config, schedules.seed(), scenes, world, zone, placed, from, now,
                recentSocial, blocks) : new SocialPlan(List.of(), 0);
        events.addAll(shared.events);
        events.sort(Comparator.comparing(Event::end).thenComparing(Event::id));
        return new Plan(events.stream().filter(item -> !item.end.isAfter(now) && item.end.isAfter(from)).collect(Collectors.toList()),
                events.stream().filter(item -> !item.start.isAfter(now) && item.end.isAfter(now)).collect(Collectors.toList()), conflicts,
                shared.candidates);
    }

    private static Map<String, LivingWorld.Presence> pinned(List<Block> blocks, ZoneId zone, Instant at) {
        var positions = new HashMap<String, LivingWorld.Presence>();
        for (var block : blocks) {
            if (at.isBefore(block.start) || !at.isBefore(block.end)) continue;
            for (String actor : block.actors) positions.put(actor, new LivingWorld.Presence(actor, block.scene,
                    "occupied", "unavailable", "none", "", block.start, block.end, false, true, zone.getId(), 0, 100));
        }
        return positions;
    }

    private record SocialPlan(List<Event> events, int candidates) {}

    private static SocialPlan social(Config config, String seed, Map<String, LivingWorld.SceneCapability> scenes,
                                      String world, ZoneId zone, List<Placed> slots, Instant from, Instant now,
                                      List<Event> recent, List<Block> blocks) {
        var byScene = new HashMap<String, List<Placed>>();
        for (Placed slot : slots) {
            var scene = scenes.get(slot.scene);
            if (scene != null && scene.maxVerifiedActors() >= 2 && scene.supportsEncounter())
                byScene.computeIfAbsent(slot.scene, ignored -> new ArrayList<>()).add(slot);
        }
        var proposals = new ArrayList<Event>();
        int candidates = 0;
        for (var group : byScene.values()) {
            group.sort(Comparator.comparing(Placed::start));
            var scene = scenes.get(group.get(0).scene);
            for (int i = 0; i < group.size(); i++) {
                Placed left = group.get(i);
                for (int j = i + 1; j < group.size(); j++) {
                    Placed right = group.get(j);
                    if (!right.start.isBefore(left.end)) break;
                    if (left.slot.actor.equals(right.slot.actor)) continue;
                    candidates++;
                    propose(config, seed, world, zone, left, right, scene, from, now, blocks, proposals);
                }
            }
        }
        proposals.sort(Comparator.comparing(Event::start).thenComparing(Event::id));
        return new SocialPlan(accept(config, seed, zone, recent, proposals), candidates);
    }

    private static void propose(Config config, String seed, String world, ZoneId zone, Placed left, Placed right,
                                LivingWorld.SceneCapability scene, Instant from, Instant now, List<Block> blocks,
                                List<Event> proposals) {
            Instant start = left.start.isAfter(right.start) ? left.start : right.start;
            Instant end = left.end.isBefore(right.end) ? left.end : right.end;
            if (start.isAfter(now) || !end.isAfter(start)) return;
            for (SocialRule rule : config.social) {
                if (!scene.supportedActivities().contains(rule.sceneActivity) || !allowed(left, right, rule)
                        || start.plus(rule.duration).isAfter(end)) continue;
                List<String> actors = List.of(left.slot.actor, right.slot.actor).stream().sorted().collect(Collectors.toList());
                List<String> sourceSlots = List.of(left.slot.occurrence.key() + "/s" + left.slot.version,
                        right.slot.occurrence.key() + "/s" + right.slot.version).stream().sorted().collect(Collectors.toList());
                Instant finishes = start.plus(rule.duration);
                if (!finishes.isAfter(from) || blocks.stream().anyMatch(block -> actors.stream()
                        .anyMatch(actor -> block.overlaps(actor, start, finishes)))) continue;
                String source = String.join("+", sourceSlots);
                String helper = rule.type.equals("help_peer") && actors.contains("trda") ? "trda" : "";
                if (rule.type.equals("help_peer") && helper.isEmpty()) continue;
                proposals.add(event(config, seed, world, zone, rule.type, actors, left.scene, start, finishes, source, helper));
                return;
            }
    }

    private static List<Event> accept(Config config, String seed, ZoneId zone, List<Event> recent,
                                      List<Event> proposals) {
        var accepted = new ArrayList<Event>();
        var seen = new ArrayList<>(recent);
        for (Event proposal : proposals) {
            var rule = config.social.stream().filter(value -> value.type.equals(proposal.type)).findFirst().orElseThrow();
            int tendency = proposal.actors.stream().mapToInt(actor -> config.tendencies.getOrDefault(actor, 0)).sum();
            Instant recentFrom = proposal.start.minus(Duration.ofDays(1));
            long priorShared = seen.stream().filter(earlier -> earlier.actors.equals(proposal.actors)
                    && earlier.end.isAfter(recentFrom) && !earlier.end.isAfter(proposal.start)).count();
            int chance = Math.max(0, Math.min(98, rule.chance + tendency + (int) Math.min(6, priorShared * 2)));
            if (Math.floorMod((seed + "/" + proposal.id).hashCode(), 100) >= chance) continue;
            boolean available = true;
            for (String actor : proposal.actors) {
                int daily = 0;
                for (var earlier : seen) {
                    if (earlier.id.equals(proposal.id) || !earlier.actors.contains(actor)
                            || earlier.start.isAfter(proposal.start)) continue;
                    if (earlier.start.atZone(zone).toLocalDate().equals(proposal.start.atZone(zone).toLocalDate())) daily++;
                    if (earlier.end.isAfter(proposal.start) || earlier.actors.equals(proposal.actors)
                            && earlier.end.plus(rule.cooldown).isAfter(proposal.start)) available = false;
                }
                if (daily >= config.dailyLimit) available = false;
            }
            if (available) {
                accepted.add(proposal);
                seen.add(proposal);
            }
        }
        return accepted;
    }

    private static boolean allowed(Placed left, Placed right, SocialRule rule) {
        boolean sameTraining = rule.type.equals("joint_training") && left.slot.type.equals("training")
                && right.slot.type.equals("training");
        if (!interruptible(left.slot, rule.allowConditional, sameTraining)
                || !interruptible(right.slot, rule.allowConditional, sameTraining)) return false;
        return rule.first.contains(left.slot.type) && rule.second.contains(right.slot.type)
                || rule.first.contains(right.slot.type) && rule.second.contains(left.slot.type);
    }

    private static boolean interruptible(Scheduled slot, boolean conditional, boolean sameTraining) {
        return (sameTraining || !"low".equals(slot.interruptibility)) && !"none".equals(slot.interruptibility)
                && ("available".equals(slot.availability) || conditional && "conditional".equals(slot.availability));
    }

    private static Event event(Config config, String seed, String world, ZoneId zone, String type, List<String> actors,
                               String scene, Instant start, Instant end, String source, String helper) {
        String id = String.join("/", world, "simulation", seed, "v" + config.version, type, String.join("+", actors),
                start.atZone(zone).toLocalDate().toString(), start.toString(), source);
        return new Event(id, type, actors, scene, start, end, source, helper);
    }

    static List<String> strings(JSONArray array) throws Exception {
        var result = new ArrayList<String>(array.length());
        for (int i = 0; i < array.length(); i++) result.add(array.getString(i));
        return List.copyOf(result);
    }

    private WorldSimulationRules() {}
}
