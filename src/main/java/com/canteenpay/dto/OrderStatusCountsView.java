package com.canteenpay.dto;

/**
 * Zero-filled order counts across ALL orders for the admin dashboard cards.
 * Intentionally excludes money totals.
 */
public record OrderStatusCountsView(
    long all,
    long created,
    long paid,
    long refunded,
    long failedOrCancelled
) {
}
