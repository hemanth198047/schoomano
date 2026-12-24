package com.schoomano.api;

import com.schoomano.domain.tenancy.TenantId;
import com.schoomano.platform.TenantTx;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Opens the approval requests that schools' triggers call for, school by school, and tells the people who hold the first step. */
@Component
public class WorkflowTriggerJob {

    private static final Logger log = LoggerFactory.getLogger(WorkflowTriggerJob.class);

    private final TenantTx tx;
    private final ApprovalNotifier notifier;
    private final boolean enabled;

    public WorkflowTriggerJob(TenantTx tx, ApprovalNotifier notifier, @Value("${schoomano.workflow.triggers:true}") boolean enabled) {
        this.tx = tx;
        this.notifier = notifier;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${schoomano.workflow.trigger-poll-ms:3600000}", initialDelayString = "${schoomano.workflow.trigger-poll-ms:3600000}")
    void tick() {
        if (!enabled) {
            return;
        }
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("workflow triggers failed", e);
        }
    }

    /** One pass over every live school. Returns how many requests were opened. */
    public int runOnce() {
        List<UUID> tenants = tx.runWithoutTenant(jdbc -> jdbc.queryForList("select ops_alert_tenants()", UUID.class));
        int opened = 0;
        for (UUID tenant : tenants) {
            try {
                opened += tx.run(new TenantId(tenant), jdbc -> {
                    List<UUID> ids = jdbc.queryForList("select workflow_triggers_run()", UUID.class);
                    for (UUID id : ids) {
                        notifier.waiting(jdbc, id);
                    }
                    return ids.size();
                });
            } catch (RuntimeException e) {
                log.warn("could not run triggers for school {}", tenant, e);
            }
        }
        return opened;
    }
}
