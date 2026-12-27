package com.canteenpay.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private static final String CONTENT_SECURITY_POLICY =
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

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .headers(headers -> headers
                .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
            )
            .csrf(csrf -> csrf
                // Only the Razorpay webhook endpoint is CSRF-exempt; it verifies X-Razorpay-Signature instead.
                .ignoringRequestMatchers("/webhooks/razorpay")
            )
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/", "/healthz", "/login", "/register", "/css/**", "/js/**", "/img/**", "/favicon.svg", "/webhooks/razorpay", "/error").permitAll()
                .requestMatchers("/admin/**").hasRole("ADMIN")
                .anyRequest().authenticated()
            )
            .exceptionHandling(ex -> ex
                .accessDeniedHandler((request, response, accessDeniedException) -> {
                    response.setStatus(403);
                    request.getRequestDispatcher("/access-denied").forward(request, response);
                })
            )
            .formLogin(form -> form
                .loginPage("/login")
                .loginProcessingUrl("/login")
                .usernameParameter("email")
                .passwordParameter("password")
                .defaultSuccessUrl("/", true)
                .failureUrl("/login?error")
                .permitAll()
            )
            .logout(logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/login?logout")
                .invalidateHttpSession(true)
                .clearAuthentication(true)
                .deleteCookies("JSESSIONID")
                .permitAll()
            );

        // CSRF protection stays ON by default — logout, orders, and payments must include the CSRF token.
        return http.build();
    }
}
