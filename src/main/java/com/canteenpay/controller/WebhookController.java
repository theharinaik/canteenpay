package com.canteenpay.controller;

import com.canteenpay.service.WebhookService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/**
 * Receives asynchronous payment notifications from Razorpay.
 * Public, CSRF-exempt for this path ONLY, and authenticated via HMAC-SHA256 signature.
 */
@RestController
public class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);
    private static final int MAX_BODY_BYTES = 64 * 1024; // 64 KB hard cap
    private static final int MAX_EVENT_ID_LENGTH = 128;
    private static final int MAX_UA_LENGTH = 60;

    private static final String SIGNATURE_HEADER = "X-Razorpay-Signature";
    private static final String EVENT_ID_HEADER = "X-Razorpay-Event-Id";

    private final WebhookService webhookService;

    public WebhookController(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @PostMapping("/webhooks/razorpay")
    public ResponseEntity<Void> handleRazorpayWebhook(HttpServletRequest request) {
        String signature = request.getHeader(SIGNATURE_HEADER);
        String rawEventId = request.getHeader(EVENT_ID_HEADER);
        boolean sigPresent = signature != null && !signature.isBlank();
        boolean eventIdPresent = rawEventId != null && !rawEventId.isBlank();

        if (!webhookService.isConfigured()) {
            logWebhook(request, "NO_SECRET_503", HttpStatus.SERVICE_UNAVAILABLE.value(), -1, sigPresent, eventIdPresent, null, null, null);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }

        BodyReadResult readResult = readRawBodyLimited(request);
        if (readResult.tooLarge()) {
            logWebhook(request, "TOO_LARGE", HttpStatus.BAD_REQUEST.value(), readResult.bytesRead(), sigPresent, eventIdPresent, null, null, null);
            return ResponseEntity.badRequest().build();
        }
        if (readResult.ioError()) {
            logWebhook(request, "RETRYABLE_ERROR", HttpStatus.INTERNAL_SERVER_ERROR.value(), readResult.bytesRead(), sigPresent, eventIdPresent, null, null, null);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        byte[] rawBody = readResult.bytes();
        if (!sigPresent) {
            logWebhook(request, "MISSING_SIGNATURE", HttpStatus.BAD_REQUEST.value(), readResult.bytesRead(), false, eventIdPresent, null, null, null);
            return ResponseEntity.badRequest().build();
        }

        // Verify HMAC-SHA256 signature over the EXACT raw bytes BEFORE parsing any JSON.
        if (!webhookService.verifySignature(rawBody, signature)) {
            logWebhook(request, "BAD_SIGNATURE", HttpStatus.BAD_REQUEST.value(), readResult.bytesRead(), true, eventIdPresent, null, null, null);
            return ResponseEntity.badRequest().build();
        }

        if (!eventIdPresent || rawEventId.trim().length() > MAX_EVENT_ID_LENGTH) {
            logWebhook(request, "MISSING_EVENT_ID", HttpStatus.BAD_REQUEST.value(), readResult.bytesRead(), true, eventIdPresent, null, null, null);
            return ResponseEntity.badRequest().build();
        }
        String eventId = rawEventId.trim();

        WebhookService.WebhookResult result = webhookService.processVerifiedEvent(eventId, rawBody);
        if (result.outcome() == WebhookService.WebhookOutcome.IGNORED_PAYMENT_STATUS) {
            // The shared handler already logged the three permitted identifiers.
            return ResponseEntity.ok().build();
        }
        HttpStatus status = result.outcome() == WebhookService.WebhookOutcome.RETRYABLE_ERROR
            ? HttpStatus.INTERNAL_SERVER_ERROR
            : HttpStatus.OK;

        // Safe to log eventId, eventType, and orderPublicId ONLY after signature verification passed.
        logWebhook(
            request,
            result.outcome().name(),
            status.value(),
            readResult.bytesRead(),
            true,
            true,
            eventId,
            result.eventType(),
            result.orderPublicId()
        );
        return ResponseEntity.status(status).build();
    }

    /**
     * Returns 405 directly (without sendError -> /error dispatch) so anonymous non-POST requests
     * never get redirected to /login by Spring Security.
     */
    @RequestMapping(
        value = "/webhooks/razorpay",
        method = {
            RequestMethod.GET,
            RequestMethod.HEAD,
            RequestMethod.PUT,
            RequestMethod.DELETE,
            RequestMethod.PATCH,
            RequestMethod.OPTIONS
        }
    )
    public ResponseEntity<Void> rejectNonPost(HttpServletRequest request) {
        boolean sigPresent = notBlank(request.getHeader(SIGNATURE_HEADER));
        boolean eventIdPresent = notBlank(request.getHeader(EVENT_ID_HEADER));
        logWebhook(request, "METHOD_NOT_ALLOWED", HttpStatus.METHOD_NOT_ALLOWED.value(), 0, sigPresent, eventIdPresent, null, null, null);
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .header("Allow", "POST")
            .build();
    }

    /**
     * Logs request metadata for outcomes other than ignored payment status. Never logs raw bodies, secrets, or signature values.
     */
    private void logWebhook(
            HttpServletRequest request,
            String outcome,
            int httpStatus,
            int bytesRead,
            boolean sigPresent,
            boolean eventIdPresent,
            String verifiedEventId,
            String verifiedEventType,
            UUID verifiedOrderPublicId) {
        String remote = resolveClientIp(request);
        String ua = sanitizeAndTruncate(request.getHeader("User-Agent"), MAX_UA_LENGTH);
        String contentType = sanitizeAndTruncate(request.getContentType(), 80);
        long contentLength = request.getContentLengthLong();

        if (verifiedEventId != null) {
            log.info(
                "Webhook request: outcome={}, status={}, method={}, remote={}, ua=\"{}\", contentType=\"{}\", contentLength={}, bytesRead={}, sigPresent={}, eventIdPresent={}, eventId={}, eventType={}, orderPublicId={}",
                outcome, httpStatus, request.getMethod(), remote, ua, contentType, contentLength, bytesRead,
                sigPresent ? "yes" : "no",
                eventIdPresent ? "yes" : "no",
                sanitizeAndTruncate(verifiedEventId, MAX_EVENT_ID_LENGTH),
                sanitizeAndTruncate(verifiedEventType, 100),
                verifiedOrderPublicId == null ? "none" : verifiedOrderPublicId
            );
        } else {
            log.info(
                "Webhook request: outcome={}, status={}, method={}, remote={}, ua=\"{}\", contentType=\"{}\", contentLength={}, bytesRead={}, sigPresent={}, eventIdPresent={}",
                outcome, httpStatus, request.getMethod(), remote, ua, contentType, contentLength, bytesRead,
                sigPresent ? "yes" : "no",
                eventIdPresent ? "yes" : "no"
            );
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (notBlank(forwarded)) {
            int comma = forwarded.indexOf(',');
            String first = comma >= 0 ? forwarded.substring(0, comma) : forwarded;
            return sanitizeAndTruncate(first, 64);
        }
        String cfIp = request.getHeader("CF-Connecting-IP");
        if (notBlank(cfIp)) {
            return sanitizeAndTruncate(cfIp, 64);
        }
        return sanitizeAndTruncate(request.getRemoteAddr(), 64);
    }

    /**
     * Reads exact raw bytes from the request input stream while enforcing the 64 KB limit.
     * Does not trust Content-Length alone.
     */
    private BodyReadResult readRawBodyLimited(HttpServletRequest request) {
        try (InputStream in = request.getInputStream();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_BODY_BYTES) {
                    return new BodyReadResult(null, total, true, false);
                }
                out.write(buffer, 0, read);
            }
            return new BodyReadResult(out.toByteArray(), total, false, false);
        } catch (IOException ex) {
            log.warn("Could not read Razorpay webhook body (exception={})", ex.getClass().getSimpleName());
            return new BodyReadResult(null, -1, false, true);
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String sanitizeAndTruncate(String value, int maxLen) {
        if (value == null) {
            return "none";
        }
        String cleaned = value.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.isEmpty()) {
            return "none";
        }
        return cleaned.length() <= maxLen ? cleaned : cleaned.substring(0, maxLen);
    }

    private record BodyReadResult(byte[] bytes, int bytesRead, boolean tooLarge, boolean ioError) {
    }
}
