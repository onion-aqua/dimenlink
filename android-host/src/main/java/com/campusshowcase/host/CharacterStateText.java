package com.campusshowcase.host;

import android.content.Context;

final class CharacterStateText {
    private CharacterStateText() {}

    static String name(Context context, CharacterState.Dimension dimension) {
        return values(context, dimension)[0];
    }

    static String level(Context context, CharacterState.Dimension dimension, int value) {
        int level = CharacterState.level(value);
        return "Lv." + level + " " + values(context, dimension)[level];
    }

    static String description(Context context, CharacterState.Dimension dimension, int value) {
        return values(context, dimension)[10 + CharacterState.level(value)];
    }

    private static String[] values(Context context, CharacterState.Dimension dimension) {
        int resource = switch (dimension.key()) {
            case "affection" -> R.array.state_ui_affection;
            case "trust" -> R.array.state_ui_trust;
            case "intimacy" -> R.array.state_ui_intimacy;
            case "stability" -> R.array.state_ui_stability;
            case "stress" -> R.array.state_ui_stress;
            case "energy" -> R.array.state_ui_energy;
            default -> throw new IllegalArgumentException(dimension.key());
        };
        return context.getResources().getStringArray(resource);
    }
}
