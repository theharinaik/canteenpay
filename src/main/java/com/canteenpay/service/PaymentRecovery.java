package com.canteenpay.service;

import com.canteenpay.entity.OrderStatus;
import com.canteenpay.repository.PaymentRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@Profile("(dev | cloud) & !test")
@ConditionalOnProperty(name = "canteenpay.recovery.enabled", havingValue = "true")
public class PaymentRecovery {
    private static final Logger log = LoggerFactory.getLogger(PaymentRecovery.class);
    private final PaymentRepository payments;
    private final PaymentService service;
    private long cursor;

    public PaymentRecovery(PaymentRepository payments, PaymentService service) {
        this.payments = payments;
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${canteenpay.recovery.interval-ms:60000}", initialDelay = 15000)
    public void recover() {
        recoverAt(Instant.now());
    }

    void recoverAt(Instant now) {
        var batch = payments.findTop20ByOrderStatusAndCreatedAtBetweenAndIdGreaterThanOrderByIdAsc(
            OrderStatus.CREATED, now.minus(24, ChronoUnit.HOURS), now.minusSeconds(120), cursor);
        for (var payment : batch) {
            cursor = payment.getId();
            var order = payment.getOrder();
            try {
                var result = service.reconcile(order.getPublicId(), order.getOwner());
                log.info("Payment reconciliation for order {} returned {}", order.getPublicId(), result.outcome());
            } catch (RuntimeException ex) {
                log.warn("Payment reconciliation deferred for order {} ({})",
                    order.getPublicId(), ex.getClass().getSimpleName());
            }
        }
        if (batch.size() < 20) {
            cursor = 0;
        }
    }
}
