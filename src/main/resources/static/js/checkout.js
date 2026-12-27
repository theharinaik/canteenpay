(function () {
    "use strict";

    var config = document.getElementById("checkout-config");
    var verifyForm = document.getElementById("verify-form");
    var payButton = document.getElementById("open-checkout-btn");
    var messageBox = document.getElementById("payment-message");

    if (!config || !verifyForm || !payButton || !messageBox) {
        return;
    }

    var keyId = config.getAttribute("data-key-id");
    var orderId = config.getAttribute("data-order-id");
    var amount = Number(config.getAttribute("data-amount"));
    var currency = config.getAttribute("data-currency");
    var userName = config.getAttribute("data-user-name") || "";
    var userEmail = config.getAttribute("data-user-email") || "";
    var verifyUrl = config.getAttribute("data-verify-url");

    if (verifyUrl) {
        verifyForm.setAttribute("action", verifyUrl);
    }

    function showMessage(text, cssClass) {
        messageBox.textContent = text;
        messageBox.className = "alert " + cssClass;
        messageBox.hidden = false;
    }

    function openRazorpay() {
        if (typeof window.Razorpay !== "function") {
            showMessage("Could not load Razorpay Checkout. Please refresh the page or check your internet connection.", "alert-error");
            payButton.textContent = "Try again";
            payButton.hidden = false;
            return;
        }

        var options = {
            key: keyId,
            amount: amount,
            currency: currency,
            name: "CanteenPay",
            description: "College Canteen Order",
            order_id: orderId,
            prefill: {
                name: userName,
                email: userEmail
            },
            theme: {
                color: "#8A5530"
            },
            handler: function (response) {
                document.getElementById("razorpay_payment_id").value = response.razorpay_payment_id || "";
                document.getElementById("razorpay_order_id").value = response.razorpay_order_id || "";
                document.getElementById("razorpay_signature").value = response.razorpay_signature || "";
                showMessage("Confirming your payment with the server...", "alert-info");
                verifyForm.submit();
            },
            modal: {
                ondismiss: function () {
                    showMessage("Payment was cancelled or closed. Your order is still saved — click Try again whenever you are ready.", "alert-info");
                    payButton.textContent = "Try again";
                    payButton.hidden = false;
                }
            }
        };

        var rzp = new window.Razorpay(options);
        rzp.on("payment.failed", function () {
            showMessage("Your payment did not go through. Your order was not charged — please try again.", "alert-error");
            payButton.textContent = "Try again";
            payButton.hidden = false;
        });

        rzp.open();
    }

    payButton.addEventListener("click", openRazorpay);
    openRazorpay();
})();
