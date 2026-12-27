package com.canteenpay;

import com.canteenpay.controller.PaymentController;
import com.canteenpay.service.PaymentService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.canteenpay.dto.OrderLineRequest;
import com.canteenpay.dto.OrderView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class PaymentIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private TransactionTemplate transactions;

    @ParameterizedTest
    @ValueSource(strings = {"pending", "same", "different", "locked-same", "locked-different"})
    void browserLockConflictRereadsBeforeRedirect(String winner) throws Exception {
        var view = createAliceOrder();
        String id = startPaymentAndGetRazorpayOrderId(view, alice);
        String pid = "pay_browser";
        boolean samePayment = winner.endsWith("same");
        boolean lockAcquired = winner.startsWith("locked-");
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(pid, id, 10000, "INR", "captured", "upi"));
        var orders = Mockito.mock(OrderRepository.class);
        var service = new PaymentService(orders, paymentRepository, fakeGateway, transactions);
        var controller = new PaymentController(orderService, service);
        var browser = MockMvcBuilders.standaloneSetup(controller).build();
        Mockito.when(orders.findByPublicIdAndOwner(view.publicId(), alice))
            .thenAnswer(call -> orderRepository.findByPublicIdAndOwner(view.publicId(), alice));
        Mockito.when(orders.findWithLockByPublicIdAndOwner(view.publicId(), alice))
            .thenAnswer(call -> {
                if (!winner.equals("pending")) {
                    var independent = new TransactionTemplate(
                        transactions.getTransactionManager());
                    independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                    independent.executeWithoutResult(tx -> {
                        Order order = orderRepository.findWithLockByPublicIdAndOwner(view.publicId(), alice).orElseThrow();
                        paymentRepository.findByOrder(order).orElseThrow()
                            .markCaptured(samePayment ? pid : "pay_other", "upi");
                        order.changeStatus(OrderStatus.PAID);
                    });
                    if (lockAcquired) {
                        return orderRepository.findWithLockByPublicIdAndOwner(view.publicId(), alice);
                    }
                    throw new OptimisticLockingFailureException("concurrent update");
                }
                throw new CannotAcquireLockException("lock timeout");
            });
        var result = browser.perform(post("/orders/" + view.publicId() + "/payment/verify")
                .principal(new TestingAuthenticationToken(alice.getEmail(), null))
                .param("razorpay_order_id", id).param("razorpay_payment_id", pid)
                .param("razorpay_signature", fakeGateway.sign(id, pid)))
            .andExpect(redirectedUrl("/orders/" + view.publicId()))
            .andExpect(flash().attributeCount(1));
        Mockito.verify(orders, Mockito.times(lockAcquired ? 1 : 2)).findByPublicIdAndOwner(view.publicId(), alice);
        if (samePayment) {
            result.andExpect(flash().attribute("paymentSuccess", containsString("confirmed")));
        } else {
            result.andExpect(flash().attribute("paymentInfo", "Payment is being confirmed, please refresh."));
        }
        var saved = paymentRepository.findByRazorpayOrderId(id).orElseThrow();
        assertThat(saved.getOrder().getStatus()).isEqualTo(winner.equals("pending") ? OrderStatus.CREATED : OrderStatus.PAID);
        assertThat(saved.getRazorpayPaymentId()).isEqualTo(switch (winner) {
            case "pending" -> null;
            case "same", "locked-same" -> pid;
            default -> "pay_other";
        });
    }

    @Test
    void recoveryRejectsUncapturedMismatchedAndAmbiguousAttempts() throws Exception {
        OrderView order = createAliceOrder();
        String id = startPaymentAndGetRazorpayOrderId(order, alice);
        for (var attempt : List.of(
                new PaymentGateway.GatewayPayment("pay_1", id, 10000, "INR", "authorized", "upi"),
                new PaymentGateway.GatewayPayment("pay_1", id, 10000, "INR", "failed", "upi"),
                new PaymentGateway.GatewayPayment("pay_1", id, 10000, "USD", "captured", "upi"),
                new PaymentGateway.GatewayPayment("pay_1", id, 100, "INR", "captured", "upi"),
                new PaymentGateway.GatewayPayment("pay_1", "other", 10000, "INR", "captured", "upi"))) {
            fakeGateway.stubPayment(attempt);
            if (!id.equals(attempt.orderId())) {
                var gateway = Mockito.spy(fakeGateway);
                Mockito.doReturn(List.of(attempt)).when(gateway).fetchOrderPayments(id);
                var service = new PaymentService(orderRepository, paymentRepository, gateway, transactions);
                assertThat(service.reconcile(order.publicId(), alice).outcome())
                    .isEqualTo(PaymentService.VerificationOutcome.FAILURE);
                Mockito.verify(gateway, Mockito.never()).fetchPayment(attempt.id());
            } else {
                paymentService.reconcile(order.publicId(), alice);
            }
            assertThat(orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CREATED);
        }
        for (String pid : List.of("pay_1", "pay_2")) {
            fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(pid, id, 10000, "INR", "captured", "upi"));
        }
        paymentService.reconcile(order.publicId(), alice);
        assertThat(orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);
    }

    @Test
    void concurrentRecoveryAndLateSignedCallbackApplyOneCapture() throws Exception {
        OrderView order = createAliceOrder();
        String id = startPaymentAndGetRazorpayOrderId(order, alice);
        String pid = "pay_recovered";
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(pid, id, 10000, "INR", "captured", "upi"));
        assertThatThrownBy(() -> paymentService.reconcile(order.publicId(), bob))
            .isInstanceOf(PaymentService.PaymentStateException.class);
        java.util.stream.IntStream.range(0, 4).parallel().forEach(i -> paymentService.reconcile(order.publicId(), alice));
        assertThat(orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        paymentService.verifyPayment(order.publicId(), alice, id, pid, fakeGateway.sign(id, pid));
        assertThat(paymentRepository.count()).isEqualTo(1);
        assertThat(paymentRepository.findByRazorpayPaymentId(pid)).isPresent();
    }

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

    private User alice;
    private User bob;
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
        bob = userRepository.save(new User("Bob", "bob@college.edu", passwordEncoder.encode("password123"), Role.USER));
    }

    private OrderView createAliceOrder() {
        return orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 2))); // ₹100.00 (10000 paise)
    }

    private String startPaymentAndGetRazorpayOrderId(OrderView order, User owner) throws Exception {
        mockMvc.perform(post("/orders/" + order.publicId() + "/pay")
                .with(user(owner.getEmail()).roles("USER"))
                .with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId() + "/checkout"));

        Order entity = orderRepository.findByPublicIdAndOwner(order.publicId(), owner).orElseThrow();
        return paymentRepository.findByOrder(entity).orElseThrow().getRazorpayOrderId();
    }

    @Test
    void validPaymentMarksOrderPaidShowsDetailsAndIsIdempotent() throws Exception {
        OrderView order = createAliceOrder();
        String rzpOrderId = startPaymentAndGetRazorpayOrderId(order, alice);

        // Checkout page includes public key id, CSP header, external JS, and NEVER the key secret
        mockMvc.perform(get("/orders/" + order.publicId() + "/checkout")
                .with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")))
            .andExpect(header().string("Content-Security-Policy", containsString("https://checkout.razorpay.com")))
            .andExpect(header().string("Content-Security-Policy", containsString("https://api.razorpay.com")))
            .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")))
            .andExpect(header().string("Content-Security-Policy", containsString("form-action 'self'")))
            .andExpect(content().string(containsString(FakePaymentGateway.FAKE_PUBLIC_KEY_ID)))
            .andExpect(content().string(containsString("/js/checkout.js")))
            .andExpect(content().string(not(containsString(FakePaymentGateway.FAKE_KEY_SECRET))));

        String paymentId = "pay_valid_001";
        String signature = fakeGateway.sign(rzpOrderId, paymentId);
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            paymentId, rzpOrderId, 10000L, "INR", "captured", "upi"
        ));

        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", paymentId)
                .param("razorpay_signature", signature))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId()))
            .andExpect(flash().attributeExists("paymentSuccess"));

        Order updated = orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow();
        Payment payment = paymentRepository.findByOrder(updated).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(payment.getRazorpayPaymentId()).isEqualTo(paymentId);
        assertThat(payment.getMethod()).isEqualTo("upi");

        // Order page shows PAID state, payment id, method, and NEVER the key secret
        mockMvc.perform(get("/orders/" + order.publicId())
                .with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("PAID")))
            .andExpect(content().string(containsString(paymentId)))
            .andExpect(content().string(containsString("upi")))
            .andExpect(content().string(not(containsString(FakePaymentGateway.FAKE_KEY_SECRET))));

        // Verifying twice with same payment ID is idempotent (1 payment row, still success)
        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", paymentId)
                .param("razorpay_signature", signature))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId()))
            .andExpect(flash().attributeExists("paymentSuccess"));
        assertThat(paymentRepository.count()).isEqualTo(1);

        // PAID order cannot be paid again
        mockMvc.perform(post("/orders/" + order.publicId() + "/pay")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId()))
            .andExpect(flash().attributeExists("paymentError"));
        assertThat(fakeGateway.getCreateOrderCalls()).isEqualTo(1);
    }

    @Test
    void clickingPayTwiceReusesRazorpayOrderAndIgnoresBrowserAmount() throws Exception {
        OrderView order = createAliceOrder(); // stored total = 10000 paise

        mockMvc.perform(post("/orders/" + order.publicId() + "/pay")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("amount", "100")
                .param("total", "1"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId() + "/checkout"));

        assertThat(fakeGateway.getLastCreatedAmountPaise()).isEqualTo(10000L);
        assertThat(fakeGateway.getCreateOrderCalls()).isEqualTo(1);

        // Clicking Pay a second time reuses the exact same Razorpay order
        mockMvc.perform(post("/orders/" + order.publicId() + "/pay")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId() + "/checkout"));

        assertThat(fakeGateway.getCreateOrderCalls()).isEqualTo(1);
        assertThat(paymentRepository.count()).isEqualTo(1);
    }

    @Test
    void wrongSignatureIsRejectedAndOrderStaysCreated() throws Exception {
        OrderView order = createAliceOrder();
        String rzpOrderId = startPaymentAndGetRazorpayOrderId(order, alice);

        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", "pay_bad_sig")
                .param("razorpay_signature", "totally_wrong_signature"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId()))
            .andExpect(flash().attributeExists("paymentError"));

        Order stillCreated = orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow();
        assertThat(stillCreated.getStatus()).isEqualTo(OrderStatus.CREATED);
    }

    @Test
    void razorpayOrderIdFromAnotherOrderIsRejected() throws Exception {
        OrderView order1 = createAliceOrder();
        OrderView order2 = orderService.placeOrder(bob, List.of(new OrderLineRequest(dosa.getId(), 1)));
        startPaymentAndGetRazorpayOrderId(order1, alice);
        String bobRzpOrderId = startPaymentAndGetRazorpayOrderId(order2, bob);

        mockMvc.perform(post("/orders/" + order1.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", bobRzpOrderId)
                .param("razorpay_payment_id", "pay_swap_001")
                .param("razorpay_signature", fakeGateway.sign(bobRzpOrderId, "pay_swap_001")))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order1.publicId()))
            .andExpect(flash().attributeExists("paymentError"));

        assertThat(orderRepository.findByPublicIdAndOwner(order1.publicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);
    }

    @Test
    void amountMismatchShowsContactCanteenAndStaysCreated() throws Exception {
        OrderView order = createAliceOrder();
        String rzpOrderId = startPaymentAndGetRazorpayOrderId(order, alice);
        String paymentId = "pay_mismatch_001";

        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            paymentId, rzpOrderId, 5000L, "INR", "captured", "card" // Expected 10000L!
        ));

        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", paymentId)
                .param("razorpay_signature", fakeGateway.sign(rzpOrderId, paymentId)))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + order.publicId()))
            .andExpect(flash().attribute("paymentError", org.hamcrest.Matchers.containsString("do not pay again")));

        assertThat(orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);
    }

    @Test
    void authorizedAndFailedStatusesLeaveOrderCreated() throws Exception {
        OrderView order = createAliceOrder();
        String rzpOrderId = startPaymentAndGetRazorpayOrderId(order, alice);

        // Authorized -> pending message, still CREATED
        String authPayId = "pay_auth_001";
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            authPayId, rzpOrderId, 10000L, "INR", "authorized", "upi"
        ));
        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", authPayId)
                .param("razorpay_signature", fakeGateway.sign(rzpOrderId, authPayId)))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attribute("paymentInfo", org.hamcrest.Matchers.containsString("being confirmed")));

        assertThat(orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);

        // Failed -> friendly failure + Try again flag, still CREATED
        String failedPayId = "pay_failed_001";
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            failedPayId, rzpOrderId, 10000L, "INR", "failed", "card"
        ));
        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", failedPayId)
                .param("razorpay_signature", fakeGateway.sign(rzpOrderId, failedPayId)))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("paymentError"))
            .andExpect(flash().attribute("showTryAgain", true));

        assertThat(orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);
    }

    @Test
    void failedAttemptCanRetryWithNewPaymentIdOnSameGatewayOrder() throws Exception {
        OrderView order = createAliceOrder();
        String gatewayOrder = startPaymentAndGetRazorpayOrderId(order, alice);
        for (String status : List.of("failed", "captured")) {
            String paymentId = "pay_retry_" + status;
            fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
                paymentId, gatewayOrder, 10000L, "INR", status, "upi"));
            mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                    .with(user(alice.getEmail()).roles("USER")).with(csrf())
                    .param("razorpay_order_id", gatewayOrder)
                    .param("razorpay_payment_id", paymentId)
                    .param("razorpay_signature", fakeGateway.sign(gatewayOrder, paymentId)))
                .andExpect(status().is3xxRedirection());
            Order saved = orderRepository.findByPublicIdAndOwner(order.publicId(), alice).orElseThrow();
            if ("failed".equals(status)) {
                assertThat(saved.getStatus()).isEqualTo(OrderStatus.CREATED);
                assertThat(startPaymentAndGetRazorpayOrderId(order, alice)).isEqualTo(gatewayOrder);
            } else {
                assertThat(saved.getStatus()).isEqualTo(OrderStatus.PAID);
                assertThat(paymentRepository.findByOrder(saved).orElseThrow().getRazorpayPaymentId())
                    .isEqualTo(paymentId);
            }
        }
    }
    @Test
    void samePaymentIdCannotBeAppliedToSecondOrder() throws Exception {
        OrderView order1 = createAliceOrder();
        OrderView order2 = orderService.placeOrder(bob, List.of(new OrderLineRequest(dosa.getId(), 2)));
        String rzpOrder1 = startPaymentAndGetRazorpayOrderId(order1, alice);
        String rzpOrder2 = startPaymentAndGetRazorpayOrderId(order2, bob);

        String sharedPaymentId = "pay_shared_001";
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            sharedPaymentId, rzpOrder1, 10000L, "INR", "captured", "upi"
        ));

        // Pay order1 successfully
        mockMvc.perform(post("/orders/" + order1.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrder1)
                .param("razorpay_payment_id", sharedPaymentId)
                .param("razorpay_signature", fakeGateway.sign(rzpOrder1, sharedPaymentId)))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("paymentSuccess"));

        // Try reusing the same paymentId on order2 (even if gateway returns order2's id)
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            sharedPaymentId, rzpOrder2, 10000L, "INR", "captured", "upi"
        ));
        mockMvc.perform(post("/orders/" + order2.publicId() + "/payment/verify")
                .with(user(bob.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrder2)
                .param("razorpay_payment_id", sharedPaymentId)
                .param("razorpay_signature", fakeGateway.sign(rzpOrder2, sharedPaymentId)))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("paymentError"));

        assertThat(orderRepository.findByPublicIdAndOwner(order2.publicId(), bob).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);

        // Confirm DB unique constraint directly too
        Order order2Entity = orderRepository.findByPublicIdAndOwner(order2.publicId(), bob).orElseThrow();
        Payment order2Payment = paymentRepository.findByOrder(order2Entity).orElseThrow();
        order2Payment.markCaptured(sharedPaymentId, "upi");
        assertThatThrownBy(() -> paymentRepository.saveAndFlush(order2Payment))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void otherUserGets404AndMissingCsrfReturns403() throws Exception {
        OrderView aliceOrder = createAliceOrder();
        startPaymentAndGetRazorpayOrderId(aliceOrder, alice);

        // Bob gets 404 on pay, checkout, and verify
        mockMvc.perform(post("/orders/" + aliceOrder.publicId() + "/pay")
                .with(user(bob.getEmail()).roles("USER"))
                .with(csrf()))
            .andExpect(status().isNotFound());

        mockMvc.perform(get("/orders/" + aliceOrder.publicId() + "/checkout")
                .with(user(bob.getEmail()).roles("USER")))
            .andExpect(status().isNotFound());

        mockMvc.perform(post("/orders/" + aliceOrder.publicId() + "/payment/verify")
                .with(user(bob.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", "order_x")
                .param("razorpay_payment_id", "pay_x")
                .param("razorpay_signature", "sig_x"))
            .andExpect(status().isNotFound());

        // Missing CSRF returns 403 on pay and verify
        mockMvc.perform(post("/orders/" + aliceOrder.publicId() + "/pay")
                .with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/orders/" + aliceOrder.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .param("razorpay_order_id", "order_x")
                .param("razorpay_payment_id", "pay_x")
                .param("razorpay_signature", "sig_x"))
            .andExpect(status().isForbidden());
    }

    @Test
    void verifyCallbackLogsOrderIdAndOutcomeOnlyWithoutSecretsOrPaymentId(CapturedOutput output) throws Exception {
        OrderView order = createAliceOrder();
        String rzpOrderId = startPaymentAndGetRazorpayOrderId(order, alice);

        // 1. Failure (bad signature)
        String badSig = "sig_bad_must_not_log";
        String badPayId = "pay_bad_must_not_log";
        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", badPayId)
                .param("razorpay_signature", badSig))
            .andExpect(status().is3xxRedirection());

        // 2. Authorized (pending)
        String pendingPayId = "pay_pend_must_not_log";
        String pendingSig = fakeGateway.sign(rzpOrderId, pendingPayId);
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            pendingPayId, rzpOrderId, 10000L, "INR", "authorized", "upi"
        ));
        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", pendingPayId)
                .param("razorpay_signature", pendingSig))
            .andExpect(status().is3xxRedirection());

        // 3. Success (captured) + 4. Already-PAID idempotent success
        String okPayId = "pay_ok_must_not_log";
        String okSig = fakeGateway.sign(rzpOrderId, okPayId);
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            okPayId, rzpOrderId, 10000L, "INR", "captured", "netbanking"
        ));
        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", okPayId)
                .param("razorpay_signature", okSig))
            .andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/orders/" + order.publicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", rzpOrderId)
                .param("razorpay_payment_id", okPayId)
                .param("razorpay_signature", okSig))
            .andExpect(status().is3xxRedirection());

        String logs = output.getOut();
        String prefix = "verify callback received for order " + order.publicId() + ", result ";
        assertThat(logs).contains(prefix + "FAILURE");
        assertThat(logs).contains(prefix + "PENDING");
        assertThat(logs).contains(prefix + "SUCCESS");

        // Ensure NO payment IDs, signatures, or secrets appear in verify-callback log lines
        List<String> verifyLines = logs.lines()
            .filter(line -> line.contains("verify callback received for order"))
            .toList();
        assertThat(verifyLines).hasSize(4);
        assertThat(verifyLines).allSatisfy(line -> {
            assertThat(line).doesNotContain(badPayId);
            assertThat(line).doesNotContain(pendingPayId);
            assertThat(line).doesNotContain(okPayId);
            assertThat(line).doesNotContain(badSig);
            assertThat(line).doesNotContain(pendingSig);
            assertThat(line).doesNotContain(okSig);
            assertThat(line).doesNotContain(FakePaymentGateway.FAKE_KEY_SECRET);
        });
    }
}
