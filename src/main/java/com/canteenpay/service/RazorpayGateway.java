package com.canteenpay.service;

import com.canteenpay.config.RazorpayProperties;
import com.razorpay.Order;
import com.razorpay.Payment;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import com.razorpay.Refund;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Real Razorpay implementation using the official Razorpay Java SDK.
 * Active outside the "test" profile so automated tests never touch Razorpay.
 *
 * Note on timeouts: razorpay-java 1.4.10 uses OkHttp internally with a
 * 10-second connect timeout and 60-second read/write timeouts.
 */
@Component
@Profile("!test")
public class RazorpayGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(RazorpayGateway.class);
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String CURRENCY_INR = "INR";

    private final RazorpayClient client;
    private final String keyId;
    private final String keySecret;

    public RazorpayGateway(RazorpayProperties properties) {
        this.keyId = properties.getKeyId() == null ? "" : properties.getKeyId().trim();
        this.keySecret = properties.getKeySecret() == null ? "" : properties.getKeySecret().trim();

        if (this.keyId.isEmpty() || this.keySecret.isEmpty()) {
            throw new IllegalStateException(
                "Missing Razorpay credentials! Please set RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET "
                    + "environment variables before starting CanteenPay."
            );
        }

        if (!this.keyId.startsWith("rzp_test_") || this.keyId.length() == 9) {
            throw new IllegalStateException("RAZORPAY_KEY_ID must be a Razorpay Test Mode key.");
        }

        try {
            this.client = new RazorpayClient(this.keyId, this.keySecret);
        } catch (RazorpayException ex) {
            log.warn("Razorpay client initialization failed (exception={})", ex.getClass().getSimpleName());
            throw new IllegalStateException("Could not initialize the Razorpay client.", ex);
        }
    }

    @Override
    public GatewayOrder createOrder(long amountPaise, String receipt, Map<String, String> notes) {
        try {
            JSONObject request = new JSONObject();
            request.put("amount", amountPaise);
            request.put("currency", CURRENCY_INR);
            request.put("receipt", receipt);
            if (notes != null && !notes.isEmpty()) {
                JSONObject notesJson = new JSONObject();
                notes.forEach(notesJson::put);
                request.put("notes", notesJson);
            }

            Order created = client.orders.create(request);
            return new GatewayOrder(
                created.get("id"),
                ((Number) created.get("amount")).longValue(),
                created.get("currency"),
                created.get("status")
            );
        } catch (RazorpayException | RuntimeException ex) {
            logGatewayFailure("createOrder", ex);
            throw new PaymentGatewayException("Could not start payment right now. Please try again shortly.", ex);
        }
    }

    @Override
    public List<GatewayPayment> fetchOrderPayments(String orderId) {
        try {
            return client.orders.fetchPayments(orderId).stream().map(RazorpayGateway::toGatewayPayment).toList();
        } catch (RazorpayException | RuntimeException ex) {
            logGatewayFailure("fetchOrderPayments", ex);
            throw new PaymentGatewayException("Could not retrieve order payments.", ex);
        }
    }

    private static GatewayPayment toGatewayPayment(Payment payment) {
        Object methodObj = payment.get("method");
        Object orderIdObj = payment.get("order_id");
        return new GatewayPayment(
            payment.get("id"),
            orderIdObj == null ? null : orderIdObj.toString(),
            ((Number) payment.get("amount")).longValue(),
            payment.get("currency"),
            payment.get("status"),
            methodObj == null ? null : methodObj.toString()
        );
    }

    @Override
    public GatewayPayment fetchPayment(String paymentId) {
        try {
            Payment payment = client.payments.fetch(paymentId);
            return toGatewayPayment(payment);
        } catch (RazorpayException | RuntimeException ex) {
            logGatewayFailure("fetchPayment", ex);
            throw new PaymentGatewayException("Could not confirm payment status right now. Please try again shortly.", ex);
        }
    }

    @Override
    public GatewayRefund refundPayment(String paymentId, long amountPaise, String receipt, Map<String, String> notes) {
        try {
            JSONObject request = new JSONObject();
            request.put("amount", amountPaise);
            request.put("receipt", receipt);
            if (notes != null && !notes.isEmpty()) {
                JSONObject notesJson = new JSONObject();
                notes.forEach(notesJson::put);
                request.put("notes", notesJson);
            }

            Refund refund = client.payments.refund(paymentId, request);
            return toGatewayRefund(refund);
        } catch (RazorpayException ex) {
            logGatewayFailure("refundPayment", ex);
            boolean isClientRejection = ex.getStatusCode() >= 400 && ex.getStatusCode() < 500;
            String message = isClientRejection
                ? "Razorpay rejected this refund request. Please verify the payment and try again."
                : "Refund submitted, please check status in a moment.";
            throw new PaymentGatewayException(message, ex, isClientRejection);
        } catch (RuntimeException ex) {
            logGatewayFailure("refundPayment", ex);
            throw new PaymentGatewayException("Refund submitted, please check status in a moment.", ex, false);
        }
    }

    @Override
    public GatewayRefund fetchRefund(String refundId) {
        try {
            Refund refund = client.refunds.fetch(refundId);
            return toGatewayRefund(refund);
        } catch (RazorpayException | RuntimeException ex) {
            logGatewayFailure("fetchRefund", ex);
            throw new PaymentGatewayException("Could not check refund status right now. Please try again shortly.", ex);
        }
    }

    @Override
    public List<GatewayRefund> fetchRefundsForPayment(String paymentId) {
        try {
            List<Refund> refunds = client.refunds.fetchMultipleRefund(paymentId);
            return refunds.stream().map(RazorpayGateway::toGatewayRefund).toList();
        } catch (RazorpayException | RuntimeException ex) {
            logGatewayFailure("fetchRefundsForPayment", ex);
            throw new PaymentGatewayException("Could not check existing refunds right now. Please try again shortly.", ex);
        }
    }

    private static GatewayRefund toGatewayRefund(Refund refund) {
        Object receiptObj = refund.get("receipt");
        Object paymentIdObj = refund.get("payment_id");
        Object statusObj = refund.get("status");
        Object currencyObj = refund.get("currency");
        return new GatewayRefund(
            refund.get("id"),
            paymentIdObj == null ? null : paymentIdObj.toString(),
            ((Number) refund.get("amount")).longValue(),
            currencyObj == null ? null : currencyObj.toString(),
            statusObj == null ? null : statusObj.toString(),
            receiptObj == null ? null : receiptObj.toString()
        );
    }

    @Override
    public boolean verifySignature(String razorpayOrderId, String razorpayPaymentId, String razorpaySignature) {
        return verifyHmacSha256Signature(razorpayOrderId, razorpayPaymentId, razorpaySignature, this.keySecret);
    }

    /**
     * Computes HMAC-SHA256 of "orderId|paymentId" using keySecret and compares in constant time.
     */
    public static boolean verifyHmacSha256Signature(
            String razorpayOrderId,
            String razorpayPaymentId,
            String razorpaySignature,
            String secret) {
        if (isBlank(razorpayOrderId) || isBlank(razorpayPaymentId) || isBlank(razorpaySignature) || isBlank(secret)) {
            return false;
        }
        try {
            String payload = razorpayOrderId + "|" + razorpayPaymentId;
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            byte[] expectedBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            String expectedHex = HexFormat.of().formatHex(expectedBytes);

            byte[] a = expectedHex.getBytes(StandardCharsets.UTF_8);
            byte[] b = razorpaySignature.trim().getBytes(StandardCharsets.UTF_8);
            return MessageDigest.isEqual(a, b);
        } catch (GeneralSecurityException ex) {
            log.warn("HMAC-SHA256 signature check failed (exception={})", ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Logs safe diagnostic metadata only: never logs keys, secrets, headers, signatures, or full responses.
     */
    static void logGatewayFailure(String operation, Exception ex) {
        if (ex instanceof RazorpayException rzpEx) {
            String code = rzpEx.getCode();
            String description = rzpEx.getDescription();
            int statusCode = rzpEx.getStatusCode();
            log.warn(
                "Razorpay {} failed (exception={}, httpStatus={}, code={}, description={})",
                operation,
                rzpEx.getClass().getSimpleName(),
                statusCode > 0 ? statusCode : "n/a",
                code != null && code.matches("(BAD_REQUEST|SERVER|GATEWAY)_ERROR") ? code : "n/a",
                safeDescription(description)
            );
            return;
        }
        log.warn("Razorpay {} failed (exception={})", operation, ex.getClass().getSimpleName());
    }

    @Override
    public String getPublicKeyId() {
        return this.keyId;
    }

    // Provider text can echo arbitrary input. Keep only known diagnostic words.
    private static String safeDescription(String description) {
        if (isBlank(description) || description.matches("(?s).*[{}\\[\\]<>].*")) {
            return "n/a";
        }
        String clean = description.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "").trim();
        StringBuilder result = new StringBuilder();
        for (String word : clean.split("\\s+")) {
            if (!result.isEmpty()) {
                result.append(' ');
            }
            result.append(switch (word.toLowerCase(java.util.Locale.ROOT)) {
                case "the", "is", "was", "not", "a", "an", "for", "this", "already", "has", "been",
                     "payment", "order", "refund", "amount", "currency", "receipt", "request", "server",
                     "invalid", "failed", "error", "authentication", "captured", "processed", "duplicate",
                     "required", "missing", "found", "timeout", "please", "try", "again", "later" -> word;
                default -> "[redacted]";
            });
            if (result.length() >= 100) {
                return result.substring(0, 100);
            }
        }
        return result.toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
