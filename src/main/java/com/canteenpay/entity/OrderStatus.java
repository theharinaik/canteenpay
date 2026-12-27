package com.canteenpay.entity;

/**
 * Allowed lifecycle states for an order.
 * Stored as text ("CREATED", "PAID", etc.) in PostgreSQL.
 */
public enum OrderStatus {
    CREATED,
    PAID,
    FAILED,
    CANCELLED,
    REFUNDED;

    /**
     * Single source of truth for allowed status transitions.
     * - CREATED  -> PAID, FAILED, or CANCELLED
     * - PAID     -> REFUNDED
     * - All other transitions are forbidden (e.g. PAID can never become FAILED or CREATED).
     */
    public boolean canTransitionTo(OrderStatus next) {
        if (next == null) {
            return false;
        }
        return switch (this) {
            case CREATED -> next == PAID || next == FAILED || next == CANCELLED;
            case PAID -> next == REFUNDED;
            case FAILED, CANCELLED, REFUNDED -> false;
        };
    }
}
