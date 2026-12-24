package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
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
import org.springframework.web.bind.annotation.RestController;

/** M18: a guardian gives or declines consent for their child to join an activity that asks for it; staff see the answers. */
@RestController
@RequestMapping("/api/v1")
public class ActivityConsentController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final ScopeDirectory scopes;
    private final AcademicAccess access;

    public ActivityConsentController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, ScopeDirectory scopes, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.scopes = scopes;
        this.access = access;
    }

    public record ConsentCreate(@NotNull UUID studentId, @NotNull @Pattern(regexp = "GIVEN|DECLINED") String decision, @Size(max = 300) String note) { }

    public record ConsentView(UUID activityId, UUID studentId, String decision, boolean replacedEarlier) { }

    public record ChildOffer(UUID activityId, String name, String kind, long feePaise, String decision, boolean member) { }

    public record Answer(UUID studentId, String name, String decision, String note, OffsetDateTime decidedAt, boolean member) { }

    @PostMapping("/activities/{id}/consent")
    public ConsentView consent(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ConsentCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), req.studentId()).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.CONSENT_GIVE, Resource.ordinary("activity", id, path, req.studentId()));
            if (jdbc.queryForObject("""
                select count(*) from activity a join student_enrollment e on e.tenant_id = a.tenant_id and e.academic_year_id = a.academic_year_id
                 where a.id = ? and e.student_person_id = ?
                """, Long.class, id, req.studentId()) == 0) {
                throw ApiException.notFound();
            }
            boolean earlier = jdbc.queryForObject("select count(*) from activity_consent where activity_id = ? and student_person_id = ?", Long.class, id, req.studentId()) > 0;
            try {
                jdbc.update("insert into activity_consent (tenant_id, activity_id, student_person_id, guardian_person_id, decision, note) values (?, ?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.studentId(), ctx.actor().personId(), req.decision(),
                    req.note() == null || req.note().isBlank() ? null : req.note().trim());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                throw new ApiException(HttpStatus.CONFLICT, m.contains("closed") ? "activity_closed" : "no_consent_needed",
                    m.contains("closed") ? "This activity is closed." : "This activity does not ask for consent.");
            }
            audit.write(jdbc, ctx, "activity.consent_" + req.decision().toLowerCase(), "activity", id.toString(), "SUCCESS", null, Map.of("studentId", req.studentId().toString()));
            return new ConsentView(id, req.studentId(), req.decision(), earlier);
        });
    }

    /** Open activities in the child's year that ask for consent, with the latest answer for this child. */
    @GetMapping("/students/{studentId}/activity-consents")
    public List<ChildOffer> forChild(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("activity", studentId, path, studentId));
            return jdbc.query("""
                select a.id, a.name, a.kind, a.fee_paise,
                       coalesce((select c.decision from activity_consent c where c.activity_id = a.id and c.student_person_id = e.student_person_id
                                  order by c.decided_at desc, c.id desc limit 1), 'NONE'),
                       exists (select 1 from activity_member m where m.activity_id = a.id and m.student_person_id = e.student_person_id and m.status = 'ACTIVE')
                  from activity a join student_enrollment e on e.tenant_id = a.tenant_id and e.academic_year_id = a.academic_year_id and e.campus_id = a.campus_id
                 where e.student_person_id = ? and a.requires_consent and a.status = 'OPEN' order by a.name
                """, (rs, i) -> new ChildOffer(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getBoolean(6)), studentId);
        });
    }

    /** For staff: every child with an answer, the latest answer, and whether they are in. */
    @GetMapping("/activities/{id}/consents")
    public List<Answer> answers(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.queryForList("select campus_id from activity where id = ?", UUID.class, id).stream().findFirst().orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_MANAGE, Resource.ordinary("activity", id, access.campusPath(jdbc, ctx, campusId), null));
            return jdbc.query("""
                select s.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), c.decision, c.note, c.decided_at,
                       exists (select 1 from activity_member m where m.activity_id = ? and m.student_person_id = s.student_person_id and m.status = 'ACTIVE')
                  from (select distinct student_person_id from activity_consent where activity_id = ?) s
                  join lateral (select * from activity_consent x where x.activity_id = ? and x.student_person_id = s.student_person_id
                                 order by x.decided_at desc, x.id desc limit 1) c on true
                  join person p on p.id = s.student_person_id order by 2
                """, (rs, i) -> new Answer(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, OffsetDateTime.class), rs.getBoolean(6)), id, id, id);
        });
    }
}
