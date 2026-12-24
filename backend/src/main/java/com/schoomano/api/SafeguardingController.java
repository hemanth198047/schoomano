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
import com.schoomano.platform.UploadedFile;
import com.schoomano.platform.FileScanner;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B15 safeguarding (M11). Any member of staff can raise a concern about a child and gets back only a receipt: raising
 * does not let them read it afterwards. Reading, triaging and acting needs the restricted safeguarding permission, which
 * the access policy gives to the designated safeguarding lead of the campus (not to the principal or group admin by
 * default). Handling follows fixed steps, overdue triage is flagged, and every read is audited.
 */
@RestController
@RequestMapping("/api/v1")
public class SafeguardingController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;
    private final AttachmentStore files;
    private final FileScanner scanner;

    public SafeguardingController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes, AttachmentStore files, FileScanner scanner) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record ReportCreate(@NotNull @Pattern(regexp = "^(PHYSICAL|EMOTIONAL|NEGLECT|ONLINE|BULLYING|OTHER|SEXUAL|SELF_HARM_RISK|SUBSTANCE|DISCRIMINATION|MISSING_CHILD|HOME_CONCERN)$") String category,
                               @NotNull @Pattern(regexp = "^(LOW|MEDIUM|HIGH|IMMEDIATE)$") String severity,
                               @NotBlank @Size(min = 10, max = 4000) String description, LocalDate occurredOn) { }

    public record Receipt(UUID id, OffsetDateTime receivedAt, String message) { }

    public record ReportSummary(UUID id, UUID studentId, String studentName, String category, String severity, String status,
                                OffsetDateTime reportedAt, OffsetDateTime triageDueAt, boolean triageOverdue) { }

    public record ActionView(String from, String to, String note, String by, OffsetDateTime at) { }

    public record ReferralView(UUID id, String agency, LocalDate referredOn, String reference, String note, String by, OffsetDateTime at) { }

    public record TeamMember(UUID personId, String name, String addedBy, OffsetDateTime addedAt) { }

    public record TeamAdd(@NotNull UUID personId) { }

    public record GuardianDecision(String decision, String reason, LocalDate reviewOn, String by, OffsetDateTime at, boolean reviewOverdue) { }

    public record DecisionCreate(@NotNull @Pattern(regexp = "^(INFORMED|WITHHELD)$") String decision, @Size(max = 1000) String reason, LocalDate reviewOn) { }

    public record ReportDetail(ReportSummary summary, String description, LocalDate occurredOn, String reportedBy, List<ActionView> actions,
                               List<ReferralView> referrals, List<TeamMember> team, List<GuardianDecision> guardianDecisions) { }

    public record ReferralCreate(@NotNull @Pattern(regexp = "^(POLICE|CHILD_WELFARE_COMMITTEE|CHILDLINE|HEALTH_SERVICE|SOCIAL_WORKER|OTHER)$") String agency,
                                 @NotNull LocalDate referredOn, @Size(min = 2, max = 120) String reference, @Size(max = 2000) String note) { }

    public record ActionRequest(@Pattern(regexp = "^(TRIAGED|UNDER_REVIEW|ESCALATED|CLOSED)$") String toStatus,
                                @Size(max = 4000) String note) { }

    @PostMapping("/students/{studentId}/safeguarding-reports")
    @ResponseStatus(HttpStatus.CREATED)
    public Receipt raise(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody ReportCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.SAFEGUARDING_REPORT, Resource.ordinary("safeguarding_report", null, path, studentId));
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into safeguarding_report (tenant_id, student_person_id, category, severity, description, occurred_on, reported_by)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), studentId, req.category(), req.severity(), req.description().trim(),
                    req.occurredOn(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_report", "A report needs an enrolled student and a date that is not in the future.");
            }
            audit.write(jdbc, ctx, "safeguarding.reported", "safeguarding_report", id.toString(), "SUCCESS", null,
                Map.of("severity", req.severity(), "category", req.category()));
            OffsetDateTime at = jdbc.queryForObject("select reported_at from safeguarding_report where id = ?", OffsetDateTime.class, id);
            return new Receipt(id, at, "Your report has been passed to the safeguarding lead. You do not need to do anything else.");
        });
    }

    @GetMapping("/academic-years/{yearId}/safeguarding-reports")
    public List<ReportSummary> list(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false) String status) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            ScopePath campus = access.campusPath(jdbc, ctx, year.campusId());
            authz.requireOrNotFound(jdbc, ctx, Permission.SAFEGUARDING_CASE_READ, restricted(null, campus, null, Set.of()));
            audit.write(jdbc, ctx, "safeguarding.listed", "academic_year", yearId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SUMMARY_SQL + """
                 where exists (select 1 from student_enrollment e where e.student_person_id = r.student_person_id and e.academic_year_id = ?)
                   and (?::text is null or r.status = ?)
                 order by r.status = 'CLOSED', case r.severity when 'IMMEDIATE' then 0 when 'HIGH' then 1 when 'MEDIUM' then 2 else 3 end, r.reported_at
                """, (rs, i) -> map(rs), yearId, status, status);
        });
    }

    @GetMapping("/safeguarding-reports/{id}")
    public ReportDetail detail(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ReportSummary s = authorised(jdbc, ctx, id);
            audit.write(jdbc, ctx, "safeguarding.viewed", "safeguarding_report", id.toString(), "SUCCESS", null,
                Map.of("studentId", s.studentId().toString()));
            return detailBody(jdbc, id);
        });
    }

    @PostMapping("/safeguarding-reports/{id}/actions")
    public ReportDetail act(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ActionRequest req) {
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        if (req.toStatus() == null && note == null) {
            throw ApiException.badRequest("empty_action", "Record a note, a move to the next step, or both.");
        }
        if (("ESCALATED".equals(req.toStatus()) || "CLOSED".equals(req.toStatus())) && (note == null || note.length() < 5)) {
            throw ApiException.badRequest("note_required", "Escalating or closing needs a written note (at least 5 characters).");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ReportSummary s = authorised(jdbc, ctx, id);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "report_closed", "A closed report takes no more actions.");
            }
            if ("CLOSED".equals(req.toStatus()) && ("HIGH".equals(s.severity()) || "IMMEDIATE".equals(s.severity()))
                && jdbc.queryForObject("select count(*) from safeguarding_guardian_decision where report_id = ?", Integer.class, id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "guardian_decision_needed",
                    "Record whether the guardians were told, or why not, before closing a high or immediate concern.");
            }
            // The action is written before the move: once a report is closed the database refuses further actions.
            jdbc.update("""
                insert into safeguarding_action (tenant_id, report_id, from_status, to_status, note, actor_person_id) values (?, ?, ?, ?, ?, ?)
                """, ctx.tenant().value(), id, s.status(), req.toStatus(), note, ctx.actor().personId());
            if (req.toStatus() != null) {
                try {
                    jdbc.update("update safeguarding_report set status = ? where id = ?", req.toStatus(), id);
                } catch (DataIntegrityViolationException e) {
                    throw new ApiException(HttpStatus.CONFLICT, "invalid_move", "A report cannot move from " + s.status() + " to " + req.toStatus() + ".");
                }
            }
            audit.write(jdbc, ctx, "safeguarding.acted", "safeguarding_report", id.toString(), "SUCCESS", null,
                Map.of("from", s.status(), "to", req.toStatus() == null ? s.status() : req.toStatus()));
            return detailBody(jdbc, id);
        });
    }

    /** The lead records that the guardians were told, or that telling them is held back (reason and a date to look again are required). */
    @PostMapping("/safeguarding-reports/{id}/guardian-decisions")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportDetail decideGuardians(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody DecisionCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ReportSummary s = requireLead(jdbc, ctx, id);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "report_closed", "A closed report takes no more decisions.");
            }
            String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
            if ("WITHHELD".equals(req.decision()) && (reason == null || reason.length() < 10 || req.reviewOn() == null)) {
                throw ApiException.badRequest("reason_needed", "Holding this back needs a reason (at least 10 characters) and a date to look at it again.");
            }
            try {
                jdbc.update("insert into safeguarding_guardian_decision (tenant_id, report_id, decision, reason, review_on, decided_by) values (?, ?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.decision(), reason, "WITHHELD".equals(req.decision()) ? req.reviewOn() : null, ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_decision", "The date to look again must be within the next 90 days, and only a held-back decision has one.");
            }
            audit.write(jdbc, ctx, "safeguarding.guardian_decision", "safeguarding_report", id.toString(), "SUCCESS", null, Map.of("decision", req.decision()));
            return detailBody(jdbc, id);
        });
    }

    /** Records that the school told an outside agency about this report. Permanent; not possible once the report is closed. */
    @PostMapping("/safeguarding-reports/{id}/referrals")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportDetail refer(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ReferralCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ReportSummary s = authorised(jdbc, ctx, id);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "report_closed", "A closed report takes no more referrals.");
            }
            try {
                jdbc.update("""
                    insert into safeguarding_referral (tenant_id, report_id, agency, referred_on, reference, note, recorded_by) values (?, ?, ?, ?, ?, ?, ?)
                    """, ctx.tenant().value(), id, req.agency(), req.referredOn(),
                    req.reference() == null || req.reference().isBlank() ? null : req.reference().trim(),
                    req.note() == null || req.note().isBlank() ? null : req.note().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_referral", "The date cannot be in the future or before the report was raised.");
            }
            audit.write(jdbc, ctx, "safeguarding.referred", "safeguarding_report", id.toString(), "SUCCESS", null, Map.of("agency", req.agency()));
            return detailBody(jdbc, id);
        });
    }

    /** Reports the caller has been named to; the only list a case-team member (who holds no role over safeguarding) can see. */
    @GetMapping("/safeguarding-reports/assigned")
    public List<ReportSummary> assigned(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            audit.write(jdbc, ctx, "safeguarding.assigned_listed", "person", ctx.actor().personId().toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SUMMARY_SQL + """
                 where r.status <> 'CLOSED' and exists (select 1 from safeguarding_case_team t
                        where t.report_id = r.id and t.person_id = ? and t.removed_at is null)
                 order by r.reported_at
                """, (rs, i) -> map(rs), ctx.actor().personId());
        });
    }

    /** Staff who could be named: anyone with a current role, not already on the team, and not a pupil. Only for the lead. */
    @GetMapping("/safeguarding-reports/{id}/team/candidates")
    public List<Map<String, Object>> candidates(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireLead(jdbc, ctx, id);
            return jdbc.queryForList("""
                select p.id as "personId", trim(p.given_name || ' ' || coalesce(p.family_name, '')) as name
                  from person p
                 where exists (select 1 from role_grant g where g.person_id = p.id and (g.valid_to is null or g.valid_to > now()))
                   and not exists (select 1 from student_enrollment e where e.student_person_id = p.id)
                   and not exists (select 1 from safeguarding_case_team t where t.report_id = ? and t.person_id = p.id and t.removed_at is null)
                 order by name limit 100
                """, id);
        });
    }

    /** Names one member of staff to the case team. Only the designated lead (by role) may; a break-glass holder or team member may not. */
    @PostMapping("/safeguarding-reports/{id}/team")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportDetail addToTeam(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody TeamAdd req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ReportSummary s = requireLead(jdbc, ctx, id);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "report_closed", "A closed report takes no case team.");
            }
            try {
                jdbc.update("insert into safeguarding_case_team (tenant_id, report_id, person_id, added_by) values (?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.personId(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "cannot_add", "That person is already on the team or is not a member of staff.");
            }
            UUID campus = jdbc.queryForObject(
                "select e.campus_id from student_enrollment e where e.student_person_id = ? order by e.created_at desc limit 1", UUID.class, s.studentId());
            jdbc.queryForObject("select notice_tell_staff('SECURITY', ?, ?, ?, ?::uuid[], null)", Integer.class, campus,
                "You have been added to a safeguarding case team",
                "Open Safeguarding and look under reports assigned to you. Keep what you read confidential.",
                "{" + req.personId() + "}");
            audit.write(jdbc, ctx, "safeguarding.team_added", "safeguarding_report", id.toString(), "SUCCESS", null, Map.of("personId", req.personId().toString()));
            return detailBody(jdbc, id);
        });
    }

    @DeleteMapping("/safeguarding-reports/{id}/team/{personId}")
    public ReportDetail removeFromTeam(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID personId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireLead(jdbc, ctx, id);
            int n = jdbc.update("update safeguarding_case_team set removed_by = ?, removed_at = clock_timestamp() where report_id = ? and person_id = ? and removed_at is null",
                ctx.actor().personId(), id, personId);
            if (n == 0) {
                throw ApiException.notFound();
            }
            audit.write(jdbc, ctx, "safeguarding.team_removed", "safeguarding_report", id.toString(), "SUCCESS", null, Map.of("personId", personId.toString()));
            return detailBody(jdbc, id);
        });
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private ReportDetail detailBody(JdbcTemplate jdbc, UUID id) {
        ReportSummary s = jdbc.query(SUMMARY_SQL + " where r.id = ?", (rs, i) -> map(rs), id).get(0);
        Map<String, Object> row = jdbc.queryForMap("""
            select r.description, r.occurred_on, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')) as reporter
              from safeguarding_report r left join person p on p.id = r.reported_by where r.id = ?
            """, id);
        List<ActionView> actions = jdbc.query("""
            select a.from_status, a.to_status, a.note, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), a.at
              from safeguarding_action a left join person p on p.id = a.actor_person_id
             where a.report_id = ? order by a.at, a.id
            """, (rs, i) -> new ActionView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, OffsetDateTime.class)), id);
        List<ReferralView> referrals = jdbc.query("""
            select f.id, f.agency, f.referred_on, f.reference, f.note, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), f.recorded_at
              from safeguarding_referral f left join person p on p.id = f.recorded_by
             where f.report_id = ? order by f.referred_on, f.recorded_at
            """, (rs, i) -> new ReferralView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getObject(7, OffsetDateTime.class)), id);
        return new ReportDetail(s, (String) row.get("description"), toLocalDate(row.get("occurred_on")), (String) row.get("reporter"), actions, referrals, team(jdbc, id), guardianDecisions(jdbc, id));
    }

    private List<GuardianDecision> guardianDecisions(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("""
            select d.decision, d.reason, d.review_on, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), d.decided_at,
                   d.decision = 'WITHHELD' and d.review_on <= current_date
                   and d.id = (select x.id from safeguarding_guardian_decision x where x.report_id = d.report_id order by x.decided_at desc limit 1)
              from safeguarding_guardian_decision d left join person p on p.id = d.decided_by
             where d.report_id = ? order by d.decided_at, d.id
            """, (rs, i) -> new GuardianDecision(rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getString(4),
                rs.getObject(5, OffsetDateTime.class), rs.getBoolean(6)), id);
    }

    private List<TeamMember> team(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("""
            select t.person_id, trim(p.given_name || ' ' || coalesce(p.family_name, '')),
                   trim(coalesce(a.given_name, '') || ' ' || coalesce(a.family_name, '')), t.added_at
              from safeguarding_case_team t join person p on p.id = t.person_id left join person a on a.id = t.added_by
             where t.report_id = ? and t.removed_at is null order by t.added_at
            """, (rs, i) -> new TeamMember(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, OffsetDateTime.class)), id);
    }

    /** The lead acts by role only: being on the case team or holding emergency access opens a report but does not let you pick the team. */
    private ReportSummary requireLead(JdbcTemplate jdbc, RequestContext ctx, UUID id) {
        ReportSummary s = jdbc.query(SUMMARY_SQL + " where r.id = ?", (rs, i) -> map(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
        ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), s.studentId()).orElseThrow(ApiException::notFound);
        var d = authz.check(jdbc, ctx, Permission.SAFEGUARDING_CASE_READ, restricted(id, path, s.studentId(), Set.of()));
        if (!d.allowed() || d.basis() != com.schoomano.domain.access.AccessDecision.Basis.ROLE) {
            throw ApiException.notFound();
        }
        return s;
    }

    private static LocalDate toLocalDate(Object o) {
        return o == null ? null : ((java.sql.Date) o).toLocalDate();
    }

    private static final String SUMMARY_SQL = """
        select r.id, r.student_person_id, trim(p.given_name || ' ' || coalesce(p.family_name, '')), r.category, r.severity, r.status,
               r.reported_at,
               r.reported_at + case r.severity when 'IMMEDIATE' then interval '1 hour' when 'HIGH' then interval '4 hours' else interval '24 hours' end,
               (r.status = 'REPORTED' and now() > r.reported_at +
                   case r.severity when 'IMMEDIATE' then interval '1 hour' when 'HIGH' then interval '4 hours' else interval '24 hours' end)
          from safeguarding_report r join person p on p.id = r.student_person_id
        """;

    private static ReportSummary map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ReportSummary(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5),
            rs.getString(6), rs.getObject(7, OffsetDateTime.class), rs.getObject(8, OffsetDateTime.class), rs.getBoolean(9));
    }

    /** Loads the report only if the caller may read restricted safeguarding records for that child. */
    // ---- files kept with a report (the same people who may read the report, no one else) -------------------------

    @PostMapping("/safeguarding-reports/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addFile(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ReportSummary s = authorised(jdbc, ctx, id);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "report_closed", "A closed report takes no more files.");
            }
            files.add(jdbc, ctx, "SAFEGUARDING_REPORT", id, up);
            return files.list(jdbc, "SAFEGUARDING_REPORT", id);
        });
    }

    @GetMapping("/safeguarding-reports/{id}/files")
    public List<AttachmentStore.FileView> fileList(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authorised(jdbc, ctx, id);
            return files.list(jdbc, "SAFEGUARDING_REPORT", id);
        });
    }

    @GetMapping("/safeguarding-reports/{id}/files/{fileId}")
    public ResponseEntity<byte[]> file(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authorised(jdbc, ctx, id);
            return files.download(jdbc, ctx, "SAFEGUARDING_REPORT", id, fileId);
        });
    }

    private ReportSummary authorised(JdbcTemplate jdbc, RequestContext ctx, UUID id) {
        ReportSummary s = jdbc.query(SUMMARY_SQL + " where r.id = ?", (rs, i) -> map(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
        ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), s.studentId()).orElseThrow(ApiException::notFound);
        Set<UUID> team = Set.copyOf(jdbc.queryForList(
            "select person_id from safeguarding_case_team where report_id = ? and removed_at is null", UUID.class, id));
        authz.requireOrNotFound(jdbc, ctx, Permission.SAFEGUARDING_CASE_READ, restricted(id, path, s.studentId(), team));
        return s;
    }

    private static Resource restricted(UUID id, ScopePath path, UUID studentId, Set<UUID> team) {
        return new Resource("safeguarding_case", id, path, Sensitivity.SAFEGUARDING, studentId, team);
    }
}
