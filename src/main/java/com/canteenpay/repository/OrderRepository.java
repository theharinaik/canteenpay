package com.canteenpay.repository;

import com.canteenpay.dto.AdminOrderRow;
import com.canteenpay.dto.OrderStatusCountRow;
import com.canteenpay.dto.OrderSummaryRow;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.User;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, Long> {

    @EntityGraph(attributePaths = "items")
    Optional<Order> findByPublicIdAndOwner(UUID publicId, User owner);

    /**
     * Acquires a row-level pessimistic write lock (SELECT ... FOR UPDATE) with a 5-second JPA lock timeout hint
     * so simultaneous "Pay now" clicks on the same order cannot create duplicate Razorpay orders.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "5000"))
    @Query("SELECT o FROM Order o WHERE o.publicId = :publicId AND o.owner = :owner")
    Optional<Order> findWithLockByPublicIdAndOwner(@Param("publicId") UUID publicId, @Param("owner") User owner);

    /**
     * Acquires a row-level pessimistic write lock by publicId (used by the verified Razorpay webhook,
     * which has no logged-in browser user).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "5000"))
    @Query("SELECT o FROM Order o WHERE o.publicId = :publicId")
    Optional<Order> findWithLockByPublicId(@Param("publicId") UUID publicId);

    /**
     * Fetches a user's order summaries, total item counts, and refund status in ONE SQL query (no N+1).
     * Each order has at most one refund row (enforced by uk_refunds_order_id), so SUM is never inflated.
     */
    @Query("""
        SELECT new com.canteenpay.dto.OrderSummaryRow(
            o.publicId,
            o.status,
            o.totalPaise,
            COALESCE(SUM(i.quantity), 0),
            o.createdAt,
            r.status
        )
        FROM Order o
        LEFT JOIN o.items i
        LEFT JOIN Refund r ON r.order = o
        WHERE o.owner = :owner
        GROUP BY o.id, o.publicId, o.status, o.totalPaise, o.createdAt, r.status
        ORDER BY o.createdAt DESC, o.id DESC
        """)
    List<OrderSummaryRow> findOrderSummariesByOwner(@Param("owner") User owner);

    @EntityGraph(attributePaths = {"items", "owner"})
    Optional<Order> findWithDetailsByPublicId(UUID publicId);

    /**
     * Single-query paginated admin order list with optional status filter and escaped search
     * on publicId or owner email. Explicit countQuery avoids inflated counts from the items join.
     */
    @Query(
        value = """
            SELECT new com.canteenpay.dto.AdminOrderRow(
                o.publicId,
                u.email,
                o.status,
                o.totalPaise,
                COALESCE(SUM(i.quantity), 0),
                o.createdAt
            )
            FROM Order o
            JOIN o.owner u
            LEFT JOIN o.items i
            WHERE (:status IS NULL OR o.status = :status)
              AND (
                  :searchPattern IS NULL
                  OR LOWER(u.email) LIKE :searchPattern ESCAPE '\\'
                  OR LOWER(CAST(o.publicId AS string)) LIKE :searchPattern ESCAPE '\\'
              )
            GROUP BY o.id, o.publicId, u.email, o.status, o.totalPaise, o.createdAt
            ORDER BY o.createdAt DESC, o.id DESC
            """,
        countQuery = """
            SELECT COUNT(o.id)
            FROM Order o
            JOIN o.owner u
            WHERE (:status IS NULL OR o.status = :status)
              AND (
                  :searchPattern IS NULL
                  OR LOWER(u.email) LIKE :searchPattern ESCAPE '\\'
                  OR LOWER(CAST(o.publicId AS string)) LIKE :searchPattern ESCAPE '\\'
              )
            """
    )
    Page<AdminOrderRow> findAdminOrderSummaries(
        @Param("status") OrderStatus status,
        @Param("searchPattern") String searchPattern,
        Pageable pageable
    );

    /**
     * Counts orders grouped by status across ALL orders in the database (one SQL query).
     */
    @Query("""
        SELECT new com.canteenpay.dto.OrderStatusCountRow(o.status, COUNT(o.id))
        FROM Order o
        GROUP BY o.status
        """)
    List<OrderStatusCountRow> countOrdersByStatus();
}
