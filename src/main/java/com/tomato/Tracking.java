package com.tomato;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

/** Keeps a small Redis cache of each order, computes ETAs and publishes live events. */
@Service
class TrackingService {
    private final StringRedisTemplate redis;
    private final JdbcTemplate db;
    private final RiderStore riders;
    private final ObjectMapper json;

    TrackingService(StringRedisTemplate redis, JdbcTemplate db, RiderStore riders, ObjectMapper json) {
        this.redis = redis;
        this.db = db;
        this.riders = riders;
        this.json = json;
    }

    private Map<String, String> cached(String orderId) {
        return redis.<String, String>opsForHash().entries("trk:" + orderId);
    }

    private static Geo.Job job(String id, Map<String, String> h) {
        return new Geo.Job(id, h.get("status").equals("PICKED_UP"),
                new Geo.Point(Double.parseDouble(h.get("rLat")), Double.parseDouble(h.get("rLng"))),
                new Geo.Point(Double.parseDouble(h.get("dLat")), Double.parseDouble(h.get("dLng"))));
    }

    List<Geo.Job> jobs(String riderId) {
        var out = new ArrayList<Geo.Job>();
        for (String id : riders.activeOrders(riderId)) {
            var h = cached(id);
            if (!h.isEmpty() && !OrderRules.terminal(h.get("status"))) {
                out.add(job(id, h));
            }
        }
        return out;
    }

    Map<String, Object> event(String orderId, String type) {
        var h = cached(orderId);
        if (h.isEmpty()) {
            return null;
        }
        String status = h.get("status");
        String riderId = h.getOrDefault("riderId", "");
        var job = job(orderId, h);
        Map<String, Object> rider = null;
        Integer eta = null;
        Geo.Point pos = null;
        if (!riderId.isEmpty()) {
            pos = riders.position(riderId);
            rider = new LinkedHashMap<>();
            rider.put("id", riderId);
            rider.put("lat", pos == null ? null : pos.lat());
            rider.put("lng", pos == null ? null : pos.lng());
        }
        if (status.equals("DELIVERED")) {
            eta = 0;
        } else if (!status.equals("CANCELLED")) {
            if (!riderId.isEmpty()) {
                Geo.Point start = pos == null ? job.restaurant() : pos;
                eta = Geo.etaSeconds(start, Geo.route(start, jobs(riderId)), orderId);
            } else {
                double age = (System.currentTimeMillis() - Long.parseLong(h.get("created"))) / 1000.0;
                double prep = status.equals("READY") ? 0 : Math.max(0, 900 - age);
                eta = (int) (prep + 240 + Geo.travelSeconds(job.restaurant(), job.drop()) + Geo.STOP_SECONDS);
            }
        }
        var e = new LinkedHashMap<String, Object>();
        e.put("type", type);
        e.put("order_id", orderId);
        e.put("status", status);
        e.put("rider", rider);
        e.put("eta_seconds", eta);
        return e;
    }

    private void publish(String orderId, String type) {
        var e = event(orderId, type);
        if (e != null) {
            redis.convertAndSend("track:" + orderId, json.writeValueAsString(e));
        }
    }

    void riderMoved(String riderId) {
        for (String orderId : riders.activeOrders(riderId)) {
            publish(orderId, "location");
        }
    }

    /** Call after every committed change to an order. */
    void sync(UUID orderId) {
        var o = db.queryForMap("SELECT * FROM orders WHERE id=?", orderId);
        String id = orderId.toString();
        String status = (String) o.get("status");
        String riderId = o.get("rider_id") == null ? "" : o.get("rider_id").toString();
        redis.opsForHash().putAll("trk:" + id, Map.of(
                "status", status, "riderId", riderId,
                "created", String.valueOf(((java.sql.Timestamp) o.get("created_at")).getTime()),
                "rLat", o.get("r_lat").toString(), "rLng", o.get("r_lng").toString(),
                "dLat", o.get("d_lat").toString(), "dLng", o.get("d_lng").toString()));
        redis.expire("trk:" + id, Duration.ofDays(2));
        if (!riderId.isEmpty()) {
            if (OrderRules.terminal(status)) {
                redis.opsForSet().remove("rider:orders:" + riderId, id);
            } else {
                redis.opsForSet().add("rider:orders:" + riderId, id);
            }
        }
        publish(id, "status");
    }
}

/** SSE gateway: one Redis pattern subscription per instance, fanned out to connected clients. */
@RestController
class TrackingController {
    private final Map<String, List<SseEmitter>> clients = new ConcurrentHashMap<>();
    private final TrackingService tracking;
    private final OrderService orders;
    private final ObjectMapper json;

    TrackingController(TrackingService tracking, OrderService orders, ObjectMapper json) {
        this.tracking = tracking;
        this.orders = orders;
        this.json = json;
    }

    MessageListener listener() {
        return (message, pattern) -> {
            String orderId = new String(message.getChannel(), StandardCharsets.UTF_8).substring("track:".length());
            var list = clients.get(orderId);
            if (list != null) {
                Map<?, ?> event = json.readValue(new String(message.getBody(), StandardCharsets.UTF_8), Map.class);
                list.forEach(emitter -> send(emitter, event));
            }
        };
    }

    private void send(SseEmitter emitter, Map<?, ?> event) {
        try {
            emitter.send(SseEmitter.event().name((String) event.get("type"))
                    .data(json.writeValueAsString(event), MediaType.TEXT_PLAIN));
            if (OrderRules.terminal((String) event.get("status"))) {
                emitter.complete();
            }
        } catch (IOException | IllegalStateException e) {
            emitter.completeWithError(e);
        }
    }

    @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter track(@PathVariable UUID id, Authentication auth) {
        orders.visible(id, Caller.of(auth));
        String key = id.toString();
        var emitter = new SseEmitter(30 * 60_000L);
        clients.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable remove = () -> clients.computeIfPresent(key, (k, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        var snapshot = tracking.event(key, "status"); // sent after registering, so nothing is missed
        if (snapshot != null) {
            send(emitter, snapshot);
        }
        return emitter;
    }
}

@Configuration
class TrackingConfig {
    @Bean
    RedisMessageListenerContainer trackingListeners(RedisConnectionFactory factory, TrackingController gateway) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.addMessageListener(gateway.listener(), new PatternTopic("track:*"));
        return container;
    }
}
