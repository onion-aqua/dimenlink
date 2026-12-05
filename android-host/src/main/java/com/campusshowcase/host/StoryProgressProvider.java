package com.campusshowcase.host;

final class StoryProgressProvider {
    static int canonChapter(String world, String character) {
        // Android's saved playback positions are scoped to generated script versions and do not encode canon chapter unlocks.
        return 0;
    }

    private StoryProgressProvider() {}
}
