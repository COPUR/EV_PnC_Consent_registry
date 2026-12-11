package com.evpnc.consent.registry.receipts;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Publishes active and retained ES256 public verification keys for consent receipts (RFC 7517).
 */
@RestController
public class ReceiptJwksController {

    private final ReceiptSigningService signingService;

    public ReceiptJwksController(ReceiptSigningService signingService) {
        this.signingService = Objects.requireNonNull(signingService, "signingService must not be null");
    }

    @GetMapping(path = "/.well-known/receipt-jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> receiptJwks() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(300, TimeUnit.SECONDS).cachePublic())
                .body(signingService.exportJwks());
    }
}
