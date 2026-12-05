package com.campusshowcase.host;

record AsrResult(String rawText, String normalizedText, String correctedText, int segmentId,
                 long durationMs, long inferenceMs) {}
