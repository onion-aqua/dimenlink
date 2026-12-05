package com.campusshowcase.host;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AsrTextNormalizer {
    private static final Pattern WHITESPACE = Pattern.compile("[\\p{Zs}\\t]+");
    private static final Pattern BEFORE_PUNCTUATION = Pattern.compile(" +([，。！？；：、,.!?;:])");
    private final Pattern aliases;
    private final Map<String, String> replacements;

    AsrTextNormalizer(Map<String, String> replacements) {
        this.replacements = Map.copyOf(replacements);
        String patterns = replacements.keySet().stream()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed().thenComparing(String::compareTo))
                .map(AsrTextNormalizer::aliasPattern)
                .collect(java.util.stream.Collectors.joining("|"));
        aliases = patterns.isEmpty() ? null : Pattern.compile(patterns);
    }

    private static String aliasPattern(String alias) {
        String match = Pattern.quote(alias);
        if (Character.UnicodeScript.of(alias.codePointAt(0)) == Character.UnicodeScript.LATIN)
            match = "(?<![\\p{IsLatin}\\p{N}_])" + match;
        if (Character.UnicodeScript.of(alias.codePointBefore(alias.length())) == Character.UnicodeScript.LATIN)
            match += "(?![\\p{IsLatin}\\p{N}_])";
        return match;
    }

    AsrResult result(String raw, AsrSegments.Segment segment, long inferenceMs) {
        String normalized = BEFORE_PUNCTUATION.matcher(WHITESPACE.matcher(raw.strip()).replaceAll(" ")).replaceAll("$1");
        String corrected = normalized;
        if (aliases != null) {
            var match = aliases.matcher(normalized);
            var text = new StringBuffer();
            while (match.find()) match.appendReplacement(text, Matcher.quoteReplacement(replacements.get(match.group())));
            corrected = match.appendTail(text).toString();
        }
        return new AsrResult(raw, normalized, corrected, segment.id(),
                AsrConfig.duration(segment.samples().length), inferenceMs);
    }

    static void append(StringBuilder text, String part) {
        if (part.isEmpty()) return;
        if (text.length() > 0) {
            int last = text.codePointBefore(text.length()), first = part.codePointAt(0);
            if (Character.UnicodeScript.of(first) == Character.UnicodeScript.LATIN &&
                    (Character.UnicodeScript.of(last) == Character.UnicodeScript.LATIN || ".,!?:;".indexOf(last) >= 0))
                text.append(' ');
        }
        text.append(part);
    }
}
