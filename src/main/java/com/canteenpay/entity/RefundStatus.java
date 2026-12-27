package com.canteenpay.entity;

/**
 * Refund lifecycle states stored as text in PostgreSQL.
 */
public enum RefundStatus {
    PENDING,
    PROCESSED,
    FAILED
}
