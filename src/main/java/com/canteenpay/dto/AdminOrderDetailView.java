package com.canteenpay.dto;

import java.util.List;
import java.util.UUID;

/**
 * Safe view object for /admin/orders/{publicId}.
 */
public record AdminOrderDetailView(
    UUID publicId,
    String ownerFullName,
    String ownerEmail,
    String status,
    String formattedTotal,
    String createdAtDisplay,
    String updatedAtDisplay,
    List<OrderItemView> items,
    PaymentSummaryView payment,
    RefundView refund,
    List<AdminActionView> auditLog,
    boolean canRequestRefund,
    boolean canCheckRefundStatus
) {
}
