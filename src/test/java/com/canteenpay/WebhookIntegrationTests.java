package com.canteenpay;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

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
import com.canteenpay.repository.WebhookEventRepository;
import com.canteenpay.service.OrderService;
import com.canteenpay.service.PaymentGateway;
import com.canteenpay.service.PaymentService;
import com.canteenpay.service.WebhookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "razorpay.webhook-secret=test_webhook_secret_only_for_tests")
@ExtendWith(OutputCaptureExtension.class)
class WebhookIntegrationTests {

    private static final String WEBHOOK_SECRET = "test_webhook_secret_only_for_tests";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private WebhookService webhookService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private AdminActionRepository adminActionRepository;

    @Autowired
    private WebhookEventRepository webhookEventRepository;

    @Autowired
    private MenuItemRepository menuItemRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private FakePaymentGateway fakeGateway;

    private User alice;
    private MenuItem dosa;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        webhookEventRepository.deleteAll();
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();

        dosa = menuItemRepository.findAllByOrderByIdAsc().stream()
            .filter(i -> i.getName().equals("Masala Dosa")).findFirst().orElseThrow();
        alice = userRepository.save(new User("Alice", "alice@college.edu", passwordEncoder.encode("password123"), Role.USER));
    }

    private String signRawBytes(byte[] rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(rawBody));
    }

    private OrderWithPayment createOrderWithPayment() {
        OrderView orderView = orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 2))); // 10000 paise
        paymentService.initiatePayment(orderView.publicId(), alice);
        Order order = orderRepository.findByPublicIdAndOwner(orderView.publicId(), alice).orElseThrow();
        Payment payment = paymentRepository.findByOrder(order).orElseThrow();
        return new OrderWithPayment(order, payment);
    }

    private String paymentCapturedJson(String rzpOrderId, String paymentId, long amountPaise, String currency, String status, String method) {
        return """
            {
              "entity": "event",
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "%s",
                    "order_id": "%s",
                    "amount": %d,
                    "currency": "%s",
                    "status": "%s",
                    "method": "%s"
                  }
                }
              }
            }
            """.formatted(paymentId, rzpOrderId, amountPaise, currency, status, method);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"authorized", "failed", "created", "refunded", "CaPtUrEd"})
    void signedOrderPaidRequiresCapturedStatus(String state, CapturedOutput output) throws Exception {
        var pair = createOrderWithPayment();
        String id = pair.payment().getRazorpayOrderId();
        byte[] body = orderPaidJson(id, "pay_status", 10000, "card")
            .replace("\"status\": \"captured\",", state == null ? "" : "\"status\": \"" + state + "\",")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay").contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(body))
                .header("X-Razorpay-Event-Id", "evt_status").content(body))
            .andExpect(status().isOk());

        Order saved = orderRepository.findByPublicIdAndOwner(pair.order().getPublicId(), alice).orElseThrow();
        Payment payment = paymentRepository.findByOrder(saved).orElseThrow();
        if ("CaPtUrEd".equals(state)) {
            assertThat(saved.getStatus()).isEqualTo(OrderStatus.PAID);
            assertThat(payment.getRazorpayPaymentId()).isEqualTo("pay_status");
        } else {
            assertThat(saved.getStatus()).isEqualTo(OrderStatus.CREATED);
            assertThat(payment.getRazorpayPaymentId()).isNull();
            assertThat(payment.getStatus()).isEqualTo(pair.payment().getStatus());
            assertThat(output.getAll()).contains("eventId=evt_status, eventType=order.paid, orderId=" + id + ")")
                .doesNotContain("pay_status", signRawBytes(body));
        }
    }

    private String orderPaidJson(String rzpOrderId, String paymentId, long amountPaise, String method) {
        return """
            {
              "entity": "event",
              "event": "order.paid",
              "payload": {
                "order": { "entity": { "id": "%s", "amount": %d, "currency": "INR", "status": "paid" } },
                "payment": {
                  "entity": {
                    "id": "%s",
                    "order_id": "%s",
                    "amount": %d,
                    "currency": "INR",
                    "status": "captured",
                    "method": "%s"
                  }
                }
              }
            }
            """.formatted(rzpOrderId, amountPaise, paymentId, rzpOrderId, amountPaise, method);
    }

    @Test
    void validPaymentCapturedWebhookMarksOrderPaidWithoutCsrf() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();
        byte[] body = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_wh_001", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(body))
                .header("X-Razorpay-Event-Id", "evt_001")
                .content(body))
            .andExpect(status().isOk());

        Order updated = orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow();
        Payment payment = paymentRepository.findByOrder(updated).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(payment.getRazorpayPaymentId()).isEqualTo("pay_wh_001");
        assertThat(payment.getMethod()).isEqualTo("upi");
        assertThat(webhookEventRepository.count()).isEqualTo(1);
    }

    @Test
    void orderPaidWorksAndMissingPaymentEntityIsHandledSafely() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();

        // Missing payment entity -> 200, order stays CREATED
        byte[] missingPayment = """
            {"event":"order.paid","payload":{"order":{"entity":{"id":"%s","status":"paid"}}}}
            """.formatted(owp.payment().getRazorpayOrderId()).getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(missingPayment))
                .header("X-Razorpay-Event-Id", "evt_order_missing_pay")
                .content(missingPayment))
            .andExpect(status().isOk());
        assertThat(orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);

        // Full order.paid payload -> marks PAID
        byte[] valid = orderPaidJson(owp.payment().getRazorpayOrderId(), "pay_op_001", 10000L, "card")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(valid))
                .header("X-Razorpay-Event-Id", "evt_order_paid_ok")
                .content(valid))
            .andExpect(status().isOk());
        assertThat(orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
    }

    @Test
    void invalidOrMissingSignatureAndMissingEventIdReturn400() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();
        byte[] body = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_bad_001", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);

        // Wrong signature
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", "wrong_signature")
                .header("X-Razorpay-Event-Id", "evt_bad_sig")
                .content(body))
            .andExpect(status().isBadRequest());

        // Missing signature header
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Event-Id", "evt_no_sig")
                .content(body))
            .andExpect(status().isBadRequest());

        // Missing event id header
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(body))
                .content(body))
            .andExpect(status().isBadRequest());

        assertThat(orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);
        assertThat(webhookEventRepository.count()).isZero();
    }

    @Test
    void repeatedEventIdChangesNothingAndConcurrentDuplicatesApplyOnce() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();
        byte[] body = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_dup_001", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        String sig = signRawBytes(body);

        // Sequential duplicate
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", sig)
                .header("X-Razorpay-Event-Id", "evt_dup_seq")
                .content(body))
            .andExpect(status().isOk());

        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", sig)
                .header("X-Razorpay-Event-Id", "evt_dup_seq")
                .content(body))
            .andExpect(status().isOk());
        assertThat(webhookEventRepository.count()).isEqualTo(1);
        assertThat(paymentRepository.count()).isEqualTo(1);

        // Concurrent duplicate with CountDownLatch (no sleeps)
        OrderWithPayment owp2 = createOrderWithPayment();
        byte[] body2 = paymentCapturedJson(owp2.payment().getRazorpayOrderId(), "pay_dup_conc", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch startGate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<WebhookService.WebhookOutcome> f1 = pool.submit(() -> {
                ready.countDown();
                startGate.await(5, TimeUnit.SECONDS);
                return webhookService.processVerifiedEvent("evt_dup_conc", body2).outcome();
            });
            Future<WebhookService.WebhookOutcome> f2 = pool.submit(() -> {
                ready.countDown();
                startGate.await(5, TimeUnit.SECONDS);
                return webhookService.processVerifiedEvent("evt_dup_conc", body2).outcome();
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();

            WebhookService.WebhookOutcome o1 = f1.get(5, TimeUnit.SECONDS);
            WebhookService.WebhookOutcome o2 = f2.get(5, TimeUnit.SECONDS);
            assertThat(List.of(o1, o2)).containsExactlyInAnyOrder(
                WebhookService.WebhookOutcome.PROCESSED,
                WebhookService.WebhookOutcome.DUPLICATE
            );
        }

        assertThat(orderRepository.findByPublicIdAndOwner(owp2.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        assertThat(webhookEventRepository.existsByEventId("evt_dup_conc")).isTrue();
        assertThat(paymentRepository.count()).isEqualTo(2); // 1 per order
    }

    @Test
    void amountMismatchAndNonCapturedStatusLeaveOrderCreated() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();

        // Amount mismatch
        byte[] mismatch = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_mis_001", 5000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(mismatch))
                .header("X-Razorpay-Event-Id", "evt_mis")
                .content(mismatch))
            .andExpect(status().isOk());

        // Non-captured status on payment.captured
        byte[] authOnly = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_auth_001", 10000L, "INR", "authorized", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(authOnly))
                .header("X-Razorpay-Event-Id", "evt_non_cap")
                .content(authOnly))
            .andExpect(status().isOk());

        assertThat(orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.CREATED);
    }

    @Test
    void unknownOrderMalformedJsonAndIgnoredEventReturn200() throws Exception {
        byte[] unknownOrder = paymentCapturedJson("order_does_not_exist", "pay_unk_001", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(unknownOrder))
                .header("X-Razorpay-Event-Id", "evt_unk")
                .content(unknownOrder))
            .andExpect(status().isOk());

        byte[] malformed = "{not valid json".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(malformed))
                .header("X-Razorpay-Event-Id", "evt_malformed")
                .content(malformed))
            .andExpect(status().isOk());

        byte[] ignored = "{\"event\":\"refund.created\",\"payload\":{}}".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(ignored))
                .header("X-Razorpay-Event-Id", "evt_ignored")
                .content(ignored))
            .andExpect(status().isOk());
    }

    @Test
    void webhookThenVerifyAndVerifyThenWebhookBothEndPaidWithOnePayment() throws Exception {
        // Case A: Webhook arrives FIRST, browser verify arrives SECOND
        OrderWithPayment first = createOrderWithPayment();
        String payA = "pay_order_a";
        byte[] bodyA = paymentCapturedJson(first.payment().getRazorpayOrderId(), payA, 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(bodyA))
                .header("X-Razorpay-Event-Id", "evt_case_a")
                .content(bodyA))
            .andExpect(status().isOk());

        mockMvc.perform(post("/orders/" + first.order().getPublicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", first.payment().getRazorpayOrderId())
                .param("razorpay_payment_id", payA)
                .param("razorpay_signature", fakeGateway.sign(first.payment().getRazorpayOrderId(), payA)))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/orders/" + first.order().getPublicId()))
            .andExpect(flash().attributeExists("paymentSuccess"));

        assertThat(orderRepository.findByPublicIdAndOwner(first.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);

        // Case B: Browser verify arrives FIRST, webhook arrives SECOND
        OrderWithPayment second = createOrderWithPayment();
        String payB = "pay_order_b";
        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            payB, second.payment().getRazorpayOrderId(), 10000L, "INR", "captured", "card"
        ));
        mockMvc.perform(post("/orders/" + second.order().getPublicId() + "/payment/verify")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("razorpay_order_id", second.payment().getRazorpayOrderId())
                .param("razorpay_payment_id", payB)
                .param("razorpay_signature", fakeGateway.sign(second.payment().getRazorpayOrderId(), payB)))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("paymentSuccess"));

        byte[] bodyB = paymentCapturedJson(second.payment().getRazorpayOrderId(), payB, 10000L, "INR", "captured", "card")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(bodyB))
                .header("X-Razorpay-Event-Id", "evt_case_b")
                .content(bodyB))
            .andExpect(status().isOk());

        assertThat(orderRepository.findByPublicIdAndOwner(second.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        assertThat(paymentRepository.count()).isEqualTo(2); // 1 per order
    }

    @Test
    void paymentFailedDoesNotStorePaymentIdAndAllowsRetry() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();
        String failedJson = """
            {"event":"payment.failed","payload":{"payment":{"entity":{"id":"pay_failed_attempt","order_id":"%s","status":"failed"}}}}
            """.formatted(owp.payment().getRazorpayOrderId());
        byte[] failedBytes = failedJson.getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(failedBytes))
                .header("X-Razorpay-Event-Id", "evt_fail_1")
                .content(failedBytes))
            .andExpect(status().isOk());

        Order afterFail = orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow();
        Payment payAfterFail = paymentRepository.findByOrder(afterFail).orElseThrow();
        assertThat(afterFail.getStatus()).isEqualTo(OrderStatus.CREATED);
        assertThat(payAfterFail.getStatus()).isEqualTo("failed");
        assertThat(payAfterFail.getRazorpayPaymentId()).isNull();

        // Subsequent successful capture works cleanly on the same Payment row
        byte[] retryOk = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_retry_ok", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(retryOk))
                .header("X-Razorpay-Event-Id", "evt_retry_ok")
                .content(retryOk))
            .andExpect(status().isOk());

        assertThat(orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        assertThat(paymentRepository.findByOrder(afterFail).orElseThrow().getRazorpayPaymentId())
            .isEqualTo("pay_retry_ok");
    }

    @Test
    void paidOrderWithDifferentPaymentIdIsNotModified() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();
        byte[] first = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_first_1", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(first))
                .header("X-Razorpay-Event-Id", "evt_first_1")
                .content(first))
            .andExpect(status().isOk());

        byte[] second = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_second_2", 10000L, "INR", "captured", "card")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(second))
                .header("X-Razorpay-Event-Id", "evt_second_2")
                .content(second))
            .andExpect(status().isOk());

        Payment stillFirst = paymentRepository.findByOrder(owp.order()).orElseThrow();
        assertThat(stillFirst.getRazorpayPaymentId()).isEqualTo("pay_first_1");
        assertThat(stillFirst.getMethod()).isEqualTo("upi");
    }

    @Test
    void exactRawBytesWithWhitespaceAndUnicodeVerifyAndOversizedPayloadRejected() throws Exception {
        OrderWithPayment owp = createOrderWithPayment();
        String spacedUnicode = "  \t{\n  \"event\" :   \"payment.captured\" , \n"
            + "  \"notes_extra\": \"Canteen \u20B950 \uD83C\uDF5B\" , \n"
            + "  \"payload\" : { \"payment\" : { \"entity\" : { "
            + "\"id\" : \"pay_uni_01\", \"order_id\" : \"" + owp.payment().getRazorpayOrderId() + "\", "
            + "\"amount\" : 10000, \"currency\" : \"INR\", \"status\" : \"captured\", \"method\" : \"upi\" } } } }\n  ";
        byte[] raw = spacedUnicode.getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(raw))
                .header("X-Razorpay-Event-Id", "evt_uni_01")
                .content(raw))
            .andExpect(status().isOk());
        assertThat(orderRepository.findByPublicIdAndOwner(owp.order().getPublicId(), alice).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);

        // Over 64 KB rejected with 400
        byte[] tooLarge = new byte[64 * 1024 + 10];
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(tooLarge))
                .header("X-Razorpay-Event-Id", "evt_big")
                .content(tooLarge))
            .andExpect(status().isBadRequest());
    }

    @Test
    void otherEndpointsStillRequireCsrfAndGetWebhookReturns405() throws Exception {
        mockMvc.perform(get("/webhooks/razorpay"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(header().string("Allow", "POST"));

        mockMvc.perform(put("/webhooks/razorpay"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(header().string("Allow", "POST"));

        mockMvc.perform(post("/orders")
                .with(user(alice.getEmail()).roles("USER"))
                .param("qty_" + dosa.getId(), "1"))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/logout")
                .with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isForbidden());
    }

    @Test
    void logsStructuredOutcomeCodesAndNeverLeaksSecretsSignaturesOrPayloads(CapturedOutput output) throws Exception {
        OrderWithPayment owp = createOrderWithPayment();
        byte[] validBody = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_log_01", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        String validSig = signRawBytes(validBody);

        // MISSING_SIGNATURE
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("User-Agent", "Razorpay-Webhook/v1")
                .header("X-Razorpay-Event-Id", "evt_log_no_sig")
                .content(validBody))
            .andExpect(status().isBadRequest());

        // BAD_SIGNATURE
        String badSig = "deadbeef_never_log_this_sig";
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", badSig)
                .header("X-Razorpay-Event-Id", "evt_log_bad_sig")
                .content(validBody))
            .andExpect(status().isBadRequest());

        // MISSING_EVENT_ID
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", validSig)
                .content(validBody))
            .andExpect(status().isBadRequest());

        // TOO_LARGE
        byte[] tooLarge = new byte[64 * 1024 + 5];
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(tooLarge))
                .header("X-Razorpay-Event-Id", "evt_log_big")
                .content(tooLarge))
            .andExpect(status().isBadRequest());

        // PROCESSED + DUPLICATE
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", validSig)
                .header("X-Razorpay-Event-Id", "evt_log_ok")
                .content(validBody))
            .andExpect(status().isOk());
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", validSig)
                .header("X-Razorpay-Event-Id", "evt_log_ok")
                .content(validBody))
            .andExpect(status().isOk());

        // UNKNOWN_ORDER
        byte[] unknown = paymentCapturedJson("order_unknown_log", "pay_unk_log", 10000L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(unknown))
                .header("X-Razorpay-Event-Id", "evt_log_unk")
                .content(unknown))
            .andExpect(status().isOk());

        // IGNORED_EVENT_TYPE
        byte[] ignored = "{\"event\":\"refund.created\",\"payload\":{}}".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(ignored))
                .header("X-Razorpay-Event-Id", "evt_log_ign")
                .content(ignored))
            .andExpect(status().isOk());

        // MALFORMED_JSON
        byte[] malformed = "{bad".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(malformed))
                .header("X-Razorpay-Event-Id", "evt_log_mal")
                .content(malformed))
            .andExpect(status().isOk());

        // AMOUNT_MISMATCH
        byte[] mismatch = paymentCapturedJson(owp.payment().getRazorpayOrderId(), "pay_mis_log", 100L, "INR", "captured", "upi")
            .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(mismatch))
                .header("X-Razorpay-Event-Id", "evt_log_mis")
                .content(mismatch))
            .andExpect(status().isOk());

        String logs = output.getOut();
        assertThat(logs).contains("outcome=MISSING_SIGNATURE");
        assertThat(logs).contains("outcome=BAD_SIGNATURE");
        assertThat(logs).contains("outcome=MISSING_EVENT_ID");
        assertThat(logs).contains("outcome=TOO_LARGE");
        assertThat(logs).contains("outcome=PROCESSED");
        assertThat(logs).contains("outcome=DUPLICATE");
        assertThat(logs).contains("outcome=UNKNOWN_ORDER");
        assertThat(logs).contains("outcome=IGNORED_EVENT_TYPE");
        assertThat(logs).contains("outcome=MALFORMED_JSON");
        assertThat(logs).contains("outcome=AMOUNT_MISMATCH");

        // Never log the secret, signatures, or raw payload body
        assertThat(logs).doesNotContain(WEBHOOK_SECRET);
        assertThat(logs).doesNotContain(validSig);
        assertThat(logs).doesNotContain(badSig);
        assertThat(logs).doesNotContain("{bad");
        assertThat(WebhookService.computeSecretFingerprint(WEBHOOK_SECRET)).hasSize(8);
    }

    private record OrderWithPayment(Order order, Payment payment) {
    }
}
