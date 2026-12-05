package com.campusshowcase.host;

/** Paces background copies on display frames, keeping fractional frame intervals across callbacks. */
final class GlassSampleCadence {
    private final long periodNanos;
    private long nextSampleNanos;

    GlassSampleCadence(int setting) {
        int maxRate = switch (setting) {
            case 0 -> 30;
            case 2 -> 120;
            default -> 60;
        };
        periodNanos = 1_000_000_000L / maxRate;
    }

    boolean due(long frameNanos) {
        // Allow small variations in frame timestamps at nominal rates such as 59.94 or 60 Hz.
        if (frameNanos + 100_000 < nextSampleNanos) return false;
        if (nextSampleNanos == 0 || frameNanos - nextSampleNanos >= periodNanos)
            nextSampleNanos = frameNanos;
        nextSampleNanos += periodNanos;
        return true;
    }
}
