package com.canteenpay.dto;

import java.util.UUID;

/**
 * Safe checkout data sent to checkout.html.
 * Contains ONLY the public Razorpay key ID — never the key secret.
 */
public record CheckoutView(
    UUID orderPublicId,
    String formattedTotal,
    String razorpayKeyId,
    String razorpayOrderId,
    long amountPaise,
    String currency,
    String userName,
    String userEmail
) {
}
