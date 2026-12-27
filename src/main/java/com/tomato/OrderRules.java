package com.tomato;

import java.util.Map;
import java.util.Set;

/** The state machine: current status, target status, roles that may make the move. */
final class OrderRules {
    static final Map<String, Map<String, Set<String>>> TRANSITIONS = Map.of(
            "PLACED", Map.of("ACCEPTED", Set.of("restaurant"),
                    "CANCELLED", Set.of("customer", "restaurant", "admin")),
            "ACCEPTED", Map.of("READY", Set.of("restaurant"), "CANCELLED", Set.of("restaurant", "admin")),
            "READY", Map.of("PICKED_UP", Set.of("rider"), "CANCELLED", Set.of("admin")),
            "PICKED_UP", Map.of("DELIVERED", Set.of("rider")),
            "DELIVERED", Map.of(),
            "CANCELLED", Map.of());

    static boolean terminal(String status) {
        return status.equals("DELIVERED") || status.equals("CANCELLED");
    }
}
