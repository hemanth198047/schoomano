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
 * M26 triggers: "when a compliance item is overdue, or an invoice is overdue by N days, open an approval request on this
 * chain". The requests are opened by a background job on behalf of the person who set the trigger up. Triggers are never
 * edited, only retired. Designing chains is the permission needed to set them.
 */
@RestController
@RequestMapping("/api/v1")
public class WorkflowTriggerController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public WorkflowTriggerController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record TriggerCreate(@NotBlank @Pattern(regexp = "COMPLIANCE_OVERDUE|INVOICE_OVERDUE") String event,
                                @NotBlank @Pattern(regexp = "^[a-z][a-z0-9-]{2,40}$") String chainKey, @Min(0) @Max(365) Integer afterDays) { }

    public record TriggerView(UUID id, String event, String chainKey, int afterDays, String status, OffsetDateTime createdAt) { }

    @PostMapping("/campuses/{campusId}/workflow-triggers")
    @ResponseStatus(HttpStatus.CREATED)
    public TriggerView create(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody TriggerCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, campusId);
            try {
                UUID id = jdbc.queryForObject("""
                    insert into workflow_trigger (tenant_id, campus_id, event, chain_key, after_days, created_by) values (?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, req.event(), req.chainKey(), req.afterDays() == null ? 0 : req.afterDays(), ctx.actor().personId());
                audit.write(jdbc, ctx, "workflow.trigger_added", "workflow_trigger", id.toString(), "SUCCESS", null, Map.of("event", req.event()));
                return rows(jdbc, "t.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("workflow_trigger_one_active")) {
                    throw new ApiException(HttpStatus.CONFLICT, "duplicate_trigger", "This campus already has that trigger for that chain.");
                }
                if (m.contains("at most 5")) {
                    throw new ApiException(HttpStatus.CONFLICT, "too_many_triggers", "A campus can have at most 5 triggers. Retire one first.");
                }
                if (m.contains("chain must exist")) {
                    throw ApiException.badRequest("unknown_chain", "Choose a chain of this campus.");
                }
                throw e;
            }
        });
    }

    @GetMapping("/campuses/{campusId}/workflow-triggers")
    public List<TriggerView> list(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, campusId);
            return rows(jdbc, "t.campus_id = ? and t.retired_at is null", campusId);
        });
    }

    @PostMapping("/workflow-triggers/{id}/retire")
    public TriggerView retire(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.queryForList("select campus_id from workflow_trigger where id = ?", UUID.class, id).stream().findFirst().orElseThrow(ApiException::notFound);
            require(jdbc, ctx, campusId);
            if (jdbc.update("update workflow_trigger set retired_at = now() where id = ? and retired_at is null", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_retired", "This trigger is already retired.");
            }
            audit.write(jdbc, ctx, "workflow.trigger_retired", "workflow_trigger", id.toString(), "SUCCESS", null, Map.of());
            return rows(jdbc, "t.id = ?", id).get(0);
        });
    }

    private List<TriggerView> rows(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("select t.id, t.event, t.chain_key, t.after_days, case when t.retired_at is null then 'ACTIVE' else 'RETIRED' end, t.created_at "
            + "from workflow_trigger t where " + where + " order by t.created_at limit 50",
            (rs, i) -> new TriggerView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getObject(6, OffsetDateTime.class)), args);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.WORKFLOW_DESIGN, Resource.ordinary("workflow", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
