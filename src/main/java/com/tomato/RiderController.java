package com.tomato;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders/{riderId}")
public class RiderController {
    record Ping(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final RiderStore riders;
    private final TrackingService tracking;
    private final OrderService orders;
    private final RateLimiter limiter;

    RiderController(JdbcTemplate db, TransactionTemplate tx, RiderStore riders, TrackingService tracking,
                    OrderService orders, RateLimiter limiter) {
        this.db = db;
        this.tx = tx;
        this.riders = riders;
        this.tracking = tracking;
        this.orders = orders;
        this.limiter = limiter;
    }

    private static void self(UUID riderId, Authentication auth, String... roles) {
        Caller c = Caller.of(auth, roles);
        if (!c.role().equals("admin") && !c.id().equals(riderId)) {
            throw Caller.forbidden();
        }
    }

    @PostMapping("/location")
    Map<String, Boolean> location(@PathVariable UUID riderId, @Valid @RequestBody Ping ping, Authentication auth) {
        self(riderId, auth, "rider");
        limiter.check("ping:" + riderId, 120);
        riders.ping(riderId.toString(), ping.lat(), ping.lng());
        tracking.riderMoved(riderId.toString());
        return Map.of("ok", true);
    }

    @GetMapping("/offers")
    Map<String, Object> offers(@PathVariable UUID riderId, Authentication auth) {
        self(riderId, auth, "rider", "admin");
        var list = db.queryForList("SELECT id AS offer_id, order_id FROM offers WHERE rider_id=? "
                + "AND status='PENDING' AND expires_at > clock_timestamp() ORDER BY created_at", riderId);
        return Map.of("offers", list);
    }

    @PostMapping("/offers/{offerId}/accept")
    Map<String, Object> accept(@PathVariable UUID riderId, @PathVariable UUID offerId, Authentication auth) {
        self(riderId, auth, "rider");
        var found = db.queryForList("SELECT order_id FROM offers WHERE id=? AND rider_id=?", UUID.class,
                offerId, riderId);
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Offer not found");
        }
        UUID orderId = found.get(0);
        // errors are returned, not thrown, so that marking an offer expired still commits
        ApiException error = tx.execute(status -> {
            var o = orders.find(orderId, true);
            var offer = db.queryForMap("SELECT status, expires_at <= clock_timestamp() AS late "
                    + "FROM offers WHERE id=? FOR UPDATE", offerId);
            String state = (String) offer.get("status");
            if (state.equals("ACCEPTED")) {
                return null; // retry of a successful accept
            }
            if (state.equals("EXPIRED") || (state.equals("PENDING") && (Boolean) offer.get("late"))) {
                db.update("UPDATE offers SET status='EXPIRED' WHERE id=?", offerId);
                return new ApiException(HttpStatus.GONE, "OFFER_EXPIRED", "The offer timed out");
            }
            if (!state.equals("PENDING") || !o.get("status").equals("READY") || o.get("rider_id") != null) {
                return new ApiException(HttpStatus.CONFLICT, "OFFER_UNAVAILABLE", "Order is no longer available");
            }
            var r = db.queryForMap("SELECT load,capacity FROM riders WHERE id=? FOR UPDATE", riderId);
            if ((Integer) r.get("load") >= (Integer) r.get("capacity")) {
                return new ApiException(HttpStatus.CONFLICT, "RIDER_AT_CAPACITY", "You cannot carry another order");
            }
            db.update("UPDATE riders SET load=load+1 WHERE id=?", riderId);
            db.update("UPDATE offers SET status='ACCEPTED' WHERE id=?", offerId);
            db.update("UPDATE orders SET rider_id=?, assigned_at=clock_timestamp() WHERE id=?", riderId, orderId);
            orders.logEvent(orderId, "ASSIGNED");
            return null;
        });
        if (error != null) {
            throw error;
        }
        tracking.sync(orderId);
        var out = orders.toJson(orders.find(orderId, false));
        out.put("offer_id", offerId);
        return out;
    }

    @GetMapping("/route")
    Map<String, Object> route(@PathVariable UUID riderId, Authentication auth) {
        self(riderId, auth, "rider", "admin");
        var jobs = tracking.jobs(riderId.toString());
        var start = riders.position(riderId.toString());
        if (start == null) {
            start = jobs.isEmpty() ? new Geo.Point(0, 0) : jobs.get(0).restaurant();
        }
        var stops = Geo.route(start, jobs).stream().map(s -> Map.<String, Object>of(
                "type", s.type(), "order_id", s.orderId(), "lat", s.at().lat(), "lng", s.at().lng())).toList();
        return Map.of("stops", stops);
    }
}
