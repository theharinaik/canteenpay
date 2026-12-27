package com.canteenpay.dto;

import java.util.UUID;

/**
 * Safe view object for one row on the /orders history page.
 */
public record OrderSummaryView(
    UUID publicId,
    String status,
    String formattedTotal,
    long totalQuantity,
    String createdAtDisplay,
    String refundStatus
) {
}
