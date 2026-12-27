package com.canteenpay.dto;

/**
 * Safe refund view object for the admin order detail page.
 */
public record RefundView(
    Long id,
    String razorpayRefundId,
    String formattedAmount,
    String status,
    String reason,
    String requestedByEmail,
    String createdAtDisplay,
    String updatedAtDisplay
) {
}
