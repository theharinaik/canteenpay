package com.canteenpay.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "razorpay")
public class RazorpayProperties {

    private String keyId;
    private String keySecret;
    private String webhookSecret;

    public String getKeyId() {
        return keyId;
    }

    public void setKeyId(String keyId) {
        this.keyId = keyId;
    }

    public String getKeySecret() {
        return keySecret;
    }

    public void setKeySecret(String keySecret) {
        this.keySecret = keySecret;
    }

    public String getWebhookSecret() {
        return webhookSecret;
    }

    public void setWebhookSecret(String webhookSecret) {
        this.webhookSecret = webhookSecret;
    }

    /**
     * Intentionally omits keySecret and webhookSecret so secrets never appear in logs.
     */
    @Override
    public String toString() {
        return "RazorpayProperties{keyIdConfigured=" + (keyId != null && !keyId.isBlank())
            + ", keySecretConfigured=" + (keySecret != null && !keySecret.isBlank())
            + ", webhookSecretConfigured=" + (webhookSecret != null && !webhookSecret.isBlank()) + '}';
    }
}
