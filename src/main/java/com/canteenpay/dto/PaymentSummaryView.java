package com.canteenpay.dto;

/**
 * Safe summary of a captured payment shown on the order detail page.
 */
public record PaymentSummaryView(
    String razorpayPaymentId,
    String status,
    String method
) {
}
