package com.canteenpay;

import com.canteenpay.entity.Role;
import com.canteenpay.entity.User;
import com.canteenpay.repository.AdminActionRepository;
import com.canteenpay.repository.OrderRepository;
import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.repository.RefundRepository;
import com.canteenpay.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@SpringBootTest
@AutoConfigureMockMvc
class AuthIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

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

    @Test
    void rejectsMultibytePasswordBeyondBcryptLimit() throws Exception {
        String password = "\u20ac".repeat(25);
        mockMvc.perform(post("/register").with(csrf()).param("fullName", "Test Student")
                .param("email", "bytes@example.com").param("password", password).param("confirmPassword", password))
            .andExpect(status().isOk()).andExpect(content().string(containsString("72 UTF-8 bytes")));
        assertThat(userRepository.count()).isZero();
    }

    @Test
    void healthIsPublicAndDoesNotExposeDiagnostics() throws Exception {
        mockMvc.perform(get("/healthz"))
            .andExpect(status().isOk())
            .andExpect(content().string("ok"));
    }

    @BeforeEach
    void cleanDatabase() {
        adminActionRepository.deleteAll();
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void publicPagesWorkAndOtherPagesRequireLogin() throws Exception {
        mockMvc.perform(get("/"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Click to enter")))
            .andExpect(content().string(containsString("href=\"/login\"")));

        mockMvc.perform(get("/login")).andExpect(status().isOk());
        mockMvc.perform(get("/register")).andExpect(status().isOk());

        mockMvc.perform(get("/menu"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
    }

    @Test
    void registerNormalizesEmailHashesPasswordAndAssignsUserRole() throws Exception {
        mockMvc.perform(post("/register")
                .with(csrf())
                .param("fullName", "  Alice Smith  ")
                .param("email", "  Alice.Smith@College.EDU  ")
                .param("password", "strongPass123")
                .param("confirmPassword", "strongPass123")
                .param("role", "ADMIN")) // Must be ignored — server always sets USER
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login"));

        User saved = userRepository.findByEmail("alice.smith@college.edu").orElseThrow();
        assertThat(saved.getFullName()).isEqualTo("Alice Smith");
        assertThat(saved.getEmail()).isEqualTo("alice.smith@college.edu");
        assertThat(saved.getRole()).isEqualTo(Role.USER);
        assertThat(saved.getPasswordHash()).isNotEqualTo("strongPass123");
        assertThat(saved.getPasswordHash()).startsWith("$2");
        assertThat(passwordEncoder.matches("strongPass123", saved.getPasswordHash())).isTrue();
        assertThat(saved.toString()).doesNotContain(saved.getPasswordHash());
    }

    @Test
    void registerRejectsShortPasswordBadEmailBlankNameAndMismatch() throws Exception {
        mockMvc.perform(post("/register")
                .with(csrf())
                .param("fullName", "   ")
                .param("email", "not-an-email")
                .param("password", "short")
                .param("confirmPassword", "different"))
            .andExpect(status().isOk())
            .andExpect(view().name("register"))
            .andExpect(content().string(containsString("Please enter your full name.")))
            .andExpect(content().string(containsString("Please enter a valid email address.")))
            .andExpect(content().string(containsString("Password must be at least 8 characters long.")))
            .andExpect(content().string(containsString("Passwords do not match.")));

        assertThat(userRepository.count()).isZero();
    }

    @Test
    void registerRejectsDuplicateEmailCaseInsensitively() throws Exception {
        userRepository.save(new User(
            "Bob Lee",
            "bob@college.edu",
            passwordEncoder.encode("secretPass99"),
            Role.USER
        ));

        mockMvc.perform(post("/register")
                .with(csrf())
                .param("fullName", "Bob Clone")
                .param("email", "  BOB@COLLEGE.EDU ")
                .param("password", "anotherPass99")
                .param("confirmPassword", "anotherPass99"))
            .andExpect(status().isOk())
            .andExpect(view().name("register"))
            .andExpect(content().string(containsString("An account with this email already exists.")));

        assertThat(userRepository.count()).isEqualTo(1);
    }

    @Test
    void loginAcceptsNormalizedEmailHidesHashAndLogoutRequiresCsrf() throws Exception {
        String hash = passwordEncoder.encode("mySecret123");
        userRepository.save(new User("Carol Diaz", "carol@college.edu", hash, Role.USER));

        // Wrong password fails
        mockMvc.perform(post("/login")
                .with(csrf())
                .param("email", "carol@college.edu")
                .param("password", "wrongPass123"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login?error"));

        // Correct password with mixed case and spaces succeeds
        MvcResult loginResult = mockMvc.perform(post("/login")
                .with(csrf())
                .param("email", "  CAROL@College.Edu  ")
                .param("password", "mySecret123"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/"))
            .andReturn();

        MockHttpSession session = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertThat(session).isNotNull();

        // Home page shows email and Logout button, never the password hash
        mockMvc.perform(get("/").session(session))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("carol@college.edu")))
            .andExpect(content().string(containsString("Log out")))
            .andExpect(content().string(not(containsString(hash))));

        // Logout WITHOUT CSRF token is rejected
        mockMvc.perform(post("/logout").session(session))
            .andExpect(status().isForbidden());

        // Logout WITH CSRF token succeeds
        mockMvc.perform(post("/logout").session(session).with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/login?logout"));
    }

    @Test
    void registerRequiresCsrfToken() throws Exception {
        mockMvc.perform(post("/register")
                .param("fullName", "Dan Test")
                .param("email", "dan@college.edu")
                .param("password", "validPass123")
                .param("confirmPassword", "validPass123"))
            .andExpect(status().isForbidden());
    }

    @Test
    void errorDispatchReturns404AnonymouslyWhileProtectedRoutesEnforceAuth() throws Exception {
        // Anonymous Tomcat /error dispatch with 404 renders error/404 without redirecting to /login
        mockMvc.perform(get("/error")
                .accept(org.springframework.http.MediaType.TEXT_HTML)
                .requestAttr("jakarta.servlet.error.status_code", 404))
            .andExpect(status().isNotFound())
            .andExpect(content().string(containsString("Page not found")));

        // Protected routes still redirect anonymous users to /login
        mockMvc.perform(get("/orders"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
        mockMvc.perform(get("/admin/orders"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));

        // Direct anonymous request to an unknown non-permitted path still redirects to /login
        // because anyRequest().authenticated() runs before MVC routing
        mockMvc.perform(get("/does-not-exist"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));

        // Normal USER still gets 403 on /admin/**
        mockMvc.perform(get("/admin/orders")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("student@college.edu").roles("USER")))
            .andExpect(status().isForbidden());
    }
}
