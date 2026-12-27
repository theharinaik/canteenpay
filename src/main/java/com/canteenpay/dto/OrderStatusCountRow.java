package com.canteenpay.dto;

import com.canteenpay.entity.OrderStatus;

/**
 * Grouped count projection across ALL orders in PostgreSQL.
 */
public record OrderStatusCountRow(
    OrderStatus status,
    long count
) {
}
