package com.tomato;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Lock order everywhere: the order row first, then the rider row. */
@Service
class OrderService {
    record Created(Map<String, Object> order, boolean fresh) {
    }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final TrackingService tracking;
    private final DispatchQueue queue;
    private final ObjectMapper json;

    OrderService(JdbcTemplate db, TransactionTemplate tx, TrackingService tracking, DispatchQueue queue,
                 ObjectMapper json) {
        this.db = db;
        this.tx = tx;
        this.tracking = tracking;
        this.queue = queue;
        this.json = json;
    }

    Map<String, Object> toJson(Map<String, Object> o) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", o.get("id"));
        out.put("status", o.get("status"));
        out.put("total", o.get("total"));
        out.put("paid", o.get("paid"));
        out.put("customer_id", o.get("customer_id"));
        out.put("restaurant_id", o.get("restaurant_id"));
        out.put("rider_id", o.get("rider_id"));
        out.put("items", json.readValue(o.get("items").toString(), List.class));
        out.put("delivery", Map.of("lat", o.get("d_lat"), "lng", o.get("d_lng")));
        out.put("created_at", ((java.sql.Timestamp) o.get("created_at")).toInstant().toString());
        return out;
    }

    Map<String, Object> find(UUID id, boolean lock) {
        var rows = db.queryForList("SELECT * FROM orders WHERE id=?" + (lock ? " FOR UPDATE" : ""), id);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Order not found");
        }
        return rows.get(0);
    }

    private static boolean owns(Map<String, Object> o, Caller c) {
        return c.role().equals("admin") || c.id().equals(o.get(c.role() + "_id"));
    }

    Map<String, Object> visible(UUID id, Caller caller) {
        var o = find(id, false);
        if (!owns(o, caller)) {
            throw Caller.forbidden();
        }
        return o;
    }

    void logEvent(UUID orderId, String event) {
        db.update("INSERT INTO order_events(order_id,event) VALUES(?,?)", orderId, event);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    Created create(UUID customerId, String key, OrderController.NewOrder req) {
        String hash = sha256(json.writeValueAsString(req));
        UUID id = UUID.randomUUID();
        Created result = tx.execute(status -> {
            // a concurrent duplicate blocks on this insert until the first request commits
            int fresh = db.update("INSERT INTO idempotency_keys VALUES(?,?,?,?) ON CONFLICT DO NOTHING",
                    customerId, key, hash, id);
            if (fresh == 0) {
                var old = db.queryForMap("SELECT * FROM idempotency_keys WHERE customer_id=? AND key=?",
                        customerId, key);
                if (!old.get("request_hash").equals(hash)) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
                            "This key was used with a different request body");
                }
                return new Created(toJson(find((UUID) old.get("order_id"), false)), false);
            }
            var rest = db.queryForList("SELECT lat,lng FROM users WHERE id=? AND role='restaurant'",
                    req.restaurantId());
            if (rest.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Restaurant not found");
            }
            Object rLat = rest.get(0).get("lat"), rLng = rest.get(0).get("lng");
            Object dLat = rLat, dLng = rLng;
            if (req.delivery() != null) {
                dLat = req.delivery().lat();
                dLng = req.delivery().lng();
            } else {
                var me = db.queryForMap("SELECT lat,lng FROM users WHERE id=?", customerId);
                if (me.get("lat") != null) {
                    dLat = me.get("lat");
                    dLng = me.get("lng");
                }
            }
            BigDecimal total = req.itemsOrDefault().stream()
                    .map(i -> BigDecimal.valueOf(i.priceOrDefault())
                            .multiply(BigDecimal.valueOf(i.quantityOrDefault())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
            db.update("INSERT INTO orders(id,customer_id,restaurant_id,status,items,total,r_lat,r_lng,d_lat,d_lng) "
                            + "VALUES(?,?,?,'PLACED',?::jsonb,?,?,?,?,?)",
                    id, customerId, req.restaurantId(), json.writeValueAsString(req.itemsOrDefault()), total,
                    rLat, rLng, dLat, dLng);
            logEvent(id, "PLACED");
            return new Created(toJson(find(id, false)), true);
        });
        if (result.fresh()) {
            tracking.sync(id);
        }
        return result;
    }

    Map<String, Object> changeStatus(UUID id, String target, Caller caller) {
        var updated = tx.execute(status -> {
            var o = find(id, true);
            if (!owns(o, caller)) {
                throw Caller.forbidden();
            }
            String current = (String) o.get("status");
            var roles = OrderRules.TRANSITIONS.get(current).get(target);
            if (roles == null) {
                throw new ApiException(HttpStatus.CONFLICT, "ILLEGAL_TRANSITION",
                        "Cannot move from " + current + " to " + target);
            }
            if (!roles.contains(caller.role())) {
                throw Caller.forbidden();
            }
            if (target.equals("ACCEPTED") && !(Boolean) o.get("paid")) {
                throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REQUIRED",
                        "The order cannot be accepted before payment succeeds");
            }
            db.update("UPDATE orders SET status=?, next_dispatch_at=clock_timestamp() + interval '2 seconds' "
                    + "WHERE id=?", target, id);
            logEvent(id, target);
            if (target.equals("CANCELLED")) {
                db.update("UPDATE offers SET status='CANCELLED' WHERE order_id=? AND status='PENDING'", id);
            }
            if (OrderRules.terminal(target) && o.get("rider_id") != null) {
                db.update("UPDATE riders SET load=load-1 WHERE id=?", o.get("rider_id"));
            }
            return toJson(find(id, false));
        });
        tracking.sync(id);
        if (target.equals("READY")) {
            queue.publish(id);
        }
        return updated;
    }
}
