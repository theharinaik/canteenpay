package com.canteenpay.controller;

import com.canteenpay.service.OrderService;
import jakarta.persistence.OptimisticLockException;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Turns expected errors into clean, friendly HTML pages without leaking stack traces or internals.
 */
@ControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(OrderService.OrderNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public String handleOrderNotFound() {
        return "error/404";
    }

    @ExceptionHandler(AccessDeniedException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public String handleAccessDenied() {
        return "error/403";
    }

    @ExceptionHandler({ObjectOptimisticLockingFailureException.class, OptimisticLockException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    public String handleOptimisticLockConflict(Model model) {
        model.addAttribute("errorTitle", "Order changed elsewhere");
        model.addAttribute("errorMessage", "This order was just updated in another tab or session. Please refresh and try again.");
        return "error";
    }
}
