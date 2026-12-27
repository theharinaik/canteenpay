package com.canteenpay;

import com.canteenpay.dto.OrderLineRequest;
import com.canteenpay.dto.OrderStatusCountsView;
import com.canteenpay.dto.OrderSummaryView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Payment;
import com.canteenpay.entity.Refund;
import com.canteenpay.entity.Role;
import com.canteenpay.entity.User;
import com.canteenpay.repository.AdminActionRepository;
import com.canteenpay.repository.MenuItemRepository;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import com.canteenpay.repository.UserRepository;
import com.canteenpay.service.AdminOrderService;
import com.canteenpay.service.MenuService;
import com.canteenpay.service.OrderService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class UiRedesignRegressionTests {

    private static final String EXPECTED_CSP =
        "default-src 'self'; "
            + "script-src 'self' https://checkout.razorpay.com; "
            + "frame-src 'self' https://api.razorpay.com https://checkout.razorpay.com; "
            + "connect-src 'self' https://api.razorpay.com; "
            + "img-src 'self' data: https://*.razorpay.com; "
            + "style-src 'self' 'unsafe-inline' https://checkout.razorpay.com; "
            + "frame-ancestors 'none'; "
            + "object-src 'none'; "
            + "base-uri 'self'; "
            + "form-action 'self'";

    private static final Pattern INLINE_SCRIPT_PATTERN =
        Pattern.compile("<script(?![^>]*\\bsrc=)(?![^>]*\\bth:src=)[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern INLINE_HANDLER_PATTERN =
        Pattern.compile("\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTERNAL_URL_PATTERN =
        Pattern.compile("https?://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern POST_FORM_PATTERN =
        Pattern.compile("<form\\b[^>]*\\bmethod\\s*=\\s*[\"']post[\"'][^>]*>([\\s\\S]*?)</form>", Pattern.CASE_INSENSITIVE);
    private static final Pattern INPUT_TAG_PATTERN =
        Pattern.compile("<input\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSRF_NAME_PATTERN =
        Pattern.compile("\\bname\\s*=\\s*[\"']_csrf[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_EMPTY_VALUE_PATTERN =
        Pattern.compile("\\bvalue\\s*=\\s*[\"'][^\"']+[\"']", Pattern.CASE_INSENSITIVE);

    private static final List<String> ALLOWED_TEMPLATE_URLS = List.of(
        "http://www.thymeleaf.org",
        "http://www.thymeleaf.org/extras/spring-security",
        "http://www.w3.org/2000/svg",
        "https://checkout.razorpay.com/v1/checkout.js"
    );

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MenuService menuService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private AdminOrderService adminOrderService;

    @Autowired
    private MenuItemRepository menuItemRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private AdminActionRepository adminActionRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void contentSecurityPolicyHeaderMatchesExactBaseline() throws Exception {
        for (String path : List.of("/", "/login", "/register")) {
            mockMvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", EXPECTED_CSP));
        }
    }

    @Test
    void anonymousUsersCanAccessApprovedSvgAssets() throws Exception {
        for (String path : List.of(
            "/favicon.svg",
            "/img/hero-canteen.svg",
            "/img/food-dosa.svg",
            "/img/food-samosa.svg",
            "/img/food-sandwich.svg",
            "/img/food-coffee.svg",
            "/img/food-chai.svg",
            "/img/food-default.svg"
        )) {
            mockMvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", EXPECTED_CSP));
        }
    }

    @Test
    void staticImgDirectoryContainsOnlyApprovedIllustrations() throws IOException {
        Path imgDir = Path.of("src/main/resources/static/img");
        try (Stream<Path> files = Files.walk(imgDir)) {
            List<Path> regularFiles = files.filter(Files::isRegularFile).toList();
            assertThat(regularFiles).isNotEmpty();
            assertThat(regularFiles.stream().map(imgDir::relativize).map(Path::toString).toList())
                .containsExactlyInAnyOrder("food-dosa.svg", "food-samosa.svg", "food-sandwich.svg",
                    "food-coffee.svg", "food-chai.svg", "food-default.svg", "hero-canteen.svg");
        }
    }

    @Test
    void anonymousUsersCanAccessIllustrationsWhileProtectedPagesRedirect() throws Exception {
        Path imgDir = Path.of("src/main/resources/static/img");
        try (Stream<Path> files = Files.walk(imgDir)) {
            List<Path> illustrations = files.filter(Files::isRegularFile).toList();
            assertThat(illustrations).isNotEmpty();
            for (Path illustration : illustrations) {
                String url = "/img/" + imgDir.relativize(illustration).toString().replace('\\', '/');
                mockMvc.perform(get(url))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith("image/svg+xml"))
                    .andExpect(content().string(containsString("<svg")))
                    .andExpect(header().string("Content-Security-Policy", EXPECTED_CSP));
            }
        }

        for (String protectedPath : List.of("/menu", "/orders", "/admin/orders")) {
            mockMvc.perform(get(protectedPath))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/login"));
        }
    }

    @Test
    void protectedPagesRedirectAnonymousUsersToLogin() throws Exception {
        for (String path : List.of("/menu", "/orders", "/admin/orders")) {
            mockMvc.perform(get(path))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/login"));
        }
    }

    @Test
    void templatesDoNotUseThUtextOrInlineScriptsOrEventHandlers() throws IOException {
        Path templatesDir = Path.of("src/main/resources/templates");
        try (Stream<Path> files = Files.walk(templatesDir)) {
            List<Path> htmlFiles = files.filter(p -> p.toString().endsWith(".html")).toList();
            assertThat(htmlFiles).isNotEmpty();
            for (Path file : htmlFiles) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                assertThat(content)
                    .as("th:utext forbidden in %s", file)
                    .doesNotContain("th:utext");
                assertThat(INLINE_SCRIPT_PATTERN.matcher(content).find())
                    .as("Inline <script> forbidden in %s", file)
                    .isFalse();
                assertThat(INLINE_HANDLER_PATTERN.matcher(content).find())
                    .as("Inline event handler forbidden in %s", file)
                    .isFalse();
            }
        }
    }

    @Test
    void templatesContainNoUnexpectedExternalUrls() throws IOException {
        Path templatesDir = Path.of("src/main/resources/templates");
        try (Stream<Path> files = Files.walk(templatesDir)) {
            List<Path> htmlFiles = files.filter(p -> p.toString().endsWith(".html")).toList();
            assertThat(htmlFiles).isNotEmpty();
            for (Path file : htmlFiles) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                Matcher matcher = EXTERNAL_URL_PATTERN.matcher(content);
                while (matcher.find()) {
                    String url = matcher.group();
                    boolean isRazorpayScriptInCheckout =
                        file.endsWith("checkout.html") && url.equals("https://checkout.razorpay.com/v1/checkout.js");
                    boolean isXmlNamespace = ALLOWED_TEMPLATE_URLS.contains(url)
                        && !url.equals("https://checkout.razorpay.com/v1/checkout.js");
                    assertThat(isRazorpayScriptInCheckout || isXmlNamespace)
                        .as("Unexpected external URL %s in %s", url, file)
                        .isTrue();
                }
            }
        }
    }

    @Test
    void menuImageMappingReturnsFixedPathsAndFallback() {
        assertThat(MenuService.resolveImagePath("Masala Dosa")).isEqualTo("/img/food-dosa.svg");
        assertThat(MenuService.resolveImagePath("Samosa (2 pcs)")).isEqualTo("/img/food-samosa.svg");
        assertThat(MenuService.resolveImagePath("Veg Sandwich")).isEqualTo("/img/food-sandwich.svg");
        assertThat(MenuService.resolveImagePath("Cold Coffee")).isEqualTo("/img/food-coffee.svg");
        assertThat(MenuService.resolveImagePath("Masala Chai")).isEqualTo("/img/food-chai.svg");
        assertThat(MenuService.resolveImagePath("Iced Tea")).isEqualTo("/img/food-chai.svg");
        assertThat(MenuService.resolveHeroImagePath()).isEqualTo("/img/hero-canteen.svg");

        // Constant path selection rule (never forms paths from user input)
        assertThat(MenuService.selectImagePath(true, "/img/food/dosa.jpg", "/img/food-dosa.svg"))
            .isEqualTo("/img/food/dosa.jpg");
        assertThat(MenuService.selectImagePath(false, "/img/food/dosa.jpg", "/img/food-dosa.svg"))
            .isEqualTo("/img/food-dosa.svg");

        // Fallback for unknown, traversal-like, blank, or null names
        assertThat(MenuService.resolveImagePath("Paneer Butter Masala")).isEqualTo("/img/food-default.svg");
        assertThat(MenuService.resolveImagePath("../secret.txt")).isEqualTo("/img/food-default.svg");
        assertThat(MenuService.resolveImagePath("   ")).isEqualTo("/img/food-default.svg");
        assertThat(MenuService.resolveImagePath(null)).isEqualTo("/img/food-default.svg");
    }

    @Test
    void menuPageIncludesPricePaiseEstimateLabelAndLocalSvgImages() throws Exception {
        assertThat(menuService.getMenuForDisplay())
            .isNotEmpty()
            .allSatisfy(item -> {
                assertThat(item.pricePaise()).isGreaterThanOrEqualTo(100L);
                assertThat(item.imagePath())
                    .startsWith("/img/")
                    .isIn("/img/food-dosa.svg", "/img/food-samosa.svg", "/img/food-sandwich.svg",
                        "/img/food-coffee.svg", "/img/food-chai.svg", "/img/food-default.svg");
            });

        String dosaImg = MenuService.resolveImagePath("Masala Dosa");
        String html = mockMvc.perform(get("/menu").with(user("student@college.edu").roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("data-price-paise=\"5000\"")))
            .andExpect(content().string(containsString(dosaImg)))
            .andExpect(content().string(containsString("/js/menu.js")))
            .andExpect(content().string(containsString("loading=\"lazy\"")))
            .andExpect(content().string(containsString("estimated; the final total is calculated by the server")))
            .andExpect(header().string("Content-Security-Policy", EXPECTED_CSP))
            .andReturn().getResponse().getContentAsString();
        for (var item : menuService.getMenuForDisplay()) {
            assertThat(html).contains("src=\"" + item.imagePath() + "\"");
        }
        assertThat(html).doesNotContain(".webp", ".jpg", ".jpeg");
    }

    @Test
    void orderHistoryShowsEachOrderOnceWithRefundStatusInConstantQueries() throws Exception {
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();

        User student = userRepository.save(new User(
            "UI Test Student",
            "ui-student@college.edu",
            passwordEncoder.encode("password123"),
            Role.USER
        ));
        List<MenuItem> menu = menuItemRepository.findAllByOrderByIdAsc();
        MenuItem item1 = menu.get(0);
        MenuItem item2 = menu.get(1);

        // Place 1 order with 2 distinct items and a PENDING refund
        var first = orderService.placeOrder(student, List.of(
            new OrderLineRequest(item1.getId(), 2),
            new OrderLineRequest(item2.getId(), 1)
        ));
        Order firstEntity = orderRepository.findByPublicIdAndOwner(first.publicId(), student).orElseThrow();
        firstEntity.changeStatus(OrderStatus.PAID);
        orderRepository.saveAndFlush(firstEntity);
        refundRepository.saveAndFlush(new Refund(firstEntity, firstEntity.getTotalPaise(), "Sample reason", student));

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            List<OrderSummaryView> oneOrder = orderService.getOrdersForUser(student);
            long queriesForOneOrder = stats.getPrepareStatementCount();
            assertThat(oneOrder).hasSize(1);
            assertThat(oneOrder.get(0).totalQuantity()).isEqualTo(3L);
            assertThat(oneOrder.get(0).refundStatus()).isEqualTo("PENDING");

            // Add 4 more orders (5 total), each with 2 items
            for (int i = 0; i < 4; i++) {
                orderService.placeOrder(student, List.of(
                    new OrderLineRequest(item1.getId(), 1),
                    new OrderLineRequest(item2.getId(), 1)
                ));
            }

            stats.clear();
            List<OrderSummaryView> fiveOrders = orderService.getOrdersForUser(student);
            long queriesForFiveOrders = stats.getPrepareStatementCount();

            assertThat(fiveOrders).hasSize(5);
            assertThat(fiveOrders.stream().map(OrderSummaryView::publicId).distinct().count()).isEqualTo(5L);
            assertThat(queriesForFiveOrders).isEqualTo(queriesForOneOrder).isEqualTo(1L);

            mockMvc.perform(get("/orders").with(user(student.getEmail()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Refund PENDING")));
        } finally {
            stats.setStatisticsEnabled(wasEnabled);
            refundRepository.deleteAll();
            orderRepository.deleteAll();
            userRepository.deleteAll();
        }
    }

    @Test
    @WithMockUser(username = "student@college.edu", roles = "USER")
    void statusCountsMethodRequiresAdminRole() {
        assertThatThrownBy(() -> adminOrderService.getOrderStatusCounts())
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @WithMockUser(username = "admin@college.edu", roles = "ADMIN")
    void adminStatusCountsCoverAllPagesAndZeroFillMissingStatuses() throws Exception {
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();

        try {
            User student = userRepository.save(new User(
                "Counts Student",
                "counts@college.edu",
                passwordEncoder.encode("password123"),
                Role.USER
            ));
            MenuItem dosa = menuItemRepository.findAllByOrderByIdAsc().get(0);

            // 23 orders total (> 20 per page): 20 CREATED, 2 PAID, 1 CANCELLED, 0 FAILED, 0 REFUNDED
            for (int i = 0; i < 20; i++) {
                orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
            }
            for (int i = 0; i < 2; i++) {
                var paid = orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
                Order o = orderRepository.findByPublicIdAndOwner(paid.publicId(), student).orElseThrow();
                o.changeStatus(OrderStatus.PAID);
                orderRepository.saveAndFlush(o);
            }
            var cancelled = orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
            Order cancelledEntity = orderRepository.findByPublicIdAndOwner(cancelled.publicId(), student).orElseThrow();
            cancelledEntity.changeStatus(OrderStatus.CANCELLED);
            orderRepository.saveAndFlush(cancelledEntity);

            OrderStatusCountsView counts = adminOrderService.getOrderStatusCounts();
            assertThat(counts.all()).isEqualTo(23L);
            assertThat(counts.created()).isEqualTo(20L);
            assertThat(counts.paid()).isEqualTo(2L);
            assertThat(counts.refunded()).isEqualTo(0L);
            assertThat(counts.failedOrCancelled()).isEqualTo(1L);
            assertThat(counts.created() + counts.paid() + counts.refunded() + counts.failedOrCancelled())
                .isEqualTo(counts.all());

            mockMvc.perform(get("/admin/orders"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Total matching orders: 23")))
                .andExpect(content().string(containsString("Page 1 of 2")))
                .andExpect(content().string(containsString("FAILED / CANCELLED")))
                .andExpect(content().string(containsString("REFUNDED")));
        } finally {
            orderRepository.deleteAll();
            userRepository.deleteAll();
        }
    }

    @Test
    @WithMockUser(username = "admin@college.edu", roles = "ADMIN")
    void adminOrderDetailRendersNativeRefundDialogAndTimeline() throws Exception {
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();

        try {
            User student = userRepository.save(new User(
                "Dialog Student",
                "dialog@college.edu",
                passwordEncoder.encode("password123"),
                Role.USER
            ));
            MenuItem dosa = menuItemRepository.findAllByOrderByIdAsc().get(0);
            var created = orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
            Order order = orderRepository.findByPublicIdAndOwner(created.publicId(), student).orElseThrow();
            order.changeStatus(OrderStatus.PAID);
            orderRepository.saveAndFlush(order);

            Payment payment = new Payment(order, "order_rzp_dialog_1", order.getTotalPaise(), "INR", "created");
            payment.markCaptured("pay_rzp_dialog_1", "upi");
            paymentRepository.saveAndFlush(payment);

            mockMvc.perform(get("/admin/orders/" + created.publicId()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"refund-confirm-dialog\"")))
                .andExpect(content().string(containsString("id=\"refund-dialog-cancel\"")))
                .andExpect(content().string(containsString("type=\"button\"")))
                .andExpect(content().string(containsString("data-refund-form=\"true\"")))
                .andExpect(content().string(containsString("maxlength=\"200\"")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("/js/admin.js")));
        } finally {
            paymentRepository.deleteAll();
            orderRepository.deleteAll();
            userRepository.deleteAll();
        }
    }

    @Test
    void errorPagesRenderCleanlyWithoutStackTracesOrInternalDetails() throws Exception {
        int[] codes = {403, 404, 500};
        String[] expectedText = {"Access denied", "Page not found", "Something went wrong"};

        for (int i = 0; i < codes.length; i++) {
            mockMvc.perform(get("/error")
                    .accept(MediaType.TEXT_HTML)
                    .requestAttr("jakarta.servlet.error.status_code", codes[i])
                    .requestAttr("jakarta.servlet.error.message", "Secret internal SQL failure"))
                .andExpect(status().is(codes[i]))
                .andExpect(content().string(containsString(expectedText[i])))
                .andExpect(content().string(not(containsString("Secret internal SQL failure"))))
                .andExpect(content().string(not(containsString("StackTrace"))))
                .andExpect(content().string(not(containsString("org.springframework"))))
                .andExpect(content().string(not(containsString("at com.canteenpay"))));
        }
    }

    @Test
    void staticCssAndJsAssetsAccessibleAnonymously() throws Exception {
        for (String path : List.of("/css/app.css", "/js/ui.js", "/js/menu.js", "/js/admin.js")) {
            mockMvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", EXPECTED_CSP));
        }
    }

    @Test
    void studentGetsClean403PageOnAdminOrders() throws Exception {
        // MockMvc records Servlet forwards instead of executing them, so verify both the forward and target page.
        mockMvc.perform(get("/admin/orders").with(user("student@college.edu").roles("USER")))
            .andExpect(status().isForbidden())
            .andExpect(forwardedUrl("/access-denied"));

        mockMvc.perform(get("/access-denied").with(user("student@college.edu").roles("USER")))
            .andExpect(status().isForbidden())
            .andExpect(content().string(containsString("Access denied")))
            .andExpect(content().string(not(containsString("StackTrace"))))
            .andExpect(content().string(not(containsString("org.springframework"))));
    }

    @Test
    void everyRenderedPostFormIncludesCsrfToken() throws Exception {
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();

        try {
            User student = userRepository.save(new User(
                "CSRF Student",
                "csrf-student@college.edu",
                passwordEncoder.encode("password123"),
                Role.USER
            ));
            User admin = userRepository.save(new User(
                "CSRF Admin",
                "csrf-admin@college.edu",
                passwordEncoder.encode("password123"),
                Role.ADMIN
            ));
            MenuItem dosa = menuItemRepository.findAllByOrderByIdAsc().get(0);

            // 1. CREATED order with unpaid Razorpay order row (for checkout page)
            var createdView = orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
            Order createdOrder = orderRepository.findByPublicIdAndOwner(createdView.publicId(), student).orElseThrow();
            paymentRepository.saveAndFlush(new Payment(createdOrder, "order_rzp_csrf_1", createdOrder.getTotalPaise(), "INR", "created"));

            // 2. PAID order with captured payment (for admin Issue full refund form)
            var paidView = orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
            Order paidOrder = orderRepository.findByPublicIdAndOwner(paidView.publicId(), student).orElseThrow();
            paidOrder.changeStatus(OrderStatus.PAID);
            orderRepository.saveAndFlush(paidOrder);
            Payment captured = new Payment(paidOrder, "order_rzp_csrf_2", paidOrder.getTotalPaise(), "INR", "created");
            captured.markCaptured("pay_rzp_csrf_2", "upi");
            paymentRepository.saveAndFlush(captured);

            // 3. PAID order with PENDING refund (for admin Check refund status form)
            var pendingView = orderService.placeOrder(student, List.of(new OrderLineRequest(dosa.getId(), 1)));
            Order pendingOrder = orderRepository.findByPublicIdAndOwner(pendingView.publicId(), student).orElseThrow();
            pendingOrder.changeStatus(OrderStatus.PAID);
            orderRepository.saveAndFlush(pendingOrder);
            Payment capturedPending = new Payment(pendingOrder, "order_rzp_csrf_3", pendingOrder.getTotalPaise(), "INR", "created");
            capturedPending.markCaptured("pay_rzp_csrf_3", "upi");
            paymentRepository.saveAndFlush(capturedPending);
            refundRepository.saveAndFlush(new Refund(pendingOrder, pendingOrder.getTotalPaise(), "Pending check", admin));

            // Anonymous pages with POST forms
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/login")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/login", 1
            );
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/register")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/register", 1
            );

            // Student pages with POST forms (logout + page-specific forms)
            var studentAuth = user(student.getEmail()).roles("USER");
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/").with(studentAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/", 1
            );
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/menu").with(studentAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/menu", 2
            );
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/orders").with(studentAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/orders", 1
            );
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/orders/" + createdView.publicId()).with(studentAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/orders/{createdId}", 2
            );
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/orders/" + createdView.publicId() + "/checkout").with(studentAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/orders/{createdId}/checkout", 2
            );

            // Admin pages with POST forms (logout + refund / check-status forms)
            var adminAuth = user(admin.getEmail()).roles("ADMIN");
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/admin/orders").with(adminAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/admin/orders", 1
            );
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/admin/orders/" + paidView.publicId()).with(adminAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/admin/orders/{paidId}", 2
            );
            assertEveryPostFormHasCsrf(
                mockMvc.perform(get("/admin/orders/" + pendingView.publicId()).with(adminAuth)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "/admin/orders/{pendingRefundId}", 2
            );
        } finally {
            refundRepository.deleteAll();
            paymentRepository.deleteAll();
            orderRepository.deleteAll();
            userRepository.deleteAll();
        }
    }

    private static void assertEveryPostFormHasCsrf(String html, String page, int minPostForms) {
        Matcher formMatcher = POST_FORM_PATTERN.matcher(html);
        int found = 0;
        while (formMatcher.find()) {
            found++;
            String formBody = formMatcher.group(1);
            boolean hasCsrf = false;
            Matcher inputMatcher = INPUT_TAG_PATTERN.matcher(formBody);
            while (inputMatcher.find()) {
                String tag = inputMatcher.group();
                if (CSRF_NAME_PATTERN.matcher(tag).find() && NON_EMPTY_VALUE_PATTERN.matcher(tag).find()) {
                    hasCsrf = true;
                    break;
                }
            }
            assertThat(hasCsrf)
                .as("POST form #%d on %s must include a non-empty hidden _csrf input", found, page)
                .isTrue();
        }
        assertThat(found)
            .as("Expected at least %d POST form(s) on %s", minPostForms, page)
            .isGreaterThanOrEqualTo(minPostForms);
    }

    @Test
    void welcomePageShowsLogoOnlyTopBarAndRequiredActionsAndSignedInShowsWelcomeBack() throws Exception {
        String welcomeHtml = mockMvc.perform(get("/"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Welcome to CanteenPay")))
            .andExpect(content().string(containsString("Click to enter")))
            .andExpect(content().string(containsString("href=\"/login\"")))
            .andReturn().getResponse().getContentAsString();
        assertThat(welcomeHtml)
            .as("Signed-out welcome top bar should contain logo only (no nav block)")
            .doesNotContain("aria-label=\"Account navigation\"")
            .doesNotContain("aria-label=\"Primary navigation\"");

        String loginHtml = mockMvc.perform(get("/login"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("aria-label=\"Account navigation\"")))
            .andReturn().getResponse().getContentAsString();
        assertThat(loginHtml).contains("Sign up", "href=\"/register\"", "student account");

        String registerHtml = mockMvc.perform(get("/register"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("aria-label=\"Account navigation\"")))
            .andReturn().getResponse().getContentAsString();
        assertThat(registerHtml).contains("Log in");

        mockMvc.perform(get("/").with(user("student@college.edu").roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Welcome back")))
            .andExpect(content().string(containsString("student@college.edu")))
            .andExpect(content().string(containsString("Browse menu")))
            .andExpect(content().string(containsString("My orders")));
    }

    @Test
    void mobileTabBarShowsOnlyRealRoutesAndIsHiddenOnWelcomeAndAuthPages() throws Exception {
        for (String publicPage : List.of("/", "/login", "/register")) {
            String html = mockMvc.perform(get(publicPage))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
            assertThat(html)
                .as("Mobile tab bar must be hidden on %s", publicPage)
                .doesNotContain("aria-label=\"Mobile navigation\"");
        }

        String studentMenu = mockMvc.perform(get("/menu").with(user("student@college.edu").roles("USER")))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(studentMenu).contains("aria-label=\"Mobile navigation\"");
        assertThat(studentMenu).contains("aria-current=\"page\"");
        assertThat(studentMenu).doesNotContain("href=\"/admin/orders\"");

        String adminOrders = mockMvc.perform(get("/admin/orders").with(user("admin@college.edu").roles("ADMIN")))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertThat(adminOrders).contains("aria-label=\"Mobile navigation\"");
        assertThat(adminOrders).contains("href=\"/admin/orders\"");
        assertThat(adminOrders).contains("aria-current=\"page\"");
    }
}
