package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.access.Sensitivity;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/** Health forms that guardians send for their own child, reviewed by the school nurse (B147). */
@RestController
@RequestMapping("/api/v1")
public class HealthFormController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;

    public HealthFormController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record FormCreate(@Pattern(regexp = "^(A\\+|A-|B\\+|B-|AB\\+|AB-|O\\+|O-)$") String bloodGroup,
                             @Size(max = 2000) String allergies, @Size(max = 2000) String conditions, @Size(max = 2000) String medicines) { }

    public record Decline(@NotBlank @Size(min = 5, max = 300) String reason) { }

    public record FormView(UUID id, UUID studentId, String studentName, String bloodGroup, String allergies, String conditions,
                           String medicines, String status, OffsetDateTime submittedAt, String submittedBy, String reviewedBy,
                           OffsetDateTime reviewedAt, String reviewNote) { }

    private static final String SQL = """
        select f.id, f.student_person_id, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')) as student,
               f.blood_group, f.allergies, f.conditions, f.medicines, f.status, f.submitted_at,
               trim(coalesce(g.given_name, '') || ' ' || coalesce(g.family_name, '')) as sender,
               trim(coalesce(r.given_name, '') || ' ' || coalesce(r.family_name, '')) as reviewer, f.reviewed_at, f.review_note
          from health_form f
          join person s on s.tenant_id = f.tenant_id and s.id = f.student_person_id
          join person g on g.tenant_id = f.tenant_id and g.id = f.submitted_by
          left join person r on r.tenant_id = f.tenant_id and r.id = f.reviewed_by
        """;

    private static FormView row(java.sql.ResultSet rs) throws java.sql.SQLException {
        String reviewer = rs.getString("reviewer");
        return new FormView(rs.getObject("id", UUID.class), rs.getObject("student_person_id", UUID.class), rs.getString("student"),
            rs.getString("blood_group"), rs.getString("allergies"), rs.getString("conditions"), rs.getString("medicines"),
            rs.getString("status"), rs.getObject("submitted_at", OffsetDateTime.class), rs.getString("sender"),
            reviewer == null || reviewer.isBlank() ? null : reviewer, rs.getObject("reviewed_at", OffsetDateTime.class), rs.getString("review_note"));
    }

    @PostMapping("/students/{studentId}/health-forms")
    @ResponseStatus(HttpStatus.CREATED)
    public FormView send(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody FormCreate req) {
        if (blank(req.bloodGroup()) && blank(req.allergies()) && blank(req.conditions()) && blank(req.medicines())) {
            throw ApiException.badRequest("empty_form", "Fill in at least one detail.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.CONSENT_GIVE, Resource.ordinary("health_form", null, path, studentId));
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into health_form (tenant_id, student_person_id, submitted_by, blood_group, allergies, conditions, medicines)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), studentId, ctx.actor().personId(), clean(req.bloodGroup()), clean(req.allergies()),
                    clean(req.conditions()), clean(req.medicines()));
            } catch (DataIntegrityViolationException e) {
                String why = String.valueOf(e.getMostSpecificCause().getMessage());
                throw new ApiException(HttpStatus.CONFLICT, "form_rejected", why.contains("health_form_one_waiting")
                    ? "A form for this child is already waiting for the nurse."
                    : "Only a guardian of an enrolled child can send a health form.");
            }
            audit.write(jdbc, ctx, "health.form_sent", "health_form", id.toString(), "SUCCESS", null, Map.of("studentId", studentId.toString()));
            return jdbc.query(SQL + " where f.id = ?", (rs, i) -> row(rs), id).get(0);
        });
    }

    @GetMapping("/students/{studentId}/health-forms")
    public List<FormView> forChild(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            boolean nurse = authz.check(jdbc, ctx, Permission.HEALTH_RECORD_READ,
                new Resource("health_record", studentId, path, Sensitivity.HEALTH, studentId, Set.of())).allowed();
            if (!nurse) {
                authz.requireOrNotFound(jdbc, ctx, Permission.CONSENT_GIVE, Resource.ordinary("health_form", null, path, studentId));
            }
            return jdbc.query(SQL + " where f.student_person_id = ? order by f.submitted_at desc limit 20", (rs, i) -> row(rs), studentId);
        });
    }

    @GetMapping("/academic-years/{yearId}/health-forms")
    public List<FormView> waiting(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            ScopePath campus = access.campusPath(jdbc, ctx, year.campusId());
            authz.requireOrNotFound(jdbc, ctx, Permission.HEALTH_RECORD_READ, new Resource("health_record", null, campus, Sensitivity.HEALTH, null, Set.of()));
            audit.write(jdbc, ctx, "health.forms_listed", "academic_year", yearId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SQL + """
                 where f.status = 'PENDING'
                   and exists (select 1 from student_enrollment e where e.student_person_id = f.student_person_id and e.academic_year_id = ?)
                 order by f.submitted_at
                """, (rs, i) -> row(rs), yearId);
        });
    }

    @PostMapping("/health-forms/{id}/accept")
    public FormView accept(RequestContext ctx, @PathVariable UUID id) {
        return review(ctx, id, "ACCEPTED", null);
    }

    @PostMapping("/health-forms/{id}/decline")
    public FormView decline(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody Decline req) {
        return review(ctx, id, "DECLINED", req.reason().trim());
    }

    private FormView review(RequestContext ctx, UUID id, String status, String note) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID student = jdbc.query("select student_person_id from health_form where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), student).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.HEALTH_RECORD_READ, new Resource("health_record", student, path, Sensitivity.HEALTH, student, Set.of()));
            try {
                jdbc.update("update health_form set status = ?, reviewed_by = ?, review_note = ? where id = ?", status, ctx.actor().personId(), note, id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "already_reviewed", "This form has already been reviewed.");
            }
            audit.write(jdbc, ctx, status.equals("ACCEPTED") ? "health.form_accepted" : "health.form_declined", "health_form", id.toString(),
                "SUCCESS", note, Map.of("studentId", student.toString()));
            return jdbc.query(SQL + " where f.id = ?", (rs, i) -> row(rs), id).get(0);
        });
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String clean(String s) {
        return blank(s) ? null : s.trim();
    }
}
