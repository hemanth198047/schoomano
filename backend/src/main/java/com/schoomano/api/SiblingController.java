package com.schoomano.api;

import com.schoomano.domain.access.AccessDecision;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * M03 brothers and sisters. Children are siblings when they share a household, or an active guardian; the office can put a child
 * in a sibling's household (starting one if there is none) or take the child out of their household.
 */
@RestController
@RequestMapping("/api/v1")
public class SiblingController {

    private final TenantTx tenantTx;
    private final ScopeDirectory scopes;
    private final Authorizer authz;
    private final AuditWriter audit;

    public SiblingController(TenantTx tenantTx, ScopeDirectory scopes, Authorizer authz, AuditWriter audit) {
        this.tenantTx = tenantTx;
        this.scopes = scopes;
        this.authz = authz;
        this.audit = audit;
    }

    public record LinkRequest(@NotNull UUID siblingId) { }

    public record SiblingView(UUID id, String schoolRef, String displayName, String status, String placement, boolean sameHousehold, boolean sharedGuardian,
                              List<String> guardians) { }

    public record Siblings(List<String> households, List<SiblingView> siblings) { }

    @GetMapping("/students/{studentId}/siblings")
    public Siblings siblings(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = path(jdbc, ctx, studentId);
            AccessDecision basic = authz.check(jdbc, ctx, Permission.STUDENT_READ_BASIC, Resource.ordinary("student", studentId, path, studentId));
            if (!basic.allowed() || basic.basis() != AccessDecision.Basis.ROLE) {
                throw ApiException.notFound();
            }
            List<String> households = jdbc.queryForList("""
                select h.name from household h join household_member m on m.household_id = h.id where m.person_id = ? order by h.name
                """, String.class, studentId);
            List<SiblingView> list = jdbc.query("""
                select p.id, p.school_ref, trim(p.given_name || ' ' || coalesce(p.family_name, '')), p.status,
                       (select y.label || ', ' || coalesce(g.name || ' ' || s.code, 'not in a class')
                          from student_enrollment e join academic_year y on y.id = e.academic_year_id
                          left join class_section s on s.id = e.class_section_id left join grade_level g on g.id = s.grade_level_id
                         where e.student_person_id = p.id order by y.starts_on desc limit 1),
                       exists (select 1 from household_member a join household_member b on b.household_id = a.household_id
                                where a.person_id = ? and b.person_id = p.id),
                       exists (select 1 from guardian_relationship a join guardian_relationship b on b.guardian_person_id = a.guardian_person_id
                                where a.student_person_id = ? and b.student_person_id = p.id and a.status <> 'ENDED' and b.status <> 'ENDED'),
                       array(select trim(gp.given_name || ' ' || coalesce(gp.family_name, '')) from guardian_relationship r join person gp on gp.id = r.guardian_person_id
                              where r.student_person_id = p.id and r.status <> 'ENDED' order by 1)
                  from person p
                 where p.id <> ? and p.status = 'ACTIVE' and (
                       exists (select 1 from household_member a join household_member b on b.household_id = a.household_id
                                where a.person_id = ? and b.person_id = p.id and b.member_role = 'STUDENT')
                    or exists (select 1 from guardian_relationship a join guardian_relationship b on b.guardian_person_id = a.guardian_person_id
                                where a.student_person_id = ? and b.student_person_id = p.id and a.status <> 'ENDED' and b.status <> 'ENDED'))
                 order by 3, p.id
                """, (rs, i) -> new SiblingView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                    rs.getBoolean(6), rs.getBoolean(7), List.of((String[]) rs.getArray(8).getArray())),
                studentId, studentId, studentId, studentId, studentId);
            return new Siblings(households, list);
        });
    }

    /** Puts the child in the household of a sibling, starting one named after the sibling when there is none. */
    @PostMapping("/students/{studentId}/household")
    @ResponseStatus(HttpStatus.CREATED)
    public Siblings join(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody LinkRequest req) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            requireWrite(jdbc, ctx, studentId);
            requireWrite(jdbc, ctx, req.siblingId());
            if (studentId.equals(req.siblingId())) {
                throw ApiException.badRequest("same_child", "Choose a different child.");
            }
            if (!isStudent(jdbc, req.siblingId())) {
                throw ApiException.badRequest("not_a_student", "That person is not a student.");
            }
            if (jdbc.queryForObject("""
                select count(*) from household_member a join household_member b on b.household_id = a.household_id where a.person_id = ? and b.person_id = ?
                """, Integer.class, studentId, req.siblingId()) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_together", "These children already share a household.");
            }
            if (jdbc.queryForObject("select count(*) from household_member where person_id = ? and member_role = 'STUDENT'", Integer.class, studentId) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_in_household", "This child is already in another household. Take them out of it first.");
            }
            List<UUID> existing = jdbc.queryForList(
                "select household_id from household_member where person_id = ? and member_role = 'STUDENT' order by household_id limit 1", UUID.class, req.siblingId());
            UUID household;
            if (existing.isEmpty()) {
                String family = jdbc.queryForObject("select coalesce(family_name, given_name) from person where id = ?", String.class, req.siblingId());
                household = jdbc.queryForObject("insert into household (tenant_id, name) values (?, ?) returning id", UUID.class, ctx.tenant().value(), family + " household");
                jdbc.update("insert into household_member (tenant_id, household_id, person_id, member_role) values (?, ?, ?, 'STUDENT')",
                    ctx.tenant().value(), household, req.siblingId());
            } else {
                household = existing.get(0);
            }
            jdbc.update("insert into household_member (tenant_id, household_id, person_id, member_role) values (?, ?, ?, 'STUDENT')",
                ctx.tenant().value(), household, studentId);
            audit.write(jdbc, ctx, "student.household_joined", "student", studentId.toString(), "SUCCESS", null,
                Map.of("siblingId", req.siblingId().toString(), "householdId", household.toString()));
            return null;
        });
        return siblings(ctx, studentId);
    }

    @PostMapping("/students/{studentId}/household/leave")
    public Siblings leave(RequestContext ctx, @PathVariable UUID studentId) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            requireWrite(jdbc, ctx, studentId);
            if (jdbc.update("delete from household_member where person_id = ? and member_role = 'STUDENT'", studentId) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "not_in_household", "This child is not in a household.");
            }
            audit.write(jdbc, ctx, "student.household_left", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return null;
        });
        return siblings(ctx, studentId);
    }

    private boolean isStudent(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("""
            select (select count(*) from student_enrollment where student_person_id = ?) + (select count(*) from guardian_relationship where student_person_id = ?)
            """, Integer.class, id, id) > 0;
    }

    private ScopePath path(JdbcTemplate jdbc, RequestContext ctx, UUID studentId) {
        if (jdbc.queryForList("select id from person where id = ?", UUID.class, studentId).isEmpty()) {
            throw ApiException.notFound();
        }
        return scopes.studentPath(jdbc, ctx.tenant(), studentId).orElse(ScopePath.group(ctx.tenant()));
    }

    private void requireWrite(JdbcTemplate jdbc, RequestContext ctx, UUID studentId) {
        ScopePath path = path(jdbc, ctx, studentId);
        authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_BASIC, Resource.ordinary("student", studentId, path, null));
        authz.requireOrForbidden(jdbc, ctx, Permission.STUDENT_WRITE, Resource.ordinary("student", studentId, path, null));
    }
}
