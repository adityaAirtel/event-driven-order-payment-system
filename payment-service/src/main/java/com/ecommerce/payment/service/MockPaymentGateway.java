package com.ecommerce.payment.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/**
 * Simulates an external payment gateway for demos and Saga rollback testing.
 * Declines payments above the configured limit or when the idempotency key contains "fail".
 */
@Component
public class MockPaymentGateway {

    private final BigDecimal maxAutoApproveAmount;

    public MockPaymentGateway(
            @Value("${payment.gateway.max-auto-approve-amount:5000.00}") BigDecimal maxAutoApproveAmount
    ) {
        this.maxAutoApproveAmount = maxAutoApproveAmount;
    }

    public ChargeResult charge(BigDecimal amount, String idempotencyKey) {
        if (idempotencyKey != null && idempotencyKey.toLowerCase(Locale.ROOT).contains("fail")) {
            return new ChargeResult(false, "Payment gateway declined transaction");
        }
        if (amount.compareTo(maxAutoApproveAmount) > 0) {
            return new ChargeResult(
                    false,
                    "Insufficient funds: amount " + amount.setScale(2, RoundingMode.HALF_UP)
                            + " exceeds auto-approve limit " + maxAutoApproveAmount.setScale(2, RoundingMode.HALF_UP)
            );
        }
        return new ChargeResult(true, null);
    }

    public record ChargeResult(boolean success, String failureReason) {
    }
}
