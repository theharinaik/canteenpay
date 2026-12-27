(function () {
    "use strict";

    var form = document.querySelector("[data-refund-form]");
    var dialog = document.getElementById("refund-confirm-dialog");
    if (!form || !dialog || typeof dialog.showModal !== "function") {
        // Without JS or native dialog support, the normal submit button still submits directly.
        return;
    }

    var reasonInput = form.querySelector("#reason");
    var reasonPreview = document.getElementById("refund-dialog-reason");
    var cancelBtn = document.getElementById("refund-dialog-cancel");
    var confirmBtn = document.getElementById("refund-dialog-confirm");
    var confirmed = false;

    form.addEventListener("submit", function (event) {
        if (confirmed) {
            return;
        }
        event.preventDefault();
        if (typeof form.reportValidity === "function" && !form.reportValidity()) {
            return;
        }
        if (reasonPreview && reasonInput) {
            reasonPreview.textContent = String(reasonInput.value || "").trim();
        }
        if (confirmBtn) {
            confirmBtn.disabled = false;
        }
        dialog.showModal();
    });

    if (cancelBtn) {
        cancelBtn.addEventListener("click", function () {
            confirmed = false;
            dialog.close();
        });
    }

    dialog.addEventListener("cancel", function () {
        confirmed = false;
    });

    if (confirmBtn) {
        confirmBtn.addEventListener("click", function () {
            if (confirmed) {
                return;
            }
            confirmed = true;
            confirmBtn.disabled = true;
            dialog.close();
            if (typeof form.requestSubmit === "function") {
                form.requestSubmit();
            } else {
                form.submit();
            }
        });
    }
})();
