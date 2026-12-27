package com.canteenpay.controller;

import com.canteenpay.dto.RegisterRequest;
import com.canteenpay.service.UserService;
import jakarta.validation.Valid;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class AuthController {

    private final UserService userService;

    public AuthController(UserService userService) {
        this.userService = userService;
    }

    @InitBinder("registerRequest")
    void configureRegistration(WebDataBinder binder) {
        binder.setAllowedFields("fullName", "email", "password", "confirmPassword");
        binder.setAutoGrowNestedPaths(false);
    }

    @GetMapping("/login")
    public String loginPage() {
        return "login";
    }

    @GetMapping("/register")
    public String registerPage(Model model) {
        model.addAttribute("registerRequest", new RegisterRequest());
        return "register";
    }

    @PostMapping("/register")
    public String register(
            @Valid @ModelAttribute("registerRequest") RegisterRequest request,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes) {

        if (request.getPassword() != null && request.getConfirmPassword() != null
                && !request.getPassword().isEmpty() && !request.getConfirmPassword().isEmpty()
                && !request.getPassword().equals(request.getConfirmPassword())) {
            bindingResult.rejectValue("confirmPassword", "password.mismatch", "Passwords do not match.");
        }

        if (request.getPassword() != null && !bindingResult.hasFieldErrors("password")
                && request.getPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            bindingResult.rejectValue("password", "password.bytes", "Password must fit within 72 UTF-8 bytes.");
        }

        if (bindingResult.hasErrors()) {
            return "register";
        }

        try {
            userService.register(request);
        } catch (UserService.DuplicateEmailException ex) {
            bindingResult.rejectValue("email", "email.duplicate", ex.getMessage());
            return "register";
        }

        redirectAttributes.addFlashAttribute("successMessage", "Account created! Please log in.");
        return "redirect:/login";
    }
}
