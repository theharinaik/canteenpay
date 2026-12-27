package com.canteenpay.dto;

/**
 * Browser-submitted order line. Intentionally contains ONLY the menu item ID and quantity —
 * prices, names, and totals are always read and calculated on the server.
 */
public record OrderLineRequest(Long menuItemId, Integer quantity) {
}
