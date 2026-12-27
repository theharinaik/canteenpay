package com.canteenpay.service;

import com.canteenpay.dto.AdminActionView;
import com.canteenpay.dto.AdminOrderDetailView;
import com.canteenpay.dto.AdminOrderPageView;
import com.canteenpay.dto.AdminOrderRow;
import com.canteenpay.dto.AdminOrderSummaryView;
import com.canteenpay.dto.OrderItemView;
import com.canteenpay.dto.OrderStatusCountRow;
import com.canteenpay.dto.OrderStatusCountsView;
import com.canteenpay.dto.PaymentSummaryView;
import com.canteenpay.dto.RefundView;
import com.canteenpay.entity.AdminAction;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.Refund;
import com.canteenpay.entity.RefundStatus;
import com.canteenpay.entity.User;
import com.canteenpay.repository.AdminActionRepository;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class AdminOrderService {

    private static final Logger log = LoggerFactory.getLogger(AdminOrderService.class);
    public static final int MAX_PAGE_SIZE = 20;
    private static final DateTimeFormatter TIME_FORMAT =
        DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH).withZone(ZoneId.of("Asia/Kolkata"));

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final AdminActionRepository adminActionRepository;
    private final PaymentGateway paymentGateway;
    private final RefundReconciler refundReconciler;
    private final TransactionTemplate transactionTemplate;

    public AdminOrderService(
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            RefundRepository refundRepository,
            AdminActionRepository adminActionRepository,
            PaymentGateway paymentGateway,
            RefundReconciler refundReconciler,
            TransactionTemplate transactionTemplate) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.adminActionRepository = adminActionRepository;
        this.paymentGateway = paymentGateway;
        this.refundReconciler = refundReconciler;
        this.transactionTemplate = transactionTemplate;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public AdminOrderPageView listOrders(String statusParam, String rawSearch, int requestedPage, int requestedSize) {
        OrderStatus statusFilter = parseStatus(statusParam);
        String cleanSearch = rawSearch == null ? "" : rawSearch.trim();
        if (cleanSearch.length() > 100) {
            cleanSearch = cleanSearch.substring(0, 100);
        }
        String searchPattern = cleanSearch.isEmpty()
            ? null
            : "%" + escapeLike(cleanSearch.toLowerCase(Locale.ROOT)) + "%";

        int safePage = Math.max(0, requestedPage);
        int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, requestedSize));

        Page<AdminOrderRow> result = orderRepository.findAdminOrderSummaries(
            statusFilter, searchPattern, PageRequest.of(safePage, safeSize)
        );

        List<AdminOrderSummaryView> views = result.getContent().stream()
            .map(row -> new AdminOrderSummaryView(
                row.publicId(),
                row.ownerEmail(),
                row.status().name(),
                MenuService.formatPricePaise(row.totalPaise()),
                row.totalQuantity(),
                formatTime(row.createdAt())
            ))
            .toList();

        return new AdminOrderPageView(
            views,
            result.getNumber(),
            result.getTotalPages(),
            result.getTotalElements(),
            result.hasPrevious(),
            result.hasNext(),
            statusFilter == null ? "" : statusFilter.name(),
            cleanSearch
        );
    }

    /**
     * Counts ALL orders by status in a single SQL query (not just the current 20-row page).
     * Zero-fills missing statuses so counts always sum cleanly to total orders.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public OrderStatusCountsView getOrderStatusCounts() {
        Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            counts.put(status, 0L);
        }
        for (OrderStatusCountRow row : orderRepository.countOrdersByStatus()) {
            if (row.status() != null) {
                counts.put(row.status(), row.count());
            }
        }
        long created = counts.get(OrderStatus.CREATED);
        long paid = counts.get(OrderStatus.PAID);
        long refunded = counts.get(OrderStatus.REFUNDED);
        long failedOrCancelled = counts.get(OrderStatus.FAILED) + counts.get(OrderStatus.CANCELLED);
        long all = created + paid + refunded + failedOrCancelled;
        return new OrderStatusCountsView(all, created, paid, refunded, failedOrCancelled);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public AdminOrderDetailView getOrderDetail(UUID publicId) {
        Order order = orderRepository.findWithDetailsByPublicId(publicId)
            .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));

        List<OrderItemView> items = order.getItems().stream()
            .map(i -> new OrderItemView(
                i.getItemName(),
                MenuService.resolveImagePath(i.getItemName()),
                MenuService.formatPricePaise(i.getUnitPricePaise()),
                i.getQuantity(),
                MenuService.formatPricePaise(i.getLineTotalPaise())
            ))
            .toList();

        Payment payment = paymentRepository.findByOrder(order).orElse(null);
        PaymentSummaryView paymentView = (payment != null && payment.getRazorpayPaymentId() != null)
            ? new PaymentSummaryView(payment.getRazorpayPaymentId(), payment.getStatus(), payment.getMethod())
            : null;

        Refund refund = refundRepository.findByOrder(order).orElse(null);
        RefundView refundView = refund == null ? null : new RefundView(
            refund.getId(),
            refund.getRazorpayRefundId(),
            MenuService.formatPricePaise(refund.getAmountPaise()),
            refund.getStatus().name(),
            refund.getReason(),
            refund.getRequestedBy().getEmail(),
            formatTime(refund.getCreatedAt()),
            formatTime(refund.getUpdatedAt())
        );

        List<AdminActionView> auditLog = adminActionRepository
            .findByOrderPublicIdOrderByCreatedAtDescIdDesc(publicId).stream()
            .map(a -> new AdminActionView(
                a.getAdminUser().getEmail(),
                a.getAction(),
                a.getDetail(),
                formatTime(a.getCreatedAt())
            ))
            .toList();

        boolean hasCapturedPayment = payment != null
            && payment.getRazorpayPaymentId() != null
            && "captured".equalsIgnoreCase(payment.getStatus());
        boolean canRequestRefund = order.getStatus() == OrderStatus.PAID
            && hasCapturedPayment
            && (refund == null || refund.getStatus() == RefundStatus.FAILED);
        boolean canCheckRefundStatus = refund != null && refund.getStatus() == RefundStatus.PENDING;

        return new AdminOrderDetailView(
            order.getPublicId(),
            order.getOwner().getFullName(),
            order.getOwner().getEmail(),
            order.getStatus().name(),
            MenuService.formatPricePaise(order.getTotalPaise()),
            formatTime(order.getCreatedAt()),
            formatTime(order.getUpdatedAt()),
            items,
            paymentView,
            refundView,
            auditLog,
            canRequestRefund,
            canCheckRefundStatus
        );
    }

    /**
     * Full refund only for PAID orders:
     * 1. Transaction 1 (short): lock order, verify PAID + captured payment + no active refund, save PENDING refund + audit log.
     * 2. Outside any DB transaction: check existing refunds by receipt first (retry safety!), then call Razorpay refund API using stored totalPaise.
     * 3. Transaction 2 (short): lock order, save razorpayRefundId, reconcile via RefundReconciler.
     */
    @PreAuthorize("hasRole('ADMIN')")
    public RefundActionResult requestFullRefund(UUID publicId, User admin, String rawReason) {
        String reason = rawReason == null ? "" : rawReason.trim();
        if (reason.isEmpty()) {
            return RefundActionResult.error("Please enter a reason for the refund.");
        }
        if (reason.length() > Refund.MAX_REASON_LENGTH) {
            return RefundActionResult.error("Refund reason must be " + Refund.MAX_REASON_LENGTH + " characters or fewer.");
        }

        // --- Transaction 1: lock order, validate eligibility, insert/reset PENDING refund + audit log ---
        RefundInit init;
        try {
            init = transactionTemplate.execute(status -> {
                Order order = orderRepository.findWithLockByPublicId(publicId)
                    .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));

                if (order.getStatus() != OrderStatus.PAID) {
                    throw new RefundStateException("Only PAID orders can be refunded (current status: " + order.getStatus() + ").");
                }

                Payment payment = paymentRepository.findByOrder(order).orElse(null);
                if (payment == null || payment.getRazorpayPaymentId() == null || !"captured".equalsIgnoreCase(payment.getStatus())) {
                    throw new RefundStateException("This order does not have a captured payment to refund.");
                }

                Refund refund = refundRepository.findByOrder(order).orElse(null);
                if (refund != null && (refund.getStatus() == RefundStatus.PENDING || refund.getStatus() == RefundStatus.PROCESSED)) {
                    throw new RefundStateException("A refund for this order is already " + refund.getStatus() + ".");
                }

                if (refund == null) {
                    refund = new Refund(order, order.getTotalPaise(), reason, admin);
                } else {
                    refund.resetForRetry(reason, admin);
                }
                Refund savedRefund = refundRepository.saveAndFlush(refund);

                adminActionRepository.save(new AdminAction(
                    admin,
                    "REFUND_REQUESTED",
                    publicId,
                    reason
                ));

                return new RefundInit(savedRefund.getId(), savedRefund.getReceipt(), payment.getRazorpayPaymentId(), order.getTotalPaise());
            });
        } catch (PessimisticLockingFailureException | LockTimeoutException | PessimisticLockException ex) {
            log.warn("Refund initiation lock conflict for order {} (exception={})", publicId, ex.getClass().getSimpleName());
            return RefundActionResult.pending("Another refund update is in progress. Please refresh in a moment.");
        } catch (RefundStateException ex) {
            return RefundActionResult.error(ex.getMessage());
        }

        if (init == null) {
            return RefundActionResult.pending("Refund submitted, please check status in a moment.");
        }

        String receipt = init.receipt();

        // --- Outside DB transaction: check existing refunds by receipt first (retry safety!) ---
        PaymentGateway.GatewayRefund gatewayRefund = null;
        try {
            List<PaymentGateway.GatewayRefund> existing = paymentGateway.fetchRefundsForPayment(init.razorpayPaymentId());
            if (existing == null) {
                return RefundActionResult.pending("Could not confirm prior refunds. Check status before retrying.");
            }
            if (!existing.isEmpty()) {
                gatewayRefund = existing.stream()
                    .filter(r -> receipt.equals(r.receipt()))
                    .findFirst()
                    .orElse(null);
                if (gatewayRefund == null) {
                    return RefundActionResult.pending("A different refund exists for this payment. Please review it before retrying.");
                }
            }
        } catch (PaymentGatewayException ex) {
            // Cannot safely know if Razorpay already created this refund -> keep PENDING.
            log.warn("Could not check existing refunds before creating refund for order {} and refundRow {}",
                publicId, init.refundRowId());
            return RefundActionResult.pending("Refund submitted, please check status in a moment.");
        }

        // --- Call Razorpay refund API only if no refund exists with this receipt ---
        if (gatewayRefund == null) {
            try {
                String submissionReceipt = receipt;
                if (!receipt.startsWith("cpr_")) {
                    submissionReceipt = transactionTemplate.execute(tx -> {
                        Order order = orderRepository.findWithLockByPublicId(publicId).orElseThrow();
                        Refund row = refundRepository.findByOrder(order).orElseThrow();
                        if (order.getStatus() != OrderStatus.PAID || row.getStatus() != RefundStatus.PENDING
                                || row.getRazorpayRefundId() != null || !row.getId().equals(init.refundRowId())) {
                            return null;
                        }
                        return row.ensureUniqueReceipt();
                    });
                    if (submissionReceipt == null) {
                        return RefundActionResult.pending("Refund status changed. Please refresh.");
                    }
                }
                gatewayRefund = paymentGateway.refundPayment(
                    init.razorpayPaymentId(),
                    init.amountPaise(),
                    submissionReceipt,
                    Map.of("orderPublicId", publicId.toString())
                );
            } catch (PaymentGatewayException ex) {
                if (ex.isDefiniteRejection()) {
                    // Explicit HTTP 4xx rejection from Razorpay -> mark FAILED so admin can retry.
                    log.warn("Refund rejected by gateway for order {} and refundRow {}", publicId, init.refundRowId());
                    markRefundFailed(publicId, init.refundRowId());
                    return RefundActionResult.error(ex.getMessage());
                }
                // Timeout / network error / 5xx -> outcome unknown -> keep PENDING!
                log.warn("Refund outcome unknown for order {} and refundRow {}", publicId, init.refundRowId());
                return RefundActionResult.pending("Refund submitted, please check status in a moment.");
            }
        }

        // --- Transaction 2: lock order, save razorpayRefundId, reconcile refund & order ---
        return applyGatewayRefund(publicId, init.refundRowId(), gatewayRefund);
    }

    /**
     * Fetches the refund status from Razorpay (by razorpayRefundId, or by receipt for stuck
     * PENDING rows with no razorpayRefundId yet) and reconciles the refund row and order.
     */
    @PreAuthorize("hasRole('ADMIN')")
    public RefundActionResult checkRefundStatus(UUID publicId, User admin) {
        RefundLookup lookup = transactionTemplate.execute(status -> {
            Order order = orderRepository.findWithDetailsByPublicId(publicId)
                .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));

            Refund refund = refundRepository.findByOrder(order).orElse(null);
            if (refund == null) {
                throw new RefundStateException("No refund record exists for this order.");
            }
            Payment payment = paymentRepository.findByOrder(order).orElse(null);
            if (payment == null || payment.getRazorpayPaymentId() == null) {
                throw new RefundStateException("No payment record found for this order.");
            }

            adminActionRepository.save(new AdminAction(
                admin,
                "REFUND_STATUS_CHECKED",
                publicId,
                refund.getRazorpayRefundId() == null ? "Checked by receipt" : "Checked " + refund.getRazorpayRefundId()
            ));

            return new RefundLookup(refund.getId(), refund.getReceipt(), refund.getRazorpayRefundId(), payment.getRazorpayPaymentId());
        });

        if (lookup == null) {
            return RefundActionResult.error("Could not check refund status.");
        }

        PaymentGateway.GatewayRefund gatewayRefund;
        try {
            if (lookup.razorpayRefundId() != null) {
                gatewayRefund = paymentGateway.fetchRefund(lookup.razorpayRefundId());
            } else {
                String receipt = lookup.receipt();
                List<PaymentGateway.GatewayRefund> list = paymentGateway.fetchRefundsForPayment(lookup.razorpayPaymentId());
                gatewayRefund = list == null ? null : list.stream()
                    .filter(r -> receipt.equals(r.receipt()))
                    .findFirst()
                    .orElse(null);
                if (gatewayRefund == null) {
                    return RefundActionResult.pending("No refund found at Razorpay yet for this order. It may still be processing.");
                }
            }
        } catch (PaymentGatewayException ex) {
            log.warn("Refund status fetch failed for order {} and refundRow {}", publicId, lookup.refundRowId());
            return RefundActionResult.error("Could not check refund status right now. Please try again shortly.");
        }

        return applyGatewayRefund(publicId, lookup.refundRowId(), gatewayRefund);
    }

    private RefundActionResult applyGatewayRefund(UUID publicId, Long refundRowId, PaymentGateway.GatewayRefund gatewayRefund) {
        if (gatewayRefund == null || gatewayRefund.id() == null) {
            return RefundActionResult.pending("Refund submitted, please check status in a moment.");
        }
        try {
            RefundReconciler.ReconcileResult outcome = transactionTemplate.execute(status -> {
                Order lockedOrder = orderRepository.findWithLockByPublicId(publicId)
                    .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));
                Refund lockedRefund = refundRepository.findByOrder(lockedOrder)
                    .orElseThrow(() -> new RefundStateException("Refund record not found."));

                Payment payment = paymentRepository.findByOrder(lockedOrder).orElseThrow();
                if (!lockedRefund.getId().equals(refundRowId)
                        || gatewayRefund.paymentId() == null || !gatewayRefund.paymentId().equals(payment.getRazorpayPaymentId())
                        || (lockedRefund.getRazorpayRefundId() == null
                            ? !lockedRefund.getReceipt().equals(gatewayRefund.receipt())
                            : !lockedRefund.getRazorpayRefundId().equals(gatewayRefund.id()))) {
                    return RefundReconciler.ReconcileResult.MISMATCH;
                }
                return refundReconciler.reconcileLocked(
                    lockedOrder,
                    lockedRefund,
                    gatewayRefund.id(),
                    gatewayRefund.amountPaise(),
                    gatewayRefund.currency(),
                    gatewayRefund.status()
                );
            });

            if (outcome == null) {
                return RefundActionResult.pending("Refund submitted, please check status in a moment.");
            }

            return switch (outcome) {
                case PROCESSED, ALREADY_PROCESSED -> RefundActionResult.success("Refund processed! The order is now REFUNDED.");
                case FAILED -> RefundActionResult.error("Refund failed at Razorpay. You can retry the refund.");
                case STILL_PENDING -> RefundActionResult.pending("Refund submitted, awaiting confirmation.");
                case MISMATCH -> RefundActionResult.error("Refund details did not match this order. Please contact support.");
                case IGNORED -> RefundActionResult.pending("Refund status could not be updated automatically. Please review the order.");
            };
        } catch (PessimisticLockingFailureException | LockTimeoutException | PessimisticLockException
                 | ObjectOptimisticLockingFailureException | OptimisticLockException ex) {
            log.warn("Refund reconcile lock conflict for order {} and refundRow {}", publicId, refundRowId);
            return RefundActionResult.pending("Refund submitted, please check status in a moment.");
        }
    }

    private void markRefundFailed(UUID publicId, Long refundRowId) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Order lockedOrder = orderRepository.findWithLockByPublicId(publicId).orElse(null);
                if (lockedOrder == null) {
                    return;
                }
                Refund lockedRefund = refundRepository.findByOrder(lockedOrder).orElse(null);
                if (lockedRefund != null && lockedRefund.getStatus() == RefundStatus.PENDING) {
                    lockedRefund.markFailed(null);
                    refundRepository.saveAndFlush(lockedRefund);
                }
            });
        } catch (RuntimeException ex) {
            log.warn("Could not mark refund FAILED for order {} and refundRow {} (exception={})",
                publicId, refundRowId, ex.getClass().getSimpleName());
        }
    }

    private static OrderStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return OrderStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String escapeLike(String input) {
        return input
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");
    }

    private static String formatTime(Instant instant) {
        return TIME_FORMAT.format(instant);
    }

    private record RefundInit(Long refundRowId, String receipt, String razorpayPaymentId, long amountPaise) {
    }

    private record RefundLookup(Long refundRowId, String receipt, String razorpayRefundId, String razorpayPaymentId) {
    }

    public enum RefundActionOutcome {
        SUCCESS,
        PENDING,
        ERROR
    }

    public record RefundActionResult(RefundActionOutcome outcome, String message) {
        static RefundActionResult success(String msg) {
            return new RefundActionResult(RefundActionOutcome.SUCCESS, msg);
        }

        static RefundActionResult pending(String msg) {
            return new RefundActionResult(RefundActionOutcome.PENDING, msg);
        }

        static RefundActionResult error(String msg) {
            return new RefundActionResult(RefundActionOutcome.ERROR, msg);
        }
    }

    public static class RefundStateException extends RuntimeException {
        public RefundStateException(String message) {
            super(message);
        }
    }
}
