package com.canteenpay;

import com.canteenpay.repository.PaymentRepository;
import com.canteenpay.service.PaymentRecovery;
import com.canteenpay.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class PaymentRecoveryProfileTests {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withBean(PaymentRepository.class, () -> mock(PaymentRepository.class))
        .withBean(PaymentService.class, () -> mock(PaymentService.class))
        .withUserConfiguration(PaymentRecovery.class);

    private void check(String profiles, boolean expected, String... settings) {
        runner.withPropertyValues("spring.profiles.active=" + profiles).withPropertyValues(settings)
            .run(context -> {
                assertThat(context).hasNotFailed();
                if (expected) {
                    assertThat(context).hasSingleBean(PaymentRecovery.class);
                    assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks())
                        .hasSize(1);
                } else {
                    assertThat(context).doesNotHaveBean(PaymentRecovery.class);
                }
            });
    }

    @Test
    void cloudRequiresExplicitOptIn() {
        check("cloud", false);
        check("dev,cloud", false);
        check("cloud,dev", false);
        check("cloud", false, "canteenpay.recovery.enabled=false");
        check("cloud", false, "canteenpay.recovery.enabled=invalid");
        check("cloud", true, "canteenpay.recovery.enabled=true");
    }

    @Test
    void devRetainsDefaultAndCanBeDisabled() {
        check("dev", true);
        check("dev", false, "canteenpay.recovery.enabled=false");
    }

    @Test
    void testAndUnrelatedProfilesNeverScheduleRecovery() {
        for (String profile : new String[]{"test", "cloud,test", "dev,test", "other"}) {
            check(profile, false, "canteenpay.recovery.enabled=true");
        }
    }
}
