package com.campusshowcase.host;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.DoubleSupplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class GroupReplyPolicy {
    record Member(String id, String name, boolean busy, int recentReplies) {}
    private record Candidate(Member member, double priority) {}

    static boolean mentioned(String text, Member member) {
        return containsMention(text, member.name()) || containsMention(text, member.id());
    }

    private static boolean containsMention(String text, String name) {
        if (name.isEmpty()) return false;
        return Pattern.compile("(?<![a-zA-Z0-9_])[@＠]" + Pattern.quote(name) + "(?![a-zA-Z0-9_])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text).find();
    }

    static List<Member> speakers(List<Member> members, String text, int limit, DoubleSupplier random) {
        var addressed = members.stream().filter(member -> mentioned(text, member)).limit(limit).collect(Collectors.toList());
        if (!addressed.isEmpty()) return addressed;

        boolean question = text.endsWith("?") || text.endsWith("？");
        var candidates = new ArrayList<Candidate>();
        for (Member member : members) {
            if (member.busy()) continue;
            double chance = initiative(member.id()) + (question ? .12 : 0) - .10 * member.recentReplies();
            if (text.contains(member.name())) chance += .22;
            double draw = random.getAsDouble();
            if (draw < chance) candidates.add(new Candidate(member, chance - draw));
        }
        candidates.sort(Comparator.comparingDouble(Candidate::priority).reversed());
        return candidates.stream().limit(limit).map(Candidate::member).collect(Collectors.toList());
    }

    private static double initiative(String id) {
        return switch (id) {
            case "fktn", "hume", "kcna", "ssmk" -> .72;
            case "hmsz", "kllj", "shro", "ttmr" -> .34;
            default -> .52;
        };
    }

    private GroupReplyPolicy() {}
}
