package com.canteenpay.controller;

import com.canteenpay.dto.CheckoutView;
import com.canteenpay.entity.User;
import com.canteenpay.service.OrderService;
import com.canteenpay.service.PaymentGatewayException;
import com.canteenpay.service.PaymentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.UUID;

@Controller
public class PaymentController {

    private static final Logger log = LoggerFactory.getLogger(PaymentController.class);

    private final OrderService orderService;
    private final PaymentService paymentService;

    public PaymentController(OrderService orderService, PaymentService paymentService) {
        this.orderService = orderService;
        this.paymentService = paymentService;
    }

    /**
     * Starts payment for a CREATED order.
     * Intentionally ignores any amount/price/currency parameters from the browser.
     */
    @PostMapping("/orders/{publicId}/pay")
    public String startPayment(
            @PathVariable String publicId,
            Authentication authentication,
            RedirectAttributes redirectAttributes) {

        UUID orderUuid = parseUuidOrNotFound(publicId);
        User currentUser = orderService.requireUserByEmail(authentication.getName());

        try {
            paymentService.initiatePayment(orderUuid, currentUser);
            return "redirect:/orders/" + orderUuid + "/checkout";
        } catch (PaymentService.PaymentStateException | PaymentGatewayException ex) {
            redirectAttributes.addFlashAttribute("paymentError", ex.getMessage());
            return "redirect:/orders/" + orderUuid;
        }
    }

    /**
     * Read-only checkout page that opens Razorpay Checkout via /js/checkout.js.
     */
    @GetMapping("/orders/{publicId}/checkout")
    public String checkoutPage(
            @PathVariable String publicId,
            Authentication authentication,
            Model model,
            RedirectAttributes redirectAttributes) {

        UUID orderUuid = parseUuidOrNotFound(publicId);
        User currentUser = orderService.requireUserByEmail(authentication.getName());

        try {
            CheckoutView checkout = paymentService.getCheckoutView(orderUuid, currentUser);
            model.addAttribute("checkout", checkout);
            return "checkout";
        } catch (PaymentService.PaymentStateException ex) {
            redirectAttributes.addFlashAttribute("paymentError", ex.getMessage());
            return "redirect:/orders/" + orderUuid;
        }
    }

    /**
     * Verifies Razorpay's callback form submission.
     */
    @PostMapping("/orders/{publicId}/payment/verify")
    public String verifyPayment(
            @PathVariable String publicId,
            @RequestParam(name = "razorpay_order_id", required = false) String razorpayOrderId,
            @RequestParam(name = "razorpay_payment_id", required = false) String razorpayPaymentId,
            @RequestParam(name = "razorpay_signature", required = false) String razorpaySignature,
            Authentication authentication,
            RedirectAttributes redirectAttributes) {

        UUID orderUuid = parseUuidOrNotFound(publicId);
        User currentUser = orderService.requireUserByEmail(authentication.getName());

        PaymentService.VerificationResult result = paymentService.verifyPayment(
            orderUuid,
            currentUser,
            razorpayOrderId,
            razorpayPaymentId,
            razorpaySignature
        );

        // Logs only the order publicId and outcome word — never payment IDs, signatures, or secrets.
        log.info("verify callback received for order {}, result {}", orderUuid, result.outcome());

        switch (result.outcome()) {
            case SUCCESS -> redirectAttributes.addFlashAttribute("paymentSuccess", result.message());
            case PENDING -> redirectAttributes.addFlashAttribute("paymentInfo", result.message());
            case RETRYABLE_FAILURE -> {
                redirectAttributes.addFlashAttribute("paymentError", result.message());
                redirectAttributes.addFlashAttribute("showTryAgain", true);
            }
            case CONTACT_SUPPORT, FAILURE -> redirectAttributes.addFlashAttribute("paymentError", result.message());
        }

        return "redirect:/orders/" + orderUuid;
    }

    private UUID parseUuidOrNotFound(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw new OrderService.OrderNotFoundException("Order not found.");
        }
    }
}
