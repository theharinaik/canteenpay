package com.canteenpay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class WebhookUnconfiguredTests {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void returns503WhenWebhookSecretIsUnset(CapturedOutput output) throws Exception {
        mockMvc.perform(post("/webhooks/razorpay")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"event\":\"payment.captured\"}"))
            .andExpect(status().isServiceUnavailable());

        assertThat(output.getOut()).contains("outcome=NO_SECRET_503");
    }

    @Test
    void getRequestReturns405WithAllowPostAndNoLoginRedirect(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/webhooks/razorpay"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(header().string("Allow", "POST"));

        assertThat(output.getOut()).contains("outcome=METHOD_NOT_ALLOWED");
    }
}
