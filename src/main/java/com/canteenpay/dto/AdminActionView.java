package com.canteenpay.dto;

/**
 * Safe audit-log entry view for the admin order detail page.
 */
public record AdminActionView(
    String adminEmail,
    String action,
    String detail,
    String createdAtDisplay
) {
}
