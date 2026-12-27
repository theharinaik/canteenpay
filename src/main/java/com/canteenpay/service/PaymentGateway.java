package com.canteenpay.service;

import java.util.List;
import java.util.Map;

/**
 * Abstraction over the payment provider so tests can use a fake gateway
 * and never call Razorpay over the network.
 */
public interface PaymentGateway {

    GatewayOrder createOrder(long amountPaise, String receipt, Map<String, String> notes);

    List<GatewayPayment> fetchOrderPayments(String orderId);

    GatewayPayment fetchPayment(String paymentId);

    GatewayRefund refundPayment(String paymentId, long amountPaise, String receipt, Map<String, String> notes);

    GatewayRefund fetchRefund(String refundId);

    List<GatewayRefund> fetchRefundsForPayment(String paymentId);

    boolean verifySignature(String razorpayOrderId, String razorpayPaymentId, String razorpaySignature);

    /**
     * Public key ID only — safe to send to Razorpay Checkout in the browser.
     * The key secret must NEVER leave the server.
     */
    String getPublicKeyId();

    record GatewayOrder(String id, long amountPaise, String currency, String status) {
    }

    record GatewayPayment(
        String id,
        String orderId,
        long amountPaise,
        String currency,
        String status,
        String method
    ) {
    }

    record GatewayRefund(
        String id,
        String paymentId,
        long amountPaise,
        String currency,
        String status,
        String receipt
    ) {
    }
}
