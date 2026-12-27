package com.tomato;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** Rule-based delay reasons, and the check applied to model-written answers. Pure functions. */
final class DelayRules {
    private record Stage(String start, String end, int allowedMinutes, String code, String text) {
    }

    record Reason(String code, String description, long minutesOver) {
    }

    private static final List<Stage> STAGES = List.of(
            new Stage("PLACED", "PAID", 5, "AWAITING_PAYMENT", "payment has not completed"),
            new Stage("PAID", "ACCEPTED", 3, "RESTAURANT_SLOW_TO_ACCEPT", "the restaurant was slow to accept"),
            new Stage("ACCEPTED", "READY", 20, "KITCHEN_DELAY", "food preparation is taking longer than usual"),
            new Stage("READY", "ASSIGNED", 2, "NO_RIDER_AVAILABLE", "no rider was free nearby"),
            new Stage("ASSIGNED", "PICKED_UP", 10, "RIDER_PICKUP_DELAY", "the rider is slow to collect the food"),
            new Stage("PICKED_UP", "DELIVERED", 25, "TRANSIT_DELAY", "the ride is taking longer than usual"));

    static List<Reason> classify(Map<String, Instant> times, String status, int expiredOffers, Instant now) {
        var out = new ArrayList<Reason>();
        if (status.equals("CANCELLED")) {
            return out;
        }
        for (Stage s : STAGES) {
            Instant start = times.get(s.start());
            if (start == null) {
                continue;
            }
            long over = Duration.between(start, times.getOrDefault(s.end(), now)).toMinutes() - s.allowedMinutes();
            if (over <= 0) {
                continue;
            }
            boolean ignored = s.code().equals("NO_RIDER_AVAILABLE") && expiredOffers > 0;
            out.add(ignored ? new Reason("RIDERS_NOT_ACCEPTING", "nearby riders did not accept in time", over)
                    : new Reason(s.code(), s.text(), over));
        }
        out.sort(Comparator.comparingLong(Reason::minutesOver).reversed());
        return out;
    }

    /** Rejects wording that claims a state or a minute value the data does not support. */
    static boolean grounded(String answer, String status, Integer etaMinutes, List<Reason> reasons) {
        String t = answer.toLowerCase();
        var claims = Map.of(
                "\\bdelivered\\b|\\bhas arrived\\b", List.of("DELIVERED"),
                "picked[ -]up|on (its|the|their) way|out for delivery|en ?route", List.of("PICKED_UP", "DELIVERED"),
                "\\bcancel", List.of("CANCELLED"),
                "\\bis ready\\b|\\bfood is ready\\b", List.of("READY", "PICKED_UP", "DELIVERED"),
                "being (prepared|cooked)|\\bpreparing\\b", List.of("ACCEPTED"));
        for (var c : claims.entrySet()) {
            if (Pattern.compile(c.getKey()).matcher(t).find() && !c.getValue().contains(status)) {
                return false;
            }
        }
        var minutes = Pattern.compile("(\\d{1,6})\\s*-?\\s*min").matcher(t);
        while (minutes.find()) {
            long n = Long.parseLong(minutes.group(1));
            boolean known = (etaMinutes != null && etaMinutes == n)
                    || reasons.stream().anyMatch(r -> r.minutesOver() == n);
            if (!known) {
                return false;
            }
        }
        return true;
    }
}
