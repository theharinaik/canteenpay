package com.canteenpay.service;

import com.canteenpay.dto.CheckoutView;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.User;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final String CURRENCY_INR = "INR";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final TransactionTemplate transactionTemplate;

    public PaymentService(
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            PaymentGateway paymentGateway,
            TransactionTemplate transactionTemplate) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.paymentGateway = paymentGateway;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Creates a Razorpay order for a CREATED order, or reuses the existing one if already created.
     *
     * Lock, existing-payment re-check, gateway createOrder call, and Payment save all run inside
     * ONE transaction holding a PESSIMISTIC_WRITE row lock (5-second JPA timeout hint) on the order row, so
     * simultaneous "Pay now" clicks cannot create duplicate Razorpay orders.
     */
    public void initiatePayment(UUID publicId, User owner) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Order order = orderRepository.findWithLockByPublicIdAndOwner(publicId, owner)
                    .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));

                if (order.getStatus() != OrderStatus.CREATED) {
                    throw new PaymentStateException("This order cannot be paid because its status is " + order.getStatus() + ".");
                }

                if (paymentRepository.findByOrder(order).isPresent()) {
                    return;
                }

                // Amount ALWAYS comes from the stored order total — never from the browser.
                PaymentGateway.GatewayOrder gatewayOrder = paymentGateway.createOrder(
                    order.getTotalPaise(),
                    publicId.toString(),
                    Map.of("orderPublicId", publicId.toString())
                );

                if (gatewayOrder == null || trimOrEmpty(gatewayOrder.id()).isEmpty()
                        || gatewayOrder.amountPaise() != order.getTotalPaise()
                        || !CURRENCY_INR.equals(gatewayOrder.currency())) {
                    throw new PaymentGatewayException("Invalid checkout order returned by the payment provider.");
                }

                Payment payment = new Payment(
                    order,
                    gatewayOrder.id(),
                    order.getTotalPaise(),
                    CURRENCY_INR,
                    gatewayOrder.status() == null ? "created" : gatewayOrder.status()
                );
                paymentRepository.saveAndFlush(payment);
            });
        } catch (PessimisticLockingFailureException | LockTimeoutException | PessimisticLockException ex) {
            log.warn("Payment initiation lock timeout/failure for order {} (exception={})", publicId, ex.getClass().getSimpleName());
            throw new PaymentStateException("Payment is already starting, please wait a moment and refresh.");
        } catch (PaymentGatewayException ex) {
            log.warn("Payment initiation gateway failure for order {} (exception={})", publicId, ex.getClass().getSimpleName());
            throw ex;
        } catch (DataIntegrityViolationException ex) {
            // Safety net in case a unique constraint prevents a duplicate payment row.
            log.warn("Payment initiation duplicate prevented for order {} (exception={})", publicId, ex.getClass().getSimpleName());
        } catch (OrderService.OrderNotFoundException | PaymentStateException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Unexpected error while starting payment for order {} (exception={})", publicId, ex.getClass().getSimpleName());
            throw new PaymentGatewayException("Could not start payment right now. Please try again shortly.");
        }
    }

    /**
     * Read-only checkout view. GET /checkout never creates or modifies data.
     */
    @Transactional(readOnly = true)
    public CheckoutView getCheckoutView(UUID publicId, User owner) {
        Order order = orderRepository.findByPublicIdAndOwner(publicId, owner)
            .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));

        if (order.getStatus() != OrderStatus.CREATED) {
            throw new PaymentStateException("This order is already " + order.getStatus() + ".");
        }

        Payment payment = paymentRepository.findByOrder(order)
            .orElseThrow(() -> new PaymentStateException("Please click Pay now to start payment for this order."));

        return new CheckoutView(
            order.getPublicId(),
            MenuService.formatPricePaise(order.getTotalPaise()),
            paymentGateway.getPublicKeyId(),
            payment.getRazorpayOrderId(),
            payment.getAmountPaise(),
            payment.getCurrency(),
            owner.getFullName(),
            owner.getEmail()
        );
    }

    /**
     * Verifies a payment returned by Razorpay Checkout.
     * The gateway fetchPayment() call intentionally runs OUTSIDE any database transaction,
     * followed by a short separate transaction that re-reads and updates the order.
     */
    public VerificationResult verifyPayment(
            UUID publicId,
            User owner,
            String razorpayOrderId,
            String razorpayPaymentId,
            String razorpaySignature) {

        String cleanOrderId = trimOrEmpty(razorpayOrderId);
        String cleanPaymentId = trimOrEmpty(razorpayPaymentId);
        String cleanSignature = trimOrEmpty(razorpaySignature);

        // Step 1 (short read transaction): check ownership, idempotency, and stored razorpay_order_id.
        PreCheckResult preCheck = transactionTemplate.execute(status -> {
            Order order = orderRepository.findByPublicIdAndOwner(publicId, owner)
                .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));

            Payment payment = paymentRepository.findByOrder(order).orElse(null);
            if (payment == null) {
                return PreCheckResult.failed("No payment session was found for this order. Please click Pay now.");
            }

            if (order.getStatus() == OrderStatus.PAID) {
                if (cleanPaymentId.equals(payment.getRazorpayPaymentId())) {
                    return PreCheckResult.alreadyPaid();
                }
                return PreCheckResult.failed("This order has already been paid.");
            }

            if (order.getStatus() != OrderStatus.CREATED) {
                return PreCheckResult.failed("This order cannot be paid because its status is " + order.getStatus() + ".");
            }

            if (!payment.getRazorpayOrderId().equals(cleanOrderId)) {
                return PreCheckResult.failed("Payment details do not match this order.");
            }

            return PreCheckResult.ready(payment.getRazorpayOrderId(), order.getTotalPaise());
        });

        if (preCheck == null) {
            return VerificationResult.failure("Could not verify your payment. Please try again.");
        }
        if (preCheck.outcome() == PreCheckOutcome.ALREADY_PAID) {
            return VerificationResult.success("Payment confirmed! Your order is marked as PAID.");
        }
        if (preCheck.outcome() == PreCheckOutcome.FAILED) {
            log.warn("Payment verification rejected for order {}", publicId);
            return VerificationResult.failure(preCheck.message());
        }

        // Step 2 (no DB transaction): verify HMAC-SHA256 signature in constant time.
        if (cleanPaymentId.isEmpty() || !paymentGateway.verifySignature(preCheck.storedRazorpayOrderId(), cleanPaymentId, cleanSignature)) {
            log.warn("Payment signature verification failed for order {}", publicId);
            return VerificationResult.failure("We could not verify this payment. Your order was not marked as paid.");
        }

        return confirmCaptured(publicId, owner, preCheck, cleanPaymentId);
    }

    // Server-only path. No payment IDs or status values from the browser are accepted.
    public VerificationResult reconcile(UUID publicId, User owner) {
        Payment session = paymentRepository.findByOrderPublicIdAndOrderOwner(publicId, owner)
            .orElseThrow(() -> new PaymentStateException("Payment session not found."));
        Order order = session.getOrder();
        if (order.getStatus() != OrderStatus.CREATED) {
            return VerificationResult.pending("No pending payment to recover.");
        }
        String gatewayOrder = session.getRazorpayOrderId();
        var captures = paymentGateway.fetchOrderPayments(gatewayOrder).stream()
            .filter(p -> "captured".equals(p.status())).toList();
        if (captures.size() != 1) {
            return VerificationResult.pending("No unambiguous capture found.");
        }
        var capture = captures.get(0);
        if (!gatewayOrder.equals(capture.orderId()) || trimOrEmpty(capture.id()).isEmpty()
                || capture.amountPaise() != order.getTotalPaise() || !CURRENCY_INR.equals(capture.currency())) {
            return VerificationResult.failure("Capture did not match the order.");
        }
        return confirmCaptured(publicId, owner, PreCheckResult.ready(gatewayOrder, order.getTotalPaise()), capture.id());
    }

    private VerificationResult confirmCaptured(UUID publicId, User owner, PreCheckResult preCheck, String cleanPaymentId) {
        // Fetch the payment independently before entering the write transaction.
        PaymentGateway.GatewayPayment fetched;
        try {
            fetched = paymentGateway.fetchPayment(cleanPaymentId);
        } catch (PaymentGatewayException ex) {
            log.warn("Payment fetch failed during verification for order {} (exception={})", publicId, ex.getClass().getSimpleName());
            return VerificationResult.failure("Could not confirm payment with Razorpay right now. Please try again shortly.");
        }

        // Step 4: verify fetched payment details match our order.
        if (fetched == null
                || !cleanPaymentId.equals(fetched.id())
                || fetched.amountPaise() != preCheck.expectedAmountPaise()
                || !CURRENCY_INR.equalsIgnoreCase(trimOrEmpty(fetched.currency()))
                || !preCheck.storedRazorpayOrderId().equals(trimOrEmpty(fetched.orderId()))) {
            // Log ONLY order publicId and razorpay payment id (never secrets, signatures, or full responses).
            log.warn("Payment details mismatch for order {} and payment {}", publicId, cleanPaymentId);
            return VerificationResult.contactSupport(
                "Your payment details did not match this order. Please do not pay again — contact the canteen with your order ID."
            );
        }

        String fetchedStatus = trimOrEmpty(fetched.status()).toLowerCase();
        if ("authorized".equals(fetchedStatus)) {
            return VerificationResult.pending("Payment is being confirmed, please refresh shortly.");
        }
        if ("failed".equals(fetchedStatus)) {
            return VerificationResult.retryableFailure("Your payment did not go through. Please try again.");
        }
        if (!"captured".equals(fetchedStatus)) {
            log.warn("Unexpected payment status during verification for order {}", publicId);
            return VerificationResult.pending("Payment is being confirmed, please refresh shortly.");
        }

        // Step 5 (short separate write transaction): re-read order, re-check status, save payment & mark PAID.
        try {
            return transactionTemplate.execute(status -> {
                Order order = orderRepository.findWithLockByPublicIdAndOwner(publicId, owner)
                    .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));

                Payment payment = paymentRepository.findByOrder(order)
                    .orElseThrow(() -> new PaymentStateException("Payment record not found."));

                if (order.getStatus() != OrderStatus.CREATED) {
                    return concurrentResult(order, payment, cleanPaymentId);
                }

                if (order.getTotalPaise() != fetched.amountPaise() || payment.getAmountPaise() != fetched.amountPaise()
                        || !trimOrEmpty(fetched.currency()).equalsIgnoreCase(payment.getCurrency())
                        || !payment.getRazorpayOrderId().equals(preCheck.storedRazorpayOrderId())) {
                    return VerificationResult.failure("Payment details do not match this order.");
                }

                if (paymentRepository.existsByRazorpayPaymentId(cleanPaymentId)) {
                    log.warn("Duplicate payment ID rejected for order {} and payment {}", publicId, cleanPaymentId);
                    return VerificationResult.contactSupport(
                        "This payment has already been used for another order. Please do not pay again — contact the canteen."
                    );
                }

                String safeMethod = Payment.truncateMethod(fetched.method());
                payment.markCaptured(cleanPaymentId, safeMethod);
                order.changeStatus(OrderStatus.PAID);

                paymentRepository.saveAndFlush(payment);
                orderRepository.saveAndFlush(order);

                return VerificationResult.success("Payment confirmed! Your order is marked as PAID.");
            });
        } catch (OptimisticLockingFailureException | OptimisticLockException
                | PessimisticLockingFailureException | LockTimeoutException | PessimisticLockException ex) {
            log.warn("Lock conflict during verification for order {} (exception={})", publicId, ex.getClass().getSimpleName());
            return handleConcurrentUpdate(publicId, owner, cleanPaymentId);
        } catch (DataIntegrityViolationException ex) {
            log.warn(
                "Unique payment constraint prevented duplicate apply for order {} and payment {} (exception={})",
                publicId, cleanPaymentId, ex.getClass().getSimpleName()
            );
            return VerificationResult.contactSupport(
                "This payment has already been applied. Please do not pay again — contact the canteen."
            );
        }
    }

    private VerificationResult handleConcurrentUpdate(UUID publicId, User owner, String paymentId) {
        return transactionTemplate.execute(status -> {
            Order order = orderRepository.findByPublicIdAndOwner(publicId, owner)
                .orElseThrow(() -> new OrderService.OrderNotFoundException("Order not found."));
            Payment payment = paymentRepository.findByOrder(order).orElse(null);

            return concurrentResult(order, payment, paymentId);
        });
    }

    private static VerificationResult concurrentResult(Order order, Payment payment, String paymentId) {
        if (order.getStatus() == OrderStatus.PAID && payment != null && paymentId.equals(payment.getRazorpayPaymentId())) {
            return VerificationResult.success("Payment confirmed! Your order is marked as PAID.");
        }
        return VerificationResult.pending("Payment is being confirmed, please refresh.");
    }

    private static String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private enum PreCheckOutcome {
        READY,
        ALREADY_PAID,
        FAILED
    }

    private record PreCheckResult(
        PreCheckOutcome outcome,
        String storedRazorpayOrderId,
        long expectedAmountPaise,
        String message
    ) {
        static PreCheckResult ready(String orderId, long amountPaise) {
            return new PreCheckResult(PreCheckOutcome.READY, orderId, amountPaise, null);
        }

        static PreCheckResult alreadyPaid() {
            return new PreCheckResult(PreCheckOutcome.ALREADY_PAID, null, 0L, null);
        }

        static PreCheckResult failed(String message) {
            return new PreCheckResult(PreCheckOutcome.FAILED, null, 0L, message);
        }
    }

    public enum VerificationOutcome {
        SUCCESS,
        PENDING,
        RETRYABLE_FAILURE,
        CONTACT_SUPPORT,
        FAILURE
    }

    public record VerificationResult(VerificationOutcome outcome, String message) {
        static VerificationResult success(String message) {
            return new VerificationResult(VerificationOutcome.SUCCESS, message);
        }

        static VerificationResult pending(String message) {
            return new VerificationResult(VerificationOutcome.PENDING, message);
        }

        static VerificationResult retryableFailure(String message) {
            return new VerificationResult(VerificationOutcome.RETRYABLE_FAILURE, message);
        }

        static VerificationResult contactSupport(String message) {
            return new VerificationResult(VerificationOutcome.CONTACT_SUPPORT, message);
        }

        static VerificationResult failure(String message) {
            return new VerificationResult(VerificationOutcome.FAILURE, message);
        }
    }

    public static class PaymentStateException extends RuntimeException {
        public PaymentStateException(String message) {
            super(message);
        }
    }
}
