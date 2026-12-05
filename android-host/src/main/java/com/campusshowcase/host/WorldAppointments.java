package com.campusshowcase.host;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class WorldAppointments {
    private static final java.util.regex.Pattern BOOKING_QUERY = java.util.regex.Pattern.compile(
            "预约|约定|约好|约的|赴约|爽约|迟到|等我|约在|订的|约了|取消|予定|予約|約束|appointment|booking|scheduled",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    static final String KIND = "world_appointment";
    enum Status { proposed, confirmed, cancelled, completed, missed, unavailable, expired }

    record Appointment(String id, String worldId, String branchId, String character, String title, String scene,
                       Instant start, Instant end, ZoneId timezone, Status status, List<String> participants,
                       String sourceMessageId, String reason, int revision, boolean reminderSuppressed,
                       Instant charactersArrivedAt, Instant playerArrivedAt) {
        Appointment(String id, String worldId, String branchId, String character, String title, String scene,
                    Instant start, Instant end, ZoneId timezone, Status status, List<String> participants,
                    String sourceMessageId, String reason, int revision) {
            this(id, worldId, branchId, character, title, scene, start, end, timezone, status, participants,
                    sourceMessageId, reason, revision, false, null, null);
        }

        Appointment(String id, String worldId, String branchId, String character, String title, String scene,
                    Instant start, Instant end, ZoneId timezone, Status status) {
            this(id, worldId, branchId, character, title, scene, start, end, timezone, status, List.of(character), "", "", 1);
        }

        Appointment {
            participants = List.copyOf(participants);
        }

        boolean active(Instant time) { return status == Status.confirmed && !time.isBefore(start) && time.isBefore(end); }
        boolean overlaps(Appointment other) { return start.isBefore(other.end) && other.start.isBefore(end); }

        JSONObject json() throws Exception {
            return PhoneClient.object("appointmentId", id, "worldId", worldId, "memoryBranchId", branchId,
                    "ownerCharacterId", character, "characterIds", new JSONArray(participants), "title", title, "sceneId", scene,
                    "startAtUtc", start.toString(), "endAtUtc", end.toString(), "worldTimezone", timezone.getId(),
                    "status", status.name(), "sourceMessageId", sourceMessageId.isEmpty() ? JSONObject.NULL : sourceMessageId,
                    "reason", reason, "revision", revision, "reminderSuppressed", reminderSuppressed,
                    "charactersArrivedAt", charactersArrivedAt == null ? JSONObject.NULL : charactersArrivedAt.toString(),
                    "playerArrivedAt", playerArrivedAt == null ? JSONObject.NULL : playerArrivedAt.toString());
        }

        Appointment withStatus(Status value) {
            return new Appointment(id, worldId, branchId, character, title, scene, start, end, timezone, value,
                    participants, sourceMessageId, reason, revision, reminderSuppressed, charactersArrivedAt, playerArrivedAt);
        }

        Appointment withoutReminders(int currentRevision) {
            return new Appointment(id, worldId, branchId, character, title, scene, start, end, timezone, status,
                    participants, sourceMessageId, reason, Math.max(revision, currentRevision), true,
                    charactersArrivedAt, playerArrivedAt);
        }

        Appointment withArrival(Instant at, boolean playerPresent) {
            return new Appointment(id, worldId, branchId, character, title, scene, start, end, timezone, status,
                    participants, sourceMessageId, reason, revision, reminderSuppressed,
                    charactersArrivedAt == null ? at : charactersArrivedAt, playerPresent ? at : playerArrivedAt);
        }

        String displayStatus() {
            return switch (status) {
                case confirmed -> playerArrivedAt != null ? "checked_in" : charactersArrivedAt != null ? "waiting" : status.name();
                case missed -> charactersArrivedAt != null ? "missed" : "expired";
                default -> status.name();
            };
        }

        boolean sameSlot(Appointment other) {
            return id.equals(other.id) && start.equals(other.start) && end.equals(other.end)
                    && scene.equals(other.scene) && participants.equals(other.participants);
        }

        Appointment confirm(String title, String scene, Instant start, Instant end, ZoneId zone) {
            int version = reminderSuppressed || status != Status.confirmed && status != Status.proposed
                    || status == Status.confirmed && (!this.start.equals(start) || !this.end.equals(end)
                    || !this.scene.equals(scene) || !timezone.equals(zone) || !this.title.equals(title)) ? revision + 1 : revision;
            return new Appointment(id, worldId, branchId, character, title, scene, start, end, zone, Status.confirmed,
                    participants, sourceMessageId, reason, version);
        }

        static Appointment read(JSONObject row) throws Exception {
            var actors = row.getJSONArray("characterIds");
            var participants = new ArrayList<String>(actors.length());
            for (int i = 0; i < actors.length(); i++) participants.add(actors.getString(i));
            return new Appointment(row.getString("appointmentId"), row.getString("worldId"), row.getString("memoryBranchId"),
                    row.optString("ownerCharacterId", participants.get(0)), row.getString("title"), row.getString("sceneId"),
                    Instant.parse(row.getString("startAtUtc")), Instant.parse(row.getString("endAtUtc")),
                    ZoneId.of(row.getString("worldTimezone")), Status.valueOf(row.getString("status")), participants,
                    row.isNull("sourceMessageId") ? "" : row.optString("sourceMessageId"), row.optString("reason"),
                    row.optInt("revision", 1), row.optBoolean("reminderSuppressed"),
                    row.isNull("charactersArrivedAt") ? null : Instant.parse(row.getString("charactersArrivedAt")),
                    row.isNull("playerArrivedAt") ? null : Instant.parse(row.getString("playerArrivedAt")));
        }
    }

    static List<Appointment> list(PhoneStore store, String world) throws Exception {
        JSONArray records = store.inWorld(world, () -> store.list(KIND, world));
        var appointments = new ArrayList<Appointment>(records.length());
        for (int i = 0; i < records.length(); i++) appointments.add(Appointment.read(records.getJSONObject(i)));
        appointments.sort(Comparator.comparing(Appointment::start).thenComparing(Appointment::id));
        return appointments;
    }

    static Appointment current(PhoneStore store, LivingWorld world, String worldId, String branch, Instant now) throws Exception {
        var appointments = confirmed(store, world, worldId, branch, now);
        return appointments.isEmpty() ? null : appointments.get(0);
    }

    static boolean asksAboutBooking(String question) {
        return BOOKING_QUERY.matcher(question).find();
    }

    static JSONArray forRecall(PhoneStore store, LivingWorld livingWorld, String world, String branch, String actor, String question,
                               Instant now) throws Exception {
        var selected = list(store, world);
        selected.removeIf(row -> !row.branchId().equals(branch) || !row.participants().contains(actor));
        var terms = EncounterMemory.relevantTerms(question);
        selected.sort(Comparator.comparingInt((Appointment row) -> {
            var words = PhoneMemory.terms(row.title() + " " + row.scene());
            words.retainAll(terms);
            return words.size();
        }).thenComparing(Appointment::start).reversed());
        var result = new JSONArray();
        for (var appointment : selected) {
            var row = refresh(store, livingWorld, appointment, now);
            result.put(PhoneClient.object("source", "appointment", "title", row.title(), "status", row.status().name(),
                    "scene", row.scene(), "participants", CharacterContextAssembler.characterNames(new JSONArray(row.participants())),
                    "charactersArrived", row.charactersArrivedAt() != null, "playerCheckedIn", row.playerArrivedAt() != null,
                    "playerMissed", row.status() == Status.missed && row.charactersArrivedAt() != null,
                    "localStart", row.start().atZone(row.timezone()).toString()));
            if (result.length() == 4) break;
        }
        return result;
    }

    static List<Appointment> confirmed(PhoneStore store, LivingWorld livingWorld, String world, String branch, Instant now) throws Exception {
        var result = new ArrayList<Appointment>();
        for (Appointment appointment : list(store, world)) {
            if (!appointment.branchId().equals(branch)) continue;
            Appointment current = refresh(store, livingWorld, appointment, now);
            if (current.status() == Status.confirmed) result.add(current);
        }
        return result;
    }

    static Appointment refresh(PhoneStore store, LivingWorld world, Appointment appointment, Instant now) throws Exception {
        Instant arrival = null;
        if (appointment.active(now) && appointment.charactersArrivedAt() == null
                && world.appointmentPresent(appointment, now)) arrival = now;
        if (arrival == null && statusAt(appointment, now) == appointment.status()) return appointment;
        Instant observedArrival = arrival;
        return store.inWorld(appointment.worldId(), () -> store.transaction(() -> {
            var latest = store.get(KIND, appointment.id());
            if (latest == null) return appointment.withStatus(Status.cancelled);
            var current = Appointment.read(latest);
            if (!current.sameSlot(appointment) || current.revision() != appointment.revision()) return current;
            var observed = observedArrival != null && current.status() == Status.confirmed
                    ? current.withArrival(observedArrival, false) : current;
            var refreshed = observed.withStatus(statusAt(observed, now));
            if (!refreshed.equals(current)) save(store, refreshed);
            return refreshed;
        }));
    }

    static Status statusAt(Appointment appointment, Instant now) {
        Instant deadline = appointment.status() == Status.proposed ? appointment.start() : appointment.end();
        if (now.isBefore(deadline)) return appointment.status();
        return switch (appointment.status()) {
            case confirmed -> appointment.playerArrivedAt() != null ? Status.completed
                    : appointment.charactersArrivedAt() != null ? Status.missed : Status.unavailable;
            case proposed -> Status.expired;
            default -> appointment.status();
        };
    }

    static void settleDue(PhoneStore store, LivingWorld livingWorld, String world, Instant now) throws Exception {
        for (var appointment : list(store, world)) {
            if (appointment.status() == Status.confirmed && !now.isBefore(appointment.start()))
                refresh(store, livingWorld, appointment, now);
        }
    }

    static boolean checkIn(PhoneStore store, LivingWorld livingWorld, String world, String id, String scene,
                           java.util.Set<String> present, Instant at) throws Exception {
        return store.inWorld(world, () -> store.transaction(() -> {
            JSONObject saved = store.get(KIND, id);
            if (saved == null) return false;
            var appointment = Appointment.read(saved);
            if (appointment.playerArrivedAt() != null || !appointment.scene().equals(scene)
                    || !present.containsAll(appointment.participants()) || at.isBefore(appointment.start())
                    || !at.isBefore(appointment.end()) || !livingWorld.appointmentOnActiveRoute(appointment)) return false;
            if (appointment.status() == Status.confirmed) {
                save(store, appointment.withArrival(at, true));
                return true;
            }
            if (appointment.status() == Status.missed || appointment.status() == Status.unavailable) {
                save(store, appointment.withArrival(at, true).withStatus(Status.completed));
                return true;
            }
            return false;
        }));
    }

    static void seedTestAppointments(PhoneStore store, LivingWorld world, String source, String test, Instant at)
            throws Exception {
        store.inWorld(test, () -> store.transaction(() -> {
            for (var booking : list(store, source)) {
                JSONObject saved = store.get(KIND, booking.id());
                boolean onRoute = switch (booking.status()) {
                    case confirmed, completed, missed, unavailable -> world.appointmentOnActiveRoute(booking);
                    default -> false;
                };
                if (!onRoute) {
                    if (saved != null) store.remove(KIND, booking.id());
                    continue;
                }
                if (saved != null) {
                    var previous = Appointment.read(saved);
                    // Moving the test clock alone keeps attendance on the same booking.
                    if (previous.revision() == booking.revision() && previous.sameSlot(booking)
                            && previous.reminderSuppressed() == booking.reminderSuppressed()) continue;
                }
                if (!at.isBefore(booking.end()) || (booking.status() != Status.confirmed && at.isBefore(booking.start()))) {
                    if (saved != null) store.remove(KIND, booking.id());
                    continue;
                }
                save(store, new Appointment(booking.id(), test, booking.branchId(), booking.character(), booking.title(),
                        booking.scene(), booking.start(), booking.end(), booking.timezone(), Status.confirmed,
                        booking.participants(), booking.sourceMessageId(), booking.reason(), booking.revision(),
                        booking.reminderSuppressed(), null, null));
            }
            return null;
        }));
    }

    static void validate(Appointment candidate, List<Appointment> existing, int capacity, Instant now) {
        if (candidate.title().isBlank() || candidate.participants().isEmpty()
                || capacity < candidate.participants().size() || !candidate.start().isAfter(now)
                || !candidate.end().isAfter(candidate.start())) throw new IllegalArgumentException("appointment_time_or_scene");
        var sameScene = new ArrayList<Appointment>();
        for (Appointment prior : existing) {
            if (prior.status() != Status.confirmed || !candidate.worldId().equals(prior.worldId())
                    || prior.id().equals(candidate.id()) || !candidate.overlaps(prior)) continue;
            if (prior.participants().stream().anyMatch(candidate.participants()::contains))
                throw new IllegalArgumentException("appointment_character_conflict");
            if (candidate.scene().equals(prior.scene())) sameScene.add(prior);
        }
        var boundaries = new ArrayList<Instant>();
        boundaries.add(candidate.start());
        for (Appointment prior : sameScene) if (prior.start().isAfter(candidate.start())) boundaries.add(prior.start());
        for (Instant boundary : boundaries) {
            int seats = sameScene.stream().filter(row -> row.active(boundary)).mapToInt(row -> row.participants().size()).sum();
            if (seats + candidate.participants().size() > capacity)
                throw new IllegalArgumentException("appointment_scene_capacity");
        }
    }

    static void save(PhoneStore store, Appointment value) throws Exception {
        store.put(KIND, value.id(), value.worldId(), value.json());
    }

    static void cancelBranch(PhoneStore store, String world, String branch) throws Exception {
        cancelBranch(store, world, branch, java.util.Set.of());
    }

    static void cancelBranch(PhoneStore store, String world, String branch, java.util.Set<String> retained) throws Exception {
        for (Appointment appointment : list(store, world)) {
            if (appointment.branchId().equals(branch) && !retained.contains(appointment.id())
                    && (appointment.status() == Status.confirmed || appointment.status() == Status.proposed))
                save(store, appointment.withStatus(Status.cancelled));
        }
    }

    static void cancelConfirmed(PhoneStore store, String world, String branch) throws Exception {
        for (Appointment appointment : list(store, world))
            if (appointment.branchId().equals(branch) && appointment.status() == Status.confirmed)
                save(store, appointment.withStatus(Status.cancelled));
    }

    static void finishEncounter(PhoneStore store, String world, String branch, String character, String scene,
                                Instant start, Instant end) throws Exception {
        finishEncounter(store, world, branch, List.of(character), scene, start, end);
    }

    static void finishEncounter(PhoneStore store, String world, String branch, List<String> characters, String scene,
                                Instant start, Instant end) throws Exception {
        for (Appointment appointment : list(store, world)) {
            if ((appointment.status() == Status.confirmed || appointment.status() == Status.missed) && appointment.branchId().equals(branch)
                    && characters.containsAll(appointment.participants()) && appointment.scene().equals(scene)
                    && start.isBefore(appointment.end()) && end.isAfter(appointment.start()))
                save(store, appointment.withStatus(Status.completed));
        }
    }

    static List<Appointment> finishGroupEncounter(PhoneStore store, String world, JSONObject event,
                                                  List<GroupEncounterMemory.Participant> roster) throws Exception {
        var branches = new java.util.HashMap<String, String>();
        for (var participant : roster) branches.put(participant.characterId(), participant.branchId());
        var completed = new ArrayList<Appointment>();
        JSONArray rows = event.getJSONArray("rows");
        for (Appointment appointment : list(store, world)) {
            if (world.endsWith(".debug") && !NarrativeDirector.ownsBooking(store, appointment)) continue;
            if (!appointment.branchId().equals(branches.get(appointment.character()))
                    || !appointment.scene().equals(event.optString("sceneId"))
                    || !branches.keySet().containsAll(appointment.participants())
                    || appointment.status() != Status.confirmed && appointment.status() != Status.missed) continue;
            if (witnessedAppointment(appointment, rows)) {
                Appointment fulfilment = appointment.withStatus(Status.completed);
                save(store, fulfilment);
                completed.add(fulfilment);
            }
        }
        return completed;
    }

    static boolean witnessedAppointment(Appointment appointment, JSONArray rows) throws Exception {
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            String type = row.optString("type");
            if (!"dialogue".equals(type) && !"action".equals(type)) continue;
            Instant at = Instant.parse(row.getString("at"));
            if (at.isBefore(appointment.start()) || !at.isBefore(appointment.end())) continue;
            JSONArray seen = row.getJSONArray("audienceCharacterIds");
            var audience = new java.util.HashSet<String>();
            for (int j = 0; j < seen.length(); j++) audience.add(seen.getString(j));
            if (audience.containsAll(appointment.participants())) return true;
        }
        return false;
    }

    private WorldAppointments() {}
}
