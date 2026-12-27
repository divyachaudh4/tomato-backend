package com.tomato;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Race test against a running server: BASE_URL=http://localhost:8080 mvn test -Dtest=DispatchRaceIT */
@EnabledIfEnvironmentVariable(named = "BASE_URL", matches = "http.+")
class DispatchRaceIT {
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> post(String path, String token, String body) {
        var req = HttpRequest.newBuilder(URI.create(System.getenv("BASE_URL") + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        try {
            return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> values(String json, String field) {
        return Pattern.compile("\"" + field + "\":\"([^\"]+)\"").matcher(json).results()
                .map(m -> m.group(1)).toList();
    }

    @Test
    void parallelRegistrationOfOneEmailCreatesOneUser() {
        String body = "{\"role\":\"customer\",\"name\":\"a\",\"email\":\"" + UUID.randomUUID()
                + "@x.io\",\"password\":\"password123\"}";
        var codes = IntStream.range(0, 10).parallel()
                .mapToObj(i -> post("/api/auth/register", null, body).statusCode()).toList();
        assertEquals(1, codes.stream().filter(c -> c == 201).count());
    }

    @Test
    void parallelIdempotentCreationMakesOneOrder() {
        String actors = post("/api/eval/actors", null,
                "{\"riders\":0,\"restaurants\":1,\"customers\":1,\"near\":{\"lat\":10,\"lng\":10}}").body();
        var ids = values(actors, "id");
        var tokens = values(actors, "token");
        // the response lists each id next to its token; pick the restaurant id and the customer token
        String restaurantId = values(actors.substring(actors.indexOf("\"restaurants\"")), "id").get(0);
        String customer = values(actors.substring(actors.indexOf("\"customers\"")), "token").get(0);
        assertEquals(2, ids.size());
        assertEquals(2, tokens.size());
        String key = UUID.randomUUID().toString();
        var created = IntStream.range(0, 10).parallel().mapToObj(i -> {
            var req = HttpRequest.newBuilder(URI.create(System.getenv("BASE_URL") + "/api/orders"))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + customer)
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"restaurant_id\":\"" + restaurantId + "\"}"))
                    .build();
            try {
                return http.send(req, HttpResponse.BodyHandlers.ofString());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toList();
        assertEquals(1, created.stream().filter(r -> r.statusCode() == 201).count());
        assertTrue(created.stream().allMatch(r -> r.statusCode() == 200 || r.statusCode() == 201));
    }
}
