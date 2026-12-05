package com.campusshowcase.host;

import java.util.List;

final class DialogueCamera {
    static final List<String> CALL = List.of("face_closeup", "chest_up", "waist_up");
    static final List<String> ENCOUNTER = List.of("chest_up", "waist_up", "knee_up", "full_body");
    static final List<String> STORY = List.of("face_closeup", "chest_up", "waist_up", "knee_up", "full_body");
    static final List<String> SIDES = List.of("front", "left_45", "right_45");
    static final List<String> PITCHES = List.of("natural", "high", "low");

    static boolean supports(String shot, boolean encounter) {
        return "speaker_upper_body".equals(shot) || (encounter ? ENCOUNTER : STORY).contains(shot);
    }

    private DialogueCamera() {}
}
