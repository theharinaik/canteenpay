package com.canteenpay.controller;

import com.canteenpay.dto.AdminOrderDetailView;
import com.canteenpay.dto.AdminOrderPageView;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.User;
import com.canteenpay.service.AdminOrderService;
import com.canteenpay.service.OrderService;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.UUID;

@Controller
@RequestMapping("/admin/orders")
public class AdminController {

    private final AdminOrderService adminOrderService;
    private final OrderService orderService;

    public AdminController(AdminOrderService adminOrderService, OrderService orderService) {
        this.adminOrderService = adminOrderService;
        this.orderService = orderService;
    }

    @GetMapping
    public String listOrders(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "q", required = false) String query,
            @RequestParam(name = "page", required = false) String rawPage,
            @RequestParam(name = "size", required = false) String rawSize,
            Model model) {

        int page = parseIntOrDefault(rawPage, 0);
        int size = parseIntOrDefault(rawSize, AdminOrderService.MAX_PAGE_SIZE);

        AdminOrderPageView orderPage = adminOrderService.listOrders(status, query, page, size);
        model.addAttribute("orderPage", orderPage);
        model.addAttribute("statusCounts", adminOrderService.getOrderStatusCounts());
        model.addAttribute("allStatuses", OrderStatus.values());
        return "admin/orders";
    }

    @GetMapping("/{publicId}")
    public String orderDetail(@PathVariable String publicId, Model model) {
        UUID orderUuid = parseUuidOrNotFound(publicId);
        AdminOrderDetailView order = adminOrderService.getOrderDetail(orderUuid);
        model.addAttribute("order", order);
        return "admin/order-detail";
    }

    /**
     * Full refund only — intentionally ignores any amount, currency, or role fields from the browser.
     */
    @PostMapping("/{publicId}/refund")
    public String refundOrder(
            @PathVariable String publicId,
            @RequestParam(name = "reason", required = false) String reason,
            Authentication authentication,
            RedirectAttributes redirectAttributes) {

        UUID orderUuid = parseUuidOrNotFound(publicId);
        User admin = orderService.requireUserByEmail(authentication.getName());

        AdminOrderService.RefundActionResult result = adminOrderService.requestFullRefund(orderUuid, admin, reason);
        addFlash(redirectAttributes, result);
        return "redirect:/admin/orders/" + orderUuid;
    }

    @PostMapping("/{publicId}/refund/check")
    public String checkRefundStatus(
            @PathVariable String publicId,
            Authentication authentication,
            RedirectAttributes redirectAttributes) {

        UUID orderUuid = parseUuidOrNotFound(publicId);
        User admin = orderService.requireUserByEmail(authentication.getName());

        try {
            AdminOrderService.RefundActionResult result = adminOrderService.checkRefundStatus(orderUuid, admin);
            addFlash(redirectAttributes, result);
        } catch (AdminOrderService.RefundStateException ex) {
            redirectAttributes.addFlashAttribute("adminError", ex.getMessage());
        }
        return "redirect:/admin/orders/" + orderUuid;
    }

    private static void addFlash(RedirectAttributes attrs, AdminOrderService.RefundActionResult result) {
        switch (result.outcome()) {
            case SUCCESS -> attrs.addFlashAttribute("adminSuccess", result.message());
            case PENDING -> attrs.addFlashAttribute("adminInfo", result.message());
            case ERROR -> attrs.addFlashAttribute("adminError", result.message());
        }
    }

    private static int parseIntOrDefault(String raw, int defaultValue) {
        if (raw == null || raw.isBlank() || raw.trim().length() > 9) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static UUID parseUuidOrNotFound(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw new OrderService.OrderNotFoundException("Order not found.");
        }
    }
}
