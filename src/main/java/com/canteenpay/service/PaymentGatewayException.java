package com.canteenpay.service;

/**
 * Safe exception thrown when a payment gateway call fails.
 * Messages are written for end users and never contain raw SDK responses or secrets.
 *
 * definiteRejection is true ONLY when Razorpay returned an explicit HTTP 4xx rejection
 * (meaning we know the request was NOT accepted). For timeouts, network errors, or 5xx,
 * definiteRejection is false because the outcome is unknown.
 */
public class PaymentGatewayException extends RuntimeException {

    private final boolean definiteRejection;

    public PaymentGatewayException(String safeMessage) {
        this(safeMessage, null, false);
    }

    public PaymentGatewayException(String safeMessage, Throwable cause) {
        this(safeMessage, cause, false);
    }

    public PaymentGatewayException(String safeMessage, Throwable cause, boolean definiteRejection) {
        super(safeMessage, cause);
        this.definiteRejection = definiteRejection;
    }

    public boolean isDefiniteRejection() {
        return definiteRejection;
    }
}
