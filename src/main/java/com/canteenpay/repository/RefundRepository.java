package com.canteenpay.repository;

import com.canteenpay.entity.Order;
import com.canteenpay.entity.Refund;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface RefundRepository extends JpaRepository<Refund, Long> {

    @EntityGraph(attributePaths = "requestedBy")
    Optional<Refund> findByOrder(Order order);

    @EntityGraph(attributePaths = {"order", "requestedBy"})
    Optional<Refund> findByOrderPublicId(UUID orderPublicId);

    Optional<Refund> findByRazorpayRefundId(String razorpayRefundId);

    boolean existsByRazorpayRefundId(String razorpayRefundId);
}
