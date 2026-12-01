package com.schoomano.api;

import com.schoomano.platform.TenantTx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Raises maintenance requests for planned jobs that have come due (see migration V87). Safe on several instances. */
@Component
public class PlannedMaintenanceRaiser {

    private static final Logger log = LoggerFactory.getLogger(PlannedMaintenanceRaiser.class);

    private final TenantTx tx;
    private final boolean enabled;

    public PlannedMaintenanceRaiser(TenantTx tx, @Value("${schoomano.maintenance.planner:true}") boolean enabled) {
        this.tx = tx;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${schoomano.maintenance.plan-poll-ms:3600000}", initialDelayString = "${schoomano.maintenance.plan-poll-ms:300000}")
    void tick() {
        if (!enabled) {
            return;
        }
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("planned maintenance failed", e);
        }
    }

    /** One pass. Returns how many requests were raised. */
    public int runOnce() {
        Integer n = tx.runWithoutTenant(jdbc -> jdbc.queryForObject("select maintenance_raise_due(?)", Integer.class, 200));
        int count = n == null ? 0 : n;
        if (count > 0) {
            log.info("raised {} planned maintenance requests", count);
        }
        return count;
    }
}
