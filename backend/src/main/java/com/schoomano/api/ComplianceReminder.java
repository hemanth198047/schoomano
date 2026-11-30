package com.schoomano.api;

import com.schoomano.domain.tenancy.TenantId;
import com.schoomano.platform.TenantTx;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reminds a campus's principal and administrators before a compliance obligation falls due, again when it is missed
 * (repeated weekly), and tells the group's administrators too once it has been missed for two weeks. Which reminder is
 * due is decided by one conditional database write, so several instances running together send one notice between them.
 */
@Component
public class ComplianceReminder {

    private static final Logger log = LoggerFactory.getLogger(ComplianceReminder.class);

    private final TenantTx tx;
    private final boolean enabled;
    private final int repeatDays;

    public ComplianceReminder(TenantTx tx, @Value("${schoomano.compliance.reminders:true}") boolean enabled,
                              @Value("${schoomano.compliance.repeat-days:7}") int repeatDays) {
        this.tx = tx;
        this.enabled = enabled;
        this.repeatDays = repeatDays;
    }

    @Scheduled(fixedDelayString = "${schoomano.compliance.poll-ms:3600000}", initialDelayString = "${schoomano.compliance.poll-ms:3600000}")
    void tick() {
        if (!enabled) {
            return;
        }
        try {
            runOnce(30, 14);
        } catch (RuntimeException e) {
            log.error("compliance reminders failed", e);
        }
    }

    /** One pass over every live school. Returns how many notices were sent. */
    public int runOnce(int soonDays, int escalateAfterDays) {
        List<UUID> tenants = tx.runWithoutTenant(jdbc -> jdbc.queryForList("select ops_alert_tenants()", UUID.class));
        int sent = 0;
        for (UUID tenant : tenants) {
            try {
                sent += tx.run(new TenantId(tenant), jdbc -> remind(jdbc, soonDays, escalateAfterDays));
            } catch (RuntimeException e) {
                log.warn("could not remind school {}", tenant, e);
            }
        }
        return sent;
    }

    private int remind(JdbcTemplate jdbc, int soonDays, int escalateAfterDays) {
        LocalDate today = jdbc.queryForObject("select (now() at time zone 'Asia/Kolkata')::date", LocalDate.class);
        List<Object[]> items = jdbc.query("""
            select id, campus_id, title, next_due_on, owner_person_id from compliance_item
             where status = 'ACTIVE' and next_due_on is not null and next_due_on <= ? order by next_due_on
            """, (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class)},
            today.plusDays(soonDays));
        int sent = 0;
        for (Object[] it : items) {
            UUID id = (UUID) it[0];
            UUID campus = (UUID) it[1];
            String title = (String) it[2];
            LocalDate due = (LocalDate) it[3];
            UUID owner = (UUID) it[4];
            long late = today.toEpochDay() - due.toEpochDay();
            String stage = late > escalateAfterDays ? "ESCALATED" : late > 0 ? "OVERDUE" : "DUE_SOON";
            Boolean mine = jdbc.queryForObject("select compliance_reminder_claim(?, ?, ?, ?)", Boolean.class, id, due, stage, repeatDays);
            if (!Boolean.TRUE.equals(mine)) {
                continue;
            }
            List<UUID> to = new ArrayList<>(jdbc.queryForList("""
                select distinct person_id from role_grant
                 where role_key in ('principal', 'campus_admin') and scope_level = 'CAMPUS' and scope_id = ?
                   and (valid_to is null or valid_to > now())
                """, UUID.class, campus));
            if (owner != null && !to.contains(owner)) {
                to.add(owner);
            }
            if ("ESCALATED".equals(stage)) {
                for (UUID g : jdbc.queryForList("select distinct person_id from role_grant where role_key = 'group_admin' and (valid_to is null or valid_to > now())", UUID.class)) {
                    if (!to.contains(g)) {
                        to.add(g);
                    }
                }
            }
            if (to.isEmpty()) {
                continue;
            }
            String heading = switch (stage) {
                case "DUE_SOON" -> "Compliance due soon: " + title;
                case "OVERDUE" -> "Compliance overdue: " + title;
                default -> "Compliance overdue for over " + escalateAfterDays + " days: " + title;
            };
            String body = switch (stage) {
                case "DUE_SOON" -> "Due on " + due + ". Record the evidence on the Compliance page once it is done.";
                default -> "It was due on " + due + " and has no new evidence. Record it on the Compliance page, or retire the item if it no longer applies.";
            };
            jdbc.queryForObject("select notice_tell_staff('OPERATIONS', ?, ?, ?, ?::uuid[], null)", Integer.class, campus, heading, body,
                "{" + String.join(",", to.stream().map(UUID::toString).toList()) + "}");
            sent++;
        }
        return sent;
    }
}
