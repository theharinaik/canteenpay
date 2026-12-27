package com.canteenpay;

import com.canteenpay.config.RazorpayProperties;
import com.canteenpay.service.RazorpayGateway;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RazorpaySignatureTest {

    @Test
    void rejectsNonTestKeysBeforeClientCreation() {
        RazorpayProperties properties = new RazorpayProperties();
        properties.setKeyId("wrong_mode");
        properties.setKeySecret("fixture");
        assertThatThrownBy(() -> new RazorpayGateway(properties))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("Test Mode");
    }

    @Test
    void initializesSdkWithTestConfigurationWithoutNetwork() {
        RazorpayProperties properties = new RazorpayProperties();
        properties.setKeyId("rzp_test_fixture");
        properties.setKeySecret("fixture");
        new RazorpayGateway(properties);
    }

    private String hmac(String data, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void verifiesValidHmacSha256SignatureAndRejectsTamperedOrBlankOnes() throws Exception {
        String secret = "sample_unit_test_secret";
        String validSig = hmac("order_ABC|pay_XYZ", secret);

        assertThat(RazorpayGateway.verifyHmacSha256Signature("order_ABC", "pay_XYZ", validSig, secret)).isTrue();
        assertThat(RazorpayGateway.verifyHmacSha256Signature("order_ABC", "pay_OTHER", validSig, secret)).isFalse();
        assertThat(RazorpayGateway.verifyHmacSha256Signature("order_ABC", "pay_XYZ", "wrong_sig", secret)).isFalse();
        assertThat(RazorpayGateway.verifyHmacSha256Signature("order_ABC", "pay_XYZ", "", secret)).isFalse();
        assertThat(RazorpayGateway.verifyHmacSha256Signature(null, "pay_XYZ", validSig, secret)).isFalse();
    }

    @Test
    void missingKeysThrowClearStartupError() {
        RazorpayProperties missing = new RazorpayProperties();
        missing.setKeyId("");
        missing.setKeySecret("");

        assertThatThrownBy(() -> new RazorpayGateway(missing))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("RAZORPAY_KEY_ID")
            .hasMessageContaining("RAZORPAY_KEY_SECRET");
    }
}
