package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.SecretBox;
import com.schoomano.platform.TenantTx;
import com.schoomano.platform.WebhookUrls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.sql.Array;
import java.util.Base64;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M27 webhooks. A group administrator registers an https address for the whole school and the kinds of event it wants;
 * each event is then posted, signed, with retries. Events about individual students are not offered until the legal
 * review of personal data leaving the system is done.
 */
@RestController
@RequestMapping("/api/v1")
public class WebhookController {

    /** The events an endpoint may ask for. None of them names or identifies a student. */
    public static final List<String> EVENT_TYPES = List.of("academic.year_rolled_over", "config.published", "import.committed",
        "timetable.published", "timetable.substitution_created", "timetable.substitution_cancelled");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final SecretBox box;

    public WebhookController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, SecretBox box) {
        this.box = box;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
    }

    public record EndpointCreate(@NotBlank @Size(min = 3, max = 80) String name, @NotBlank @Size(max = 500) String url,
                                 @NotEmpty @Size(max = 20) List<String> eventTypes, UUID campusId) { }

    public record EndpointView(UUID id, String name, String url, List<String> eventTypes, boolean active, int failures,
                               OffsetDateTime createdAt, OffsetDateTime disabledAt, String disabledReason,
                               OffsetDateTime secretRotatedAt, OffsetDateTime oldSecretValidUntil, UUID campusId) { }

    /** The only response that carries the signing secret. */
    public record EndpointIssued(EndpointView endpoint, String secret) { }

    public record DeliveryView(UUID id, String eventType, String status, int attempts, Integer lastStatus, String lastError,
                               OffsetDateTime createdAt, OffsetDateTime sentAt, int replayCount) { }

    public record Ping(UUID deliveryId) { }

    @GetMapping("/webhooks/event-types")
    public List<String> eventTypes(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            return EVENT_TYPES;
        });
    }

    @GetMapping("/webhooks")
    public List<EndpointView> list(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            return endpoints(jdbc, "true");
        });
    }

    @PostMapping("/webhooks")
    @ResponseStatus(HttpStatus.CREATED)
    public EndpointIssued create(RequestContext ctx, @Valid @RequestBody EndpointCreate req) {
        String problem = WebhookUrls.problem(req.url());
        if (problem != null) {
            throw ApiException.badRequest("bad_url", problem);
        }
        Set<String> types = new LinkedHashSet<>(req.eventTypes());
        if (!EVENT_TYPES.containsAll(types)) {
            throw ApiException.badRequest("unknown_event_type", "Choose from the event types the school offers.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            if (req.campusId() != null && jdbc.queryForObject("select count(*) from campus where id = ?", Long.class, req.campusId()) == 0) {
                throw ApiException.badRequest("unknown_campus", "Choose a campus of this school, or leave it empty for the whole school.");
            }
            String secret = newSecret();
            UUID id = jdbc.queryForObject("""
                insert into webhook_endpoint (tenant_id, name, url, secret, event_types, created_by, campus_id)
                values (?, ?, ?, ?, ?::text[], ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), req.name().trim(), req.url().trim(), box.seal(secret),
                "{" + String.join(",", types) + "}", ctx.actor().personId(), req.campusId());
            audit.write(jdbc, ctx, "webhook.created", "webhook_endpoint", id.toString(), "SUCCESS", null, Map.of("eventTypes", types.size()));
            return new EndpointIssued(endpoints(jdbc, "e.id = ?", id).get(0), secret);
        });
    }

    /**
     * Replaces the signing secret. The old one keeps signing alongside the new for the grace period (default 24 hours,
     * at most 7 days) so the receiver can change over without losing events. The new secret is shown once.
     */
    @PostMapping("/webhooks/{id}/rotate-secret")
    public EndpointIssued rotate(RequestContext ctx, @PathVariable UUID id, @RequestParam(defaultValue = "24") int graceHours) {
        if (graceHours < 0 || graceHours > 168) {
            throw ApiException.badRequest("bad_grace", "The old secret can stay valid for 0 to 168 hours.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            if (endpoints(jdbc, "e.id = ?", id).isEmpty()) {
                throw ApiException.notFound();
            }
            String secret = newSecret();
            if (!Boolean.TRUE.equals(jdbc.queryForObject("select webhook_rotate(?, ?, make_interval(hours => ?))", Boolean.class,
                    id, box.seal(secret), graceHours))) {
                throw new ApiException(HttpStatus.CONFLICT, "endpoint_off", "A switched-off endpoint cannot have its secret replaced.");
            }
            audit.write(jdbc, ctx, "webhook.secret_rotated", "webhook_endpoint", id.toString(), "SUCCESS", null, Map.of("graceHours", graceHours));
            return new EndpointIssued(endpoints(jdbc, "e.id = ?", id).get(0), secret);
        });
    }

    private static String newSecret() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    @PostMapping("/webhooks/{id}/disable")
    public EndpointView disable(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            if (endpoints(jdbc, "e.id = ?", id).isEmpty()) {
                throw ApiException.notFound();
            }
            if (jdbc.update("update webhook_endpoint set active = false, disabled_at = now(), disabled_reason = 'Switched off by an administrator' where id = ? and active", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_off", "This endpoint is already switched off.");
            }
            audit.write(jdbc, ctx, "webhook.disabled", "webhook_endpoint", id.toString(), "SUCCESS", null, Map.of());
            return endpoints(jdbc, "e.id = ?", id).get(0);
        });
    }

    @PostMapping("/webhooks/{id}/ping")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Ping ping(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            UUID delivery = jdbc.queryForObject("select webhook_ping(?)", UUID.class, id);
            if (delivery == null) {
                throw ApiException.notFound();
            }
            return new Ping(delivery);
        });
    }

    @GetMapping("/webhooks/{id}/deliveries")
    public List<DeliveryView> deliveries(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            if (endpoints(jdbc, "e.id = ?", id).isEmpty()) {
                throw ApiException.notFound();
            }
            return jdbc.query("""
                select d.id, ev.event_type, d.status, d.attempts, d.last_status, d.last_error, d.created_at, d.sent_at, d.replay_count
                  from webhook_delivery d join outbox_event ev on ev.id = d.outbox_event_id
                 where d.endpoint_id = ? order by d.created_at desc limit 50
                """, (rs, i) -> new DeliveryView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4),
                    (Integer) rs.getObject(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class), rs.getObject(8, OffsetDateTime.class), rs.getInt(9)), id);
        });
    }

    /** Sends a delivery that failed (or that the receiver says it lost) again: up to five times, for events under 30 days old. */
    @PostMapping("/webhooks/{id}/deliveries/{deliveryId}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> replay(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID deliveryId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx);
            if (jdbc.queryForObject("select count(*) from webhook_delivery where id = ? and endpoint_id = ?", Integer.class, deliveryId, id) == 0) {
                throw ApiException.notFound();
            }
            String result = jdbc.queryForObject("select webhook_replay(?)", String.class, deliveryId);
            switch (result == null ? "NOT_FOUND" : result) {
                case "OK" -> { }
                case "STILL_PENDING" -> throw new ApiException(HttpStatus.CONFLICT, "still_pending", "This delivery is still waiting to be sent.");
                case "TOO_OLD" -> throw new ApiException(HttpStatus.CONFLICT, "too_old", "Events older than 30 days cannot be sent again.");
                case "LIMIT" -> throw new ApiException(HttpStatus.CONFLICT, "replay_limit", "This delivery has already been sent again five times.");
                case "ENDPOINT_OFF" -> throw new ApiException(HttpStatus.CONFLICT, "endpoint_off", "Switch the endpoint on before sending again.");
                default -> throw ApiException.notFound();
            }
            audit.write(jdbc, ctx, "webhook.delivery_replayed", "webhook_delivery", deliveryId.toString(), "SUCCESS", null, Map.of("endpointId", id.toString()));
            return Map.<String, Object>of("queued", true);
        });
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx) {
        authz.requireOrNotFound(jdbc, ctx, Permission.WEBHOOK_MANAGE, Resource.ordinary("webhook", null, ScopePath.group(ctx.tenant()), null));
    }

    private List<EndpointView> endpoints(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("""
            select e.id, e.name, e.url, e.event_types, e.active, e.consecutive_failures, e.created_at, e.disabled_at, e.disabled_reason,
                   e.secret_rotated_at, case when e.previous_secret_expires_at > now() then e.previous_secret_expires_at end, e.campus_id
              from webhook_endpoint e where """ + " " + where + " order by e.created_at desc limit 100",
            (rs, i) -> {
                Array types = rs.getArray(4);
                return new EndpointView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), List.of((String[]) types.getArray()),
                    rs.getBoolean(5), rs.getInt(6), rs.getObject(7, OffsetDateTime.class), rs.getObject(8, OffsetDateTime.class), rs.getString(9),
                    rs.getObject(10, OffsetDateTime.class), rs.getObject(11, OffsetDateTime.class), rs.getObject(12, UUID.class));
            }, args);
    }
}
