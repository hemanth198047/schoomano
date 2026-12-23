package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** M07: links, videos, books and worksheets that go with a curriculum unit. Added by teachers, taken down, never edited. */
@RestController
@RequestMapping("/api/v1")
public class UnitResourceController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public UnitResourceController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record ResourceCreate(@NotBlank @Pattern(regexp = "LINK|VIDEO|BOOK|WORKSHEET|OTHER") String kind,
                                 @NotBlank @Size(min = 3, max = 160) String title, @Size(max = 500) String url, @Size(max = 500) String note) { }

    public record ResourceView(UUID id, String kind, String title, String url, String note, String addedBy, OffsetDateTime addedAt, boolean mine) { }

    private static final String SQL = """
        select r.id, r.kind, r.title, r.url, r.note, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), r.added_at, r.added_by
          from curriculum_resource r join person p on p.tenant_id = r.tenant_id and p.id = r.added_by
        """;

    @GetMapping("/curriculum-units/{unitId}/resources")
    public List<ResourceView> list(RequestContext ctx, @PathVariable UUID unitId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, unitGrade(jdbc, unitId), Permission.LEARNING_READ, false);
            return jdbc.query(SQL + " where r.unit_id = ? and r.removed_at is null order by r.added_at",
                (rs, i) -> row(ctx, rs), unitId);
        });
    }

    @PostMapping("/curriculum-units/{unitId}/resources")
    @ResponseStatus(HttpStatus.CREATED)
    public ResourceView add(RequestContext ctx, @PathVariable UUID unitId, @Valid @RequestBody ResourceCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, unitGrade(jdbc, unitId), Permission.LEARNING_WRITE, true);
            String url = req.url() == null || req.url().isBlank() ? null : req.url().trim();
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into curriculum_resource (tenant_id, unit_id, kind, title, url, note, added_by) values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), unitId, req.kind(), req.title().trim(), url,
                    req.note() == null || req.note().isBlank() ? null : req.note().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("at most 30")) {
                    throw new ApiException(HttpStatus.CONFLICT, "too_many_resources", "A unit keeps at most 30 resources. Take one down first.");
                }
                throw ApiException.badRequest("invalid_resource", "A link or video needs an address starting with https://.");
            }
            audit.write(jdbc, ctx, "curriculum.resource_added", "curriculum_unit", unitId.toString(), "SUCCESS", null, Map.of("kind", req.kind()));
            return jdbc.query(SQL + " where r.id = ?", (rs, i) -> row(ctx, rs), id).get(0);
        });
    }

    /** The person who added it, or a curriculum manager of the grade, takes it down. */
    @DeleteMapping("/curriculum-unit-resources/{id}")
    public ResourceView remove(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> r = jdbc.queryForList("select unit_id, added_by, removed_at from curriculum_resource where id = ?", id).stream().findFirst()
                .orElseThrow(ApiException::notFound);
            UUID grade = unitGrade(jdbc, (UUID) r.get("unit_id"));
            requireGrade(jdbc, ctx, grade, Permission.LEARNING_READ, false);
            boolean mine = ctx.actor().personId().equals(r.get("added_by"));
            if (!mine) {
                requireGrade(jdbc, ctx, grade, Permission.CURRICULUM_MANAGE, true);
            }
            if (r.get("removed_at") != null) {
                throw new ApiException(HttpStatus.CONFLICT, "already_removed", "This resource has already been taken down.");
            }
            jdbc.update("update curriculum_resource set removed_by = ?, removed_at = clock_timestamp() where id = ?", ctx.actor().personId(), id);
            audit.write(jdbc, ctx, "curriculum.resource_removed", "curriculum_unit", r.get("unit_id").toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SQL + " where r.id = ?", (rs, i) -> row(ctx, rs), id).get(0);
        });
    }

    private ResourceView row(RequestContext ctx, java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ResourceView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
            rs.getObject(7, OffsetDateTime.class), ctx.actor().personId().equals(rs.getObject(8, UUID.class)));
    }

    private UUID unitGrade(JdbcTemplate jdbc, UUID unitId) {
        return jdbc.queryForList("select grade_level_id from curriculum_unit where id = ?", UUID.class, unitId).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void requireGrade(JdbcTemplate jdbc, RequestContext ctx, UUID gradeId, Permission permission, boolean write) {
        UUID campusId = jdbc.queryForList("select p.campus_id from grade_level g join programme p on p.id = g.programme_id where g.id = ?",
            UUID.class, gradeId).stream().findFirst().orElseThrow(ApiException::notFound);
        ScopePath path = access.campusPath(jdbc, ctx, campusId);
        Resource r = Resource.ordinary("curriculum", gradeId, path, null);
        authz.requireOrNotFound(jdbc, ctx, Permission.LEARNING_READ, r);
        if (write) {
            authz.requireOrForbidden(jdbc, ctx, permission, r);
        }
    }
}
