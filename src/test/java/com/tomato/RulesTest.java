package com.tomato;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Unit tests: no database, Redis or Kafka needed. */
class RulesTest {

    @Test
    void webhookSignature() {
        byte[] raw = "{\"id\":\"e1\"}".getBytes(StandardCharsets.UTF_8);
        String good = "t=1000,v1=" + PaymentController.sign("secret", "1000", raw);
        assertDoesNotThrow(() -> PaymentController.verify("secret", good, raw, 1100));
        assertThrows(ApiException.class, () -> PaymentController.verify("other", good, raw, 1100));
        assertThrows(ApiException.class, () -> PaymentController.verify("secret", good, raw, 5000));
        assertThrows(ApiException.class, () -> PaymentController.verify("secret", null, raw, 1000));
    }

    @Test
    void stateMachine() {
        assertFalse(OrderRules.TRANSITIONS.get("PLACED").containsKey("DELIVERED"));
        assertFalse(OrderRules.TRANSITIONS.get("PICKED_UP").containsKey("CANCELLED"));
        assertTrue(OrderRules.TRANSITIONS.get("READY").get("PICKED_UP").contains("rider"));
        assertTrue(OrderRules.TRANSITIONS.get("DELIVERED").isEmpty());
    }

    @Test
    void routePicksUpBeforeDropping() {
        var here = new Geo.Point(18.52, 73.85);
        var job = new Geo.Job("a", false, new Geo.Point(18.53, 73.85), new Geo.Point(18.5201, 73.85));
        var stops = Geo.route(here, List.of(job));
        assertEquals(List.of("pickup", "drop"), stops.stream().map(Geo.Stop::type).toList());
        assertTrue(Geo.etaSeconds(here, stops, "a") > 0);
    }

    @Test
    void delayReasonAndGrounding() {
        var now = Instant.parse("2026-01-01T12:00:00Z");
        var times = Map.of("PLACED", now.minusSeconds(2400), "PAID", now.minusSeconds(2340),
                "ACCEPTED", now.minusSeconds(2280));
        var reasons = DelayRules.classify(times, "ACCEPTED", 0, now);
        assertEquals("KITCHEN_DELAY", reasons.get(0).code());
        assertTrue(DelayRules.grounded("It is being prepared, about 12 min away.", "ACCEPTED", 12, reasons));
        assertFalse(DelayRules.grounded("It is on its way!", "ACCEPTED", 12, reasons));
        assertFalse(DelayRules.grounded("It will take 5 minutes.", "ACCEPTED", 12, reasons));
    }
}
