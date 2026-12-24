package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.domain.documents.UploadRules;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.FileScanner;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import com.schoomano.platform.UploadedFile;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * B14 student support (M10). Confidential cases about a child. Only roles holding the student-support permissions
 * (principal and administrators) can see or change them; guardians, teachers and everyone outside the child's scope get
 * "not found". Opening a case's detail is itself written to the audit trail. Notes are permanent and a closed case is final.
 */
@RestController
@RequestMapping("/api/v1")
public class StudentSupportController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AttachmentStore files;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;

    private final FileScanner scanner;

    public StudentSupportController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes, FileScanner scanner, AttachmentStore files) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record CaseCreate(@NotNull @Pattern(regexp = "^(LEARNING|BEHAVIOUR|WELLBEING|ATTENDANCE|FAMILY|OTHER)$") String category,
                             @NotBlank @Size(min = 2, max = 120) String title, @Size(max = 4000) String firstNote,
                             LocalDate reviewOn) { }

    public record CaseSummary(UUID id, UUID studentId, String studentName, String category, String title, String status,
                              LocalDate reviewOn, boolean reviewDue, LocalDate openedOn) { }

    public record NoteView(UUID id, String body, String author, OffsetDateTime at) { }

    public record GoalView(UUID id, String goal, LocalDate targetOn, String status, String outcomeNote, boolean overdue, String by, OffsetDateTime at) { }

    public record GoalCreate(@NotBlank @Size(min = 5, max = 300) String goal, LocalDate targetOn) { }

    public record GoalEnd(@NotBlank @Pattern(regexp = "^(MET|DROPPED)$") String status, @Size(max = 500) String note) { }

    public record ReferralView(UUID id, String kind, UUID counsellorId, String target, String reason, String status, String outcomeNote,
                               String by, OffsetDateTime at, OffsetDateTime concludedAt, OffsetDateTime acceptedAt) { }

    public record ReferralDecline(@NotBlank @Size(min = 5, max = 500) String note) { }

    public record ReferralCreate(@NotNull @Pattern(regexp = "^(COUNSELLOR|EXTERNAL)$") String kind, UUID counsellorId,
                                 @Size(max = 120) String agency, @NotBlank @Size(min = 10, max = 1000) String reason) { }

    public record ReferralEnd(@NotBlank @Pattern(regexp = "^(COMPLETED|WITHDRAWN)$") String status, @Size(max = 500) String note) { }

    public record CounsellorView(UUID id, String name) { }

    public record ReferralQueueItem(UUID id, UUID caseId, UUID studentId, String studentName, String caseTitle, String kind, String target,
                                    String reason, String status, OffsetDateTime at) { }

    public record CaseFileView(UUID id, String fileName, String contentType, int sizeBytes, String by, OffsetDateTime at) { }

    public record CaseDetail(CaseSummary summary, String closedReason, List<NoteView> notes, List<GoalView> goals, List<ReferralView> referrals,
                             List<CaseFileView> files) { }

    public record NoteCreate(@NotBlank @Size(min = 2, max = 4000) String body) { }

    public record StatusChange(@NotNull @Pattern(regexp = "^(OPEN|MONITORING|CLOSED)$") String status,
                               @Size(max = 500) String reason, LocalDate reviewOn) { }

    public record ConcernCreate(@NotNull @Pattern(regexp = "^(LEARNING|BEHAVIOUR|WELLBEING|ATTENDANCE|FAMILY|OTHER)$") String category,
                                @NotBlank @Size(min = 10, max = 2000) String description) { }

    public record ConcernReceipt(UUID id, OffsetDateTime receivedAt, String message) { }

    public record ConcernView(UUID id, UUID studentId, String studentName, String category, String description, String raisedBy,
                              OffsetDateTime raisedAt, String status, UUID caseId, String handledNote) { }

    public record TakeConcern(@Size(min = 2, max = 120) String title, LocalDate reviewOn) { }

    public record DeclineConcern(@NotBlank @Size(min = 5, max = 500) String note) { }

    // ---- concerns raised by teachers ----------------------------------------------------------------------------

    /** Any teacher or office member raises a concern about a child. They get a receipt, and cannot read it back. */
    @PostMapping("/students/{studentId}/support-concerns")
    @ResponseStatus(HttpStatus.CREATED)
    public ConcernReceipt raise(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody ConcernCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_CONCERN_RAISE, Resource.ordinary("support_concern", null, path, studentId));
            Map<String, Object> row;
            try {
                row = jdbc.queryForMap("""
                    insert into support_concern (tenant_id, student_person_id, category, description, raised_by) values (?, ?, ?, ?, ?)
                    returning id, raised_at
                    """, ctx.tenant().value(), studentId, req.category(), req.description().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_concern", "A concern needs an enrolled student.");
            }
            UUID id = (UUID) row.get("id");
            audit.write(jdbc, ctx, "support_concern.raised", "support_concern", id.toString(), "SUCCESS", null,
                Map.of("studentId", studentId.toString(), "category", req.category()));
            return new ConcernReceipt(id, ((java.sql.Timestamp) row.get("raised_at")).toInstant().atOffset(java.time.ZoneOffset.UTC),
                "Your concern was passed to the school's support team.");
        });
    }

    /** Concerns waiting for the principal or office, oldest first, and handled ones after them. */
    @GetMapping("/academic-years/{yearId}/support-concerns")
    public List<ConcernView> concerns(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false) String status) {
        if (status != null && !status.matches("OPEN|TAKEN|DECLINED")) {
            throw ApiException.badRequest("invalid_status", "Status must be OPEN, TAKEN or DECLINED.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            ScopePath campus = access.campusPath(jdbc, ctx, year.campusId());
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_SUPPORT_READ, Resource.ordinary("support_case", null, campus, null));
            audit.write(jdbc, ctx, "support_concern.listed", "academic_year", yearId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(CONCERN_SQL + """
                 where exists (select 1 from student_enrollment e where e.student_person_id = c.student_person_id and e.academic_year_id = ?)
                   and (?::text is null or c.status = ?)
                 order by c.status <> 'OPEN', c.raised_at
                """, (rs, i) -> concern(rs), yearId, status, status);
        });
    }

    /** Opens a support case from the concern: the concern's words become the first note. */
    @PostMapping("/support-concerns/{id}/take")
    public CaseSummary take(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody TakeConcern req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ConcernView c = openConcern(jdbc, ctx, id);
            String title = req.title() != null && !req.title().isBlank() ? req.title().trim()
                : ("Concern raised by " + c.raisedBy()).substring(0, Math.min(120, ("Concern raised by " + c.raisedBy()).length()));
            UUID caseId = jdbc.queryForObject("""
                insert into student_support_case (tenant_id, student_person_id, category, title, review_on, opened_by)
                values (?, ?, ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), c.studentId(), c.category(), title, req.reviewOn(), ctx.actor().personId());
            addNote(jdbc, ctx, caseId, "Raised by " + c.raisedBy() + " on " + c.raisedAt().toLocalDate() + ": " + c.description());
            if (jdbc.update("""
                update support_concern set status = 'TAKEN', case_id = ?, handled_by = ?, handled_at = clock_timestamp() where id = ? and status = 'OPEN'
                """, caseId, ctx.actor().personId(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "concern_handled", "Someone has already dealt with this concern.");
            }
            audit.write(jdbc, ctx, "support_concern.taken", "support_concern", id.toString(), "SUCCESS", null, Map.of("caseId", caseId.toString()));
            return summary(jdbc, caseId);
        });
    }

    @PostMapping("/support-concerns/{id}/decline")
    public ConcernView decline(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody DeclineConcern req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            openConcern(jdbc, ctx, id);
            if (jdbc.update("""
                update support_concern set status = 'DECLINED', handled_by = ?, handled_at = clock_timestamp(), handled_note = ? where id = ? and status = 'OPEN'
                """, ctx.actor().personId(), req.note().trim(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "concern_handled", "Someone has already dealt with this concern.");
            }
            audit.write(jdbc, ctx, "support_concern.declined", "support_concern", id.toString(), "SUCCESS", req.note().trim(), Map.of());
            return jdbc.query(CONCERN_SQL + " where c.id = ?", (rs, i) -> concern(rs), id).get(0);
        });
    }

    private ConcernView openConcern(JdbcTemplate jdbc, RequestContext ctx, UUID id) {
        ConcernView c = jdbc.query(CONCERN_SQL + " where c.id = ?", (rs, i) -> concern(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
        requireStudent(jdbc, ctx, c.studentId(), true);
        if (!"OPEN".equals(c.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "concern_handled", "Someone has already dealt with this concern.");
        }
        return c;
    }

    private static final String CONCERN_SQL = """
        select c.id, c.student_person_id, trim(p.given_name || ' ' || coalesce(p.family_name, '')), c.category, c.description,
               trim(coalesce(r.given_name, '') || ' ' || coalesce(r.family_name, '')), c.raised_at, c.status, c.case_id, c.handled_note
          from support_concern c join person p on p.id = c.student_person_id left join person r on r.id = c.raised_by
        """;

    private static ConcernView concern(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ConcernView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5),
            rs.getString(6), rs.getObject(7, OffsetDateTime.class), rs.getString(8), rs.getObject(9, UUID.class), rs.getString(10));
    }

    @PostMapping("/students/{studentId}/support-cases")
    @ResponseStatus(HttpStatus.CREATED)
    public CaseSummary open(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody CaseCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudent(jdbc, ctx, studentId, true);
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into student_support_case (tenant_id, student_person_id, category, title, review_on, opened_by)
                    values (?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), studentId, req.category(), req.title().trim(), req.reviewOn(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_case", "A support case needs an enrolled student.");
            }
            if (req.firstNote() != null && req.firstNote().trim().length() >= 2) {
                addNote(jdbc, ctx, id, req.firstNote().trim());
            }
            audit.write(jdbc, ctx, "support_case.opened", "student_support_case", id.toString(), "SUCCESS", null,
                Map.of("studentId", studentId.toString(), "category", req.category()));
            return summary(jdbc, id);
        });
    }

    @GetMapping("/students/{studentId}/support-cases")
    public List<CaseSummary> forStudent(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudent(jdbc, ctx, studentId, false);
            audit.write(jdbc, ctx, "support_case.listed", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SUMMARY_SQL + " where c.student_person_id = ? order by c.status = 'CLOSED', c.opened_on desc",
                (rs, i) -> map(rs), studentId);
        });
    }

    /** Cases across a year's students, for the principal's overview: open and monitored first, review dates soonest first. */
    @GetMapping("/academic-years/{yearId}/support-cases")
    public List<CaseSummary> overview(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false) String status) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            ScopePath campus = access.campusPath(jdbc, ctx, year.campusId());
            Resource r = Resource.ordinary("support_case", null, campus, null);
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_SUPPORT_READ, r);
            audit.write(jdbc, ctx, "support_case.listed", "academic_year", yearId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SUMMARY_SQL + """
                 where exists (select 1 from student_enrollment e where e.student_person_id = c.student_person_id and e.academic_year_id = ?)
                   and (?::text is null or c.status = ?)
                 order by c.status = 'CLOSED', c.review_on nulls last, c.opened_on desc
                """, (rs, i) -> map(rs), yearId, status, status);
        });
    }

    @GetMapping("/support-cases/{id}")
    public CaseDetail detail(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), false);
            audit.write(jdbc, ctx, "support_case.viewed", "student_support_case", id.toString(), "SUCCESS", null,
                Map.of("studentId", s.studentId().toString()));
            return fullDetail(jdbc, id);
        });
    }

    @PostMapping("/support-cases/{id}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    public NoteView note(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody NoteCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), true);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "case_closed", "This case is closed and takes no more notes.");
            }
            UUID noteId = addNote(jdbc, ctx, id, req.body().trim());
            audit.write(jdbc, ctx, "support_case.note_added", "student_support_case", id.toString(), "SUCCESS", null, Map.of());
            return jdbc.query("""
                select n.id, n.body, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), n.created_at
                  from support_case_note n left join person p on p.id = n.author_person_id where n.id = ?
                """, (rs, i) -> new NoteView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, OffsetDateTime.class)), noteId).get(0);
        });
    }

    @PostMapping("/support-cases/{id}/status")
    public CaseSummary status(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody StatusChange req) {
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
        if ("CLOSED".equals(req.status()) && (reason == null || reason.length() < 5)) {
            throw ApiException.badRequest("reason_required", "Say why the case is being closed (at least 5 characters).");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), true);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "case_closed", "A closed case stays closed.");
            }
            boolean closing = "CLOSED".equals(req.status());
            jdbc.update("""
                update student_support_case set status = ?, review_on = ?, closed_reason = ?, closed_at = case when ? then now() end where id = ?
                """, req.status(), closing ? null : req.reviewOn() != null ? req.reviewOn() : s.reviewOn(), closing ? reason : null, closing, id);
            audit.write(jdbc, ctx, "support_case.status_changed", "student_support_case", id.toString(), "SUCCESS", reason,
                Map.of("from", s.status(), "to", req.status()));
            return summary(jdbc, id);
        });
    }

    /** Adds a goal to the child's plan. A goal is never edited; it ends once, as met or dropped. */
    @PostMapping("/support-cases/{id}/goals")
    @ResponseStatus(HttpStatus.CREATED)
    public CaseDetail addGoal(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody GoalCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), true);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "case_closed", "This case is closed and takes no more goals.");
            }
            try {
                jdbc.update("insert into support_plan_goal (tenant_id, case_id, goal, target_on, created_by) values (?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.goal().trim(), req.targetOn(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_goal", "The target date must be within the next two years, and a case has at most 10 open goals.");
            }
            audit.write(jdbc, ctx, "support_goal.added", "student_support_case", id.toString(), "SUCCESS", null, Map.of());
            return fullDetail(jdbc, id);
        });
    }

    @PostMapping("/support-goals/{goalId}/end")
    public CaseDetail endGoal(RequestContext ctx, @PathVariable UUID goalId, @Valid @RequestBody GoalEnd req) {
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        if ("DROPPED".equals(req.status()) && (note == null || note.length() < 5)) {
            throw ApiException.badRequest("note_required", "Say why the goal is being dropped (at least 5 characters).");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            List<UUID> found = jdbc.queryForList("select case_id from support_plan_goal where id = ?", UUID.class, goalId);
            if (found.isEmpty()) {
                throw ApiException.notFound();
            }
            UUID caseId = found.get(0);
            CaseSummary s = summary(jdbc, caseId);
            requireStudent(jdbc, ctx, s.studentId(), true);
            try {
                int n = jdbc.update("""
                    update support_plan_goal set status = ?, outcome_note = ?, concluded_by = ?, concluded_at = clock_timestamp()
                     where id = ? and status = 'OPEN'
                    """, req.status(), note, ctx.actor().personId(), goalId);
                if (n == 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "goal_ended", "This goal has already ended.");
                }
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "case_closed", "A closed case keeps its goals as they were.");
            }
            audit.write(jdbc, ctx, "support_goal.ended", "student_support_case", caseId.toString(), "SUCCESS", null, Map.of("status", req.status()));
            return fullDetail(jdbc, caseId);
        });
    }

    // ---- referrals from a case ----------------------------------------------------------------------------------

    /** Refers the child on, to a school counsellor or to an outside agency. A referral is kept as written and ends once. */
    @PostMapping("/support-cases/{id}/referrals")
    @ResponseStatus(HttpStatus.CREATED)
    public CaseDetail refer(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ReferralCreate req) {
        boolean counsellor = "COUNSELLOR".equals(req.kind());
        String agency = req.agency() == null || req.agency().isBlank() ? null : req.agency().trim();
        if (counsellor && (req.counsellorId() == null || agency != null)) {
            throw ApiException.badRequest("invalid_referral", "Pick the counsellor, and leave the agency empty.");
        }
        if (!counsellor && (agency == null || agency.length() < 2 || req.counsellorId() != null)) {
            throw ApiException.badRequest("invalid_referral", "Name the agency (at least 2 characters), and leave the counsellor empty.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), true);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "case_closed", "This case is closed and takes no more referrals.");
            }
            UUID referralId;
            try {
                referralId = jdbc.queryForObject("""
                    insert into support_case_referral (tenant_id, case_id, kind, counsellor_person_id, agency, reason, created_by)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), id, req.kind(), counsellor ? req.counsellorId() : null, agency, req.reason().trim(),
                    ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_referral",
                    "The person must currently be a school counsellor, and a case has at most 5 open referrals.");
            }
            audit.write(jdbc, ctx, "support_referral.raised", "student_support_case", id.toString(), "SUCCESS", null,
                Map.of("referralId", referralId.toString(), "kind", req.kind()));
            if (counsellor) {
                tell(jdbc, studentCampus(jdbc, s.studentId()), "A child has been referred to you",
                    "A support case has been referred to you. Open Student support to see it and to accept or decline it.", List.of(req.counsellorId()));
            }
            return fullDetail(jdbc, id);
        });
    }

    /** Ends a referral once: completed (an outcome note is optional) or withdrawn (say why). Still possible after the case closes. */
    @PostMapping("/support-referrals/{referralId}/end")
    public CaseDetail endReferral(RequestContext ctx, @PathVariable UUID referralId, @Valid @RequestBody ReferralEnd req) {
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        if ("WITHDRAWN".equals(req.status()) && (note == null || note.length() < 5)) {
            throw ApiException.badRequest("note_required", "Say why the referral is being withdrawn (at least 5 characters).");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            List<UUID> found = jdbc.queryForList("select case_id from support_case_referral where id = ?", UUID.class, referralId);
            if (found.isEmpty()) {
                throw ApiException.notFound();
            }
            UUID caseId = found.get(0);
            CaseSummary s = summary(jdbc, caseId);
            requireStudent(jdbc, ctx, s.studentId(), true);
            if (jdbc.update("""
                update support_case_referral set status = ?, outcome_note = ?, concluded_by = ?, concluded_at = clock_timestamp()
                 where id = ? and status in ('OPEN', 'ACCEPTED')
                """, req.status(), note, ctx.actor().personId(), referralId) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "referral_ended", "This referral has already ended.");
            }
            audit.write(jdbc, ctx, "support_referral.ended", "student_support_case", caseId.toString(), "SUCCESS", null,
                Map.of("referralId", referralId.toString(), "status", req.status()));
            return fullDetail(jdbc, caseId);
        });
    }

    /** The counsellor a referral names takes it on. It stays active until it is ended. The person who made it is told. */
    @PostMapping("/support-referrals/{referralId}/accept")
    public CaseDetail acceptReferral(RequestContext ctx, @PathVariable UUID referralId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> r = namedReferral(jdbc, ctx, referralId);
            if (jdbc.update("""
                update support_case_referral set status = 'ACCEPTED', accepted_by = ?, accepted_at = clock_timestamp()
                 where id = ? and status = 'OPEN'
                """, ctx.actor().personId(), referralId) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "referral_answered", "This referral has already been answered or ended.");
            }
            UUID caseId = (UUID) r.get("case_id");
            audit.write(jdbc, ctx, "support_referral.accepted", "student_support_case", caseId.toString(), "SUCCESS", null, Map.of("referralId", referralId.toString()));
            tell(jdbc, studentCampus(jdbc, summary(jdbc, caseId).studentId()), "A referral was accepted",
                "The counsellor has accepted a referral you made.", List.of((UUID) r.get("created_by")));
            return fullDetail(jdbc, caseId);
        });
    }

    /** The counsellor a referral names turns it down, saying why. Only before accepting. The person who made it is told. */
    @PostMapping("/support-referrals/{referralId}/decline")
    public CaseDetail declineReferral(RequestContext ctx, @PathVariable UUID referralId, @Valid @RequestBody ReferralDecline req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> r = namedReferral(jdbc, ctx, referralId);
            if (jdbc.update("""
                update support_case_referral set status = 'DECLINED', outcome_note = ?, concluded_by = ?, concluded_at = clock_timestamp()
                 where id = ? and status = 'OPEN'
                """, req.note().trim(), ctx.actor().personId(), referralId) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "referral_answered", "This referral has already been answered or ended.");
            }
            UUID caseId = (UUID) r.get("case_id");
            audit.write(jdbc, ctx, "support_referral.declined", "student_support_case", caseId.toString(), "SUCCESS", req.note().trim(), Map.of("referralId", referralId.toString()));
            tell(jdbc, studentCampus(jdbc, summary(jdbc, caseId).studentId()), "A referral was declined",
                "The counsellor has declined a referral you made. Open Student support to read why.", List.of((UUID) r.get("created_by")));
            return fullDetail(jdbc, caseId);
        });
    }

    /** The referral, if the person asking may work on its case and is the counsellor it names. */
    private Map<String, Object> namedReferral(JdbcTemplate jdbc, RequestContext ctx, UUID referralId) {
        List<Map<String, Object>> found = jdbc.queryForList(
            "select case_id, kind, counsellor_person_id, created_by from support_case_referral where id = ?", referralId);
        if (found.isEmpty()) {
            throw ApiException.notFound();
        }
        Map<String, Object> r = found.get(0);
        requireStudent(jdbc, ctx, summary(jdbc, (UUID) r.get("case_id")).studentId(), true);
        if (!ctx.actor().personId().equals(r.get("counsellor_person_id"))) {
            throw ApiException.forbidden("Only the counsellor this referral names can answer it.");
        }
        return r;
    }

    private static UUID studentCampus(JdbcTemplate jdbc, UUID studentId) {
        return jdbc.queryForList("select campus_id from student_enrollment where student_person_id = ? limit 1", UUID.class, studentId)
            .stream().findFirst().orElse(null);
    }

    /** A short staff notice. It never names the child. */
    private static void tell(JdbcTemplate jdbc, UUID campus, String title, String body, List<UUID> people) {
        if (campus == null || people.isEmpty()) {
            return;
        }
        String literal = "{" + String.join(",", people.stream().map(UUID::toString).toList()) + "}";
        jdbc.queryForObject("select notice_tell_staff('SUPPORT', ?, ?, ?, ?::uuid[], null)", Integer.class, campus, title, body, literal);
    }

    /** The school's counsellors for this campus, for the referral picker. */
    @GetMapping("/academic-years/{yearId}/counsellors")
    public List<CounsellorView> counsellors(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            ScopePath campus = access.campusPath(jdbc, ctx, year.campusId());
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_SUPPORT_READ, Resource.ordinary("support_case", null, campus, null));
            return jdbc.query("""
                select p.id, trim(p.given_name || ' ' || coalesce(p.family_name, ''))
                  from person p
                 where p.status = 'ACTIVE' and exists (
                         select 1 from role_grant g
                          where g.person_id = p.id and g.role_key = 'counsellor' and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now())
                            and (g.scope_level = 'GROUP' or (g.scope_level = 'CAMPUS' and g.scope_id = ?)))
                 order by 2, 1
                """, (rs, i) -> new CounsellorView(rs.getObject(1, UUID.class), rs.getString(2)), year.campusId());
        });
    }

    /** Referrals across a year's cases, open ones first. With mine=true, only those addressed to the person asking (the counsellor's queue). */
    @GetMapping("/academic-years/{yearId}/support-referrals")
    public List<ReferralQueueItem> referrals(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false) String status,
                                             @RequestParam(defaultValue = "false") boolean mine) {
        if (status != null && !status.matches("OPEN|ACCEPTED|COMPLETED|WITHDRAWN|DECLINED|ACTIVE")) {
            throw ApiException.badRequest("invalid_status", "Status must be OPEN, ACCEPTED, COMPLETED, WITHDRAWN, DECLINED or ACTIVE (not yet ended).");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            ScopePath campus = access.campusPath(jdbc, ctx, year.campusId());
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_SUPPORT_READ, Resource.ordinary("support_case", null, campus, null));
            audit.write(jdbc, ctx, "support_referral.listed", "academic_year", yearId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query("""
                select r.id, r.case_id, c.student_person_id, trim(sp.given_name || ' ' || coalesce(sp.family_name, '')), c.title, r.kind,
                       coalesce(trim(cp.given_name || ' ' || coalesce(cp.family_name, '')), r.agency), r.reason, r.status, r.created_at
                  from support_case_referral r
                  join student_support_case c on c.id = r.case_id
                  join person sp on sp.id = c.student_person_id
                  left join person cp on cp.id = r.counsellor_person_id
                 where exists (select 1 from student_enrollment e where e.student_person_id = c.student_person_id and e.academic_year_id = ?)
                   and (?::text is null or r.status = ? or (? = 'ACTIVE' and r.status in ('OPEN', 'ACCEPTED')))
                   and (?::boolean = false or r.counsellor_person_id = ?)
                 order by r.status <> 'OPEN', r.created_at, r.id
                """, (rs, i) -> new ReferralQueueItem(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                    rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                    rs.getObject(10, OffsetDateTime.class)), yearId, status, status, status, mine, ctx.actor().personId());
        });
    }

    // ---- files kept with a case ---------------------------------------------------------------------------------

    /** Keeps a report, letter or scan with the case. Permanent; checked and scanned before it is stored. */
    @PostMapping("/support-cases/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public CaseDetail attach(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), true);
            if ("CLOSED".equals(s.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "case_closed", "This case is closed and takes no more files.");
            }
            UUID fileId;
            AttachmentStore.Home stored = files.keep(jdbc, ctx, up.bytes());
            try {
                fileId = jdbc.queryForObject("""
                    insert into support_case_file (tenant_id, case_id, file_name, content_type, size_bytes, sha256, content, storage_key, uploaded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), id, up.fileName(), up.contentType(), up.bytes().length, up.sha256(), stored.content(), stored.key(),
                    ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                files.forget(ctx, stored);
                throw new ApiException(HttpStatus.CONFLICT, "too_many_files", "A case can have at most 10 files.");
            }
            audit.write(jdbc, ctx, "support_case.file_added", "student_support_case", id.toString(), "SUCCESS", null,
                Map.of("fileId", fileId.toString(), "contentType", up.contentType(), "bytes", up.bytes().length));
            return fullDetail(jdbc, id);
        });
    }

    /** Downloads a kept file. Always as an attachment, and every download is recorded. */
    @GetMapping("/support-cases/{id}/files/{fileId}")
    public ResponseEntity<byte[]> caseFile(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), false);
            List<Map<String, Object>> rows = jdbc.queryForList(
                "select file_name, content_type, content, storage_key, sha256 from support_case_file where id = ? and case_id = ?", fileId, id);
            if (rows.isEmpty()) {
                throw ApiException.notFound();
            }
            Map<String, Object> r = rows.get(0);
            audit.write(jdbc, ctx, "support_case.file_read", "student_support_case", id.toString(), "SUCCESS", null, Map.of("fileId", fileId.toString()));
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, UploadRules.contentDisposition((String) r.get("file_name")))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType((String) r.get("content_type")))
                .body(files.read(ctx, r));
        });
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private static final String SUMMARY_SQL = """
        select c.id, c.student_person_id, trim(p.given_name || ' ' || coalesce(p.family_name, '')), c.category, c.title, c.status,
               c.review_on, (c.status <> 'CLOSED' and c.review_on is not null and c.review_on <= current_date), c.opened_on
          from student_support_case c join person p on p.id = c.student_person_id
        """;

    private static CaseSummary map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new CaseSummary(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
            rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class), rs.getBoolean(8), rs.getObject(9, LocalDate.class));
    }

    private CaseSummary summary(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(SUMMARY_SQL + " where c.id = ?", (rs, i) -> map(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private CaseDetail fullDetail(JdbcTemplate jdbc, UUID id) {
        String reason = jdbc.queryForObject("select closed_reason from student_support_case where id = ?", String.class, id);
        List<NoteView> notes = jdbc.query("""
            select n.id, n.body, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), n.created_at
              from support_case_note n left join person p on p.id = n.author_person_id
             where n.case_id = ? order by n.created_at, n.id
            """, (rs, i) -> new NoteView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, OffsetDateTime.class)), id);
        List<GoalView> goals = jdbc.query("""
            select g.id, g.goal, g.target_on, g.status, g.outcome_note, (g.status = 'OPEN' and g.target_on is not null and g.target_on < current_date),
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), g.created_at
              from support_plan_goal g left join person p on p.id = g.created_by
             where g.case_id = ? order by g.created_at, g.id
            """, (rs, i) -> new GoalView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
                rs.getBoolean(6), rs.getString(7), rs.getObject(8, OffsetDateTime.class)), id);
        List<ReferralView> referrals = jdbc.query("""
            select r.id, r.kind, r.counsellor_person_id, coalesce(trim(cp.given_name || ' ' || coalesce(cp.family_name, '')), r.agency), r.reason, r.status,
                   r.outcome_note, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), r.created_at, r.concluded_at, r.accepted_at
              from support_case_referral r
              left join person cp on cp.id = r.counsellor_person_id
              left join person p on p.id = r.created_by
             where r.case_id = ? order by r.created_at, r.id
            """, (rs, i) -> new ReferralView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getObject(9, OffsetDateTime.class), rs.getObject(10, OffsetDateTime.class),
                rs.getObject(11, OffsetDateTime.class)), id);
        List<CaseFileView> files = jdbc.query("""
            select f.id, f.file_name, f.content_type, f.size_bytes, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), f.uploaded_at
              from support_case_file f left join person p on p.id = f.uploaded_by
             where f.case_id = ? order by f.uploaded_at, f.id
            """, (rs, i) -> new CaseFileView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                rs.getObject(6, OffsetDateTime.class)), id);
        return new CaseDetail(summary(jdbc, id), reason, notes, goals, referrals, files);
    }

    private UUID addNote(JdbcTemplate jdbc, RequestContext ctx, UUID caseId, String body) {
        return jdbc.queryForObject("""
            insert into support_case_note (tenant_id, case_id, body, author_person_id) values (?, ?, ?, ?) returning id
            """, UUID.class, ctx.tenant().value(), caseId, body, ctx.actor().personId());
    }

    // ---- messages for guardians ---------------------------------------------------------------------------------

    public record ShareCreate(@NotBlank @Size(min = 5, max = 1000) String summary) { }

    public record ShareView(UUID id, UUID caseId, String summary, String by, OffsetDateTime at, boolean withdrawn) { }

    private static final String SHARE_SQL = """
        select s.id, s.case_id, s.summary, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.shared_at, s.withdrawn_at is not null
          from support_share s left join person p on p.tenant_id = s.tenant_id and p.id = s.shared_by
        """;

    private static ShareView shareRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ShareView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
            rs.getObject(5, OffsetDateTime.class), rs.getBoolean(6));
    }

    /** Writes a short message for the child's guardians. The case, its notes and files are never shown to them. */
    @PostMapping("/support-cases/{id}/shares")
    @ResponseStatus(HttpStatus.CREATED)
    public ShareView share(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ShareCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), true);
            UUID sid = jdbc.queryForObject("insert into support_share (tenant_id, case_id, student_person_id, summary, shared_by) values (?, ?, ?, ?, ?) returning id",
                UUID.class, ctx.tenant().value(), id, s.studentId(), req.summary().trim(), ctx.actor().personId());
            audit.write(jdbc, ctx, "support_case.shared", "student_support_case", id.toString(), "SUCCESS", null, Map.of("shareId", sid.toString()));
            return jdbc.query(SHARE_SQL + " where s.id = ?", (rs, i) -> shareRow(rs), sid).get(0);
        });
    }

    @GetMapping("/support-cases/{id}/shares")
    public List<ShareView> shares(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            CaseSummary s = summary(jdbc, id);
            requireStudent(jdbc, ctx, s.studentId(), false);
            return jdbc.query(SHARE_SQL + " where s.case_id = ? order by s.shared_at", (rs, i) -> shareRow(rs), id);
        });
    }

    @PostMapping("/support-shares/{id}/withdraw")
    public ShareView withdrawShare(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID student = jdbc.query("select student_person_id from support_share where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            requireStudent(jdbc, ctx, student, true);
            if (jdbc.update("update support_share set withdrawn_by = ?, withdrawn_at = now() where id = ? and withdrawn_at is null", ctx.actor().personId(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_withdrawn", "This message is already withdrawn.");
            }
            audit.write(jdbc, ctx, "support_case.share_withdrawn", "support_share", id.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SHARE_SQL + " where s.id = ?", (rs, i) -> shareRow(rs), id).get(0);
        });
    }

    /** What the school has chosen to tell this child's guardians. Guardians who may see the child's school record can read it. */
    @GetMapping("/students/{studentId}/support-messages")
    public List<ShareView> messages(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_ACADEMIC, Resource.ordinary("support_message", null, path, studentId));
            return jdbc.query(SHARE_SQL + " where s.student_person_id = ? and s.withdrawn_at is null order by s.shared_at desc", (rs, i) -> shareRow(rs), studentId);
        });
    }

    private void requireStudent(JdbcTemplate jdbc, RequestContext ctx, UUID studentId, boolean write) {
        ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
        Resource r = Resource.ordinary("support_case", null, path, studentId);
        authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_SUPPORT_READ, r);
        if (write) {
            authz.requireOrForbidden(jdbc, ctx, Permission.STUDENT_SUPPORT_WRITE, r);
        }
    }
}
