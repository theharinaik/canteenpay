package com.canteenpay;

import com.canteenpay.dto.OrderLineRequest;
import com.canteenpay.dto.OrderView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderItem;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Role;
import com.canteenpay.entity.User;
import com.canteenpay.repository.AdminActionRepository;
import com.canteenpay.repository.MenuItemRepository;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import com.canteenpay.repository.UserRepository;
import com.canteenpay.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@SpringBootTest
@AutoConfigureMockMvc
class OrderIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OrderService orderService;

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
    private JdbcTemplate jdbcTemplate;

    private User alice;
    private User bob;
    private MenuItem dosa;
    private MenuItem coffee;

    @BeforeEach
    void setUp() {
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();
        // Reset seeded items prices cleanly in case a test updated one
        dosa = menuItemRepository.findAllByOrderByIdAsc().stream()
            .filter(i -> i.getName().equals("Masala Dosa")).findFirst().orElseThrow();
        coffee = menuItemRepository.findAllByOrderByIdAsc().stream()
            .filter(i -> i.getName().equals("Cold Coffee")).findFirst().orElseThrow();
        jdbcTemplate.update("UPDATE menu_items SET price_paise = 5000, available = true WHERE id = ?", dosa.getId());
        jdbcTemplate.update("UPDATE menu_items SET price_paise = 4550, available = true WHERE id = ?", coffee.getId());

        alice = userRepository.save(new User("Alice", "alice@college.edu", passwordEncoder.encode("password123"), Role.USER));
        bob = userRepository.save(new User("Bob", "bob@college.edu", passwordEncoder.encode("password123"), Role.USER));
    }

    @Test
    void calculatesTotalCorrectlyIgnoresTamperedFieldsAndMatchesSumOfLines() throws Exception {
        MvcResult result = mockMvc.perform(post("/orders")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("qty_" + dosa.getId(), "2")    // 2 * 5000 = 10000
                .param("qty_" + coffee.getId(), "1")  // 1 * 4550 = 4550 -> total 14550 (₹145.50)
                // Tampered browser fields that must be completely ignored:
                .param("price", "1")
                .param("total", "1")
                .param("unitPricePaise", "100")
                .param("itemName", "Free Food"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("/orders/*"))
            .andReturn();

        String location = result.getResponse().getRedirectedUrl();
        UUID publicId = UUID.fromString(location.substring("/orders/".length()));

        // Verify saved order total equals exact sum of its line totals
        Order saved = orderRepository.findByPublicIdAndOwner(publicId, alice).orElseThrow();
        long sumOfLines = saved.getItems().stream().mapToLong(OrderItem::getLineTotalPaise).sum();
        assertThat(saved.getTotalPaise()).isEqualTo(14550L);
        assertThat(saved.getTotalPaise()).isEqualTo(sumOfLines);
        assertThat(saved.getStatus()).isEqualTo(OrderStatus.CREATED);

        // Verify owner gets 200 with rupee prices and snapshot names
        mockMvc.perform(get(location).with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Masala Dosa")))
            .andExpect(content().string(containsString("Cold Coffee")))
            .andExpect(content().string(containsString("₹145.50")))
            .andExpect(content().string(containsString("CREATED")));
    }

    @Test
    void changingMenuPriceAfterOrderDoesNotChangeExistingOrder() {
        OrderView created = orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 2)));
        assertThat(created.formattedTotal()).isEqualTo("₹100.00");

        // Raise Masala Dosa price in DB from ₹50.00 to ₹90.00
        jdbcTemplate.update("UPDATE menu_items SET price_paise = 9000 WHERE id = ?", dosa.getId());

        OrderView fetchedLater = orderService.getOrderForUser(created.publicId(), alice);
        assertThat(fetchedLater.formattedTotal()).isEqualTo("₹100.00");
        assertThat(fetchedLater.items().get(0).formattedUnitPrice()).isEqualTo("₹50.00");
    }

    @Test
    void rejectsUnavailableUnknownDuplicateAndEmptyOrders() {
        // Unavailable item
        MenuItem unavailable = menuItemRepository.saveAndFlush(
            new MenuItem("Sold Out Puff", "Temp unavailable item", 2500L, false)
        );
        try {
            assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(new OrderLineRequest(unavailable.getId(), 1))))
                .isInstanceOf(OrderService.InvalidOrderException.class);
        } finally {
            menuItemRepository.delete(unavailable);
        }

        // Unknown item
        assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(new OrderLineRequest(999999L, 1))))
            .isInstanceOf(OrderService.InvalidOrderException.class);

        // Duplicate item ID
        assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(
            new OrderLineRequest(dosa.getId(), 1),
            new OrderLineRequest(dosa.getId(), 2))))
            .isInstanceOf(OrderService.InvalidOrderException.class);

        // Empty order
        assertThatThrownBy(() -> orderService.placeOrder(alice, List.of()))
            .isInstanceOf(OrderService.InvalidOrderException.class);
    }

    @Test
    void rejectsInvalidQuantitiesAndOverflowTotals() {
        // Quantity 0, negative, and 11 rejected directly by service
        assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 0))))
            .isInstanceOf(OrderService.InvalidOrderException.class);
        assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), -1))))
            .isInstanceOf(OrderService.InvalidOrderException.class);
        assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 11))))
            .isInstanceOf(OrderService.InvalidOrderException.class);

        // Overflow-sized unit price (Long.MAX_VALUE) rejected cleanly
        MenuItem hugeItem = menuItemRepository.saveAndFlush(
            new MenuItem("Overflow Platter", "Triggers Math.multiplyExact overflow", Long.MAX_VALUE / 2 + 10, true)
        );
        try {
            assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(new OrderLineRequest(hugeItem.getId(), 2))))
                .isInstanceOf(OrderService.InvalidOrderException.class);
        } finally {
            menuItemRepository.delete(hugeItem);
        }

        // Over ₹5,000.00 safety cap rejected cleanly
        MenuItem priceyItem = menuItemRepository.saveAndFlush(
            new MenuItem("Mega Feast", "Over max order cap", 300_000L, true) // ₹3,000 each -> 2 = ₹6,000
        );
        try {
            assertThatThrownBy(() -> orderService.placeOrder(alice, List.of(new OrderLineRequest(priceyItem.getId(), 2))))
                .isInstanceOf(OrderService.InvalidOrderException.class);
        } finally {
            menuItemRepository.delete(priceyItem);
        }
    }

    @Test
    void nonNumericAndHugeQuantitiesShowFriendlyMenuErrorNot500() throws Exception {
        mockMvc.perform(post("/orders")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("qty_" + dosa.getId(), "abc")
                .param("qty_" + coffee.getId(), "2"))
            .andExpect(status().isOk())
            .andExpect(view().name("menu"))
            .andExpect(content().string(containsString("Please enter a valid whole number")))
            .andExpect(content().string(containsString("value=\"2\"")));

        mockMvc.perform(post("/orders")
                .with(user(alice.getEmail()).roles("USER"))
                .with(csrf())
                .param("qty_" + dosa.getId(), "99999999999"))
            .andExpect(status().isOk())
            .andExpect(view().name("menu"))
            .andExpect(content().string(containsString("between 0 and 10")));
    }

    @Test
    void otherUserGets404AndOrdersListsAreIsolated() throws Exception {
        OrderView aliceOrder = orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 1)));
        OrderView bobOrder = orderService.placeOrder(bob, List.of(new OrderLineRequest(coffee.getId(), 2)));

        // Alice sees her order (200), Bob gets 404 (not 403)
        mockMvc.perform(get("/orders/" + aliceOrder.publicId()).with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isOk());

        mockMvc.perform(get("/orders/" + aliceOrder.publicId()).with(user(bob.getEmail()).roles("USER")))
            .andExpect(status().isNotFound())
            .andExpect(view().name("error/404"));

        // Invalid UUID also gets 404
        mockMvc.perform(get("/orders/not-a-uuid").with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isNotFound());

        // /orders list shows ONLY each user's own orders
        String aliceShortId = aliceOrder.publicId().toString().substring(0, 8);
        String bobShortId = bobOrder.publicId().toString().substring(0, 8);

        mockMvc.perform(get("/orders").with(user(alice.getEmail()).roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString(aliceShortId)))
            .andExpect(content().string(not(containsString(bobShortId))));

        mockMvc.perform(get("/orders").with(user(bob.getEmail()).roles("USER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString(bobShortId)))
            .andExpect(content().string(not(containsString(aliceShortId))));
    }

    @Test
    void loggedOutAccessRedirectsToLoginAndPostWithoutCsrfFails() throws Exception {
        OrderView aliceOrder = orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 1)));

        mockMvc.perform(get("/orders"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));

        mockMvc.perform(get("/orders/" + aliceOrder.publicId()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));

        mockMvc.perform(post("/orders")
                .with(user(alice.getEmail()).roles("USER"))
                .param("qty_" + dosa.getId(), "1"))
            .andExpect(status().isForbidden());
    }

    @Test
    void lineTotalCheckConstraintRejectsMismatchedValues() {
        Order order = new Order(alice, 5000L);
        // Wrong lineTotalPaise (9999 instead of 5000 * 1) must be rejected by DB CHECK constraint
        order.addItem(new OrderItem(dosa.getId(), "Masala Dosa", 5000L, 1, 9999L));

        assertThatThrownBy(() -> orderRepository.saveAndFlush(order))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void optimisticLockingDetectsConcurrentUpdates() {
        OrderView created = orderService.placeOrder(alice, List.of(new OrderLineRequest(dosa.getId(), 1)));

        Order copy1 = orderRepository.findByPublicIdAndOwner(created.publicId(), alice).orElseThrow();
        Order copy2 = orderRepository.findByPublicIdAndOwner(created.publicId(), alice).orElseThrow();

        copy1.changeStatus(OrderStatus.PAID);
        orderRepository.saveAndFlush(copy1);

        copy2.changeStatus(OrderStatus.CANCELLED);
        assertThatThrownBy(() -> orderRepository.saveAndFlush(copy2))
            .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }
}
