package com.canteenpay.service;

import com.razorpay.RazorpayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class RazorpayGatewayLoggingTests {
    @Test
    void boundsAndRedactsDiagnostics(CapturedOutput output) {
        var error = mock(RazorpayException.class);
        String fake = "rzp_test_" + "fixtureOnlyValue";
        String signature = "abcdef01".repeat(8);
        when(error.getCode()).thenReturn(fake);
        when(error.getDescription()).thenReturn("Pay\r\nment " + fake + " " + signature + " failed".repeat(150),
            "{\"payload\":\"hidden\"}");
        RazorpayGateway.logGatewayFailure("fetchPayment", error);
        RazorpayGateway.logGatewayFailure("fetchPayment", error);
        String expected = ("Payment [redacted] [redacted]" + " failed".repeat(150)).substring(0, 100);
        assertThat(output.getAll()).contains("description=" + expected + ")", "description=n/a)")
            .doesNotContain(fake, signature, "hidden");
    }
}
