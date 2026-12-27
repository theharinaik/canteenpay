package com.canteenpay.service;

import com.canteenpay.config.RazorpayProperties;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.Refund;
import com.canteenpay.entity.WebhookEvent;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import com.canteenpay.repository.WebhookEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String CURRENCY_INR = "INR";
    private static final int MAX_EVENT_TYPE_LENGTH = 100;

    private final String webhookSecret;
    private final ObjectMapper objectMapper;
    private final WebhookEventRepository webhookEventRepository;
    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final RefundRepository refundRepository;
    private final RefundReconciler refundReconciler;
    private final TransactionTemplate transactionTemplate;

    public WebhookService(
            RazorpayProperties properties,
            ObjectMapper objectMapper,
            WebhookEventRepository webhookEventRepository,
            PaymentRepository paymentRepository,
            OrderRepository orderRepository,
            RefundRepository refundRepository,
            RefundReconciler refundReconciler,
            TransactionTemplate transactionTemplate) {
        this.webhookSecret = properties.getWebhookSecret() == null ? "" : properties.getWebhookSecret().trim();
        this.objectMapper = objectMapper;
        this.webhookEventRepository = webhookEventRepository;
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.refundRepository = refundRepository;
        this.refundReconciler = refundReconciler;
        this.transactionTemplate = transactionTemplate;

        if (this.webhookSecret.isEmpty()) {
            log.info("Webhook config: configured=no, length=0, fingerprint=none");
            log.warn("RAZORPAY_WEBHOOK_SECRET is not set. POST /webhooks/razorpay will respond with HTTP 503 until configured.");
        } else {
            log.info(
                "Webhook config: configured=yes, length={}, fingerprint={}",
                this.webhookSecret.length(),
                computeSecretFingerprint(this.webhookSecret)
            );
        }
    }

    public static String computeSecretFingerprint(String secret) {
        if (secret == null || secret.isEmpty()) {
            return "none";
        }
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] hash = sha256.digest(secret.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 8);
        } catch (GeneralSecurityException ex) {
            return "error";
        }
    }

    public boolean isConfigured() {
        return !this.webhookSecret.isEmpty();
    }

    /**
     * Verifies X-Razorpay-Signature as HMAC-SHA256 hex digest of the exact raw request body bytes,
     * using a constant-time comparison. Never logs the raw body, signature, or secret.
     */
    public boolean verifySignature(byte[] rawBody, String signatureHeader) {
        if (this.webhookSecret.isEmpty() || rawBody == null || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(this.webhookSecret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            byte[] expectedBytes = mac.doFinal(rawBody);
            String expectedHex = HexFormat.of().formatHex(expectedBytes);

            byte[] a = expectedHex.getBytes(StandardCharsets.UTF_8);
            byte[] b = signatureHeader.trim().getBytes(StandardCharsets.UTF_8);
            return MessageDigest.isEqual(a, b);
        } catch (GeneralSecurityException ex) {
            log.warn("Webhook HMAC-SHA256 verification failed (exception={})", ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Processes a signature-verified Razorpay webhook event atomically inside one DB transaction.
     * Never calls any Razorpay API, and never logs the raw body, signature, or secret.
     */
    public WebhookResult processVerifiedEvent(String eventId, byte[] rawBody) {
        ParsedEvent parsed = parsePayload(rawBody);
        String eventType = parsed.eventType();

        try {
            WebhookResult result = transactionTemplate.execute(status -> {
                if (webhookEventRepository.existsByEventId(eventId)) {
                    return new WebhookResult(WebhookOutcome.DUPLICATE, eventType, null);
                }

                Instant now = Instant.now();
                WebhookEvent eventRecord = new WebhookEvent(eventId, eventType, now);
                eventRecord.markProcessed(now);
                webhookEventRepository.saveAndFlush(eventRecord);

                if (!parsed.validJson()) {
                    log.warn("Webhook payload was malformed or missing event type (eventId={}, eventType={})", eventId, eventType);
                    return new WebhookResult(WebhookOutcome.MALFORMED_JSON, eventType, null);
                }

                return switch (eventType) {
                    case "payment.captured" -> handlePaymentCaptured(eventId, eventType, parsed.root());
                    case "order.paid" -> handleOrderPaid(eventId, eventType, parsed.root());
                    case "payment.failed" -> handlePaymentFailed(eventId, eventType, parsed.root());
                    case "refund.processed", "refund.failed" -> handleRefundEvent(eventId, eventType, parsed.root());
                    default -> new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, null);
                };
            });

            return result != null ? result : new WebhookResult(WebhookOutcome.RETRYABLE_ERROR, eventType, null);
        } catch (DataIntegrityViolationException ex) {
            // Check OUTSIDE the rolled-back transaction whether another delivery saved this exact eventId.
            if (isEventAlreadyRecorded(eventId)) {
                return new WebhookResult(WebhookOutcome.DUPLICATE, eventType, null);
            }
            log.warn(
                "Webhook database constraint error (eventId={}, eventType={}, exception={})",
                eventId, eventType, ex.getClass().getSimpleName()
            );
            return new WebhookResult(WebhookOutcome.RETRYABLE_ERROR, eventType, null);
        } catch (PessimisticLockingFailureException | LockTimeoutException | PessimisticLockException
                 | ObjectOptimisticLockingFailureException | OptimisticLockException ex) {
            // Entire transaction (including webhook_events row) was rolled back so Razorpay retries cleanly.
            log.warn(
                "Webhook lock conflict, asking Razorpay to retry (eventId={}, eventType={}, exception={})",
                eventId, eventType, ex.getClass().getSimpleName()
            );
            return new WebhookResult(WebhookOutcome.RETRYABLE_ERROR, eventType, null);
        } catch (RuntimeException ex) {
            log.warn(
                "Webhook internal error, asking Razorpay to retry (eventId={}, eventType={}, exception={})",
                eventId, eventType, ex.getClass().getSimpleName()
            );
            return new WebhookResult(WebhookOutcome.RETRYABLE_ERROR, eventType, null);
        }
    }

    private WebhookResult handlePaymentCaptured(String eventId, String eventType, JsonNode root) {
        JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
        PaymentFields fields = extractPaymentFields(paymentEntity);
        if (fields == null) {
            log.warn("Webhook missing required payment fields (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.MALFORMED_JSON, eventType, null);
        }
        return applyCapturedPayment(eventId, eventType, fields);
    }

    private WebhookResult handleOrderPaid(String eventId, String eventType, JsonNode root) {
        JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
        PaymentFields fields = extractPaymentFields(paymentEntity);
        if (fields == null) {
            log.warn("Webhook order.paid missing payment entity details (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.MALFORMED_JSON, eventType, null);
        }

        JsonNode orderIdNode = root.path("payload").path("order").path("entity").path("id");
        if (orderIdNode.isTextual() && !orderIdNode.asText().isBlank()
                && !orderIdNode.asText().trim().equals(fields.razorpayOrderId())) {
            log.warn("Webhook order.paid order id mismatch inside payload (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.AMOUNT_MISMATCH, eventType, null);
        }

        return applyCapturedPayment(eventId, eventType, fields);
    }

    private WebhookResult applyCapturedPayment(String eventId, String eventType, PaymentFields fields) {
        if (!"captured".equalsIgnoreCase(fields.status())) {
            log.warn("Ignoring unconfirmed payment (eventId={}, eventType={}, orderId={})",
                eventId.replaceAll("[^A-Za-z0-9_-]", "_"), eventType,
                fields.razorpayOrderId().matches("[A-Za-z0-9_-]{1,100}") ? fields.razorpayOrderId() : "invalid");
            return new WebhookResult(WebhookOutcome.IGNORED_PAYMENT_STATUS, eventType, null);
        }
        Payment paymentRef = paymentRepository.findByRazorpayOrderId(fields.razorpayOrderId()).orElse(null);
        if (paymentRef == null) {
            log.warn("Webhook received for unknown razorpay order (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.UNKNOWN_ORDER, eventType, null);
        }

        Order lockedOrder = orderRepository.findWithLockByPublicId(paymentRef.getOrder().getPublicId())
            .orElse(null);
        if (lockedOrder == null) {
            return new WebhookResult(WebhookOutcome.UNKNOWN_ORDER, eventType, null);
        }

        UUID orderPublicId = lockedOrder.getPublicId();
        Payment lockedPayment = paymentRepository.findByOrder(lockedOrder).orElse(null);
        if (lockedPayment == null || !fields.razorpayOrderId().equals(lockedPayment.getRazorpayOrderId())) {
            log.warn("Webhook payment record mismatch for order {} (eventId={}, eventType={})",
                orderPublicId, eventId, eventType);
            return new WebhookResult(WebhookOutcome.AMOUNT_MISMATCH, eventType, orderPublicId);
        }

        if (fields.amountPaise() != lockedOrder.getTotalPaise()
                || !CURRENCY_INR.equalsIgnoreCase(fields.currency())) {
            log.warn(
                "Webhook amount/currency mismatch for order {} (eventId={}, eventType={})",
                orderPublicId, eventId, eventType
            );
            return new WebhookResult(WebhookOutcome.AMOUNT_MISMATCH, eventType, orderPublicId);
        }

        if (lockedOrder.getStatus() == OrderStatus.PAID) {
            if (fields.razorpayPaymentId().equals(lockedPayment.getRazorpayPaymentId())) {
                return new WebhookResult(WebhookOutcome.PROCESSED, eventType, orderPublicId); // Already applied — idempotent no-op.
            }
            // Different payment ID on an already-PAID order: do NOT modify anything; alert for possible refund.
            log.warn(
                "Duplicate payment received for already PAID order {} (existingPaymentId={}, incomingPaymentId={})",
                orderPublicId,
                lockedPayment.getRazorpayPaymentId(),
                fields.razorpayPaymentId()
            );
            return new WebhookResult(WebhookOutcome.PROCESSED, eventType, orderPublicId);
        }

        if (lockedOrder.getStatus() != OrderStatus.CREATED) {
            log.warn(
                "Webhook ignored because order {} is in status {} (eventId={}, eventType={})",
                orderPublicId, lockedOrder.getStatus(), eventId, eventType
            );
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }

        if (paymentRepository.existsByRazorpayPaymentId(fields.razorpayPaymentId())) {
            log.warn(
                "Webhook payment ID already used on another order (order={}, eventId={}, eventType={})",
                orderPublicId, eventId, eventType
            );
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }

        lockedPayment.markCaptured(fields.razorpayPaymentId(), Payment.truncateMethod(fields.method()));
        lockedOrder.changeStatus(OrderStatus.PAID);

        paymentRepository.saveAndFlush(lockedPayment);
        orderRepository.saveAndFlush(lockedOrder);
        return new WebhookResult(WebhookOutcome.PROCESSED, eventType, orderPublicId);
    }

    private WebhookResult handlePaymentFailed(String eventId, String eventType, JsonNode root) {
        JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
        if (!paymentEntity.isObject()) {
            log.warn("Webhook payment.failed missing payment entity (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.MALFORMED_JSON, eventType, null);
        }
        String razorpayOrderId = textOrNull(paymentEntity.get("order_id"));
        if (razorpayOrderId == null) {
            log.warn("Webhook payment.failed missing order_id (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.MALFORMED_JSON, eventType, null);
        }

        Payment paymentRef = paymentRepository.findByRazorpayOrderId(razorpayOrderId).orElse(null);
        if (paymentRef == null) {
            log.warn("Webhook received for unknown razorpay order (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.UNKNOWN_ORDER, eventType, null);
        }

        Order lockedOrder = orderRepository.findWithLockByPublicId(paymentRef.getOrder().getPublicId())
            .orElse(null);
        if (lockedOrder == null) {
            return new WebhookResult(WebhookOutcome.UNKNOWN_ORDER, eventType, null);
        }

        UUID orderPublicId = lockedOrder.getPublicId();
        // Never move an order backwards; keep CREATED so the student can retry.
        if (lockedOrder.getStatus() != OrderStatus.CREATED) {
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }

        Payment lockedPayment = paymentRepository.findByOrder(lockedOrder).orElse(null);
        if (lockedPayment == null || "captured".equalsIgnoreCase(lockedPayment.getStatus())) {
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }

        // Deliberately does NOT store the failed attempt's razorpay_payment_id.
        lockedPayment.markFailedAttempt();
        paymentRepository.saveAndFlush(lockedPayment);
        return new WebhookResult(WebhookOutcome.PROCESSED, eventType, orderPublicId);
    }

    private WebhookResult handleRefundEvent(String eventId, String eventType, JsonNode root) {
        JsonNode refundEntity = root.path("payload").path("refund").path("entity");
        if (!refundEntity.isObject()) {
            log.warn("Webhook refund event missing refund entity (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.MALFORMED_JSON, eventType, null);
        }

        String refundId = textOrNull(refundEntity.get("id"));
        String paymentId = textOrNull(refundEntity.get("payment_id"));
        String currency = textOrNull(refundEntity.get("currency"));
        String status = textOrNull(refundEntity.get("status"));
        String receipt = textOrNull(refundEntity.get("receipt"));
        JsonNode amountNode = refundEntity.get("amount");

        if (refundId == null || paymentId == null || currency == null || status == null
                || amountNode == null || !amountNode.isIntegralNumber() || !amountNode.canConvertToLong()) {
            log.warn("Webhook refund event missing required fields (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.MALFORMED_JSON, eventType, null);
        }

        Payment paymentRef = paymentRepository.findByRazorpayPaymentId(paymentId).orElse(null);
        if (paymentRef == null) {
            log.warn("Webhook refund received for unknown payment (eventId={}, eventType={})", eventId, eventType);
            return new WebhookResult(WebhookOutcome.UNKNOWN_ORDER, eventType, null);
        }

        Order lockedOrder = orderRepository.findWithLockByPublicId(paymentRef.getOrder().getPublicId())
            .orElse(null);
        if (lockedOrder == null) {
            return new WebhookResult(WebhookOutcome.UNKNOWN_ORDER, eventType, null);
        }

        UUID orderPublicId = lockedOrder.getPublicId();
        Refund lockedRefund = refundRepository.findByOrder(lockedOrder).orElse(null);
        if (lockedRefund == null) {
            log.warn("Webhook refund received for order {} with no local refund row (eventId={}, eventType={})",
                orderPublicId, eventId, eventType);
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }

        // Re-check payment_id match under the order lock.
        Payment lockedPayment = paymentRepository.findByOrder(lockedOrder).orElse(null);
        if (lockedPayment == null || !paymentId.equals(lockedPayment.getRazorpayPaymentId())) {
            log.warn("Webhook refund payment mismatch for order {} (eventId={}, eventType={})",
                orderPublicId, eventId, eventType);
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }

        // If our local refund already has a razorpayRefundId, require it to match exactly.
        if (lockedRefund.getRazorpayRefundId() != null && !lockedRefund.getRazorpayRefundId().equals(refundId)) {
            log.warn("Webhook refund id mismatch for order {} (eventId={}, eventType={})", orderPublicId, eventId, eventType);
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }
        // When razorpayRefundId is not stored yet, require a non-null receipt matching our stored receipt
        // so manual dashboard refunds (null receipt) or wrong receipts never attach to this row.
        if (lockedRefund.getRazorpayRefundId() == null) {
            if (receipt == null || !receipt.equals(lockedRefund.getReceipt())) {
                log.warn("Webhook refund receipt missing or mismatched for order {} (eventId={}, eventType={})",
                    orderPublicId, eventId, eventType);
                return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
            }
        }

        String targetStatus = "refund.processed".equals(eventType) ? "processed" : "failed";
        if (!targetStatus.equalsIgnoreCase(status)) {
            log.warn("Webhook refund event status mismatch (eventId={}, eventType={}, orderPublicId={})",
                eventId, eventType, orderPublicId);
            return new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        }

        RefundReconciler.ReconcileResult reconcileResult = refundReconciler.reconcileLocked(
            lockedOrder,
            lockedRefund,
            refundId,
            amountNode.longValue(),
            currency,
            targetStatus
        );

        return switch (reconcileResult) {
            case PROCESSED, ALREADY_PROCESSED, FAILED -> new WebhookResult(WebhookOutcome.PROCESSED, eventType, orderPublicId);
            case MISMATCH -> new WebhookResult(WebhookOutcome.AMOUNT_MISMATCH, eventType, orderPublicId);
            case STILL_PENDING, IGNORED -> new WebhookResult(WebhookOutcome.IGNORED_EVENT_TYPE, eventType, orderPublicId);
        };
    }

    private boolean isEventAlreadyRecorded(String eventId) {
        try {
            Boolean exists = transactionTemplate.execute(status -> webhookEventRepository.existsByEventId(eventId));
            return Boolean.TRUE.equals(exists);
        } catch (RuntimeException ex) {
            log.warn("Webhook duplicate check failed (eventId={}, exception={})", eventId, ex.getClass().getSimpleName());
            return false;
        }
    }

    private ParsedEvent parsePayload(byte[] rawBody) {
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            if (root == null || !root.isObject()) {
                return new ParsedEvent("invalid", null, false);
            }
            String eventType = textOrNull(root.get("event"));
            if (eventType == null) {
                return new ParsedEvent("invalid", null, false);
            }
            return new ParsedEvent(truncate(eventType, MAX_EVENT_TYPE_LENGTH), root, true);
        } catch (IOException ex) {
            return new ParsedEvent("invalid", null, false);
        }
    }

    private PaymentFields extractPaymentFields(JsonNode paymentEntity) {
        if (paymentEntity == null || !paymentEntity.isObject()) {
            return null;
        }
        String paymentId = textOrNull(paymentEntity.get("id"));
        String orderId = textOrNull(paymentEntity.get("order_id"));
        String currency = textOrNull(paymentEntity.get("currency"));
        String status = textOrNull(paymentEntity.get("status"));
        String method = textOrNull(paymentEntity.get("method"));
        JsonNode amountNode = paymentEntity.get("amount");

        if (paymentId == null || orderId == null || currency == null
                || amountNode == null || !amountNode.isIntegralNumber() || !amountNode.canConvertToLong()) {
            return null;
        }

        return new PaymentFields(paymentId, orderId, amountNode.longValue(), currency, status, method);
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String trimmed = node.asText().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private record ParsedEvent(String eventType, JsonNode root, boolean validJson) {
    }

    private record PaymentFields(
        String razorpayPaymentId,
        String razorpayOrderId,
        long amountPaise,
        String currency,
        String status,
        String method
    ) {
    }

    public enum WebhookOutcome {
        PROCESSED,
        DUPLICATE,
        IGNORED_EVENT_TYPE,
        IGNORED_PAYMENT_STATUS,
        MALFORMED_JSON,
        UNKNOWN_ORDER,
        AMOUNT_MISMATCH,
        RETRYABLE_ERROR
    }

    public record WebhookResult(WebhookOutcome outcome, String eventType, UUID orderPublicId) {
    }
}
