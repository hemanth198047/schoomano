package com.schoomano.api;

import com.schoomano.platform.TenantTx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Marks online payments the provider never completed as EXPIRED once they are a day old (see migration V52). An expired
 * payment still takes the money if the provider reports it later, so expiring never loses a payment.
 */
@Component
public class PaymentExpirer {

    private static final Logger log = LoggerFactory.getLogger(PaymentExpirer.class);

    private final TenantTx tx;
    private final boolean enabled;
    private final int hours;

    public PaymentExpirer(TenantTx tx, @Value("${schoomano.payments.expirer:true}") boolean enabled,
                          @Value("${schoomano.payments.expire-after-hours:24}") int hours) {
        this.tx = tx;
        this.enabled = enabled;
        this.hours = hours;
    }

    @Scheduled(fixedDelayString = "${schoomano.payments.expire-poll-ms:3600000}", initialDelayString = "${schoomano.payments.expire-poll-ms:3600000}")
    void tick() {
        if (!enabled) {
            return;
        }
        try {
            runOnce(hours);
        } catch (RuntimeException e) {
            log.error("payment expiry failed", e);
        }
    }

    /** One pass. Returns how many payments were marked expired. */
    public int runOnce(int afterHours) {
        Integer n = tx.runWithoutTenant(jdbc -> jdbc.queryForObject("select fee_expire_stale_payments(?)", Integer.class, afterHours));
        int count = n == null ? 0 : n;
        if (count > 0) {
            log.info("expired {} stale online payments", count);
        }
        return count;
    }
}
