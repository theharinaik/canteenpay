package com.canteenpay.dto;

import java.util.UUID;

/**
 * Safe row view object for /admin/orders list.
 */
public record AdminOrderSummaryView(
    UUID publicId,
    String ownerEmail,
    String status,
    String formattedTotal,
    long totalQuantity,
    String createdAtDisplay
) {
}
