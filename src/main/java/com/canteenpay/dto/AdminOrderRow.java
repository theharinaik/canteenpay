package com.canteenpay.dto;

import com.canteenpay.entity.OrderStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Single-query database projection for /admin/orders (no N+1).
 */
public record AdminOrderRow(
    UUID publicId,
    String ownerEmail,
    OrderStatus status,
    long totalPaise,
    long totalQuantity,
    Instant createdAt
) {
}
