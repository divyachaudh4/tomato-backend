package com.tomato;

import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Every error has the same shape: {"error":{"code","message"}}. */
@RestControllerAdvice
public class ErrorHandler {

    static Map<String, Object> body(String code, String message) {
        return Map.of("error", Map.of("code", code, "message", message));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> api(ApiException e) {
        return ResponseEntity.status(e.status).body(body(e.code, e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> invalid(MethodArgumentNotValidException e) {
        var f = e.getBindingResult().getAllErrors().get(0);
        return ResponseEntity.badRequest().body(body("VALIDATION_ERROR", f.getDefaultMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(body("VALIDATION_ERROR", "Invalid JSON body"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<?> badParameter(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest().body(body("VALIDATION_ERROR", "Invalid value for " + e.getName()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> other(Exception e) {
        if (e instanceof ErrorResponse er) {
            return ResponseEntity.status(er.getStatusCode()).body(body("HTTP_ERROR", "Request failed"));
        }
        LoggerFactory.getLogger(ErrorHandler.class).error("unhandled", e);
        return ResponseEntity.internalServerError().body(body("INTERNAL_ERROR", "Something went wrong"));
    }
}
