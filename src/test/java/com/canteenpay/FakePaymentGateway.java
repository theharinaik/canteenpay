package com.canteenpay;

import com.canteenpay.service.PaymentGateway;
import com.canteenpay.service.RazorpayGateway;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory fake payment gateway active ONLY under the "test" profile.
 * Tests never call Razorpay over the network.
 */
@Component
@Profile("test")
public class FakePaymentGateway implements PaymentGateway {

    public static final String FAKE_PUBLIC_KEY_ID = "rzp_test_fake_key_id";
    public static final String FAKE_KEY_SECRET = "fake_test_only_secret_never_in_html";

    private final AtomicInteger orderSeq = new AtomicInteger(1);
    private final AtomicInteger refundSeq = new AtomicInteger(1);
    private final AtomicInteger createOrderCalls = new AtomicInteger(0);
    private final AtomicInteger refundCalls = new AtomicInteger(0);
    private final AtomicLong lastCreatedAmountPaise = new AtomicLong(0);
    private final AtomicLong lastRefundAmountPaise = new AtomicLong(0);
    private final Map<String, GatewayPayment> paymentsById = new ConcurrentHashMap<>();
    private final Map<String, GatewayRefund> refundsById = new ConcurrentHashMap<>();
    private volatile Runnable onCreateOrderHook;
    private volatile Runnable onRefundHook;
    private volatile String nextRefundStatus = "processed";
    private volatile RuntimeException nextRefundException;

    public void reset() {
        createOrderCalls.set(0);
        refundCalls.set(0);
        lastCreatedAmountPaise.set(0);
        lastRefundAmountPaise.set(0);
        paymentsById.clear();
        refundsById.clear();
        onCreateOrderHook = null;
        onRefundHook = null;
        nextRefundStatus = "processed";
        nextRefundException = null;
    }

    public void setOnRefundHook(Runnable hook) {
        this.onRefundHook = hook;
    }

    public int getRefundCalls() {
        return refundCalls.get();
    }

    public long getLastRefundAmountPaise() {
        return lastRefundAmountPaise.get();
    }

    public void setNextRefundStatus(String status) {
        this.nextRefundStatus = status;
    }

    public void setNextRefundException(RuntimeException ex) {
        this.nextRefundException = ex;
    }

    public void stubRefund(GatewayRefund refund) {
        refundsById.put(refund.id(), refund);
    }

    public void setOnCreateOrderHook(Runnable hook) {
        this.onCreateOrderHook = hook;
    }

    public int getCreateOrderCalls() {
        return createOrderCalls.get();
    }

    public long getLastCreatedAmountPaise() {
        return lastCreatedAmountPaise.get();
    }

    public void stubPayment(GatewayPayment payment) {
        paymentsById.put(payment.id(), payment);
    }

    public String sign(String razorpayOrderId, String razorpayPaymentId) {
        try {
            String payload = razorpayOrderId + "|" + razorpayPaymentId;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(FAKE_KEY_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Could not compute fake signature", ex);
        }
    }

    @Override
    public GatewayOrder createOrder(long amountPaise, String receipt, Map<String, String> notes) {
        createOrderCalls.incrementAndGet();
        lastCreatedAmountPaise.set(amountPaise);
        Runnable hook = this.onCreateOrderHook;
        if (hook != null) {
            hook.run();
        }
        String id = "order_fake_" + orderSeq.getAndIncrement();
        return new GatewayOrder(id, amountPaise, "INR", "created");
    }

    @Override
    public List<GatewayPayment> fetchOrderPayments(String orderId) {
        return paymentsById.values().stream().filter(p -> orderId.equals(p.orderId())).toList();
    }

    @Override
    public GatewayPayment fetchPayment(String paymentId) {
        GatewayPayment found = paymentsById.get(paymentId);
        if (found == null) {
            throw new IllegalStateException("No fake payment stubbed for " + paymentId);
        }
        return found;
    }

    @Override
    public GatewayRefund refundPayment(String paymentId, long amountPaise, String receipt, Map<String, String> notes) {
        refundCalls.incrementAndGet();
        lastRefundAmountPaise.set(amountPaise);
        Runnable hook = this.onRefundHook;
        if (hook != null) {
            hook.run();
        }
        RuntimeException ex = this.nextRefundException;
        if (ex != null) {
            this.nextRefundException = null;
            throw ex;
        }
        String id = "rfnd_fake_" + refundSeq.getAndIncrement();
        GatewayRefund refund = new GatewayRefund(id, paymentId, amountPaise, "INR", nextRefundStatus, receipt);
        refundsById.put(id, refund);
        return refund;
    }

    @Override
    public GatewayRefund fetchRefund(String refundId) {
        GatewayRefund found = refundsById.get(refundId);
        if (found == null) {
            throw new IllegalStateException("No fake refund stubbed for " + refundId);
        }
        return found;
    }

    @Override
    public List<GatewayRefund> fetchRefundsForPayment(String paymentId) {
        return refundsById.values().stream()
            .filter(r -> paymentId.equals(r.paymentId()))
            .toList();
    }

    @Override
    public boolean verifySignature(String razorpayOrderId, String razorpayPaymentId, String razorpaySignature) {
        return RazorpayGateway.verifyHmacSha256Signature(
            razorpayOrderId, razorpayPaymentId, razorpaySignature, FAKE_KEY_SECRET
        );
    }

    @Override
    public String getPublicKeyId() {
        return FAKE_PUBLIC_KEY_ID;
    }
}
