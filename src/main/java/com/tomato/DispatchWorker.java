package com.tomato;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Consumes "order.ready" and creates one offer at a time. Duplicate messages are harmless:
 * rows are locked and state is re-checked. Never sleeps in the consumer; retries and the
 * 30 second timeout are driven by timestamps in Postgres.
 */
@Component
class DispatchWorker {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final RiderStore riders;
    private final DispatchQueue queue;
    private final double offerTtl;
    private final double radiusKm;

    DispatchWorker(JdbcTemplate db, TransactionTemplate tx, RiderStore riders, DispatchQueue queue,
                   @Value("${app.offer-ttl-seconds}") double offerTtl, @Value("${app.radius-km}") double radiusKm) {
        this.db = db;
        this.tx = tx;
        this.riders = riders;
        this.queue = queue;
        this.offerTtl = offerTtl;
        this.radiusKm = radiusKm;
    }

    @KafkaListener(topics = DispatchQueue.TOPIC)
    void onReady(String orderId) {
        dispatch(UUID.fromString(orderId));
    }

    private static Geo.Point point(Map<String, Object> row, String prefix) {
        return new Geo.Point((Double) row.get(prefix + "_lat"), (Double) row.get(prefix + "_lng"));
    }

    /** Nearest first. Surge widens the radius; a rider already collecting nearby food is preferred. */
    private List<String> candidates(Map<String, Object> order) {
        Geo.Point pickup = point(order, "r");
        var near = riders.nearby(pickup, radiusKm);
        Integer waiting = db.queryForObject(
                "SELECT count(*) FROM orders WHERE status='READY' AND rider_id IS NULL", Integer.class);
        boolean surge = waiting != null && waiting > Math.max(near.size(), 1);
        if (surge || near.isEmpty()) {
            near = riders.nearby(pickup, radiusKm * 2);
        }
        var score = new HashMap<String, Double>();
        for (var n : near) {
            var carrying = db.queryForList(
                    "SELECT r_lat,r_lng,d_lat,d_lng FROM orders WHERE rider_id=? AND status='READY'",
                    UUID.fromString(n.riderId()));
            boolean batch = carrying.stream().anyMatch(a -> Geo.metres(pickup, point(a, "r")) < 500
                    && Geo.metres(point(order, "d"), point(a, "d")) < 2500);
            score.put(n.riderId(), n.metres() * (batch ? (surge ? 0.3 : 0.5) : 1.0));
        }
        return score.keySet().stream().sorted(Comparator.comparingDouble(score::get)).toList();
    }

    void dispatch(UUID orderId) {
        var rows = db.queryForList(
                "SELECT * FROM orders WHERE id=? AND status='READY' AND rider_id IS NULL", orderId);
        if (rows.isEmpty()) {
            return;
        }
        var candidates = candidates(rows.get(0));
        tx.executeWithoutResult(status -> {
            var o = db.queryForMap("SELECT status,rider_id FROM orders WHERE id=? FOR UPDATE", orderId);
            if (!o.get("status").equals("READY") || o.get("rider_id") != null) {
                return;
            }
            db.update("UPDATE offers SET status='EXPIRED' WHERE order_id=? AND status='PENDING' "
                    + "AND expires_at <= clock_timestamp()", orderId);
            if (!db.queryForList("SELECT 1 FROM offers WHERE order_id=? AND status='PENDING'", orderId).isEmpty()) {
                return;
            }
            var tried = new HashSet<>(db.queryForList("SELECT rider_id::text FROM offers WHERE order_id=? "
                    + "AND created_at > clock_timestamp() - interval '120 seconds'", String.class, orderId));
            for (String riderId : candidates) {
                if (tried.contains(riderId)) {
                    continue;
                }
                UUID rid = UUID.fromString(riderId);
                var r = db.queryForList("SELECT load,capacity FROM riders WHERE id=? FOR UPDATE SKIP LOCKED", rid);
                if (r.isEmpty()) {
                    continue; // another consumer is deciding about this rider
                }
                // counted after the lock; a live offer reserves one slot
                Integer pending = db.queryForObject("SELECT count(*) FROM offers WHERE rider_id=? "
                        + "AND status='PENDING' AND expires_at > clock_timestamp()", Integer.class, rid);
                if ((Integer) r.get(0).get("load") + pending >= (Integer) r.get(0).get("capacity")) {
                    continue;
                }
                db.update("INSERT INTO offers(id,order_id,rider_id,status,expires_at) "
                                + "VALUES(?,?,?,'PENDING',clock_timestamp() + ? * interval '1 second')",
                        UUID.randomUUID(), orderId, rid, offerTtl);
                return;
            }
        });
    }

    /** Expires late offers and re-publishes orders that still wait for a rider. */
    @Scheduled(fixedDelay = 1000)
    void retry() {
        db.update("UPDATE offers SET status='EXPIRED' WHERE status='PENDING' AND expires_at <= clock_timestamp()");
        // the update claims each order, so several instances do not publish it twice
        db.queryForList("""
                UPDATE orders o SET next_dispatch_at = clock_timestamp() + interval '2 seconds'
                WHERE o.status='READY' AND o.rider_id IS NULL AND o.next_dispatch_at <= clock_timestamp()
                  AND NOT EXISTS (SELECT 1 FROM offers f WHERE f.order_id=o.id AND f.status='PENDING')
                RETURNING o.id
                """, UUID.class).forEach(queue::publish);
    }
}
