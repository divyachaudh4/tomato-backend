package com.tomato;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Rider locations live only in Redis, so a ping never touches Postgres. */
@Component
class RiderStore {
    static final long OFFLINE_AFTER_MS = 60_000;

    // atomic, so a ping cannot land between "find stale" and "remove"
    private static final DefaultRedisScript<Long> SWEEP = new DefaultRedisScript<>("""
            local s = redis.call('zrangebyscore', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, 1000)
            if #s > 0 then
              redis.call('zrem', KEYS[2], unpack(s))
              redis.call('zrem', KEYS[1], unpack(s))
            end
            return #s
            """, Long.class);

    record Near(String riderId, double metres) {
    }

    private final StringRedisTemplate redis;

    RiderStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void ping(String riderId, double lat, double lng) {
        redis.opsForGeo().add("riders:geo", new org.springframework.data.geo.Point(lng, lat), riderId);
        redis.opsForZSet().add("riders:seen", riderId, System.currentTimeMillis());
        redis.opsForHash().putAll("rider:pos:" + riderId,
                Map.of("lat", String.valueOf(lat), "lng", String.valueOf(lng)));
    }

    Geo.Point position(String riderId) {
        var h = redis.<String, String>opsForHash().entries("rider:pos:" + riderId);
        return h.isEmpty() ? null
                : new Geo.Point(Double.parseDouble(h.get("lat")), Double.parseDouble(h.get("lng")));
    }

    Set<String> activeOrders(String riderId) {
        return redis.opsForSet().members("rider:orders:" + riderId);
    }

    /** Online riders within the radius, nearest first. */
    List<Near> nearby(Geo.Point p, double radiusKm) {
        var found = redis.opsForGeo().search("riders:geo",
                GeoReference.fromCoordinate(p.lng(), p.lat()),
                new Distance(radiusKm, Metrics.KILOMETERS),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().sortAscending().limit(200));
        var out = new ArrayList<Near>();
        if (found == null) {
            return out;
        }
        long cutoff = System.currentTimeMillis() - OFFLINE_AFTER_MS;
        for (var r : found) {
            String id = r.getContent().getName();
            Double seen = redis.opsForZSet().score("riders:seen", id);
            if (seen != null && seen >= cutoff) {
                out.add(new Near(id, r.getDistance().getValue() * 1000));
            }
        }
        return out;
    }

    @Scheduled(fixedDelay = 5000)
    void sweepOffline() {
        redis.execute(SWEEP, List.of("riders:seen", "riders:geo"),
                String.valueOf(System.currentTimeMillis() - OFFLINE_AFTER_MS));
    }
}
