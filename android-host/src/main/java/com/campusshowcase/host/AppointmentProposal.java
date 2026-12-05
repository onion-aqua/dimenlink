package com.campusshowcase.host;

import java.util.Collection;
import org.json.JSONArray;
import org.json.JSONObject;

final class AppointmentProposal {
    static final String OPEN = "<appointment_proposal>", CLOSE = "</appointment_proposal>";
    static final String BEAT = "APPOINTMENT";
    static final String PROPOSAL = "APPOINTMENT_PROPOSAL", AGREEMENT = "APPOINTMENT_AGREED";
    static final int DEFAULT_WAIT_MINUTES = 15;

    static JSONObject parse(String data) {
        if (data.length() > 2000) return null;
        try {
            var proposal = new JSONObject(data);
            String action = proposal.optString("actionType");
            return PROPOSAL.equals(action) || AGREEMENT.equals(action) ? proposal : null;
        } catch (org.json.JSONException invalid) {
            return null;
        }
    }

    static String instructions(LivingWorld world, Collection<String> participants, boolean beat) throws Exception {
        if (!world.appointmentEnabled() || !world.appointmentProposalEnabled()) return "";
        var scenes = new JSONArray();
        for (var scene : world.appointmentScenes()) {
            if (participants.stream().anyMatch(actor -> world.permitsEncounter(actor, scene.sceneId(), false)))
                scenes.put(PhoneClient.object("id", scene.sceneId(), "name", scene.displayName(), "capacity", scene.maxVerifiedActors()));
        }
        if (scenes.length() == 0) return "";
        return "\nCampus meet-up scheduling. Emit APPOINTMENT_PROPOSAL when inviting the player to a concrete slot."
                + (beat ? " The player confirms an invitation in the app." :
                    " Emit APPOINTMENT_AGREED when you accept a firm meet-up proposed by the player, or the player explicitly accepts your specific slot from the recent conversation."
                    + " A mutual agreement requires an exact future start and a listed place. Save it even if the player initiated it."
                    + " A counteroffer or a tentative plan is APPOINTMENT_PROPOSAL.")
                + " Resolve relative times such as 'in ten minutes' from the world clock below."
                + " If time or place is unclear, ask for it in dialogue. Use only the supported location IDs."
                + " Use a single JSON object " + (beat ? "after APPOINTMENT: within the Beat" : "between " + OPEN + " and " + CLOSE + " after normal reply metadata")
                + " with actionType, title, participantCharacterIds (include the speaker), sceneId,"
                + " startAt (ISO-8601 with offset), timezone (the world IANA zone), and reason."
                + " Supply endAt only when a specific end time or duration was agreed. The default is "
                + DEFAULT_WAIT_MINUTES + " minutes."
                + " Allowed participants: " + new JSONArray(participants)
                + ". World clock: " + world.now().atZone(world.timezone()) + ". Locations: " + scenes;
    }

    private AppointmentProposal() {}
}
