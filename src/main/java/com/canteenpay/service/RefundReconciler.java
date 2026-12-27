package com.canteenpay.service;

import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Refund;
import com.canteenpay.entity.RefundStatus;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.RefundRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Internal refund reconciliation helper with NO @PreAuthorize so both
 * AdminOrderService (admin requests/checks) and WebhookService (unauthenticated
 * Razorpay webhooks) share the exact same state-transition rules.
 */
@Service
public class RefundReconciler {

    private static final Logger log = LoggerFactory.getLogger(RefundReconciler.class);
    private static final String CURRENCY_INR = "INR";

    private final RefundRepository refundRepository;
    private final OrderRepository orderRepository;

    public RefundReconciler(RefundRepository refundRepository, OrderRepository orderRepository) {
        this.refundRepository = refundRepository;
        this.orderRepository = orderRepository;
    }

    /**
     * Reconciles a refund row and its parent order while the caller holds a PESSIMISTIC_WRITE
     * lock on lockedOrder inside an active transaction.
     *
     * Rules:
     * - Amount must equal lockedOrder.totalPaise and currency must be INR.
     * - Never moves a non-PAID order backwards and never moves a REFUNDED order again.
     * - Saves razorpayRefundId only if not already assigned to another refund row.
     */
    public ReconcileResult reconcileLocked(
            Order lockedOrder,
            Refund lockedRefund,
            String razorpayRefundId,
            long amountPaise,
            String currency,
            String gatewayStatus) {

        if (amountPaise != lockedOrder.getTotalPaise() || !CURRENCY_INR.equalsIgnoreCase(trimOrEmpty(currency))) {
            log.warn("Refund amount/currency mismatch for order {} and refund {}", lockedOrder.getPublicId(), razorpayRefundId);
            return ReconcileResult.MISMATCH;
        }

        String cleanRefundId = trimOrEmpty(razorpayRefundId);
        if (!cleanRefundId.isEmpty() && lockedRefund.getRazorpayRefundId() == null) {
            if (refundRepository.existsByRazorpayRefundId(cleanRefundId)) {
                log.warn("Duplicate razorpayRefundId ignored for order {} and refund {}", lockedOrder.getPublicId(), cleanRefundId);
                return ReconcileResult.IGNORED;
            }
            lockedRefund.attachRazorpayRefundId(cleanRefundId);
        }

        String normalizedStatus = trimOrEmpty(gatewayStatus).toLowerCase();

        if ("processed".equals(normalizedStatus)) {
            if (lockedOrder.getStatus() == OrderStatus.REFUNDED && lockedRefund.getStatus() == RefundStatus.PROCESSED) {
                return ReconcileResult.ALREADY_PROCESSED;
            }
            if (lockedOrder.getStatus() != OrderStatus.PAID) {
                log.warn("Refund processed ignored for order {} in status {}", lockedOrder.getPublicId(), lockedOrder.getStatus());
                return ReconcileResult.IGNORED;
            }
            lockedRefund.markProcessed(cleanRefundId.isEmpty() ? null : cleanRefundId);
            lockedOrder.changeStatus(OrderStatus.REFUNDED);
            refundRepository.saveAndFlush(lockedRefund);
            orderRepository.saveAndFlush(lockedOrder);
            return ReconcileResult.PROCESSED;
        }

        if ("failed".equals(normalizedStatus)) {
            if (lockedRefund.getStatus() == RefundStatus.PROCESSED || lockedOrder.getStatus() == OrderStatus.REFUNDED) {
                return ReconcileResult.ALREADY_PROCESSED;
            }
            if (lockedOrder.getStatus() != OrderStatus.PAID) {
                return ReconcileResult.IGNORED;
            }
            lockedRefund.markFailed(cleanRefundId.isEmpty() ? null : cleanRefundId);
            refundRepository.saveAndFlush(lockedRefund);
            return ReconcileResult.FAILED;
        }

        // Any other status (e.g. "pending", "created"): stay PENDING and save refund ID if we just got one.
        refundRepository.saveAndFlush(lockedRefund);
        return ReconcileResult.STILL_PENDING;
    }

    private static String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    public enum ReconcileResult {
        PROCESSED,
        ALREADY_PROCESSED,
        FAILED,
        STILL_PENDING,
        MISMATCH,
        IGNORED
    }
}
