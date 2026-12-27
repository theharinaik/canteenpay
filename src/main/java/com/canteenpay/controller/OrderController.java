package com.canteenpay.controller;

import com.canteenpay.dto.OrderLineRequest;
import com.canteenpay.dto.OrderSummaryView;
import com.canteenpay.dto.OrderView;
import com.canteenpay.entity.User;
import com.canteenpay.service.MenuService;
import com.canteenpay.service.OrderService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Controller
public class OrderController {

    private static final String QTY_PREFIX = "qty_";
    private static final int MAX_QTY_PARAMS = 100;
    private static final int MAX_ECHO_LENGTH = 16;

    private final OrderService orderService;
    private final MenuService menuService;

    public OrderController(OrderService orderService, MenuService menuService) {
        this.orderService = orderService;
        this.menuService = menuService;
    }

    @GetMapping("/orders")
    public String listOrders(Authentication authentication, Model model) {
        User currentUser = orderService.requireUserByEmail(authentication.getName());
        List<OrderSummaryView> orders = orderService.getOrdersForUser(currentUser);
        model.addAttribute("orders", orders);
        return "orders";
    }

    @GetMapping("/orders/{publicId}")
    public String orderDetail(
            @PathVariable String publicId,
            Authentication authentication,
            Model model) {
        UUID orderUuid;
        try {
            orderUuid = UUID.fromString(publicId);
        } catch (IllegalArgumentException ex) {
            throw new OrderService.OrderNotFoundException("Order not found.");
        }

        User currentUser = orderService.requireUserByEmail(authentication.getName());
        OrderView order = orderService.getOrderForUser(orderUuid, currentUser);
        model.addAttribute("order", order);
        return "order-detail";
    }

    @PostMapping("/orders")
    public String placeOrder(
            HttpServletRequest request,
            Authentication authentication,
            Model model) {

        Map<Long, String> enteredQuantities = new LinkedHashMap<>();
        List<OrderLineRequest> requestedLines = new ArrayList<>();
        String parseError = parseOrderForm(request.getParameterMap(), enteredQuantities, requestedLines);

        if (parseError != null) {
            return renderMenuWithError(model, parseError, enteredQuantities);
        }

        try {
            User currentUser = orderService.requireUserByEmail(authentication.getName());
            OrderView createdOrder = orderService.placeOrder(currentUser, requestedLines);
            return "redirect:/orders/" + createdOrder.publicId();
        } catch (OrderService.InvalidOrderException ex) {
            return renderMenuWithError(model, ex.getMessage(), enteredQuantities);
        }
    }

    /**
     * Reads only qty_{menuItemId} parameters from the request.
     * Any extra tampered fields (price, total, itemName, etc.) are completely ignored.
     */
    private String parseOrderForm(
            Map<String, String[]> paramMap,
            Map<Long, String> enteredQuantities,
            List<OrderLineRequest> requestedLines) {

        int qtyParamCount = 0;
        String firstError = null;

        for (Map.Entry<String, String[]> entry : paramMap.entrySet()) {
            String paramName = entry.getKey();
            if (!paramName.startsWith(QTY_PREFIX)) {
                continue;
            }

            qtyParamCount++;
            if (qtyParamCount > MAX_QTY_PARAMS) {
                return "Too many items submitted in one order.";
            }

            String idText = paramName.substring(QTY_PREFIX.length());
            Long menuItemId;
            try {
                if (idText.isEmpty() || idText.length() > 19) {
                    throw new NumberFormatException("Invalid id length");
                }
                menuItemId = Long.parseLong(idText);
            } catch (NumberFormatException ex) {
                if (firstError == null) {
                    firstError = "Invalid menu item selected. Please try again.";
                }
                continue;
            }

            String[] values = entry.getValue();
            if (values == null || values.length == 0) {
                continue;
            }
            if (values.length > 1) {
                if (firstError == null) {
                    firstError = "Each menu item can only be listed once in an order.";
                }
                continue;
            }

            String raw = values[0] == null ? "" : values[0].trim();
            enteredQuantities.put(menuItemId, truncateForDisplay(raw));

            if (raw.isEmpty() || raw.equals("0")) {
                continue;
            }

            if (raw.length() > 10) {
                if (firstError == null) {
                    firstError = "Quantity must be a whole number between 0 and " + OrderService.MAX_QUANTITY_PER_ITEM + ".";
                }
                continue;
            }

            int quantity;
            try {
                quantity = Integer.parseInt(raw);
            } catch (NumberFormatException ex) {
                if (firstError == null) {
                    firstError = "Please enter a valid whole number (0 to " + OrderService.MAX_QUANTITY_PER_ITEM + ") for each item.";
                }
                continue;
            }

            requestedLines.add(new OrderLineRequest(menuItemId, quantity));
        }

        return firstError;
    }

    private String truncateForDisplay(String raw) {
        if (raw.length() <= MAX_ECHO_LENGTH) {
            return raw;
        }
        return raw.substring(0, MAX_ECHO_LENGTH);
    }

    private String renderMenuWithError(Model model, String errorMessage, Map<Long, String> enteredQuantities) {
        model.addAttribute("menuItems", menuService.getMenuForDisplay());
        model.addAttribute("orderError", errorMessage);
        model.addAttribute("enteredQuantities", enteredQuantities);
        return "menu";
    }
}
