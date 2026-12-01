package com.schoomano.api;

import com.schoomano.platform.TenantTx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends announcements whose scheduled time has come (see migration V83). Safe to run on several instances at once. */
@Component
public class NoticeScheduler {

    private static final Logger log = LoggerFactory.getLogger(NoticeScheduler.class);

    private final TenantTx tx;
    private final boolean enabled;

    public NoticeScheduler(TenantTx tx, @Value("${schoomano.notices.scheduler:true}") boolean enabled) {
        this.tx = tx;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${schoomano.notices.schedule-poll-ms:60000}", initialDelayString = "${schoomano.notices.schedule-poll-ms:60000}")
    void tick() {
        if (!enabled) {
            return;
        }
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("scheduled notice release failed", e);
        }
    }

    /** One pass. Returns how many notices were sent. */
    public int runOnce() {
        Integer n = tx.runWithoutTenant(jdbc -> jdbc.queryForObject("select notice_release_due(?)", Integer.class, 100));
        int count = n == null ? 0 : n;
        if (count > 0) {
            log.info("sent {} scheduled notices", count);
        }
        return count;
    }
}
