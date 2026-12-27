package com.canteenpay.service;

import com.canteenpay.entity.*;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.UserRepository;
import com.canteenpay.service.PaymentGateway.GatewayPayment;
import jakarta.persistence.EntityManager;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PaymentRecoveryTests {
    private static final Instant NOW = Instant.parse("2040-01-01T00:00:00Z");
    @Autowired OrderRepository orders;
    @Autowired PaymentRepository payments;
    @Autowired UserRepository users;
    @Autowired EntityManager entityManager;
    @Autowired TransactionTemplate transactions;
    private final PaymentGateway gateway = mock(PaymentGateway.class);
    private PaymentRecovery recovery;
    private User owner;

    @BeforeEach
    void setup() {
        owner = users.save(new User("Recovery", "recovery@example.invalid", "unused", Role.USER));
        recovery = new PaymentRecovery(payments, new PaymentService(orders, payments, gateway, transactions));
    }

    private String session(OrderStatus status, long age, String currency) {
        Order order = new Order(owner, 10000);
        if (status == OrderStatus.REFUNDED) {
            order.changeStatus(OrderStatus.PAID);
        }
        if (status != OrderStatus.CREATED) {
            order.changeStatus(status);
        }
        orders.save(order);
        String id = "order_" + UUID.randomUUID();
        Payment payment = new Payment(order, id, 10000, currency, "created");
        ReflectionTestUtils.setField(payment, "createdAt", NOW.minusSeconds(age));
        payments.saveAndFlush(payment);
        return id;
    }

    private String pending() {
        return session(OrderStatus.CREATED, 300, "INR");
    }

    private GatewayPayment capture(String id) {
        var p = new GatewayPayment("pay_" + UUID.randomUUID(), id, 10000, "INR", "captured", "upi");
        when(gateway.fetchOrderPayments(id)).thenReturn(List.of(p));
        when(gateway.fetchPayment(p.id())).thenReturn(p);
        return p;
    }

    private void assertUnchanged(String id, OrderStatus status) {
        entityManager.flush();
        entityManager.clear();
        Payment saved = payments.findByRazorpayOrderId(id).orElseThrow();
        assertThat(saved.getOrder().getStatus()).isEqualTo(status);
        assertThat(saved.getRazorpayPaymentId()).isNull();
        assertThat(saved.getStatus()).isEqualTo("created");
    }

    @Test
    void skipsEveryNonCreatedOrder() {
        for (var status : List.of(OrderStatus.REFUNDED, OrderStatus.CANCELLED, OrderStatus.FAILED, OrderStatus.PAID)) {
            String id = session(status, 600, "INR");
            recovery.recoverAt(NOW);
            assertUnchanged(id, status);
        }
        verifyNoInteractions(gateway);
    }

    @Test
    void paymentAgeIncludesBothEndpointsOnly() {
        String young = session(OrderStatus.CREATED, 119, "INR");
        String min = session(OrderStatus.CREATED, 120, "INR");
        String max = session(OrderStatus.CREATED, 86400, "INR");
        String old = session(OrderStatus.CREATED, 86401, "INR");
        recovery.recoverAt(NOW);
        verify(gateway).fetchOrderPayments(min);
        verify(gateway).fetchOrderPayments(max);
        verifyNoMoreInteractions(gateway);
        assertUnchanged(young, OrderStatus.CREATED);
        assertUnchanged(old, OrderStatus.CREATED);
    }

    @Test
    void advancesBeyondTwentyPendingPaymentsAndWrapsAfterShortBatch() {
        var ids = java.util.stream.IntStream.range(0, 21).mapToObj(i -> pending()).toList();
        recovery.recoverAt(NOW);
        ids.subList(0, 20).forEach(id -> verify(gateway).fetchOrderPayments(id));
        verifyNoMoreInteractions(gateway);
        recovery.recoverAt(NOW);
        verify(gateway).fetchOrderPayments(ids.get(20));
        verifyNoMoreInteractions(gateway);
        recovery.recoverAt(NOW);
        verify(gateway, times(2)).fetchOrderPayments(ids.get(0));
    }

    @Test
    void listTimeoutAndDetailErrorDoNotBlockNextOrder() {
        String timeout = pending();
        when(gateway.fetchOrderPayments(timeout)).thenThrow(new PaymentGatewayException("timeout", new SocketTimeoutException()));
        String error = pending();
        var failed = capture(error);
        when(gateway.fetchPayment(failed.id())).thenThrow(new PaymentGatewayException("gateway unavailable"));
        String good = pending();
        var valid = capture(good);
        recovery.recoverAt(NOW);
        verify(gateway).fetchOrderPayments(timeout);
        verify(gateway).fetchPayment(failed.id());
        assertUnchanged(timeout, OrderStatus.CREATED);
        assertUnchanged(error, OrderStatus.CREATED);
        Payment paid = payments.findByRazorpayOrderId(good).orElseThrow();
        assertThat(paid.getOrder().getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(paid.getRazorpayPaymentId()).isEqualTo(valid.id());
    }

    @Test
    void secondFetchDisagreesWithListedCapture() {
        String id = pending();
        var listed = capture(id);
        when(gateway.fetchPayment(listed.id())).thenReturn(
            new GatewayPayment(listed.id(), id, 9999, "INR", "captured", "upi"));
        recovery.recoverAt(NOW);
        verify(gateway).fetchPayment(listed.id());
        assertUnchanged(id, OrderStatus.CREATED);
    }

    @Test
    void rejectsDifferentStoredCurrencyEvenWhenBothGatewayReadsAgree() {
        String id = session(OrderStatus.CREATED, 300, "USD");
        var listed = capture(id);
        recovery.recoverAt(NOW);
        verify(gateway).fetchPayment(listed.id());
        assertUnchanged(id, OrderStatus.CREATED);
    }
}
