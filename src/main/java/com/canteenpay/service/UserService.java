package com.canteenpay.service;

import com.canteenpay.dto.RegisterRequest;
import com.canteenpay.entity.Role;
import com.canteenpay.entity.User;
import com.canteenpay.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    public static String normalizeEmail(String email) {
        if (email == null) {
            return "";
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    @Transactional
    public User register(RegisterRequest request) {
        String fullName = request.getFullName() == null ? "" : request.getFullName().trim();
        String normalizedEmail = normalizeEmail(request.getEmail());
        String rawPassword = request.getPassword();

        if (fullName.isEmpty()) {
            throw new IllegalArgumentException("Please enter your full name.");
        }
        if (normalizedEmail.isEmpty()) {
            throw new IllegalArgumentException("Please enter your email address.");
        }
        if (rawPassword == null || rawPassword.length() < 8) {
            throw new IllegalArgumentException("Password must be at least 8 characters long.");
        }
        if (!rawPassword.equals(request.getConfirmPassword())) {
            throw new IllegalArgumentException("Passwords do not match.");
        }
        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new DuplicateEmailException("An account with this email already exists.");
        }

        // Always hash the password with BCrypt — never store plain passwords.
        String passwordHash = passwordEncoder.encode(rawPassword);

        // Everyone who signs up via the form gets the standard USER role.
        User user = new User(fullName, normalizedEmail, passwordHash, Role.USER);
        return userRepository.save(user);
    }

    public static class DuplicateEmailException extends RuntimeException {
        public DuplicateEmailException(String message) {
            super(message);
        }
    }
}
