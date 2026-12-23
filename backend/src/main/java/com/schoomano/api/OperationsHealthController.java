package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * M30: one page that says whether the things that run in the background are keeping up: events waiting to go out, notices
 * that failed or are late, webhook deliveries that failed, and API keys about to expire. Counts only; no personal data.
 */
@RestController
@RequestMapping("/api/v1")
public class OperationsHealthController {

    private final TenantTx tenantTx;
    private final Authorizer authz;

    public OperationsHealthController(TenantTx tenantTx, Authorizer authz) {
        this.tenantTx = tenantTx;
        this.authz = authz;
    }

    public record Signal(String key, String label, long count, String level) { }

    public record Health(String overall, List<Signal> signals) { }

    @GetMapping("/operations/health")
    public Health health(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.WEBHOOK_MANAGE, Resource.ordinary("operations", null, ScopePath.group(ctx.tenant()), null));
            List<Signal> out = new ArrayList<>();
            out.add(sig(jdbc, "events_stuck", "Events waiting more than 10 minutes to be published",
                "select count(*) from outbox_event where published_at is null and occurred_at < now() - interval '10 minutes'", true));
            out.add(sig(jdbc, "events_failing", "Events that have failed to publish at least 3 times",
                "select count(*) from outbox_event where published_at is null and attempts >= 3", true));
            out.add(sig(jdbc, "notices_failed", "Notice deliveries that failed in the last 7 days",
                "select count(*) from notice_delivery where status = 'FAILED' and created_at > now() - interval '7 days'", false));
            out.add(sig(jdbc, "notices_late", "Notice deliveries more than an hour overdue",
                "select count(*) from notice_delivery where status = 'PENDING' and send_after < now() - interval '1 hour'", true));
            out.add(sig(jdbc, "scheduled_late", "Scheduled notices more than 15 minutes past their time",
                "select count(*) from notice_scheduled where status = 'SCHEDULED' and send_at < now() - interval '15 minutes'", true));
            out.add(sig(jdbc, "webhooks_failed", "Webhook deliveries that failed in the last 7 days",
                "select count(*) from webhook_delivery where status = 'FAILED' and created_at > now() - interval '7 days'", false));
            out.add(sig(jdbc, "keys_expiring", "API keys that expire within 14 days",
                "select count(*) from api_key where revoked_at is null and expires_at > now() and expires_at < now() + interval '14 days'", false));
            String overall = out.stream().anyMatch(s -> s.level().equals("ACTION")) ? "ACTION"
                : out.stream().anyMatch(s -> s.level().equals("WATCH")) ? "WATCH" : "OK";
            return new Health(overall, out);
        });
    }

    /** A positive count is ACTION for things that mean the system is stuck, and WATCH for things that need a person's attention. */
    private static Signal sig(org.springframework.jdbc.core.JdbcTemplate jdbc, String key, String label, String sql, boolean stuck) {
        long n = jdbc.queryForObject(sql, Long.class);
        return new Signal(key, label, n, n == 0 ? "OK" : stuck ? "ACTION" : "WATCH");
    }
}
