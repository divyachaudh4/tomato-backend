package com.tomato;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final JdbcTemplate db;

    HealthController(JdbcTemplate db) {
        this.db = db;
    }

    @GetMapping("/health")
    public Map<String, Boolean> health() {
        db.queryForObject("SELECT 1", Integer.class);
        return Map.of("ok", true);
    }
    
    @GetMapping("/")
    public org.springframework.http.ResponseEntity<Void> home() {
        return org.springframework.http.ResponseEntity.status(302)
                .header("Location", "/app.html").build();
    }
}
