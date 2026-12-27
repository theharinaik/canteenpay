package com.canteenpay.dto;

/**
 * Safe view object for one line item on the order detail page.
 */
public record OrderItemView(
    String itemName,
    String imagePath,
    String formattedUnitPrice,
    int quantity,
    String formattedLineTotal
) {
}
