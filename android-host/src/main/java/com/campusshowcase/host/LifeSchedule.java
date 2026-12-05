package com.campusshowcase.host;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.json.JSONObject;

final class LifeSchedule {
    enum Repeat { DAILY, WEEKLY, YEARLY, ONCE }

    record Rule(String id, Repeat repeat, List<Integer> days, MonthDay anniversary, LocalDate singleDate,
                LocalTime start, LocalTime end, String activity, boolean available, double probability,
                String source, String note, double confidence) {
        boolean allDay() { return start.equals(LocalTime.MIDNIGHT) && end.equals(LocalTime.MIDNIGHT); }

        boolean matches(LocalDate date) {
            return switch (repeat) {
                case DAILY -> true;
                case WEEKLY -> days.contains(date.getDayOfWeek().getValue());
                case YEARLY -> anniversary.equals(MonthDay.from(date));
                case ONCE -> singleDate.equals(date);
            };
        }

        Occurrence on(String character, LocalDate date, ZoneId zone) {
            return new Occurrence(character + "/" + id + "/" + date, this, date, date.atTime(start).atZone(zone),
                    (end.isAfter(start) ? date : date.plusDays(1)).atTime(end).atZone(zone));
        }

        static Rule from(JSONObject row) throws Exception {
            Repeat repeat = Repeat.valueOf(row.getString("repeat"));
            var days = new ArrayList<Integer>();
            var week = row.optJSONArray("days");
            if (week != null) for (int i = 0; i < week.length(); i++) days.add(week.getInt(i));
            String date = row.optString("date");
            var start = LocalTime.parse(row.getString("start"));
            var end = LocalTime.parse(row.getString("end"));
            double probability = row.getDouble("probability");
            if (start.equals(end) && (!start.equals(LocalTime.MIDNIGHT) || !row.optBoolean("all_day"))
                    || probability < 0 || probability > 1) throw new IllegalArgumentException("Invalid life window");
            return new Rule(row.getString("id"), repeat, List.copyOf(days),
                    repeat == Repeat.YEARLY ? MonthDay.parse("--" + date) : null,
                    repeat == Repeat.ONCE ? LocalDate.parse(date) : null, start, end, row.getString("activity"),
                    row.optBoolean("available", true), probability, row.getString("source"),
                    row.getString("note"), row.getDouble("confidence"));
        }
    }

    record Occurrence(String key, Rule rule, LocalDate date, ZonedDateTime starts, ZonedDateTime ends) {
        boolean contains(Instant time) {
            return !time.isBefore(starts.toInstant()) && time.isBefore(ends.toInstant());
        }
    }

    static List<Occurrence> day(String character, List<Rule> rules, ZoneId zone, LocalDate date) {
        var start = date.atStartOfDay(zone).toInstant();
        var end = date.plusDays(1).atStartOfDay(zone).toInstant();
        var result = new ArrayList<Occurrence>();
        for (var rule : rules) for (var origin : List.of(date.minusDays(1), date)) {
            if (!rule.matches(origin)) continue;
            var event = rule.on(character, origin, zone);
            var begins = event.starts().toInstant();
            var finishes = event.ends().toInstant();
            if (finishes.isAfter(begins) && begins.isBefore(end) && finishes.isAfter(start)) result.add(event);
        }
        result.sort(Comparator.comparing(Occurrence::starts));
        return result;
    }

    static List<Occurrence> current(String character, List<Rule> rules, ZoneId zone, Instant time) {
        LocalDate today = time.atZone(zone).toLocalDate();
        var result = new ArrayList<Occurrence>();
        for (var rule : rules) for (var date : List.of(today.minusDays(1), today)) {
            if (!rule.matches(date)) continue;
            var entry = rule.on(character, date, zone);
            if (entry.contains(time)) result.add(entry);
        }
        result.sort(Comparator.comparingInt(item -> switch (item.rule().repeat()) {
            case ONCE -> 0;
            case YEARLY -> 1;
            case WEEKLY -> 2;
            case DAILY -> 3;
        }));
        return result;
    }

    static Occurrence next(String character, List<Rule> rules, ZoneId zone, Instant time) {
        LocalDate today = time.atZone(zone).toLocalDate();
        Occurrence next = null;
        for (var rule : rules) {
            if (!rule.available() || rule.probability() <= 0) continue;
            for (int i = 0; i <= 366; i++) {
                LocalDate day = today.plusDays(i);
                if (!rule.matches(day)) continue;
                var entry = rule.on(character, day, zone);
                if (entry.starts().toInstant().isBefore(time) || !entry.ends().isAfter(entry.starts())) continue;
                if (next == null || entry.starts().isBefore(next.starts())) next = entry;
                break;
            }
        }
        return next;
    }

    static boolean quiet(LocalTime time, LocalTime start, LocalTime end) {
        if (start.equals(end)) return false;
        if (end.isAfter(start)) return !time.isBefore(start) && time.isBefore(end);
        return !time.isBefore(start) || time.isBefore(end);
    }

    static boolean allows(List<Instant> deliveries, Instant time, ZoneId zone, int daily, Duration gap) {
        LocalDate today = time.atZone(zone).toLocalDate();
        int count = 0;
        for (Instant sent : deliveries) {
            if (sent.atZone(zone).toLocalDate().equals(today)) count++;
            if (sent.plus(gap).isAfter(time)) return false;
        }
        return count < daily;
    }
}
