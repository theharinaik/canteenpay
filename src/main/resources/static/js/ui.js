(function () {
    "use strict";

    // Mobile navigation toggle
    var navToggle = document.querySelector("[data-nav-toggle]");
    var navLinks = document.getElementById("main-nav");
    if (navToggle && navLinks) {
        navToggle.addEventListener("click", function () {
            var isOpen = navLinks.classList.toggle("is-open");
            navToggle.setAttribute("aria-expanded", isOpen ? "true" : "false");
        });
    }

    // Accessible password visibility toggles
    var toggles = document.querySelectorAll("[data-toggle-password]");
    toggles.forEach(function (button) {
        button.addEventListener("click", function () {
            var targetId = button.getAttribute("data-toggle-password");
            var input = targetId ? document.getElementById(targetId) : null;
            if (!input) {
                return;
            }
            var showing = input.type === "text";
            input.type = showing ? "password" : "text";
            button.setAttribute("aria-pressed", showing ? "false" : "true");
            button.textContent = showing ? "Show" : "Hide";
            button.setAttribute("aria-label", showing ? "Show password" : "Hide password");
        });
    });
})();
