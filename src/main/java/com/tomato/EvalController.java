package com.tomato;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Test hooks. Exist only when EVAL_HOOKS=true. */
@RestController
@ConditionalOnProperty(name = "app.eval-hooks", havingValue = "true")
public class EvalController {

    record Near(@NotNull Double lat, @NotNull Double lng) {
    }

    record Actors(@Min(0) @Max(2000) int riders, @Min(0) @Max(2000) int restaurants,
                  @Min(0) @Max(2000) int customers, @NotNull @Valid Near near,
                  @JsonProperty("rider_capacity") @Min(1) @Max(10) Integer riderCapacity) {
    }

    private final JdbcTemplate db;
    private final JwtService jwt;

    EvalController(JdbcTemplate db, JwtService jwt) {
        this.db = db;
        this.jwt = jwt;
    }

    @PostMapping("/api/eval/actors")
    @Transactional
    public Map<String, Object> actors(@Valid @RequestBody Actors a) {
        int capacity = a.riderCapacity() == null ? 2 : a.riderCapacity();
        return Map.of(
                "riders", create("rider", a.riders(), a.near(), capacity),
                "restaurants", create("restaurant", a.restaurants(), a.near(), capacity),
                "customers", create("customer", a.customers(), a.near(), capacity));
    }

    private List<Map<String, Object>> create(String role, int count, Near near, int capacity) {
        var out = new ArrayList<Map<String, Object>>();
        var random = ThreadLocalRandom.current();
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            db.update("INSERT INTO users(id,role,name,lat,lng) VALUES(?,?,?,?,?)", id, role, role + "-" + (i + 1),
                    near.lat() + random.nextDouble(-0.003, 0.003), near.lng() + random.nextDouble(-0.003, 0.003));
            var item = new LinkedHashMap<String, Object>();
            item.put("id", id);
            item.put("token", jwt.create(id, role));
            if (role.equals("rider")) {
                db.update("INSERT INTO riders(id,capacity) VALUES(?,?)", id, capacity);
                item.put("capacity", capacity);
            }
            out.add(item);
        }
        return out;
    }
}
