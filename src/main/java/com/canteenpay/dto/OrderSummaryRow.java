package com.canteenpay.dto;

import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.RefundStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Single-query database projection for /orders so listing orders never triggers N+1 queries.
 */
public record OrderSummaryRow(
    UUID publicId,
    OrderStatus status,
    long totalPaise,
    long totalQuantity,
    Instant createdAt,
    RefundStatus refundStatus
) {
}
