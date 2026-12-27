package com.canteenpay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.Check;

import java.time.Instant;

@Entity
@Table(
    name = "refunds",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_refunds_order_id", columnNames = "order_id"),
        @UniqueConstraint(name = "uk_refunds_razorpay_refund_id", columnNames = "razorpay_refund_id")
    }
)
@Check(constraints = "amount_paise >= 100")
public class Refund {

    public static final int MAX_REASON_LENGTH = 200;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, foreignKey = @ForeignKey(name = "fk_refunds_order"))
    private Order order;

    // Rows created before this column was introduced used their numeric ID.
    @Column(name = "gateway_receipt", unique = true, length = 36)
    private String gatewayReceipt;

    @Column(name = "razorpay_refund_id", length = 100)
    private String razorpayRefundId;

    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RefundStatus status;

    @Column(nullable = false, length = MAX_REASON_LENGTH)
    private String reason;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "requested_by_id", nullable = false, foreignKey = @ForeignKey(name = "fk_refunds_requested_by"))
    private User requestedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Refund() {
        // Required by JPA
    }

    public Refund(Order order, long amountPaise, String reason, User requestedBy) {
        this.order = order;
        this.gatewayReceipt = newReceipt();
        this.amountPaise = amountPaise;
        this.status = RefundStatus.PENDING;
        this.reason = reason;
        this.requestedBy = requestedBy;
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    private static String newReceipt() {
        return "cpr_" + java.util.UUID.randomUUID().toString().replace("-", "");
    }

    public String getReceipt() {
        return gatewayReceipt == null ? id.toString() : gatewayReceipt;
    }

    // Only after the provider confirms no prior refund exists for this payment.
    public String ensureUniqueReceipt() {
        if (gatewayReceipt == null) {
            gatewayReceipt = newReceipt();
        }
        return gatewayReceipt;
    }

    public void resetForRetry(String newReason, User requestedBy) {
        this.status = RefundStatus.PENDING;
        this.razorpayRefundId = null;
        this.reason = newReason;
        this.requestedBy = requestedBy;
        this.updatedAt = Instant.now();
    }

    public void attachRazorpayRefundId(String razorpayRefundId) {
        if (this.razorpayRefundId == null && razorpayRefundId != null && !razorpayRefundId.isBlank()) {
            this.razorpayRefundId = razorpayRefundId.trim();
            this.updatedAt = Instant.now();
        }
    }

    public void markProcessed(String razorpayRefundId) {
        attachRazorpayRefundId(razorpayRefundId);
        this.status = RefundStatus.PROCESSED;
        this.updatedAt = Instant.now();
    }

    public void markFailed(String razorpayRefundId) {
        if (this.status == RefundStatus.PROCESSED) {
            return;
        }
        attachRazorpayRefundId(razorpayRefundId);
        this.status = RefundStatus.FAILED;
        this.updatedAt = Instant.now();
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

    public String getRazorpayRefundId() {
        return razorpayRefundId;
    }

    public long getAmountPaise() {
        return amountPaise;
    }

    public RefundStatus getStatus() {
        return status;
    }

    public String getReason() {
        return reason;
    }

    public User getRequestedBy() {
        return requestedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Refund other)) {
            return false;
        }
        Long thisId = this.getId();
        return thisId != null && thisId.equals(other.getId());
    }

    @Override
    public int hashCode() {
        return Refund.class.hashCode();
    }
}
