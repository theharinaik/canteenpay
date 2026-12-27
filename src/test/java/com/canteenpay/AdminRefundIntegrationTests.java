package com.canteenpay;

import com.canteenpay.dto.OrderLineRequest;
import com.canteenpay.dto.OrderView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.Refund;
import com.canteenpay.entity.RefundStatus;
import com.canteenpay.entity.Role;
import com.canteenpay.entity.User;
import com.canteenpay.repository.AdminActionRepository;
import com.canteenpay.repository.MenuItemRepository;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import com.canteenpay.repository.UserRepository;
import com.canteenpay.repository.WebhookEventRepository;
import com.canteenpay.service.AdminOrderService;
import com.canteenpay.service.OrderService;
import com.canteenpay.service.PaymentGateway;
import com.canteenpay.service.PaymentGatewayException;
import com.canteenpay.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "razorpay.webhook-secret=admin_test_webhook_secret_only")
@ExtendWith(OutputCaptureExtension.class)
class AdminRefundIntegrationTests {

    private static final String WEBHOOK_SECRET = "admin_test_webhook_secret_only";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderService orderService;

    @Autowired
    private AdminOrderService adminOrderService;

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
    private WebhookEventRepository webhookEventRepository;

    @Autowired
    private MenuItemRepository menuItemRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private FakePaymentGateway fakeGateway;

    private User student;
    private User otherStudent;
    private User admin;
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
        student = userRepository.save(new User("Student One", "student1@college.edu", passwordEncoder.encode("password123"), Role.USER));
        otherStudent = userRepository.save(new User("Student Two", "student2@college.edu", passwordEncoder.encode("password123"), Role.USER));
        admin = userRepository.save(new User("Canteen Admin", "admin@college.edu", passwordEncoder.encode("password123"), Role.ADMIN));
    }

    private PaidOrder createPaidOrder(User owner, String paymentId) {
        OrderView view = orderService.placeOrder(owner, List.of(new OrderLineRequest(dosa.getId(), 2))); // 10000 paise
        paymentService.initiatePayment(view.publicId(), owner);
        Order order = orderRepository.findByPublicIdAndOwner(view.publicId(), owner).orElseThrow();
        Payment payment = paymentRepository.findByOrder(order).orElseThrow();

        fakeGateway.stubPayment(new PaymentGateway.GatewayPayment(
            paymentId, payment.getRazorpayOrderId(), 10000L, "INR", "captured", "upi"
        ));
        PaymentService.VerificationResult res = paymentService.verifyPayment(
            view.publicId(), owner, payment.getRazorpayOrderId(), paymentId,
            fakeGateway.sign(payment.getRazorpayOrderId(), paymentId)
        );
        assertThat(res.outcome()).isEqualTo(PaymentService.VerificationOutcome.SUCCESS);

        Order paidOrder = orderRepository.findByPublicIdAndOwner(view.publicId(), owner).orElseThrow();
        Payment paidPayment = paymentRepository.findByOrder(paidOrder).orElseThrow();
        return new PaidOrder(paidOrder, paidPayment);
    }

    private String signRawBytes(byte[] rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(rawBody));
    }

    private byte[] refundWebhookBody(String eventType, String refundId, String paymentId, long amountPaise, String status, String receipt) {
        String receiptPart = receipt == null ? "null" : "\"" + receipt + "\"";
        String json = """
            {
              "entity": "event",
              "event": "%s",
              "payload": {
                "refund": {
                  "entity": {
                    "id": "%s",
                    "payment_id": "%s",
                    "amount": %d,
                    "currency": "INR",
                    "status": "%s",
                    "receipt": %s
                  }
                }
              }
            }
            """.formatted(eventType, refundId, paymentId, amountPaise, status, receiptPart);
        return json.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void nonAdminGets403LoggedOutRedirectsAndRoleParamNeverPromotes() throws Exception {
        PaidOrder po = createPaidOrder(student, "pay_sec_01");

        // Logged out redirects to /login on all /admin/** URLs
        mockMvc.perform(get("/admin/orders"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
        mockMvc.perform(get("/admin/orders/" + po.order().getPublicId()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(csrf())
                .param("reason", "Logged out"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund/check")
                .with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));

        // Normal USER gets 403 on all /admin/** URLs
        mockMvc.perform(get("/admin/orders").with(user(student.getEmail()).roles("USER")))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/admin/orders/" + po.order().getPublicId()).with(user(student.getEmail()).roles("USER")))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(student.getEmail()).roles("USER"))
                .with(csrf())
                .param("reason", "Trying to refund")
                .param("role", "ADMIN"))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund/check")
                .with(user(student.getEmail()).roles("USER"))
                .with(csrf()))
            .andExpect(status().isForbidden());

        // Sending role=ADMIN on /register does NOT promote the account
        mockMvc.perform(post("/register")
                .with(csrf())
                .param("fullName", "Sneaky User")
                .param("email", "sneaky@college.edu")
                .param("password", "strongPass123")
                .param("confirmPassword", "strongPass123")
                .param("role", "ADMIN"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login"));
        assertThat(userRepository.findByEmail("sneaky@college.edu").orElseThrow().getRole()).isEqualTo(Role.USER);

        // Missing CSRF on admin POSTs returns 403
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .param("reason", "No CSRF"))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund/check")
                .with(user(admin.getEmail()).roles("ADMIN")))
            .andExpect(status().isForbidden());
    }

    @Test
    void adminListsAllOrdersWithFilterSearchAndPaginationCappedAt20() throws Exception {
        // Create 23 orders across two students
        for (int i = 0; i < 22; i++) {
            orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
        }
        PaidOrder otherPaid = createPaidOrder(otherStudent, "pay_list_01");

        // Page 0 with requested size=999 must be capped at 20; total count must be 23 (no join inflation!)
        mockMvc.perform(get("/admin/orders")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .param("size", "999")
                .param("page", "-5")) // negative page handled safely -> 0
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Total matching orders: 23")))
            .andExpect(content().string(containsString("Page 1 of 2")));

        // Non-numeric page handled safely without 500
        mockMvc.perform(get("/admin/orders")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .param("page", "notanumber"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Page 1 of 2")));

        // Status filter + search by email
        mockMvc.perform(get("/admin/orders")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .param("status", "PAID")
                .param("q", "student2@college.edu"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Total matching orders: 1")))
            .andExpect(content().string(containsString(otherPaid.order().getPublicId().toString().substring(0, 8))));

        // Wildcard characters in search text are escaped safely
        mockMvc.perform(get("/admin/orders")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .param("q", "%_\\"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Total matching orders: 0")));
    }

    @Test
    void fullRefundEndsRefundedIgnoresBrowserAmountWritesAuditAndBlocksDoubleRefund() throws Exception {
        PaidOrder po = createPaidOrder(student, "pay_ref_01");

        // Reason required
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "   "))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminError"));
        assertThat(fakeGateway.getRefundCalls()).isZero();

        // Issue refund with tampered amount and HTML in reason
        String htmlReason = "<script>alert('xss')</script> Out of stock";
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", htmlReason)
                .param("amount", "100") // MUST be ignored — server uses 10000L
                .param("amountPaise", "100"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminSuccess"));

        assertThat(fakeGateway.getRefundCalls()).isEqualTo(1);
        assertThat(fakeGateway.getLastRefundAmountPaise()).isEqualTo(10000L);

        Order refundedOrder = orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow();
        Refund refund = refundRepository.findByOrder(refundedOrder).orElseThrow();
        assertThat(refundedOrder.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(refund.getStatus()).isEqualTo(RefundStatus.PROCESSED);
        assertThat(refund.getAmountPaise()).isEqualTo(refundedOrder.getTotalPaise());
        assertThat(adminActionRepository.findByOrderPublicIdOrderByCreatedAtDescIdDesc(refundedOrder.getPublicId()))
            .hasSize(1);

        // Reason is HTML-escaped on admin page (no raw <script> tag!)
        mockMvc.perform(get("/admin/orders/" + po.order().getPublicId())
                .with(user(admin.getEmail()).roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("REFUNDED")))
            .andExpect(content().string(not(containsString("<script>alert"))))
            .andExpect(content().string(containsString("&lt;script&gt;alert")));

        // Student order page shows REFUNDED and NO refund button
        mockMvc.perform(get("/orders/" + po.order().getPublicId())
                .with(user(student.getEmail()).roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("REFUNDED")))
            .andExpect(content().string(not(containsString("Issue full refund"))));

        // Clicking refund again sends NO second gateway refund
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Second try"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminError"));
        assertThat(fakeGateway.getRefundCalls()).isEqualTo(1);
        assertThat(refundRepository.count()).isEqualTo(1);
    }

    @Test
    void refundingCreatedOrFailedOrdersIsRejectedAndDbAllowsAtMostOneRefundPerOrder() throws Exception {
        OrderView created = orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
        mockMvc.perform(post("/admin/orders/" + created.publicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Cancel"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminError"));

        Order createdEntity = orderRepository.findByPublicIdAndOwner(created.publicId(), student).orElseThrow();
        createdEntity.changeStatus(OrderStatus.FAILED);
        orderRepository.saveAndFlush(createdEntity);
        mockMvc.perform(post("/admin/orders/" + created.publicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Failed order"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminError"));

        // DB unique constraint allows at most one refund row per order
        PaidOrder po = createPaidOrder(student, "pay_uniq_ref");
        refundRepository.saveAndFlush(new Refund(po.order(), 10000L, "First", admin));
        assertThatThrownBy(() -> refundRepository.saveAndFlush(new Refund(po.order(), 10000L, "Second", admin)))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void definite4xxRejectionMarksFailedAndRetryWorksWhileTimeoutStaysPending() throws Exception {
        // Case 1: definite HTTP 4xx rejection -> FAILED, order stays PAID, retry works
        PaidOrder po1 = createPaidOrder(student, "pay_4xx_01");
        fakeGateway.setNextRefundException(new PaymentGatewayException("Razorpay rejected refund.", null, true));

        mockMvc.perform(post("/admin/orders/" + po1.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Customer requested"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminError"));

        assertThat(orderRepository.findByPublicIdAndOwner(po1.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        assertThat(refundRepository.findByOrder(po1.order()).orElseThrow().getStatus())
            .isEqualTo(RefundStatus.FAILED);

        String original = refundRepository.findByOrder(po1.order()).orElseThrow().getReceipt();
        assertThat(original).matches("cpr_[0-9a-f]{32}");
        // Retry succeeds!
        mockMvc.perform(post("/admin/orders/" + po1.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Retry after fix"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminSuccess"));
        assertThat(orderRepository.findByPublicIdAndOwner(po1.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.REFUNDED);

        assertThat(refundRepository.findByOrder(po1.order()).orElseThrow().getReceipt()).isEqualTo(original);

        // Case 2: timeout / unknown outcome (definiteRejection=false) -> stays PENDING, order stays PAID
        PaidOrder po2 = createPaidOrder(student, "pay_timeout_01");
        fakeGateway.setNextRefundException(new PaymentGatewayException("Refund submitted, please check status in a moment.", null, false));

        mockMvc.perform(post("/admin/orders/" + po2.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Timeout test"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attribute("adminInfo", containsString("check status")));

        Refund stuckPending = refundRepository.findByOrder(po2.order()).orElseThrow();
        assertThat(stuckPending.getStatus()).isEqualTo(RefundStatus.PENDING);
        assertThat(stuckPending.getRazorpayRefundId()).isNull();
        assertThat(orderRepository.findByPublicIdAndOwner(po2.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);

        // Student sees "Refund in progress"
        mockMvc.perform(get("/orders/" + po2.order().getPublicId())
                .with(user(student.getEmail()).roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Refund in progress")));

        // Check refund status adopts existing refund matched by receipt even with no razorpayRefundId!
        fakeGateway.stubRefund(new PaymentGateway.GatewayRefund(
            "rfnd_recovered_01", po2.payment().getRazorpayPaymentId(), 10000L, "INR", "processed", stuckPending.getReceipt()
        ));
        mockMvc.perform(post("/admin/orders/" + po2.order().getPublicId() + "/refund/check")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminSuccess"));

        assertThat(orderRepository.findByPublicIdAndOwner(po2.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.REFUNDED);
        assertThat(refundRepository.findByOrder(po2.order()).orElseThrow().getRazorpayRefundId())
            .isEqualTo("rfnd_recovered_01");
        assertThat(adminActionRepository.findByOrderPublicIdOrderByCreatedAtDescIdDesc(po2.order().getPublicId()))
            .hasSize(2);
    }

    @Test
    void pendingRefundFinalizedByWebhookWithoutLoginAndDuplicateIgnored() throws Exception {
        PaidOrder po = createPaidOrder(student, "pay_wh_ref_01");
        fakeGateway.setNextRefundStatus("pending");

        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Pending webhook test"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminInfo"));

        Refund pending = refundRepository.findByOrder(po.order()).orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(RefundStatus.PENDING);

        // Webhook arrives with NO logged-in user and NO CSRF token -> finalizes refund to PROCESSED and order to REFUNDED
        byte[] body = refundWebhookBody(
            "refund.processed", pending.getRazorpayRefundId(), po.payment().getRazorpayPaymentId(),
            10000L, "processed", pending.getReceipt()
        );
        String sig = signRawBytes(body);
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", sig)
                .header("X-Razorpay-Event-Id", "evt_rfnd_ok_1")
                .content(body))
            .andExpect(status().isOk());

        assertThat(orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.REFUNDED);
        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getStatus())
            .isEqualTo(RefundStatus.PROCESSED);

        // Duplicate refund webhook does nothing
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", sig)
                .header("X-Razorpay-Event-Id", "evt_rfnd_ok_1")
                .content(body))
            .andExpect(status().isOk());
        assertThat(webhookEventRepository.count()).isEqualTo(1);

        // Late refund.failed webhook cannot downgrade a REFUNDED order
        byte[] lateFail = refundWebhookBody(
            "refund.failed", pending.getRazorpayRefundId(), po.payment().getRazorpayPaymentId(),
            10000L, "failed", pending.getReceipt()
        );
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(lateFail))
                .header("X-Razorpay-Event-Id", "evt_rfnd_late_fail")
                .content(lateFail))
            .andExpect(status().isOk());
        assertThat(orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.REFUNDED);
        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getStatus())
            .isEqualTo(RefundStatus.PROCESSED);
    }

    @Test
    void legacyReceiptIsCheckedBeforeUpgradingFailedRefund() throws Exception {
        for (boolean alreadyRefunded : List.of(true, false)) {
            PaidOrder po = createPaidOrder(student, "pay_legacy_" + alreadyRefunded);
            Refund legacy = new Refund(po.order(), 10000L, "Previous attempt", admin);
            org.springframework.test.util.ReflectionTestUtils.setField(legacy, "gatewayReceipt", null);
            legacy.markFailed(null);
            legacy = refundRepository.saveAndFlush(legacy);
            String numeric = legacy.getId().toString();
            if (alreadyRefunded) {
                fakeGateway.stubRefund(new PaymentGateway.GatewayRefund(
                    "rfnd_legacy", po.payment().getRazorpayPaymentId(), 10000L, "INR", "processed", numeric));
            }
            mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                    .with(user(admin.getEmail()).roles("ADMIN")).with(csrf()).param("reason", "Safe retry"))
                .andExpect(flash().attributeExists("adminSuccess"));
            Refund saved = refundRepository.findByOrder(po.order()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(RefundStatus.PROCESSED);
            if (alreadyRefunded) {
                assertThat(saved.getReceipt()).isEqualTo(numeric);
                assertThat(fakeGateway.getRefundCalls()).isZero();
            } else {
                assertThat(saved.getReceipt()).matches("cpr_[0-9a-f]{32}");
                assertThat(fakeGateway.getRefundCalls()).isEqualTo(1);
            }
        }
    }

    @Test
    void differentProviderRefundBlocksSubmission() throws Exception {
        PaidOrder po = createPaidOrder(student, "pay_manual_guard");
        fakeGateway.stubRefund(new PaymentGateway.GatewayRefund(
            "rfnd_other", po.payment().getRazorpayPaymentId(), 10000L, "INR", "processed", "other"));
        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN")).with(csrf()).param("reason", "Check first"))
            .andExpect(flash().attributeExists("adminInfo"));
        assertThat(fakeGateway.getRefundCalls()).isZero();
        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getStatus()).isEqualTo(RefundStatus.PENDING);
    }

    @Test
    void retryAfterFailedRefundAdoptsExistingRefundByReceiptInsteadOfCreatingDuplicate() throws Exception {
        PaidOrder po = createPaidOrder(student, "pay_adopt_01");
        Refund existingFailed = refundRepository.saveAndFlush(new Refund(po.order(), 10000L, "Old attempt", admin));
        existingFailed.markFailed(null);
        refundRepository.saveAndFlush(existingFailed);

        // Razorpay already has a refund with the stored receipt
        fakeGateway.stubRefund(new PaymentGateway.GatewayRefund(
            "rfnd_adopted_01", po.payment().getRazorpayPaymentId(), 10000L, "INR", "processed", existingFailed.getReceipt()
        ));

        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Retry safely"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminSuccess"));

        // Must have ADOPTED the existing refund instead of calling refundPayment()!
        assertThat(fakeGateway.getRefundCalls()).isZero();
        assertThat(orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.REFUNDED);
        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getRazorpayRefundId())
            .isEqualTo("rfnd_adopted_01");
    }

    @Test
    void refundFailedWebhookOnPendingRefundMarksFailedAndKeepsOrderPaid() throws Exception {
        PaidOrder po = createPaidOrder(student, "pay_wh_fail_01");
        fakeGateway.setNextRefundStatus("pending");

        mockMvc.perform(post("/admin/orders/" + po.order().getPublicId() + "/refund")
                .with(user(admin.getEmail()).roles("ADMIN"))
                .with(csrf())
                .param("reason", "Pending then failed"))
            .andExpect(status().is3xxRedirection())
            .andExpect(flash().attributeExists("adminInfo"));

        Refund pending = refundRepository.findByOrder(po.order()).orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(RefundStatus.PENDING);

        byte[] failBody = refundWebhookBody(
            "refund.failed", pending.getRazorpayRefundId(), po.payment().getRazorpayPaymentId(),
            10000L, "failed", pending.getReceipt()
        );
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(failBody))
                .header("X-Razorpay-Event-Id", "evt_rfnd_fail_pending")
                .content(failBody))
            .andExpect(status().isOk());

        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getStatus())
            .isEqualTo(RefundStatus.FAILED);
        assertThat(orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
    }

    @Test
    void independentRefundsUseDistinctReceiptsEvenWhenGeneratedConcurrently() {
        var order = createPaidOrder(student, "pay_receipts").order();
        var receipts = java.util.stream.IntStream.range(0, 1000).parallel()
            .mapToObj(i -> new Refund(order, 10000L, "Test", admin).getReceipt()).toList();
        assertThat(receipts).doesNotHaveDuplicates().allMatch(r -> r.matches("cpr_[0-9a-f]{32}"));
    }

    @Test
    void concurrentDoubleClickRefundSendsOnlyOneGatewayRefund() throws Exception {
        PaidOrder po = createPaidOrder(student, "pay_conc_ref_01");
        CountDownLatch firstInGateway = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        fakeGateway.setOnRefundHook(() -> {
            firstInGateway.countDown();
            try {
                if (!releaseFirst.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to release first refund call");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted in fake gateway refund hook", ex);
            }
        });

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<AdminOrderService.RefundActionResult> first = pool.submit(() -> {
                var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                    admin.getEmail(), "n/a",
                    List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))
                );
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
                try {
                    return adminOrderService.requestFullRefund(po.order().getPublicId(), admin, "Double click 1");
                } finally {
                    org.springframework.security.core.context.SecurityContextHolder.clearContext();
                }
            });

            assertThat(firstInGateway.await(5, TimeUnit.SECONDS)).isTrue();

            Future<AdminOrderService.RefundActionResult> second = pool.submit(() -> {
                var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                    admin.getEmail(), "n/a",
                    List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))
                );
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
                try {
                    return adminOrderService.requestFullRefund(po.order().getPublicId(), admin, "Double click 2");
                } finally {
                    org.springframework.security.core.context.SecurityContextHolder.clearContext();
                }
            });

            // Second click must be rejected immediately while first refund row is PENDING
            AdminOrderService.RefundActionResult secondResult = second.get(5, TimeUnit.SECONDS);
            assertThat(secondResult.outcome()).isEqualTo(AdminOrderService.RefundActionOutcome.ERROR);
            assertThat(secondResult.message()).contains("PENDING");

            releaseFirst.countDown();
            AdminOrderService.RefundActionResult firstResult = first.get(5, TimeUnit.SECONDS);
            assertThat(firstResult.outcome()).isEqualTo(AdminOrderService.RefundActionOutcome.SUCCESS);
        }

        assertThat(fakeGateway.getRefundCalls()).isEqualTo(1);
        assertThat(refundRepository.count()).isEqualTo(1);
        assertThat(orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.REFUNDED);
    }

    @Test
    void refundWebhookRequiresMatchingReceiptWhenLocalRefundIdUnsetAndIgnoresManualDashboardRefund(CapturedOutput output) throws Exception {
        // 1. Local refund row is PENDING with NO razorpayRefundId yet
        PaidOrder po = createPaidOrder(student, "pay_rcpt_guard_01");
        Refund pendingNoId = refundRepository.saveAndFlush(new Refund(po.order(), 10000L, "Timeout", admin));
        assertThat(pendingNoId.getRazorpayRefundId()).isNull();

        // Null receipt (e.g. manual dashboard refund on same payment) -> ignored with WARN, 200, order stays PAID
        byte[] nullReceiptBody = refundWebhookBody(
            "refund.processed", "rfnd_manual_null", po.payment().getRazorpayPaymentId(), 10000L, "processed", null
        );
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(nullReceiptBody))
                .header("X-Razorpay-Event-Id", "evt_rfnd_null_rcpt")
                .content(nullReceiptBody))
            .andExpect(status().isOk());

        assertThat(orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getStatus())
            .isEqualTo(RefundStatus.PENDING);
        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getRazorpayRefundId())
            .isNull();

        // Wrong receipt -> ignored with WARN, 200, order stays PAID
        byte[] wrongReceiptBody = refundWebhookBody(
            "refund.processed", "rfnd_wrong_rcpt", po.payment().getRazorpayPaymentId(), 10000L, "processed", "999999"
        );
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(wrongReceiptBody))
                .header("X-Razorpay-Event-Id", "evt_rfnd_wrong_rcpt")
                .content(wrongReceiptBody))
            .andExpect(status().isOk());

        assertThat(orderRepository.findByPublicIdAndOwner(po.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        assertThat(refundRepository.findByOrder(po.order()).orElseThrow().getStatus())
            .isEqualTo(RefundStatus.PENDING);

        // 2. Manual dashboard refund on a PAID order that has NO local refund row at all -> ignored with WARN, 200, order stays PAID
        PaidOrder poManual = createPaidOrder(student, "pay_manual_only_01");
        byte[] manualNoRowBody = refundWebhookBody(
            "refund.processed", "rfnd_manual_norow", poManual.payment().getRazorpayPaymentId(), 10000L, "processed", null
        );
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Razorpay-Signature", signRawBytes(manualNoRowBody))
                .header("X-Razorpay-Event-Id", "evt_rfnd_manual_norow")
                .content(manualNoRowBody))
            .andExpect(status().isOk());

        assertThat(orderRepository.findByPublicIdAndOwner(poManual.order().getPublicId(), student).orElseThrow().getStatus())
            .isEqualTo(OrderStatus.PAID);
        assertThat(refundRepository.findByOrder(poManual.order())).isEmpty();

        String logs = output.getOut();
        assertThat(logs).contains("Webhook refund receipt missing or mismatched for order " + po.order().getPublicId());
        assertThat(logs).contains("Webhook refund received for order " + poManual.order().getPublicId() + " with no local refund row");
        assertThat(logs).doesNotContain(WEBHOOK_SECRET);
    }

    private record PaidOrder(Order order, Payment payment) {
    }
}
