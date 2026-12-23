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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** M26: a person who holds an approval role hands it to a colleague of the campus for a while. */
@RestController
@RequestMapping("/api/v1")
public class WorkflowDelegationController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public WorkflowDelegationController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record DelegationCreate(@NotNull UUID delegateId, @NotBlank @Pattern(regexp = "^[a-z][a-z0-9_]{2,40}$") String roleKey,
                                   @NotNull OffsetDateTime endsAt, @Size(max = 300) String reason) { }

    public record DelegationView(UUID id, String roleKey, String delegator, String delegate, boolean mineToEnd, boolean forMe,
                                 OffsetDateTime startsAt, OffsetDateTime endsAt, String reason, boolean active) { }

    @PostMapping("/campuses/{campusId}/workflow-delegations")
    @ResponseStatus(HttpStatus.CREATED)
    public DelegationView create(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody DelegationCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.WORKFLOW_DECIDE, Resource.ordinary("workflow", null, access.campusPath(jdbc, ctx, campusId), null));
            if (jdbc.queryForObject("select count(*) from staff_profile where person_id = ? and campus_id = ? and status = 'ACTIVE'", Long.class, req.delegateId(), campusId) == 0) {
                throw ApiException.badRequest("unknown_delegate", "Choose a member of this campus's staff.");
            }
            if (!req.endsAt().isAfter(OffsetDateTime.now())) {
                throw ApiException.badRequest("ends_in_past", "The delegation must end in the future.");
            }
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into workflow_delegation (tenant_id, campus_id, delegator_id, delegate_id, role_key, ends_at, reason)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, ctx.actor().personId(), req.delegateId(), req.roleKey(), req.endsAt(),
                    req.reason() == null || req.reason().isBlank() ? null : req.reason().trim());
            } catch (DataIntegrityViolationException e) {
                String why = String.valueOf(e.getMostSpecificCause().getMessage());
                if (why.contains("only someone who holds the role")) {
                    throw ApiException.badRequest("role_not_held", "You can only hand over a role you hold at this campus.");
                }
                throw ApiException.badRequest("invalid_delegation", "A delegation lasts up to 60 days and goes to someone else.");
            }
            audit.write(jdbc, ctx, "workflow.delegation_created", "workflow_delegation", id.toString(), "SUCCESS", null,
                Map.of("role", req.roleKey(), "delegate", req.delegateId().toString()));
            return view(ctx, campusId, id, jdbc);
        });
    }

    /** Delegations still running or coming that involve me, as the one handing over or the one standing in. */
    @GetMapping("/campuses/{campusId}/workflow-delegations")
    public List<DelegationView> mine(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID me = ctx.actor().personId();
            return jdbc.queryForList("""
                select id from workflow_delegation where campus_id = ? and (delegator_id = ? or delegate_id = ?)
                   and revoked_at is null and ends_at > clock_timestamp() order by ends_at limit 50
                """, UUID.class, campusId, me, me).stream().map(id -> view(ctx, campusId, id, jdbc)).toList();
        });
    }

    @PostMapping("/workflow-delegations/{id}/end")
    public DelegationView end(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> d = jdbc.queryForList("select campus_id, delegator_id, revoked_at from workflow_delegation where id = ?", id).stream().findFirst()
                .orElseThrow(ApiException::notFound);
            if (!ctx.actor().personId().equals(d.get("delegator_id"))) {
                throw ApiException.notFound();
            }
            if (d.get("revoked_at") != null) {
                throw new ApiException(HttpStatus.CONFLICT, "already_ended", "This delegation has already ended.");
            }
            jdbc.update("update workflow_delegation set revoked_at = clock_timestamp() where id = ?", id);
            audit.write(jdbc, ctx, "workflow.delegation_ended", "workflow_delegation", id.toString(), "SUCCESS", null, Map.of());
            return view(ctx, (UUID) d.get("campus_id"), id, jdbc);
        });
    }

    private DelegationView view(RequestContext ctx, UUID campusId, UUID id, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        UUID me = ctx.actor().personId();
        return jdbc.query("""
            select d.id, d.role_key, trim(coalesce(a.given_name, '') || ' ' || coalesce(a.family_name, '')),
                   trim(coalesce(b.given_name, '') || ' ' || coalesce(b.family_name, '')), d.delegator_id, d.delegate_id, d.starts_at, d.ends_at, d.reason,
                   d.revoked_at is null and d.starts_at <= clock_timestamp() and d.ends_at > clock_timestamp()
              from workflow_delegation d join person a on a.tenant_id = d.tenant_id and a.id = d.delegator_id
                   join person b on b.tenant_id = d.tenant_id and b.id = d.delegate_id
             where d.id = ? and d.campus_id = ?
            """, (rs, i) -> new DelegationView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                me.equals(rs.getObject(5, UUID.class)), me.equals(rs.getObject(6, UUID.class)), rs.getObject(7, OffsetDateTime.class),
                rs.getObject(8, OffsetDateTime.class), rs.getString(9), rs.getBoolean(10)), id, campusId).stream().findFirst().orElseThrow(ApiException::notFound);
    }
}
