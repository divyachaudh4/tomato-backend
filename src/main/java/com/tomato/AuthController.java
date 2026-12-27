package com.tomato;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    record Register(
            // admin is deliberately not allowed here
            @NotNull @Pattern(regexp = "customer|restaurant|rider", message = "invalid role") String role,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Email String email,
            @NotNull @Size(min = 8, max = 72, message = "password must be 8-72 characters") String password,
            @DecimalMin("-85") @DecimalMax("85") Double lat,
            @DecimalMin("-180") @DecimalMax("180") Double lng,
            @Min(1) @Max(10) Integer capacity) {
    }

    record Login(@NotBlank String email, @NotBlank String password) {
    }

    private final JdbcTemplate db;
    private final PasswordEncoder encoder;
    private final JwtService jwt;

    AuthController(JdbcTemplate db, PasswordEncoder encoder, JwtService jwt) {
        this.db = db;
        this.encoder = encoder;
        this.jwt = jwt;
    }

    /** Admins cannot self-register; one is seeded from the environment. */
    @Value("${app.admin-email:}")
    private String adminEmail;
    @Value("${app.admin-password:}")
    private String adminPassword;

    @EventListener(ApplicationReadyEvent.class)
    void seedAdmin() {
        if (!adminEmail.isBlank() && !adminPassword.isBlank()) {
            db.update("INSERT INTO users(id,role,name,email,password_hash) VALUES(?,'admin','admin',?,?) "
                            + "ON CONFLICT (email) DO NOTHING",
                    UUID.randomUUID(), adminEmail.toLowerCase(), encoder.encode(adminPassword));
        }
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> register(@Valid @RequestBody Register r) {
        if (r.role().equals("restaurant") && (r.lat() == null || r.lng() == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "restaurants need lat and lng");
        }
        UUID id = UUID.randomUUID();
        int rows = db.update("INSERT INTO users(id,role,name,email,password_hash,lat,lng) "
                        + "VALUES(?,?,?,?,?,?,?) ON CONFLICT (email) DO NOTHING",
                id, r.role(), r.name(), r.email().toLowerCase(), encoder.encode(r.password()), r.lat(), r.lng());
        if (rows == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "Email already registered");
        }
        if (r.role().equals("rider")) {
            db.update("INSERT INTO riders(id,capacity) VALUES(?,?)", id, r.capacity() == null ? 2 : r.capacity());
        }
        return Map.of("id", id, "role", r.role(), "token", jwt.create(id, r.role()));
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody Login l) {
        var rows = db.queryForList("SELECT id,role,password_hash FROM users WHERE email=?",
                l.email().toLowerCase());
        if (rows.isEmpty() || !encoder.matches(l.password(), (String) rows.get(0).get("password_hash"))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Wrong email or password");
        }
        UUID id = (UUID) rows.get(0).get("id");
        String role = (String) rows.get(0).get("role");
        return Map.of("id", id, "role", role, "token", jwt.create(id, role));
    }
}
