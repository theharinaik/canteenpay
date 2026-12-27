package com.canteenpay.dto;

import java.util.List;

/**
 * Paginated view object for /admin/orders.
 */
public record AdminOrderPageView(
    List<AdminOrderSummaryView> orders,
    int page,
    int totalPages,
    long totalElements,
    boolean hasPrevious,
    boolean hasNext,
    String selectedStatus,
    String searchQuery
) {
}
