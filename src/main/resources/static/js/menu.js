(function () {
    "use strict";

    var MIN_QTY = 0;
    var MAX_QTY = 10;

    function clampQty(raw) {
        var parsed = parseInt(raw, 10);
        if (isNaN(parsed)) {
            return MIN_QTY;
        }
        if (parsed < MIN_QTY) {
            return MIN_QTY;
        }
        if (parsed > MAX_QTY) {
            return MAX_QTY;
        }
        return parsed;
    }

    function formatPaise(paise) {
        var rupees = Math.floor(paise / 100);
        var rem = paise % 100;
        return "\u20B9" + rupees + "." + (rem < 10 ? "0" + rem : String(rem));
    }

    var qtyInputs = Array.prototype.slice.call(document.querySelectorAll("[data-price-paise]"));
    var estimateValue = document.getElementById("estimated-total");
    var estimateCount = document.getElementById("estimated-count");

    function updateEstimate() {
        var totalPaise = 0;
        var totalItems = 0;

        qtyInputs.forEach(function (input) {
            var raw = String(input.value || "").trim();
            if (!/^\d+$/.test(raw)) {
                return;
            }
            var qty = parseInt(raw, 10);
            if (qty < MIN_QTY || qty > MAX_QTY) {
                return;
            }
            var pricePaise = parseInt(input.getAttribute("data-price-paise"), 10);
            if (!isNaN(pricePaise) && pricePaise >= 0) {
                totalPaise += pricePaise * qty;
                totalItems += qty;
            }
        });

        if (estimateValue) {
            estimateValue.textContent = formatPaise(totalPaise);
        }
        if (estimateCount) {
            estimateCount.textContent = totalItems === 1 ? "1 item" : totalItems + " items";
        }
    }

    // Quantity steppers (clamped 0-10; plain input still works if JS is disabled)
    var steppers = document.querySelectorAll("[data-stepper]");
    steppers.forEach(function (stepper) {
        var input = stepper.querySelector("input[type='number']");
        var decBtn = stepper.querySelector("[data-step='-1']");
        var incBtn = stepper.querySelector("[data-step='1']");
        if (!input) {
            return;
        }
        if (decBtn) {
            decBtn.addEventListener("click", function () {
                var next = clampQty(input.value) - 1;
                input.value = String(next < MIN_QTY ? MIN_QTY : next);
                updateEstimate();
            });
        }
        if (incBtn) {
            incBtn.addEventListener("click", function () {
                var next = clampQty(input.value) + 1;
                input.value = String(next > MAX_QTY ? MAX_QTY : next);
                updateEstimate();
            });
        }
        input.addEventListener("input", updateEstimate);
        input.addEventListener("change", updateEstimate);
    });

    // Client-side filter over displayed menu cards only (does not clear quantities)
    var searchInput = document.getElementById("menu-search");
    var cards = Array.prototype.slice.call(document.querySelectorAll("[data-menu-card]"));
    var noMatches = document.getElementById("menu-no-matches");

    if (searchInput && cards.length > 0) {
        searchInput.addEventListener("input", function () {
            var query = String(searchInput.value || "").trim().toLowerCase();
            var visibleCount = 0;

            cards.forEach(function (card) {
                var haystack = (card.getAttribute("data-search-text") || "").toLowerCase();
                var matches = query === "" || haystack.indexOf(query) !== -1;
                card.classList.toggle("is-hidden", !matches);
                if (matches) {
                    visibleCount += 1;
                }
            });

            if (noMatches) {
                noMatches.hidden = visibleCount > 0;
            }
        });
    }

    updateEstimate();
})();
