package com.fancode.aggregator.provider.a;

import com.fancode.aggregator.ingestion.api.IngestionException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice(assignableTypes = ProviderAWebhookController.class)
public class WebhookExceptionHandler {
    @ExceptionHandler(IngestionException.class)
    ResponseEntity<Map<String, String>> invalid(IngestionException failure,
            @RequestAttribute(WebhookAttempt.ATTRIBUTE) WebhookAttempt attempt) {
        failure.matchId().ifPresent(attempt::recordMatchId);
        return ResponseEntity.status(failure.isConflict() ? 409 : 400)
                .body(Map.of("error", failure.isConflict() ? "delivery_id_conflict" : "invalid_update"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> malformed() {
        return ResponseEntity.badRequest().body(Map.of("error", "invalid_json"));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<Map<String, String>> databaseUnavailable() {
        return ResponseEntity.status(503).header("Retry-After", "1")
                .body(Map.of("error", "temporary_database_failure"));
    }
}
