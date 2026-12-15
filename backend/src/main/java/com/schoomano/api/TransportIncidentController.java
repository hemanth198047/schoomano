package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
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
 * M17 incident log. The attendant on a route (or the office) records a delay, breakdown, accident or behaviour incident; the
 * office closes it with what was done and may tell the route's guardians once. Reports are never edited.
 */
@RestController
@RequestMapping("/api/v1")
public class TransportIncidentController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public TransportIncidentController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record IncidentCreate(@NotNull @Pattern(regexp = "DELAY|BREAKDOWN|ACCIDENT|BEHAVIOUR|OTHER") String kind,
                                 @NotNull @Pattern(regexp = "MINOR|MAJOR") String severity,
                                 @NotBlank @Size(min = 5, max = 500) String description, OffsetDateTime occurredAt) { }

    public record IncidentClose(@NotBlank @Size(min = 5, max = 500) String resolution) { }

    public record IncidentView(UUID id, UUID routeId, String route, String kind, String severity, String description, OffsetDateTime occurredAt,
                               String reportedBy, String status, String resolution, String resolvedBy, OffsetDateTime resolvedAt, OffsetDateTime notifiedAt, Integer notifiedCount) { }

    @PostMapping("/routes/{routeId}/incidents")
    @ResponseStatus(HttpStatus.CREATED)
    public IncidentView report(RequestContext ctx, @PathVariable UUID routeId, @Valid @RequestBody IncidentCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = routeCampus(jdbc, routeId);
            authz.requireOrNotFound(jdbc, ctx, Permission.BOARDING_RECORD, Resource.ordinary("route", routeId, access.campusPath(jdbc, ctx, campusId), null));
            try {
                UUID id = jdbc.queryForObject("""
                    insert into transport_incident (tenant_id, campus_id, route_id, kind, severity, description, occurred_at, reported_by)
                    values (?, ?, ?, ?, ?, ?, coalesce(?::timestamptz, now()), ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, routeId, req.kind(), req.severity(), req.description().trim(),
                    req.occurredAt() == null ? null : req.occurredAt().toString(), ctx.actor().personId());
                audit.write(jdbc, ctx, "transport.incident_reported", "route", routeId.toString(), "SUCCESS", null, Map.of("kind", req.kind(), "severity", req.severity()));
                return one(jdbc, id);
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_time", "An incident cannot be in the future.");
            }
        });
    }

    @GetMapping("/campuses/{campusId}/incidents")
    public List<IncidentView> list(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(required = false) @Pattern(regexp = "OPEN|RESOLVED") String status) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.TRANSPORT_READ, Resource.ordinary("transport", null, access.campusPath(jdbc, ctx, campusId), null));
            return jdbc.query(VIEW + " where i.campus_id = ? and (?::text is null or i.status = ?) order by i.occurred_at desc limit 100",
                MAP, campusId, status, status);
        });
    }

    @PostMapping("/incidents/{id}/close")
    public IncidentView close(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody IncidentClose req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, incidentCampus(jdbc, id));
            if (jdbc.update("""
                update transport_incident set status = 'RESOLVED', resolution = ?, resolved_by = ?, resolved_at = now() where id = ? and status = 'OPEN'
                """, req.resolution().trim(), ctx.actor().personId(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This incident is already closed.");
            }
            audit.write(jdbc, ctx, "transport.incident_closed", "transport_incident", id.toString(), "SUCCESS", null, Map.of());
            return one(jdbc, id);
        });
    }

    /** Tells the guardians of the children on the route, once. Behaviour incidents are never sent. */
    @PostMapping("/incidents/{id}/notify")
    public IncidentView notify(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, incidentCampus(jdbc, id));
            try {
                jdbc.queryForObject("select transport_incident_notify(?)", Integer.class, id);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("already told")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_notified", "Guardians have already been told about this.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "not_sendable", "Behaviour incidents are not sent to guardians.");
            }
            audit.write(jdbc, ctx, "transport.incident_notified", "transport_incident", id.toString(), "SUCCESS", null, Map.of());
            return one(jdbc, id);
        });
    }

    private static final String VIEW = """
        select i.id, i.route_id, r.name, i.kind, i.severity, i.description, i.occurred_at,
               trim(coalesce(a.given_name, '') || ' ' || coalesce(a.family_name, '')), i.status, i.resolution,
               trim(coalesce(c.given_name, '') || ' ' || coalesce(c.family_name, '')), i.resolved_at, i.notified_at, i.notified_count
          from transport_incident i join transport_route r on r.tenant_id = i.tenant_id and r.id = i.route_id
          join person a on a.tenant_id = i.tenant_id and a.id = i.reported_by
          left join person c on c.tenant_id = i.tenant_id and c.id = i.resolved_by
        """;

    private static final org.springframework.jdbc.core.RowMapper<IncidentView> MAP = (rs, n) -> new IncidentView(
        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
        rs.getTimestamp(7).toInstant().atOffset(ZoneOffset.UTC), rs.getString(8), rs.getString(9), rs.getString(10),
        rs.getString(11) == null || rs.getString(11).isEmpty() ? null : rs.getString(11),
        rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant().atOffset(ZoneOffset.UTC),
        rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant().atOffset(ZoneOffset.UTC), (Integer) rs.getObject(14));

    private IncidentView one(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(VIEW + " where i.id = ?", MAP, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private UUID incidentCampus(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id from transport_incident where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private UUID routeCampus(JdbcTemplate jdbc, UUID routeId) {
        return jdbc.query("select campus_id from transport_route where id = ?", (rs, i) -> rs.getObject(1, UUID.class), routeId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.TRANSPORT_MANAGE, Resource.ordinary("transport", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
