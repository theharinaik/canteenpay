package com.canteenpay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.Check;

import java.time.Instant;

@Entity
@Table(
    name = "payments",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_payments_order_id", columnNames = "order_id"),
        @UniqueConstraint(name = "uk_payments_razorpay_order_id", columnNames = "razorpay_order_id"),
        @UniqueConstraint(name = "uk_payments_razorpay_payment_id", columnNames = "razorpay_payment_id")
    }
)
@Check(constraints = "amount_paise >= 100")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, foreignKey = @ForeignKey(name = "fk_payments_order"))
    private Order order;

    @Column(name = "razorpay_order_id", nullable = false, length = 100)
    private String razorpayOrderId;

    // Nullable until the payment is actually captured; UNIQUE prevents applying one payment twice.
    @Column(name = "razorpay_payment_id", length = 100)
    private String razorpayPaymentId;

    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false, length = 30)
    private String status;

    public static final int MAX_METHOD_LENGTH = 50;

    @Column(length = MAX_METHOD_LENGTH)
    private String method;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Payment() {
        // Required by JPA
    }

    public Payment(Order order, String razorpayOrderId, long amountPaise, String currency, String status) {
        this.order = order;
        this.razorpayOrderId = razorpayOrderId;
        this.amountPaise = amountPaise;
        this.currency = currency;
        this.status = status;
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void markCaptured(String razorpayPaymentId, String method) {
        this.razorpayPaymentId = razorpayPaymentId;
        this.status = "captured";
        this.method = truncateMethod(method);
        this.updatedAt = Instant.now();
    }

    /**
     * Records a failed payment attempt WITHOUT setting razorpayPaymentId,
     * so the unique payment ID column stays free for a successful retry.
     * Never overwrites an already-captured payment.
     */
    public void markFailedAttempt() {
        if ("captured".equalsIgnoreCase(this.status)) {
            return;
        }
        this.status = "failed";
        this.updatedAt = Instant.now();
    }

    public static String truncateMethod(String method) {
        if (method == null) {
            return "unknown";
        }
        String trimmed = method.trim();
        if (trimmed.isEmpty()) {
            return "unknown";
        }
        return trimmed.length() <= MAX_METHOD_LENGTH ? trimmed : trimmed.substring(0, MAX_METHOD_LENGTH);
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Order getOrder() {
        return order;
    }

    public String getRazorpayOrderId() {
        return razorpayOrderId;
    }

    public String getRazorpayPaymentId() {
        return razorpayPaymentId;
    }

    public long getAmountPaise() {
        return amountPaise;
    }

    public String getCurrency() {
        return currency;
    }

    public String getStatus() {
        return status;
    }

    public String getMethod() {
        return method;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    // equals/hashCode based on id only using instanceof and getters so Hibernate proxies compare accurately.
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Payment other)) {
            return false;
        }
        Long thisId = this.getId();
        return thisId != null && thisId.equals(other.getId());
    }

    @Override
    public int hashCode() {
        return Payment.class.hashCode();
    }
}
