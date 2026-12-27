package com.canteenpay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * Tracks processed Razorpay webhook events for idempotency (at-least-once delivery).
 */
@Entity
@Table(
    name = "webhook_events",
    uniqueConstraints = @UniqueConstraint(name = "uk_webhook_events_event_id", columnNames = "event_id")
)
public class WebhookEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, length = 128, updatable = false)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 100, updatable = false)
    private String eventType;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "processed_at")
    private Instant processedAt;

    protected WebhookEvent() {
        // Required by JPA
    }

    public WebhookEvent(String eventId, String eventType, Instant receivedAt) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.receivedAt = receivedAt;
    }

    public void markProcessed(Instant processedAt) {
        this.processedAt = processedAt;
    }

    public Long getId() {
        return id;
    }

    public String getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }

    // equals/hashCode based on id only using instanceof and getters so Hibernate proxies compare accurately.
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof WebhookEvent other)) {
            return false;
        }
        Long thisId = this.getId();
        return thisId != null && thisId.equals(other.getId());
    }

    @Override
    public int hashCode() {
        return WebhookEvent.class.hashCode();
    }
}
