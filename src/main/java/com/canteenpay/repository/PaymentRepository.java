package com.canteenpay.repository;

import com.canteenpay.entity.Order;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByOrder(Order order);

    @EntityGraph(attributePaths = {"order", "order.owner"})
    java.util.List<Payment> findTop20ByOrderStatusAndCreatedAtBetweenAndIdGreaterThanOrderByIdAsc(
        com.canteenpay.entity.OrderStatus status, java.time.Instant since, java.time.Instant until, Long cursor);

    @EntityGraph(attributePaths = {"order", "order.items"})
    Optional<Payment> findByOrderPublicIdAndOrderOwner(UUID publicId, User owner);

    @EntityGraph(attributePaths = "order")
    Optional<Payment> findByRazorpayOrderId(String razorpayOrderId);

    @EntityGraph(attributePaths = "order")
    Optional<Payment> findByRazorpayPaymentId(String razorpayPaymentId);

    boolean existsByRazorpayPaymentId(String razorpayPaymentId);
}
