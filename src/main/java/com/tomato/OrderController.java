package com.tomato;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    record Item(@Size(max = 100) String name,
                @JsonAlias("qty") @Min(1) @Max(100) Integer quantity,
                @DecimalMin("0") @DecimalMax("100000") Double price) {
        int quantityOrDefault() {
            return quantity == null ? 1 : quantity;
        }

        double priceOrDefault() {
            return price == null ? 199 : price;
        }
    }

    record Point(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                 @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    record NewOrder(@JsonProperty("restaurant_id") @JsonAlias("restaurantId") @NotNull UUID restaurantId,
                    @Size(min = 1, max = 50) List<@Valid Item> items,
                    @Valid Point delivery) {
        List<Item> itemsOrDefault() {
            return items == null ? List.of(new Item("Meal", 1, 199.0)) : items;
        }
    }

    record StatusChange(@NotNull @Pattern(regexp = "ACCEPTED|READY|PICKED_UP|DELIVERED|CANCELLED") String status) {
    }

    private final OrderService orders;
    private final TrackingService tracking;
    private final RateLimiter limiter;

    OrderController(OrderService orders, TrackingService tracking, RateLimiter limiter) {
        this.orders = orders;
        this.tracking = tracking;
        this.limiter = limiter;
    }

    @PostMapping
    ResponseEntity<Map<String, Object>> create(
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody NewOrder body, Authentication auth) {
        Caller caller = Caller.of(auth, "customer");
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Send an Idempotency-Key header (1-200 characters)");
        }
        limiter.check("orders:" + caller.id(), 600);
        var result = orders.create(caller.id(), key, body);
        return ResponseEntity.status(result.fresh() ? HttpStatus.CREATED : HttpStatus.OK).body(result.order());
    }

    @GetMapping("/{id}")
    Map<String, Object> get(@PathVariable UUID id, Authentication auth) {
        var out = orders.toJson(orders.visible(id, Caller.of(auth)));
        var live = tracking.event(id.toString(), "status");
        out.put("eta_seconds", live == null ? null : live.get("eta_seconds"));
        return out;
    }

    @PostMapping("/{id}/status")
    Map<String, Object> status(@PathVariable UUID id, @Valid @RequestBody StatusChange body, Authentication auth) {
        return orders.changeStatus(id, body.status(), Caller.of(auth));
    }
}
