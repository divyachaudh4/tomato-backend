package com.tomato;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;

record Caller(UUID id, String role) {

    static Caller of(Authentication auth, String... allowed) {
        String role = auth.getAuthorities().iterator().next().getAuthority().substring("ROLE_".length());
        if (allowed.length > 0 && !List.of(allowed).contains(role)) {
            throw forbidden();
        }
        return new Caller((UUID) auth.getPrincipal(), role);
    }

    static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You are not allowed to do this");
    }
}
