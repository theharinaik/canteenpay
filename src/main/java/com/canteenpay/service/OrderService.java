package com.canteenpay.service;

import com.canteenpay.dto.OrderItemView;
import com.canteenpay.dto.OrderLineRequest;
import com.canteenpay.dto.OrderSummaryRow;
import com.canteenpay.dto.OrderSummaryView;
import com.canteenpay.dto.OrderView;
import com.canteenpay.dto.PaymentSummaryView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderItem;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.Refund;
import com.canteenpay.entity.User;
import com.canteenpay.repository.MenuItemRepository;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import com.canteenpay.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class OrderService {

    public static final int MAX_QUANTITY_PER_ITEM = 10;
    public static final int MAX_DISTINCT_ITEMS = 15;
    public static final long MIN_ORDER_TOTAL_PAISE = 100L;     // ₹1.00 (Razorpay minimum)
    public static final long MAX_ORDER_TOTAL_PAISE = 500_000L; // ₹5,000.00 safety cap
    private static final DateTimeFormatter ORDER_TIME_FORMAT =
        DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH).withZone(ZoneId.of("Asia/Kolkata"));

    private final OrderRepository orderRepository;
    private final MenuItemRepository menuItemRepository;
    private final UserRepository userRepository;
    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;

    public OrderService(
            OrderRepository orderRepository,
            MenuItemRepository menuItemRepository,
            UserRepository userRepository,
            PaymentRepository paymentRepository,
            RefundRepository refundRepository) {
        this.orderRepository = orderRepository;
        this.menuItemRepository = menuItemRepository;
        this.userRepository = userRepository;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
    }

    /**
     * Finds the signed-in User entity by normalized email.
     */
    @Transactional(readOnly = true)
    public User requireUserByEmail(String email) {
        String normalized = UserService.normalizeEmail(email);
        return userRepository.findByEmail(normalized)
            .orElseThrow(() -> new IllegalStateException("Authenticated user account was not found."));
    }

    /**
     * Places a new order inside one database transaction.
     * Prices, item names, and totals always come from PostgreSQL — never from the browser.
     * Duplicate menu item IDs are rejected (each item may appear only once).
     */
    @Transactional
    public OrderView placeOrder(User owner, List<OrderLineRequest> requestedItems) {
        if (owner == null) {
            throw new InvalidOrderException("Please log in to place an order.");
        }
        if (requestedItems == null || requestedItems.isEmpty()) {
            throw new InvalidOrderException("Please choose at least one item to place an order.");
        }
        if (requestedItems.size() > MAX_DISTINCT_ITEMS) {
            throw new InvalidOrderException("You can order at most " + MAX_DISTINCT_ITEMS + " different items at once.");
        }

        Set<Long> seenMenuItemIds = new HashSet<>();
        List<OrderItem> snapshotItems = new ArrayList<>();
        long orderTotalPaise = 0L;

        for (OrderLineRequest line : requestedItems) {
            if (line == null || line.menuItemId() == null) {
                throw new InvalidOrderException("Invalid menu item selected.");
            }
            if (!seenMenuItemIds.add(line.menuItemId())) {
                throw new InvalidOrderException("Each menu item can only be listed once in an order.");
            }

            Integer quantity = line.quantity();
            if (quantity == null || quantity < 1 || quantity > MAX_QUANTITY_PER_ITEM) {
                throw new InvalidOrderException(
                    "Quantity for each item must be between 1 and " + MAX_QUANTITY_PER_ITEM + "."
                );
            }

            MenuItem menuItem = menuItemRepository.findById(line.menuItemId())
                .orElseThrow(() -> new InvalidOrderException("One of the selected menu items could not be found."));

            if (!menuItem.isAvailable()) {
                throw new InvalidOrderException(menuItem.getName() + " is currently unavailable.");
            }

            // Copy price and name from PostgreSQL and compute exact totals with overflow checks.
            long unitPricePaise = menuItem.getPricePaise();
            long lineTotalPaise;
            try {
                lineTotalPaise = Math.multiplyExact(unitPricePaise, quantity);
                orderTotalPaise = Math.addExact(orderTotalPaise, lineTotalPaise);
            } catch (ArithmeticException ex) {
                throw new InvalidOrderException("Order total is too large.");
            }

            snapshotItems.add(new OrderItem(
                menuItem.getId(),
                menuItem.getName(),
                unitPricePaise,
                quantity,
                lineTotalPaise
            ));
        }

        if (orderTotalPaise < MIN_ORDER_TOTAL_PAISE) {
            throw new InvalidOrderException("Order total must be at least " + MenuService.formatPricePaise(MIN_ORDER_TOTAL_PAISE) + ".");
        }
        if (orderTotalPaise > MAX_ORDER_TOTAL_PAISE) {
            throw new InvalidOrderException("Order total cannot exceed " + MenuService.formatPricePaise(MAX_ORDER_TOTAL_PAISE) + ".");
        }

        Order order = new Order(owner, orderTotalPaise);
        for (OrderItem item : snapshotItems) {
            order.addItem(item);
        }

        Order saved = orderRepository.save(order);
        return toOrderView(saved);
    }

    /**
     * Looks up an order by publicId AND owner. Throws OrderNotFoundException (404)
     * whether the order does not exist OR belongs to someone else.
     */
    @Transactional(readOnly = true)
    public OrderView getOrderForUser(UUID publicId, User owner) {
        Order order = orderRepository.findByPublicIdAndOwner(publicId, owner)
            .orElseThrow(() -> new OrderNotFoundException("Order not found."));
        return toOrderView(order);
    }

    /**
     * Lists the logged-in user's orders newest first in a single SQL query (no N+1 queries).
     */
    @Transactional(readOnly = true)
    public List<OrderSummaryView> getOrdersForUser(User owner) {
        List<OrderSummaryRow> rows = orderRepository.findOrderSummariesByOwner(owner);
        return rows.stream()
            .map(row -> new OrderSummaryView(
                row.publicId(),
                row.status().name(),
                MenuService.formatPricePaise(row.totalPaise()),
                row.totalQuantity(),
                formatOrderTime(row.createdAt()),
                row.refundStatus() != null ? row.refundStatus().name() : null
            ))
            .toList();
    }

    private OrderView toOrderView(Order order) {
        List<OrderItemView> itemViews = order.getItems().stream()
            .map(item -> new OrderItemView(
                item.getItemName(),
                MenuService.resolveImagePath(item.getItemName()),
                MenuService.formatPricePaise(item.getUnitPricePaise()),
                item.getQuantity(),
                MenuService.formatPricePaise(item.getLineTotalPaise())
            ))
            .toList();

        PaymentSummaryView paymentView = paymentRepository.findByOrder(order)
            .filter(p -> p.getRazorpayPaymentId() != null)
            .map(p -> new PaymentSummaryView(p.getRazorpayPaymentId(), p.getStatus(), p.getMethod()))
            .orElse(null);

        String refundStatus = refundRepository.findByOrder(order)
            .map(r -> r.getStatus().name())
            .orElse(null);

        return new OrderView(
            order.getPublicId(),
            order.getStatus().name(),
            MenuService.formatPricePaise(order.getTotalPaise()),
            formatOrderTime(order.getCreatedAt()),
            itemViews,
            paymentView,
            refundStatus
        );
    }

    private String formatOrderTime(Instant instant) {
        return ORDER_TIME_FORMAT.format(instant);
    }

    public static class InvalidOrderException extends RuntimeException {
        public InvalidOrderException(String message) {
            super(message);
        }
    }

    public static class OrderNotFoundException extends RuntimeException {
        public OrderNotFoundException(String message) {
            super(message);
        }
    }
}
