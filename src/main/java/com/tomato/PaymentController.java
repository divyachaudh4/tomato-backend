package com.tomato;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
public class PaymentController {
    static final long TOLERANCE_SECONDS = 300;

    record Data(@JsonProperty("order_id") UUID orderId, BigDecimal amount) {
    }

    record Event(String id, String type, Data data) {
    }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final OrderService orders;
    private final String secret;

    PaymentController(JdbcTemplate db, TransactionTemplate tx, ObjectMapper json, OrderService orders,
                      @Value("${app.webhook-secret}") String secret) {
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.orders = orders;
        this.secret = secret;
    }

    static String sign(String secret, String t, byte[] raw) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((t + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(raw));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static void verify(String secret, String header, byte[] raw, long nowSeconds) {
        var parts = new HashMap<String, String>();
        for (String p : (header == null ? "" : header).split(",")) {
            String[] kv = p.trim().split("=", 2);
            if (kv.length == 2) {
                parts.put(kv[0], kv[1]);
            }
        }
        String t = parts.getOrDefault("t", ""), v1 = parts.getOrDefault("v1", "");
        if (!t.matches("\\d{1,12}") || !MessageDigest.isEqual(
                sign(secret, t, raw).getBytes(StandardCharsets.UTF_8), v1.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Signature check failed");
        }
        if (Math.abs(nowSeconds - Long.parseLong(t)) > TOLERANCE_SECONDS) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "STALE_SIGNATURE", "Timestamp outside tolerance");
        }
    }

    @PostMapping("/api/payments/webhook")
    Map<String, Object> webhook(@RequestHeader(value = "X-Signature", required = false) String signature,
                                @RequestBody byte[] raw) {
        verify(secret, signature, raw, System.currentTimeMillis() / 1000); // before parsing
        Event e;
        try {
            e = json.readValue(new String(raw, StandardCharsets.UTF_8), Event.class);
        } catch (Exception bad) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid event body");
        }
        if (e.id() == null || e.type() == null || e.data() == null || e.data().orderId() == null
                || e.data().amount() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Missing event fields");
        }
        if (!e.type().equals("payment.succeeded")) {
            return Map.of("received", true, "ignored", true);
        }
        UUID orderId = e.data().orderId();
        return tx.execute(status -> {
            // the dedupe record and its effect commit together, or neither does
            int fresh = db.update("INSERT INTO payment_events(id,order_id,amount) VALUES(?,?,?) "
                    + "ON CONFLICT DO NOTHING", e.id(), orderId, e.data().amount());
            if (fresh == 0) {
                return Map.<String, Object>of("received", true, "duplicate", true);
            }
            var o = orders.find(orderId, true);
            if (((BigDecimal) o.get("total")).compareTo(e.data().amount()) != 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "AMOUNT_MISMATCH",
                        "Amount does not match the order total");
            }
            if (!(Boolean) o.get("paid")) {
                db.update("UPDATE orders SET paid=true WHERE id=?", orderId);
                orders.logEvent(orderId, "PAID");
            }
            return Map.<String, Object>of("received", true, "duplicate", false);
        });
    }
}
