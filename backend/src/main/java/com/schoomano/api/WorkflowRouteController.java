package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.OffsetDateTime;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M26 routing by amount: "a request on chain A for this much or more goes down chain B". The rule is applied when a request is
 * submitted; rules are never edited, only retired. Designing chains is the permission needed to set them.
 */
@RestController
@RequestMapping("/api/v1")
public class WorkflowRouteController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public WorkflowRouteController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    private static final String KEY = "^[a-z][a-z0-9-]{2,40}$";

    public record RouteCreate(@NotBlank @Pattern(regexp = KEY) String fromChainKey, @NotBlank @Pattern(regexp = KEY) String toChainKey,
                              @NotNull @Min(1) @Max(100_000_000_000L) Long minAmountPaise,
                              @Pattern(regexp = "^[a-z][a-z0-9_]{2,40}$") String requesterRoleKey) { }

    public record RouteView(UUID id, String fromChainKey, String toChainKey, long minAmountPaise, String requesterRoleKey, String status, OffsetDateTime createdAt) { }

    @PostMapping("/campuses/{campusId}/workflow-routes")
    @ResponseStatus(HttpStatus.CREATED)
    public RouteView create(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody RouteCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, campusId);
            if (req.fromChainKey().equals(req.toChainKey())) {
                throw ApiException.badRequest("same_chain", "Choose a different chain to route to.");
            }
            try {
                UUID id = jdbc.queryForObject("""
                    insert into workflow_route (tenant_id, campus_id, from_chain_key, to_chain_key, min_amount_paise, created_by, requester_role_key) values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.fromChainKey(), req.toChainKey(), req.minAmountPaise(), ctx.actor().personId(), req.requesterRoleKey());
                audit.write(jdbc, ctx, "workflow.route_added", "workflow_route", id.toString(), "SUCCESS", null, Map.of("minAmountPaise", req.minAmountPaise()));
                return rows(jdbc, "r.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("workflow_route_one_threshold")) {
                    throw new ApiException(HttpStatus.CONFLICT, "duplicate_threshold", "This chain already has a rule for that amount and requester.");
                }
                if (m.contains("at most 5")) {
                    throw new ApiException(HttpStatus.CONFLICT, "too_many_routes", "A chain can have at most 5 rules. Retire one first.");
                }
                if (m.contains("both chains")) {
                    throw ApiException.badRequest("unknown_chain", "Both chains must be chains of this campus.");
                }
                throw e;
            }
        });
    }

    @GetMapping("/campuses/{campusId}/workflow-routes")
    public List<RouteView> list(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, campusId);
            return rows(jdbc, "r.campus_id = ? and r.retired_at is null", campusId);
        });
    }

    @PostMapping("/workflow-routes/{id}/retire")
    public RouteView retire(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.queryForList("select campus_id from workflow_route where id = ?", UUID.class, id).stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, campusId);
            if (jdbc.update("update workflow_route set retired_at = now() where id = ? and retired_at is null", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_retired", "This rule is already retired.");
            }
            audit.write(jdbc, ctx, "workflow.route_retired", "workflow_route", id.toString(), "SUCCESS", null, Map.of());
            return rows(jdbc, "r.id = ?", id).get(0);
        });
    }

    private List<RouteView> rows(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("select r.id, r.from_chain_key, r.to_chain_key, r.min_amount_paise, r.requester_role_key, case when r.retired_at is null then 'ACTIVE' else 'RETIRED' end, r.created_at "
            + "from workflow_route r where " + where + " order by r.from_chain_key, r.min_amount_paise, r.requester_role_key nulls first limit 200",
            (rs, i) -> new RouteView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class)), args);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.WORKFLOW_DESIGN, Resource.ordinary("workflow", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
