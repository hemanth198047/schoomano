package com.schoomano.api;

import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.http.ResponseEntity;
import com.schoomano.platform.UploadedFile;
import com.schoomano.platform.FileScanner;
import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.people.IndianMobile;
import com.schoomano.domain.tenancy.ScopePath;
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
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B12 admissions (M02). An enquiry becomes an application, an offer, an acceptance and finally an enrolment, one
 * stage at a time. Ending an application needs a reason, an offer checks the seats left (an administrator may
 * override with a reason), and enrolling creates the child, the guardian and the class placement in one step.
 * Every move is kept in a permanent history.
 */
@RestController
@RequestMapping("/api/v1")
public class AdmissionController {

    private static final Set<String> STAGES = Set.of("APPLIED", "OFFERED", "ACCEPTED", "DECLINED", "WITHDRAWN", "REJECTED");
    private static final Set<String> NEEDS_REASON = Set.of("DECLINED", "WITHDRAWN", "REJECTED");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final AttachmentStore files;
    private final FileScanner scanner;

    public AdmissionController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, AttachmentStore files, FileScanner scanner) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record CreateRequest(@NotNull UUID gradeLevelId,
                                @NotBlank @Size(max = 80) String childGivenName, @Size(max = 80) String childFamilyName,
                                LocalDate dateOfBirth,
                                @NotBlank @Size(max = 80) String guardianGivenName, @Size(max = 80) String guardianFamilyName,
                                @NotBlank String guardianMobile, @Size(max = 200) String guardianEmail,
                                @NotNull @Pattern(regexp = "^(WALK_IN|PHONE|WEBSITE|REFERRAL|OTHER)$") String source,
                                @Size(max = 1000) String notes) { }

    public record Application(UUID id, UUID yearId, UUID gradeLevelId, String gradeName, String programmeCode,
                              String childName, LocalDate dateOfBirth, String guardianName, String guardianMobile,
                              String guardianEmail, String source, String notes, String status, UUID studentId,
                              OffsetDateTime createdAt, String priority, String priorityNote, OffsetDateTime waitlistedAt) { }

    public record Seats(UUID gradeLevelId, String gradeName, String programmeCode, Integer capacity, int enrolled, int held) { }

    public record Listing(List<Application> items, List<Seats> seats) { }

    public record EventView(String from, String to, String reason, String by, OffsetDateTime at) { }

    public record Detail(Application application, List<EventView> history) { }

    public record TransitionRequest(@NotBlank String to, @Size(max = 500) String reason, boolean overrideSeats) { }

    public record EnrolRequest(@NotNull UUID sectionId) { }

    public record Enrolled(UUID applicationId, UUID studentId, String schoolRef) { }

    // ---- create and read ------------------------------------------------------------------------------------

    @PostMapping("/academic-years/{yearId}/admissions")
    @ResponseStatus(HttpStatus.CREATED)
    public Application create(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody CreateRequest req) {
        String mobile = IndianMobile.normalise(req.guardianMobile()).orElseThrow(() -> ApiException.badRequest("invalid_mobile",
            "Enter a 10-digit Indian mobile number, for example 98450 12345."));
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()), null);
            boolean gradeOk = !jdbc.queryForList("""
                select g.id from grade_level g join programme p on p.id = g.programme_id where g.id = ? and p.campus_id = ?
                """, UUID.class, req.gradeLevelId(), year.campusId()).isEmpty();
            if (!gradeOk) {
                throw ApiException.badRequest("invalid_grade", "That grade is not offered on this campus.");
            }
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into admission_application (tenant_id, campus_id, academic_year_id, grade_level_id, child_given_name,
                        child_family_name, date_of_birth, guardian_given_name, guardian_family_name, guardian_mobile_e164,
                        guardian_email, source, notes, created_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), year.campusId(), yearId, req.gradeLevelId(), req.childGivenName().trim(),
                    blank(req.childFamilyName()), req.dateOfBirth(), req.guardianGivenName().trim(), blank(req.guardianFamilyName()),
                    mobile, blank(req.guardianEmail()), req.source(), blank(req.notes()), ctx.actor().personId());
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "already_open",
                    "This child already has an open application for this year with that guardian mobile.");
            }
            event(jdbc, ctx, id, null, "ENQUIRY", null);
            audit.write(jdbc, ctx, "admission.created", "admission_application", id.toString(), "SUCCESS", null,
                Map.of("yearId", yearId.toString(), "source", req.source()));
            return load(jdbc, id);
        });
    }

    @GetMapping("/academic-years/{yearId}/admissions")
    public Listing list(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false) String status) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireRead(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()), null);
            List<Application> items = jdbc.query(SELECT + " where a.academic_year_id = ? and (?::text is null or a.status = ?) order by a.created_at desc",
                (rs, i) -> map(rs), yearId, status, status);
            List<Seats> seats = jdbc.query("""
                select g.id, g.name, p.code, case when bool_or(s.capacity is null) then null else sum(s.capacity)::int end,
                       (select count(*) from student_enrollment e join class_section cs on cs.id = e.class_section_id
                         where cs.grade_level_id = g.id and cs.academic_year_id = ? and e.status = 'ENROLLED'),
                       (select count(*) from admission_application a where a.grade_level_id = g.id and a.academic_year_id = ?
                           and a.status in ('OFFERED','ACCEPTED'))
                  from grade_level g
                  join programme p on p.id = g.programme_id and p.campus_id = ?
                  left join class_section s on s.grade_level_id = g.id and s.academic_year_id = ?
                 group by g.id, g.name, g.ordinal, p.code
                having count(s.id) > 0
                 order by p.code, g.ordinal
                """, (rs, i) -> new Seats(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), (Integer) rs.getObject(4),
                    rs.getInt(5), rs.getInt(6)), yearId, yearId, year.campusId(), yearId);
            return new Listing(items, seats);
        });
    }

    @GetMapping("/admissions/{id}")
    public Detail detail(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireRead(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            List<EventView> history = jdbc.query("""
                select e.from_status, e.to_status, e.reason, coalesce(p.given_name || ' ' || coalesce(p.family_name, ''), ''), e.at
                  from admission_event e left join person p on p.id = e.actor_person_id
                 where e.application_id = ? order by e.at, e.id
                """, (rs, i) -> new EventView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4).trim(),
                    rs.getObject(5, OffsetDateTime.class)), id);
            return new Detail(a, history);
        });
    }

    // ---- follow-up tasks -------------------------------------------------------------------------------------

    public record FollowUpCreate(@NotNull LocalDate dueOn, @NotBlank @Size(min = 3, max = 200) String action) { }

    public record FollowUpClose(@NotBlank @Size(min = 3, max = 500) String outcome) { }

    public record FollowUpView(UUID id, UUID applicationId, String childName, String guardianName, String guardianMobile, String applicationStatus,
                               LocalDate dueOn, String action, String status, String outcome, boolean overdue) { }

    private static final String FOLLOWUP_SQL = """
        select f.id, f.application_id, trim(a.child_given_name || ' ' || coalesce(a.child_family_name, '')),
               trim(a.guardian_given_name || ' ' || coalesce(a.guardian_family_name, '')), a.guardian_mobile_e164, a.status,
               f.due_on, f.action, f.status, f.outcome, f.status = 'OPEN' and f.due_on < (now() at time zone 'Asia/Kolkata')::date
          from admission_followup f join admission_application a on a.tenant_id = f.tenant_id and a.id = f.application_id
        """;

    private static FollowUpView followUpRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new FollowUpView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
            rs.getObject(7, LocalDate.class), rs.getString(8), rs.getString(9), rs.getString(10), rs.getBoolean(11));
    }

    @PostMapping("/admissions/{id}/follow-ups")
    @ResponseStatus(HttpStatus.CREATED)
    public FollowUpView addFollowUp(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody FollowUpCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            UUID fid;
            try {
                fid = jdbc.queryForObject("insert into admission_followup (tenant_id, application_id, due_on, action, created_by) values (?, ?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), id, req.dueOn(), req.action().trim(), ctx.actor().personId());
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("closed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "application_closed", "This application is closed.");
                }
                throw ApiException.badRequest("invalid_due", "The due date must be today or within the next 180 days.");
            }
            audit.write(jdbc, ctx, "admission.followup_added", "admission_application", id.toString(), "SUCCESS", null, Map.of("dueOn", req.dueOn().toString()));
            return jdbc.query(FOLLOWUP_SQL + " where f.id = ?", (rs, i) -> followUpRow(rs), fid).get(0);
        });
    }

    /** Open follow-ups of live applications, the earliest due first; {@code scope=due} keeps those due today or earlier. */
    @GetMapping("/academic-years/{yearId}/admission-follow-ups")
    public List<FollowUpView> followUps(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false, defaultValue = "all") String scope) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireRead(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()), null);
            return jdbc.query(FOLLOWUP_SQL + """
                 where a.academic_year_id = ? and f.status = 'OPEN' and a.status in ('ENQUIRY','APPLIED','OFFERED','ACCEPTED')
                   and (? <> 'due' or f.due_on <= (now() at time zone 'Asia/Kolkata')::date)
                 order by f.due_on, f.created_at limit 200
                """, (rs, i) -> followUpRow(rs), yearId, scope);
        });
    }

    @PostMapping("/admission-follow-ups/{id}/done")
    public FollowUpView doneFollowUp(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody FollowUpClose req) {
        return closeFollowUp(ctx, id, "DONE", req.outcome().trim());
    }

    @PostMapping("/admission-follow-ups/{id}/cancel")
    public FollowUpView cancelFollowUp(RequestContext ctx, @PathVariable UUID id) {
        return closeFollowUp(ctx, id, "CANCELLED", null);
    }

    private FollowUpView closeFollowUp(RequestContext ctx, UUID id, String to, String outcome) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID app = jdbc.query("select application_id from admission_followup where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            Application a = loadOrNotFound(jdbc, app);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), app);
            if (jdbc.update("update admission_followup set status = ?, outcome = ?, closed_by = ?, closed_at = now() where id = ? and status = 'OPEN'",
                to, outcome, ctx.actor().personId(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This follow-up is already closed.");
            }
            audit.write(jdbc, ctx, "admission.followup_" + to.toLowerCase(), "admission_application", app.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(FOLLOWUP_SQL + " where f.id = ?", (rs, i) -> followUpRow(rs), id).get(0);
        });
    }

    // ---- entrance tests and interviews -----------------------------------------------------------------------

    public record StepCreate(@NotNull @Pattern(regexp = "^(ENTRANCE_TEST|INTERVIEW)$") String kind, @NotNull LocalDate scheduledOn) { }

    public record StepRecord(@NotNull @Pattern(regexp = "^(PASS|FAIL|HOLD)$") String result,
                             @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(100) Integer score,
                             @Size(max = 500) String note) { }

    public record StepView(UUID id, UUID applicationId, String kind, LocalDate scheduledOn, String status, String result, Integer score, String note) { }

    private static final String STEP_SQL = "select id, application_id, kind, scheduled_on, status, result, score, note from admission_step";

    private static StepView stepRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new StepView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, LocalDate.class),
            rs.getString(5), rs.getString(6), (Integer) rs.getObject(7), rs.getString(8));
    }

    @PostMapping("/admissions/{id}/steps")
    @ResponseStatus(HttpStatus.CREATED)
    public StepView addStep(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody StepCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            UUID sid;
            try {
                sid = jdbc.queryForObject("insert into admission_step (tenant_id, application_id, kind, scheduled_on, created_by) values (?, ?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), id, req.kind(), req.scheduledOn(), ctx.actor().personId());
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("closed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "application_closed", "This application is closed.");
                }
                throw ApiException.badRequest("invalid_date", "Pick a day from today to 180 days ahead.");
            }
            audit.write(jdbc, ctx, "admission.step_added", "admission_application", id.toString(), "SUCCESS", null, Map.of("kind", req.kind()));
            return jdbc.query(STEP_SQL + " where id = ?", (rs, i) -> stepRow(rs), sid).get(0);
        });
    }

    @GetMapping("/admissions/{id}/steps")
    public List<StepView> steps(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireRead(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            return jdbc.query(STEP_SQL + " where application_id = ? order by scheduled_on, created_at", (rs, i) -> stepRow(rs), id);
        });
    }

    @PostMapping("/admission-steps/{id}/record")
    public StepView recordStep(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody StepRecord req) {
        return closeStep(ctx, id, "DONE", req.result(), req.score(), blank(req.note()));
    }

    @PostMapping("/admission-steps/{id}/cancel")
    public StepView cancelStep(RequestContext ctx, @PathVariable UUID id) {
        return closeStep(ctx, id, "CANCELLED", null, null, null);
    }

    private StepView closeStep(RequestContext ctx, UUID id, String to, String result, Integer score, String note) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID app = jdbc.query("select application_id from admission_step where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            Application a = loadOrNotFound(jdbc, app);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), app);
            try {
                if (jdbc.update("update admission_step set status = ?, result = ?, score = ?, note = ?, closed_by = ?, closed_at = now() where id = ? and status = 'SCHEDULED'",
                    to, result, score, note, ctx.actor().personId(), id) == 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This step is already closed.");
                }
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "too_early", "A step can be recorded only on or after its day.");
            }
            audit.write(jdbc, ctx, "admission.step_" + to.toLowerCase(), "admission_application", app.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(STEP_SQL + " where id = ?", (rs, i) -> stepRow(rs), id).get(0);
        });
    }

    // ---- application fee ---------------------------------------------------------------------------------------

    public record FeeSet(@NotNull @jakarta.validation.constraints.Min(100) @jakarta.validation.constraints.Max(10000000) Long amountPaise) { }

    public record FeePaid(@NotNull @Pattern(regexp = "^(CASH|UPI|CARD|CHEQUE|OTHER)$") String method, @Size(max = 80) String reference) { }

    public record FeeWaive(@NotBlank @Size(min = 5, max = 300) String reason) { }

    public record FeeView(UUID applicationId, long amountPaise, String status, String method, String reference, String waiveReason, LocalDate closedOn) { }

    private static final String FEE_SQL = "select application_id, amount_paise, status, method, reference, waive_reason, closed_on from admission_fee";

    private static FeeView feeRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new FeeView(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class));
    }

    /** Sets the application fee, or changes the amount while it is still due. */
    @PutMapping("/admissions/{id}/fee")
    public FeeView setFee(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody FeeSet req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            try {
                if (jdbc.update("update admission_fee set amount_paise = ? where application_id = ? and status = 'DUE'", req.amountPaise(), id) == 0) {
                    if (jdbc.queryForObject("select count(*) from admission_fee where application_id = ?", Integer.class, id) > 0) {
                        throw new ApiException(HttpStatus.CONFLICT, "fee_settled", "The fee is already settled.");
                    }
                    jdbc.update("insert into admission_fee (tenant_id, application_id, amount_paise, created_by) values (?, ?, ?, ?)",
                        ctx.tenant().value(), id, req.amountPaise(), ctx.actor().personId());
                }
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "application_closed", "This application is closed.");
            }
            audit.write(jdbc, ctx, "admission.fee_set", "admission_application", id.toString(), "SUCCESS", null, Map.of("amountPaise", req.amountPaise()));
            return jdbc.query(FEE_SQL + " where application_id = ?", (rs, i) -> feeRow(rs), id).get(0);
        });
    }

    @GetMapping("/admissions/{id}/fee")
    public FeeView fee(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireRead(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            return jdbc.query(FEE_SQL + " where application_id = ?", (rs, i) -> feeRow(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
        });
    }

    @PostMapping("/admissions/{id}/fee/paid")
    public FeeView feePaid(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody FeePaid req) {
        return settleFee(ctx, id, "PAID", req.method(), blank(req.reference()), null);
    }

    @PostMapping("/admissions/{id}/fee/waive")
    public FeeView feeWaive(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody FeeWaive req) {
        return settleFee(ctx, id, "WAIVED", null, null, req.reason().trim());
    }

    private FeeView settleFee(RequestContext ctx, UUID id, String to, String method, String reference, String reason) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            if (jdbc.update("""
                update admission_fee set status = ?, method = ?, reference = ?, waive_reason = ?, closed_on = (now() at time zone 'Asia/Kolkata')::date, closed_by = ?
                 where application_id = ? and status = 'DUE'
                """, to, method, reference, reason, ctx.actor().personId(), id) == 0) {
                if (jdbc.queryForObject("select count(*) from admission_fee where application_id = ?", Integer.class, id) == 0) {
                    throw ApiException.notFound();
                }
                throw new ApiException(HttpStatus.CONFLICT, "fee_settled", "The fee is already settled.");
            }
            audit.write(jdbc, ctx, "admission.fee_" + to.toLowerCase(), "admission_application", id.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(FEE_SQL + " where application_id = ?", (rs, i) -> feeRow(rs), id).get(0);
        });
    }

    // ---- waitlist and priority ---------------------------------------------------------------------------------

    public record PriorityRequest(@NotNull @Pattern(regexp = "^(NORMAL|SIBLING|STAFF_WARD)$") String priority, @Size(max = 300) String note) { }

    public record WaitlistEntry(int position, UUID id, String childName, String guardianName, String priority, String priorityNote, OffsetDateTime since) { }

    /** Lower is better: a sibling, then a staff member's child, then everyone else. */
    private static final String RANK = "case a.priority when 'SIBLING' then 0 when 'STAFF_WARD' then 1 else 2 end";

    private int waitlistAhead(JdbcTemplate jdbc, Application a) {
        return jdbc.queryForObject("""
            select count(*)::int from admission_application o, admission_application me
             where me.id = ? and o.academic_year_id = me.academic_year_id and o.grade_level_id = me.grade_level_id and o.id <> me.id
               and o.status = 'APPLIED' and o.waitlisted_at is not null
               and (case o.priority when 'SIBLING' then 0 when 'STAFF_WARD' then 1 else 2 end,  o.waitlisted_at)
                   < (case me.priority when 'SIBLING' then 0 when 'STAFF_WARD' then 1 else 2 end, me.waitlisted_at)
            """, Integer.class, a.id());
    }

    @PutMapping("/admissions/{id}/priority")
    public Application setPriority(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody PriorityRequest req) {
        String note = blank(req.note());
        if ("NORMAL".equals(req.priority()) ? note != null : (note == null || note.length() < 5)) {
            throw ApiException.badRequest("note_needed", "A sibling or staff-ward priority needs a reason of at least 5 characters, and a normal one has none.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            try {
                jdbc.update("update admission_application set priority = ?, priority_note = ? where id = ?", req.priority(), note, id);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "application_closed", "This application is closed.");
            }
            audit.write(jdbc, ctx, "admission.priority_set", "admission_application", id.toString(), "SUCCESS", note, Map.of("priority", req.priority()));
            return load(jdbc, id);
        });
    }

    @PostMapping("/admissions/{id}/waitlist")
    public Application joinWaitlist(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            if (!"APPLIED".equals(a.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "not_applied", "Only an applied application can be waitlisted.");
            }
            jdbc.update("update admission_application set waitlisted_at = coalesce(waitlisted_at, now()) where id = ?", id);
            audit.write(jdbc, ctx, "admission.waitlisted", "admission_application", id.toString(), "SUCCESS", null, Map.of());
            return load(jdbc, id);
        });
    }

    @PostMapping("/admissions/{id}/waitlist/leave")
    public Application leaveWaitlist(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            jdbc.update("update admission_application set waitlisted_at = null where id = ?", id);
            audit.write(jdbc, ctx, "admission.waitlist_left", "admission_application", id.toString(), "SUCCESS", null, Map.of());
            return load(jdbc, id);
        });
    }

    /** The waitlist of one grade in order: sibling, staff ward, then the rest; first come first served within each. */
    @GetMapping("/academic-years/{yearId}/admissions/waitlist")
    public List<WaitlistEntry> waitlist(RequestContext ctx, @PathVariable UUID yearId, @RequestParam UUID gradeLevelId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireRead(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()), null);
            List<WaitlistEntry> rows = jdbc.query("""
                select a.id, trim(a.child_given_name || ' ' || coalesce(a.child_family_name, '')),
                       trim(a.guardian_given_name || ' ' || coalesce(a.guardian_family_name, '')), a.priority, a.priority_note, a.waitlisted_at
                  from admission_application a
                 where a.academic_year_id = ? and a.grade_level_id = ? and a.status = 'APPLIED' and a.waitlisted_at is not null
                 order by %s, a.waitlisted_at, a.id
                """.formatted(RANK), (rs, i) -> new WaitlistEntry(0, rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), rs.getObject(6, OffsetDateTime.class)), yearId, gradeLevelId);
            List<WaitlistEntry> out = new java.util.ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                WaitlistEntry r = rows.get(i);
                out.add(new WaitlistEntry(i + 1, r.id(), r.childName(), r.guardianName(), r.priority(), r.priorityNote(), r.since()));
            }
            return out;
        });
    }

    // ---- funnel report ---------------------------------------------------------------------------------------

    public record FunnelRow(String key, String label, int enquiries, int applied, int offered, int enrolled, int lost, Integer conversionPercent) { }

    public record Funnel(List<FunnelRow> bySource, List<FunnelRow> byGrade, FunnelRow total) { }

    private static final String FUNNEL_SQL = """
        select %1$s, %2$s,
               count(*)::int,
               count(*) filter (where exists (select 1 from admission_event e where e.application_id = a.id and e.to_status in ('APPLIED','OFFERED','ACCEPTED','ENROLLED')))::int,
               count(*) filter (where exists (select 1 from admission_event e where e.application_id = a.id and e.to_status in ('OFFERED','ACCEPTED','ENROLLED')))::int,
               count(*) filter (where a.status = 'ENROLLED')::int,
               count(*) filter (where a.status in ('DECLINED','WITHDRAWN','REJECTED'))::int
          from admission_application a join grade_level g on g.id = a.grade_level_id
         where a.academic_year_id = ? group by 1, 2 order by 3 desc, 2
        """;

    private static FunnelRow funnelRow(String key, String label, int enq, int app, int off, int enr, int lost) {
        return new FunnelRow(key, label, enq, app, off, enr, lost, enq == 0 ? null : (int) Math.round(enr * 100.0 / enq));
    }

    /** Where enquiries come from and how many reach each stage; counts every application of the year, however it ended. */
    @GetMapping("/academic-years/{yearId}/admission-funnel")
    public Funnel funnel(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireRead(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()), null);
            java.util.function.Function<String[], List<FunnelRow>> run = cols -> jdbc.query(FUNNEL_SQL.formatted(cols[0], cols[1]),
                (rs, i) -> funnelRow(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7)), yearId);
            List<FunnelRow> bySource = run.apply(new String[] {"a.source", "a.source"});
            List<FunnelRow> byGrade = run.apply(new String[] {"g.id::text", "g.name"});
            FunnelRow total = funnelRow("all", "All", bySource.stream().mapToInt(FunnelRow::enquiries).sum(), bySource.stream().mapToInt(FunnelRow::applied).sum(),
                bySource.stream().mapToInt(FunnelRow::offered).sum(), bySource.stream().mapToInt(FunnelRow::enrolled).sum(), bySource.stream().mapToInt(FunnelRow::lost).sum());
            return new Funnel(bySource, byGrade, total);
        });
    }

    // ---- moves ----------------------------------------------------------------------------------------------

    @PostMapping("/admissions/{id}/transition")
    public Application transition(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody TransitionRequest req) {
        if (!STAGES.contains(req.to())) {
            throw ApiException.badRequest("invalid_stage", "Move to APPLIED, OFFERED, ACCEPTED, DECLINED, WITHDRAWN or REJECTED. Use enrol to enrol.");
        }
        String reason = blank(req.reason());
        if (NEEDS_REASON.contains(req.to()) && (reason == null || reason.length() < 5)) {
            throw ApiException.badRequest("reason_required", "Say why (at least 5 characters).");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            if ("OFFERED".equals(req.to())) {
                if (a.waitlistedAt() != null && waitlistAhead(jdbc, a) > 0 && (!req.overrideSeats() || reason == null || reason.length() < 5)) {
                    throw new ApiException(HttpStatus.CONFLICT, "waitlist_order", "Others are ahead of this application on the waitlist for "
                        + a.gradeName() + ". An administrator can offer out of order by giving a reason.");
                }
                Seats s = seatsFor(jdbc, a);
                if (s.capacity() != null && s.enrolled() + s.held() >= s.capacity()) {
                    if (!req.overrideSeats() || reason == null || reason.length() < 5) {
                        throw new ApiException(HttpStatus.CONFLICT, "no_seats", "No seats are left in " + a.gradeName()
                            + " (" + s.enrolled() + " enrolled, " + s.held() + " offered, " + s.capacity() + " places). "
                            + "An administrator can offer anyway by giving a reason.");
                    }
                }
            }
            try {
                jdbc.update("update admission_application set status = ? where id = ?", req.to(), id);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "invalid_move", "An application cannot move from " + a.status() + " to " + req.to() + ".");
            }
            event(jdbc, ctx, id, a.status(), req.to(), reason);
            audit.write(jdbc, ctx, "admission." + req.to().toLowerCase(java.util.Locale.ROOT), "admission_application", id.toString(),
                "SUCCESS", reason, Map.of("from", a.status(), "overrideSeats", req.overrideSeats()));
            return load(jdbc, id);
        });
    }

    @PostMapping("/admissions/{id}/enrol")
    public Enrolled enrol(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody EnrolRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            if (!"ACCEPTED".equals(a.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "not_accepted", "Only an accepted offer can be enrolled.");
            }
            List<Object[]> sec = jdbc.query("""
                select s.capacity, g.programme_id, p.campus_id,
                       (select count(*) from student_enrollment e where e.class_section_id = s.id and e.status = 'ENROLLED')
                  from class_section s join grade_level g on g.id = s.grade_level_id join programme p on p.id = g.programme_id
                 where s.id = ? and s.academic_year_id = ? and s.grade_level_id = ?
                """, (rs, i) -> new Object[] {(Integer) rs.getObject(1), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getInt(4)},
                req.sectionId(), a.yearId(), a.gradeLevelId());
            if (sec.isEmpty()) {
                throw ApiException.badRequest("invalid_section", "Choose a class of the grade applied for, in this year.");
            }
            Integer capacity = (Integer) sec.get(0)[0];
            if (capacity != null && (Integer) sec.get(0)[3] >= capacity) {
                throw new ApiException(HttpStatus.CONFLICT, "class_full", "That class is full.");
            }
            UUID programmeId = (UUID) sec.get(0)[1];
            UUID campusId = (UUID) sec.get(0)[2];
            Map<String, Object> raw = jdbc.queryForMap("""
                select child_given_name, child_family_name, date_of_birth, guardian_given_name, guardian_family_name,
                       guardian_mobile_e164, guardian_email from admission_application where id = ?
                """, id);
            String ref = jdbc.queryForObject("""
                select 'STU-' || lpad((coalesce(max(substring(school_ref from '^STU-([0-9]+)$')::int), 0) + 1)::text, 5, '0') from person
                """, String.class);
            UUID student = jdbc.queryForObject("""
                insert into person (tenant_id, school_ref, given_name, family_name, date_of_birth, created_by, provenance)
                values (?, ?, ?, ?, ?, ?, '{"source":"ADMISSION"}'::jsonb) returning id
                """, UUID.class, ctx.tenant().value(), ref, raw.get("child_given_name"), raw.get("child_family_name"),
                raw.get("date_of_birth"), ctx.actor().personId());
            jdbc.update("""
                insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id, programme_id, class_section_id)
                values (?, ?, ?, ?, ?, ?)
                """, ctx.tenant().value(), student, campusId, a.yearId(), programmeId, req.sectionId());
            String mobile = (String) raw.get("guardian_mobile_e164");
            List<UUID> existing = jdbc.queryForList("select id from person where mobile_e164 = ?", UUID.class, mobile);
            UUID guardian;
            if (existing.isEmpty()) {
                String gref = jdbc.queryForObject("""
                    select 'GRD-' || lpad((coalesce(max(substring(school_ref from '^GRD-([0-9]+)$')::int), 0) + 1)::text, 5, '0') from person
                    """, String.class);
                guardian = jdbc.queryForObject("""
                    insert into person (tenant_id, school_ref, given_name, family_name, mobile_e164, email, created_by, provenance)
                    values (?, ?, ?, ?, ?, ?, ?, '{"source":"ADMISSION"}'::jsonb) returning id
                    """, UUID.class, ctx.tenant().value(), gref, raw.get("guardian_given_name"), raw.get("guardian_family_name"), mobile,
                    raw.get("guardian_email"), ctx.actor().personId());
            } else {
                guardian = existing.get(0);
            }
            jdbc.update("""
                insert into guardian_relationship (tenant_id, guardian_person_id, student_person_id, relationship_type,
                    can_view_attendance, can_view_academic, can_pay_fees, can_give_consent, can_receive_notices, can_pickup,
                    status, updated_by, updated_at)
                values (?, ?, ?, 'GUARDIAN', true, true, true, true, true, false, 'ACTIVE', ?, now())
                """, ctx.tenant().value(), guardian, student, ctx.actor().personId());
            UUID household = jdbc.queryForObject("insert into household (tenant_id, name) values (?, ?) returning id", UUID.class,
                ctx.tenant().value(), (raw.get("child_family_name") != null ? raw.get("child_family_name") : raw.get("child_given_name")) + " household");
            jdbc.update("insert into household_member (tenant_id, household_id, person_id, member_role) values (?, ?, ?, 'STUDENT')",
                ctx.tenant().value(), household, student);
            jdbc.update("insert into household_member (tenant_id, household_id, person_id, member_role) values (?, ?, ?, 'GUARDIAN') on conflict do nothing",
                ctx.tenant().value(), household, guardian);
            jdbc.update("update admission_application set status = 'ENROLLED', student_person_id = ?, class_section_id = ? where id = ?",
                student, req.sectionId(), id);
            event(jdbc, ctx, id, "ACCEPTED", "ENROLLED", null);
            audit.write(jdbc, ctx, "admission.enrolled", "admission_application", id.toString(), "SUCCESS", null,
                Map.of("studentId", student.toString(), "sectionId", req.sectionId().toString(), "guardianReused", !existing.isEmpty()));
            return new Enrolled(id, student, ref);
        });
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private static final String SELECT = """
        select a.id, a.academic_year_id, a.grade_level_id, g.name, p.code,
               trim(a.child_given_name || ' ' || coalesce(a.child_family_name, '')), a.date_of_birth,
               trim(a.guardian_given_name || ' ' || coalesce(a.guardian_family_name, '')), a.guardian_mobile_e164,
               a.guardian_email, a.source, a.notes, a.status, a.student_person_id, a.created_at,
               a.priority, a.priority_note, a.waitlisted_at
          from admission_application a
          join grade_level g on g.id = a.grade_level_id
          join programme p on p.id = g.programme_id
        """;

    private static Application map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Application(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4),
            rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class), rs.getString(8), IndianMobile.display(rs.getString(9)),
            rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13), rs.getObject(14, UUID.class),
            rs.getObject(15, OffsetDateTime.class), rs.getString(16), rs.getString(17), rs.getObject(18, OffsetDateTime.class));
    }

    private Application load(JdbcTemplate jdbc, UUID id) {
        return loadOrNotFound(jdbc, id);
    }

    private Application loadOrNotFound(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(SELECT + " where a.id = ?", (rs, i) -> map(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private ScopePath campusOf(JdbcTemplate jdbc, RequestContext ctx, UUID yearId) {
        return access.campusPath(jdbc, ctx, access.loadYear(jdbc, ctx, yearId).campusId());
    }

    private Seats seatsFor(JdbcTemplate jdbc, Application a) {
        return jdbc.query("""
            select (case when bool_or(s.capacity is null) then null else sum(s.capacity)::int end),
                   (select count(*) from student_enrollment e join class_section cs on cs.id = e.class_section_id
                     where cs.grade_level_id = ? and cs.academic_year_id = ? and e.status = 'ENROLLED'),
                   (select count(*) from admission_application x where x.grade_level_id = ? and x.academic_year_id = ?
                       and x.status in ('OFFERED','ACCEPTED'))
              from class_section s where s.grade_level_id = ? and s.academic_year_id = ?
            """, (rs, i) -> new Seats(a.gradeLevelId(), a.gradeName(), a.programmeCode(), (Integer) rs.getObject(1), rs.getInt(2), rs.getInt(3)),
            a.gradeLevelId(), a.yearId(), a.gradeLevelId(), a.yearId(), a.gradeLevelId(), a.yearId()).get(0);
    }

    private void event(JdbcTemplate jdbc, RequestContext ctx, UUID id, String from, String to, String reason) {
        jdbc.update("""
            insert into admission_event (tenant_id, application_id, from_status, to_status, reason, actor_person_id)
            values (?, ?, ?, ?, ?, ?)
            """, ctx.tenant().value(), id, from, to, reason, ctx.actor().personId());
    }

    private void requireRead(JdbcTemplate jdbc, RequestContext ctx, ScopePath campus, UUID id) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ADMISSION_READ, Resource.ordinary("admission", id, campus, null));
    }

    private void requireManage(JdbcTemplate jdbc, RequestContext ctx, ScopePath campus, UUID id) {
        requireRead(jdbc, ctx, campus, id);
        authz.requireOrForbidden(jdbc, ctx, Permission.ADMISSION_MANAGE, Resource.ordinary("admission", id, campus, null));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ---- documents kept with an application ------------------------------------------------------------------

    @PostMapping("/admissions/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addFile(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireManage(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            files.add(jdbc, ctx, "ADMISSION", id, up);
            return files.list(jdbc, "ADMISSION", id);
        });
    }

    @GetMapping("/admissions/{id}/files")
    public List<AttachmentStore.FileView> fileList(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireRead(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            return files.list(jdbc, "ADMISSION", id);
        });
    }

    @GetMapping("/admissions/{id}/files/{fileId}")
    public ResponseEntity<byte[]> file(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Application a = loadOrNotFound(jdbc, id);
            requireRead(jdbc, ctx, campusOf(jdbc, ctx, a.yearId()), id);
            return files.download(jdbc, ctx, "ADMISSION", id, fileId);
        });
    }
}
