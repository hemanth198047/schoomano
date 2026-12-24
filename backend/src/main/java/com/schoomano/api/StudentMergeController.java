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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * M03 duplicate students. When a child has been entered twice, the office merges the duplicate into the record to keep. The
 * duplicate is marked MERGED and points to the kept record; its attendance, marks and fees stay on it as history; its current
 * enrollments are withdrawn; each of its guardian links is copied to the kept record (or simply ended when that guardian is
 * already linked there) and ended on the duplicate. A merge is never undone. Both records must be in a campus the caller manages.
 */
@RestController
@RequestMapping("/api/v1")
public class StudentMergeController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final ScopeDirectory scopes;

    public StudentMergeController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, ScopeDirectory scopes) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.scopes = scopes;
    }

    public record MergeRequest(@NotNull UUID keepId, @NotBlank @Size(min = 5, max = 300) String reason) { }

    public record MergeView(UUID duplicateId, UUID keptId, String reason, int linksMoved, int linksEnded, OffsetDateTime mergedAt) { }

    @PostMapping("/students/{duplicateId}/merge")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CREATED)
    public MergeView merge(RequestContext ctx, @PathVariable UUID duplicateId, @Valid @RequestBody MergeRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            if (duplicateId.equals(req.keepId())) {
                throw ApiException.badRequest("same_student", "Choose a different record to keep.");
            }
            require(jdbc, ctx, duplicateId);
            require(jdbc, ctx, req.keepId());
            status(jdbc, duplicateId, "ACTIVE", "already_merged", "This record has already been merged.");
            status(jdbc, req.keepId(), "ACTIVE", "keep_not_active", "The record to keep must be an active student.");

            List<Map<String, Object>> links = jdbc.queryForList("""
                select id, guardian_person_id, relationship_type, can_view_attendance, can_view_academic, can_pay_fees, can_give_consent,
                       can_receive_notices, can_pickup, status, valid_from, valid_to
                  from guardian_relationship where student_person_id = ? and status <> 'ENDED'
                """, duplicateId);
            int moved = 0;
            int ended = 0;
            for (Map<String, Object> l : links) {
                UUID guardian = (UUID) l.get("guardian_person_id");
                boolean alreadyThere = jdbc.queryForObject("select count(*) from guardian_relationship where student_person_id = ? and guardian_person_id = ? and status <> 'ENDED'",
                    Integer.class, req.keepId(), guardian) > 0;
                if (!alreadyThere) {
                    jdbc.update("""
                        insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type, can_view_attendance, can_view_academic,
                               can_pay_fees, can_give_consent, can_receive_notices, can_pickup, status, valid_from, valid_to, provenance)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                        """, ctx.tenant().value(), guardian, req.keepId(), l.get("relationship_type"), l.get("can_view_attendance"), l.get("can_view_academic"),
                        l.get("can_pay_fees"), l.get("can_give_consent"), l.get("can_receive_notices"), l.get("can_pickup"), l.get("status"),
                        l.get("valid_from"), l.get("valid_to"), "{\"movedFromMergedStudent\":\"" + duplicateId + "\"}");
                    moved++;
                } else {
                    ended++;
                }
                jdbc.update("update guardian_relationship set status = 'ENDED', ended_at = now(), valid_to = coalesce(valid_to, now()), updated_at = now(), updated_by = ? where id = ?",
                    ctx.actor().personId(), l.get("id"));
            }
            jdbc.update("update student_enrollment set status = 'WITHDRAWN' where student_person_id = ? and status = 'ENROLLED'", duplicateId);
            jdbc.update("update person set status = 'MERGED', merged_into = ?, updated_at = now(), updated_by = ? where id = ?", req.keepId(), ctx.actor().personId(), duplicateId);
            jdbc.update("""
                insert into student_merge (tenant_id, duplicate_id, kept_id, reason, links_moved, links_ended, merged_by) values (?, ?, ?, ?, ?, ?, ?)
                """, ctx.tenant().value(), duplicateId, req.keepId(), req.reason().trim(), moved, ended, ctx.actor().personId());
            audit.write(jdbc, ctx, "student.merged", "student", duplicateId.toString(), "SUCCESS", req.reason().trim(),
                Map.of("keptId", req.keepId().toString(), "linksMoved", String.valueOf(moved), "linksEnded", String.valueOf(ended)));
            return view(jdbc, duplicateId);
        });
    }

    /** Where a merged record went, if it was merged. */
    @GetMapping("/students/{studentId}/merge")
    public MergeView read(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_BASIC, Resource.ordinary("student", studentId, path, studentId));
            List<MergeView> found = jdbc.query("select duplicate_id, kept_id, reason, links_moved, links_ended, merged_at from student_merge where duplicate_id = ?",
                (rs, i) -> new MergeView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4), rs.getInt(5),
                    rs.getObject(6, OffsetDateTime.class)), studentId);
            return found.stream().findFirst().orElseThrow(ApiException::notFound);
        });
    }

    private MergeView view(JdbcTemplate jdbc, UUID duplicateId) {
        return jdbc.query("select duplicate_id, kept_id, reason, links_moved, links_ended, merged_at from student_merge where duplicate_id = ?",
            (rs, i) -> new MergeView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4), rs.getInt(5),
                rs.getObject(6, OffsetDateTime.class)), duplicateId).get(0);
    }

    private void status(JdbcTemplate jdbc, UUID studentId, String expected, String code, String detail) {
        String s = jdbc.queryForObject("select status from person where id = ?", String.class, studentId);
        if (!expected.equals(s)) {
            throw new ApiException(HttpStatus.CONFLICT, code, detail);
        }
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, UUID studentId) {
        if (jdbc.queryForObject("select count(*) from student_enrollment where student_person_id = ?", Integer.class, studentId) == 0) {
            throw ApiException.notFound();
        }
        ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
        authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_BASIC, Resource.ordinary("student", studentId, path, null));
        authz.requireOrForbidden(jdbc, ctx, Permission.STUDENT_WRITE, Resource.ordinary("student", studentId, path, null));
        authz.requireOrForbidden(jdbc, ctx, Permission.PERSON_MANAGE, Resource.ordinary("guardian", null, path, null));
    }
}
