package com.canteenpay.dto;

/**
 * Safe view object sent to the menu page template instead of the JPA entity.
 */
public record MenuItemView(
    Long id,
    String name,
    String description,
    String formattedPrice,
    long pricePaise,
    boolean available,
    String imagePath
) {
}
