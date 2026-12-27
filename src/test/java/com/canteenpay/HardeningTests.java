package com.canteenpay;

import com.canteenpay.dto.OrderLineRequest;
import com.canteenpay.dto.OrderView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderItem;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.Role;
import com.canteenpay.entity.User;
import com.canteenpay.repository.AdminActionRepository;
import com.canteenpay.repository.MenuItemRepository;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import com.canteenpay.repository.UserRepository;
import com.canteenpay.service.OrderService;
import com.canteenpay.service.PaymentGateway;
import com.canteenpay.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest
class HardeningTests {

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private AdminActionRepository adminActionRepository;

    @Autowired
    private MenuItemRepository menuItemRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private FakePaymentGateway fakeGateway;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private User alice;
    private MenuItem dosa;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();

        dosa = menuItemRepository.findAllByOrderByIdAsc().stream()
            .filter(i -> i.getName().equals("Masala Dosa")).findFirst().orElseThrow();
        alice = userRepository.save(new User("Alice", "alice@college.edu", passwordEncoder.encode("password123"), Role.USER));
    }

    @Test
    void paymentMethodIsTruncatedToColumnLengthAndHandlesBlank() {
        Order order = new Order(alice, 5000L);
        Payment payment = new Payment(order, "order_test_len", 5000L, "INR", "created");

        String overlongMethod = "a".repeat(80);
        payment.markCaptured("pay_len_1", overlongMethod);
        assertThat(payment.getMethod()).hasSize(Payment.MAX_METHOD_LENGTH);

        payment.markCaptured("pay_len_2", "   ");
        assertThat(payment.getMethod()).isEqualTo("unknown");

        payment.markCaptured("pay_len_3", null);
        assertThat(payment.getMethod()).isEqualTo("unknown");
    }

    @Test
    void userAndEntitiesUseIdBasedProxySafeEqualsAndHashCode() {
        User u1 = new User("Alice", "a@college.edu", "h1", Role.USER);
        User u2 = new User("Alice Copy", "b@college.edu", "h2", Role.USER);
        // Unsaved (null id) entities are not equal to each other
        assertThat(u1).isNotEqualTo(u2);

        ReflectionTestUtils.setField(u1, "id", 42L);
        ReflectionTestUtils.setField(u2, "id", 42L);
        assertThat(u1).isEqualTo(u2);
        assertThat(u1.hashCode()).isEqualTo(u2.hashCode());

        // Simulated Hibernate proxy subclass still equals real entity and has identical hashCode
        User userProxy = new User("Proxy", "p@college.edu", "hp", Role.USER) {
            @Override
            public Long getId() {
                return 42L;
            }
        };
        assertThat(u1).isEqualTo(userProxy);
        assertThat(userProxy).isEqualTo(u1);
        assertThat(userProxy.hashCode()).isEqualTo(u1.hashCode());

        Order order = new Order(u1, 5000L);
        ReflectionTestUtils.setField(order, "id", 7L);
        Order orderProxy = new Order(u1, 5000L) {
            @Override
            public Long getId() {
                return 7L;
            }
        };
        assertThat(order).isEqualTo(orderProxy);
        assertThat(orderProxy.hashCode()).isEqualTo(order.hashCode());

        MenuItem item = new MenuItem("Dosa", "Desc", 5000L, true);
        OrderItem orderItem = new OrderItem(1L, "Dosa", 5000L, 1, 5000L);
        Payment payment = new Payment(order, "order_1", 5000L, "INR", "created");
        assertThat(item.hashCode()).isEqualTo(MenuItem.class.hashCode());
        assertThat(orderItem.hashCode()).isEqualTo(OrderItem.class.hashCode());
        assertThat(payment.hashCode()).isEqualTo(Payment.class.hashCode());
    }

    @Test
    void concurrentInitiatePaymentCallsCreateOnlyOneGatewayOrder() throws Exception {
        OrderView order = orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 1)));

        CountDownLatch firstEnteredGateway = new CountDownLatch(1);
        CountDownLatch secondAboutToCall = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        fakeGateway.setOnCreateOrderHook(() -> {
            firstEnteredGateway.countDown();
            try {
                if (!releaseFirst.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to release first gateway call");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting in fake gateway", ex);
            }
        });

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> first = pool.submit(() -> paymentService.initiatePayment(order.publicId(), alice));

            // Wait deterministically until thread 1 holds the row lock and is inside createOrder().
            assertThat(firstEnteredGateway.await(5, TimeUnit.SECONDS)).isTrue();

            Future<?> second = pool.submit(() -> {
                secondAboutToCall.countDown();
                paymentService.initiatePayment(order.publicId(), alice);
            });

            assertThat(secondAboutToCall.await(5, TimeUnit.SECONDS)).isTrue();
            // Confirm thread 2 is blocked on the DB lock and has NOT entered createOrder().
            assertThat(fakeGateway.getCreateOrderCalls()).isEqualTo(1);

            // Release thread 1 so it saves the Payment row and commits, unblocking thread 2.
            releaseFirst.countDown();

            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        }

        // Thread 2 must have re-checked inside the lock and reused thread 1's Payment row.
        assertThat(fakeGateway.getCreateOrderCalls()).isEqualTo(1);
        assertThat(paymentRepository.count()).isEqualTo(1);
    }

    @Test
    void lockTimeoutShowsFriendlyMessage() {
        OrderRepository lockingRepo = mock(OrderRepository.class);
        PaymentRepository payRepo = mock(PaymentRepository.class);
        PaymentGateway gateway = mock(PaymentGateway.class);

        UUID orderId = UUID.randomUUID();
        when(lockingRepo.findWithLockByPublicIdAndOwner(any(), any()))
            .thenThrow(new CannotAcquireLockException("Simulated lock timeout"));

        PaymentService service = new PaymentService(lockingRepo, payRepo, gateway, transactionTemplate);

        assertThatThrownBy(() -> service.initiatePayment(orderId, alice))
            .isInstanceOf(PaymentService.PaymentStateException.class)
            .hasMessageContaining("Payment is already starting");
    }
}
