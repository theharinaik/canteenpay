package com.canteenpay.dto;

import java.util.List;
import java.util.UUID;

/**
 * Safe view object for the order summary/detail page.
 */
public record OrderView(
    UUID publicId,
    String status,
    String formattedTotal,
    String createdAtDisplay,
    List<OrderItemView> items,
    PaymentSummaryView payment,
    String refundStatus
) {
}
