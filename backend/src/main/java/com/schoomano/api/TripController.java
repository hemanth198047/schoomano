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
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M19 trips and events. Campus staff plan a trip and invite students; a guardian with the consent capability gives or
 * declines consent for their own child until the deadline (every decision is kept, the latest counts); on the day staff
 * record departure and return headcounts, only for children whose latest consent is "given".
 */
@RestController
@RequestMapping("/api/v1")
public class TripController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;
    private final ApprovalNotifier notifier;

    public TripController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes, ApprovalNotifier notifier) {
        this.notifier = notifier;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record TripCreate(@NotBlank @Size(min = 2, max = 120) String name, @NotBlank @Size(min = 2, max = 200) String destination,
                             @NotNull LocalDate tripDate, @Min(0) long costPaise, @NotNull LocalDate consentDeadline,
                             @Min(1) @Max(1000) Integer capacity, Boolean requiresDeclaration, UUID chainId) { }

    public record TripView(UUID id, String name, String destination, LocalDate tripDate, long costPaise, LocalDate consentDeadline,
                           Integer capacity, String status, int invited, int given, int declined, int departed, int returned, String approval) { }

    public record InviteBatch(@NotEmpty @Size(max = 200) List<@NotNull UUID> studentIds) { }

    public record InviteResult(int added, int alreadyOnList) { }

    public record Participant(UUID id, UUID studentId, String name, String consent, boolean departed, boolean returned) { }

    public record ConsentCreate(@NotNull UUID studentId, @NotNull @Pattern(regexp = "GIVEN|DECLINED") String decision, @Size(max = 500) String note,
                                 @Size(max = 100) String signedName, @Size(max = 1000) String medicalDeclaration,
                                 @Pattern(regexp = "^\\+?[0-9]{8,15}$") String emergencyPhone) { }

    public record ConsentView(UUID tripId, UUID studentId, String decision, boolean replacedEarlier) { }

    public record InvoiceTrip(@NotNull LocalDate dueOn) { }

    public record InvoiceTripResult(int invoiced, int alreadyInvoiced, int withoutConsent, long totalPaise) { }

    public record HeadcountCreate(@NotNull UUID studentId, @NotNull @Pattern(regexp = "DEPARTED|RETURNED") String checkpoint) { }

    public record HeadcountResult(UUID studentId, String checkpoint, boolean replayed) { }

    public record ChildTrip(UUID tripId, String name, String destination, LocalDate tripDate, long costPaise, LocalDate consentDeadline,
                            String status, String consent, boolean canDecide, boolean requiresDeclaration) { }

    public record PlanRequest(@NotBlank @Size(min = 20, max = 4000) String riskAssessment, @Min(1) @Max(60) int maxStudentsPerStaff,
                              @NotBlank @Size(min = 5, max = 40) String emergencyLine) { }

    public record PlanView(String riskAssessment, int maxStudentsPerStaff, String emergencyLine) { }

    public record StaffAdd(@NotNull UUID staffId, @NotNull @Pattern(regexp = "LEAD|ATTENDANT") String role) { }

    public record StaffView(UUID staffId, String name, String role) { }

    public record Readiness(PlanView plan, List<StaffView> staff, int consenting, int awaitingAnswer, int staffNeeded, boolean ready, List<String> problems) { }

    public record Reminded(int guardians) { }

    public record DayChild(UUID studentId, String name, boolean departed, boolean returned, List<DayContact> guardians,
                          String medicalDeclaration, String emergencyPhone, String emergencyFlag) { }

    public record DayContact(String name, String mobile) { }

    public record DaySheet(String tripName, String destination, LocalDate tripDate, String emergencyLine, List<StaffView> staff, List<DayChild> children) { }

    // ---- planning --------------------------------------------------------------------------------------------

    @PostMapping("/academic-years/{yearId}/trips")
    @ResponseStatus(HttpStatus.CREATED)
    public TripView create(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody TripCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            manage(jdbc, ctx, year.campusId());
            if (req.consentDeadline().isAfter(req.tripDate())) {
                throw ApiException.badRequest("deadline_after_trip", "Consent must close on or before the day of the trip.");
            }
            if (req.tripDate().isBefore(LocalDate.now(IST))) {
                throw ApiException.badRequest("trip_in_past", "Plan trips for today or later.");
            }
            UUID workflowId = null;
            if (req.chainId() != null) {
                authz.requireOrNotFound(jdbc, ctx, Permission.WORKFLOW_SUBMIT, Resource.ordinary("workflow", null, access.campusPath(jdbc, ctx, year.campusId()), null));
                try {
                    workflowId = jdbc.queryForObject("""
                        insert into workflow_request (tenant_id, campus_id, definition_id, requester_id, subject, details) values (?, ?, ?, ?, ?, ?) returning id
                        """, UUID.class, ctx.tenant().value(), year.campusId(), req.chainId(), ctx.actor().personId(),
                        "Trip: " + req.name().trim(), req.destination().trim() + " on " + req.tripDate());
                } catch (DataIntegrityViolationException e) {
                    throw ApiException.badRequest("unknown_chain", "Choose a published approval chain of this campus.");
                }
            }
            UUID id = jdbc.queryForObject("""
                insert into trip (tenant_id, campus_id, academic_year_id, name, destination, trip_date, cost_paise, consent_deadline, capacity, created_by, requires_declaration, workflow_request_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), year.campusId(), yearId, req.name().trim(), req.destination().trim(), req.tripDate(),
                req.costPaise(), req.consentDeadline(), req.capacity(), ctx.actor().personId(), Boolean.TRUE.equals(req.requiresDeclaration()), workflowId);
            audit.write(jdbc, ctx, "trip.planned", "trip", id.toString(), "SUCCESS", null, Map.of());
            if (workflowId != null) {
                notifier.waiting(jdbc, workflowId);
            }
            return one(jdbc, id);
        });
    }

    @GetMapping("/academic-years/{yearId}/trips")
    public List<TripView> list(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            read(jdbc, ctx, year.campusId());
            return jdbc.query(VIEW_SQL + " where t.academic_year_id = ? order by t.trip_date desc, t.name", VIEW, yearId);
        });
    }

    @PostMapping("/trips/{id}/cancel")
    public TripView cancel(RequestContext ctx, @PathVariable UUID id) {
        return finish(ctx, id, "CANCELLED", "trip.cancelled");
    }

    @PostMapping("/trips/{id}/complete")
    public TripView complete(RequestContext ctx, @PathVariable UUID id) {
        return finish(ctx, id, "COMPLETED", "trip.completed");
    }

    private TripView finish(RequestContext ctx, UUID id, String status, String action) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, tripCampus(jdbc, id));
            try {
                int n = jdbc.update("update trip set status = ? where id = ? and status = 'PLANNED'", status, id);
                if (n == 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "trip_finished", "This trip has already been completed or cancelled.");
                }
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("not been approved")) {
                    throw new ApiException(HttpStatus.CONFLICT, "not_approved", "This trip has not been approved yet.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "too_early", "A trip cannot be completed before its day.");
            }
            audit.write(jdbc, ctx, action, "trip", id.toString(), "SUCCESS", null, Map.of());
            return one(jdbc, id);
        });
    }

    // ---- safety ----------------------------------------------------------------------------------------------

    @PutMapping("/trips/{id}/plan")
    public Readiness savePlan(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody PlanRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, tripCampus(jdbc, id));
            try {
                jdbc.update("""
                    insert into trip_plan (tenant_id, trip_id, risk_assessment, max_students_per_staff, emergency_line, recorded_by) values (?, ?, ?, ?, ?, ?)
                    on conflict (tenant_id, trip_id) do update set risk_assessment = excluded.risk_assessment,
                      max_students_per_staff = excluded.max_students_per_staff, emergency_line = excluded.emergency_line,
                      recorded_by = excluded.recorded_by, updated_at = now()
                    """, ctx.tenant().value(), id, req.riskAssessment().trim(), req.maxStudentsPerStaff(), req.emergencyLine().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "trip_closed", "This trip is no longer open.");
            }
            audit.write(jdbc, ctx, "trip.plan_saved", "trip", id.toString(), "SUCCESS", null, Map.of());
            return readiness(jdbc, id);
        });
    }

    @PostMapping("/trips/{id}/staff")
    @ResponseStatus(HttpStatus.CREATED)
    public Readiness addStaff(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody StaffAdd req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = tripCampus(jdbc, id);
            manage(jdbc, ctx, campusId);
            boolean staff = Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from staff_profile where person_id = ? and campus_id = ? and status = 'ACTIVE')", Boolean.class, req.staffId(), campusId));
            if (!staff) {
                throw ApiException.badRequest("not_staff", "Only staff of this campus can go on the trip.");
            }
            try {
                jdbc.update("insert into trip_staff (tenant_id, trip_id, staff_person_id, role, added_by) values (?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.staffId(), req.role(), ctx.actor().personId());
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "staff_already_named", e.getMessage() != null && e.getMessage().contains("one_lead")
                    ? "This trip already has a lead." : "This person is already on the trip.");
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "trip_closed", "This trip is no longer open.");
            }
            audit.write(jdbc, ctx, "trip.staff_added", "trip", id.toString(), "SUCCESS", null, Map.of("staffId", req.staffId().toString(), "role", req.role()));
            return readiness(jdbc, id);
        });
    }

    @DeleteMapping("/trips/{id}/staff/{staffId}")
    public Readiness removeStaff(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID staffId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, tripCampus(jdbc, id));
            try {
                if (jdbc.update("delete from trip_staff where trip_id = ? and staff_person_id = ?", id, staffId) == 0) {
                    throw ApiException.notFound();
                }
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "trip_closed", "This trip is no longer open.");
            }
            audit.write(jdbc, ctx, "trip.staff_removed", "trip", id.toString(), "SUCCESS", null, Map.of("staffId", staffId.toString()));
            return readiness(jdbc, id);
        });
    }

    /** What is still missing before the trip can go: a written plan, a lead, and enough adults for the children with consent. */
    @GetMapping("/trips/{id}/readiness")
    public Readiness readinessOf(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, tripCampus(jdbc, id));
            return readiness(jdbc, id);
        });
    }

    @PostMapping("/trips/{id}/remind-consent")
    public Reminded remind(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, tripCampus(jdbc, id));
            int n;
            try {
                n = jdbc.queryForObject("select trip_remind_consent(?)", Integer.class, id);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                throw new ApiException(HttpStatus.CONFLICT, m.contains("deadline") ? "deadline_passed" : "trip_closed",
                    m.contains("deadline") ? "The consent deadline has passed." : "This trip is no longer open.");
            }
            audit.write(jdbc, ctx, "trip.consent_reminded", "trip", id.toString(), "SUCCESS", null, Map.of("guardians", n));
            return new Reminded(n);
        });
    }

    /** For the day: the children with consent, who has boarded, and the guardians to ring. Reading it is audited. */
    @GetMapping("/trips/{id}/day-sheet")
    public DaySheet daySheet(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, tripCampus(jdbc, id));
            Object[] t = jdbc.queryForObject("select name, destination, trip_date from trip where id = ?",
                (rs, i) -> new Object[] {rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate.class)}, id);
            String line = jdbc.query("select emergency_line from trip_plan where trip_id = ?", (rs, i) -> rs.getString(1), id).stream().findFirst().orElse(null);
            Map<UUID, List<DayContact>> contacts = new java.util.LinkedHashMap<>();
            jdbc.query("select student_id, guardian_name, mobile from trip_day_contacts(?)", rs -> {
                contacts.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>()).add(new DayContact(rs.getString(2), rs.getString(3)));
            }, id);
            // The short emergency flag only, and only for staff who may read flags at this campus (no health detail ever).
            boolean flags = authz.check(jdbc, ctx, Permission.HEALTH_OPERATIONAL_FLAG_READ, Resource.ordinary("health_flag", null, access.campusPath(jdbc, ctx, tripCampus(jdbc, id)), null)).allowed();
            List<DayChild> children = jdbc.query("""
                select p.student_person_id, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')),
                       exists (select 1 from trip_headcount h where h.trip_id = p.trip_id and h.student_person_id = p.student_person_id and h.checkpoint = 'DEPARTED'),
                       exists (select 1 from trip_headcount h where h.trip_id = p.trip_id and h.student_person_id = p.student_person_id and h.checkpoint = 'RETURNED'),
                       (select c.medical_declaration from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id order by c.decided_at desc, c.id limit 1),
                       (select c.emergency_phone from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id order by c.decided_at desc, c.id limit 1),
                       case when ? then (select h.emergency_flag from health_record h where h.tenant_id = p.tenant_id and h.student_person_id = p.student_person_id) end
                  from trip_participant p join person s on s.tenant_id = p.tenant_id and s.id = p.student_person_id
                 where p.trip_id = ? and p.status = 'INVITED'
                   and (select c.decision from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id
                         order by c.decided_at desc, c.id limit 1) = 'GIVEN'
                 order by 2
                """, (rs, i) -> new DayChild(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4),
                    contacts.getOrDefault(rs.getObject(1, UUID.class), List.of()), rs.getString(5), rs.getString(6), rs.getString(7)), flags, id);
            if (flags) {
                audit.write(jdbc, ctx, "health.flags_listed", "trip", id.toString(), "SUCCESS", null, Map.of());
            }
            audit.write(jdbc, ctx, "trip.day_sheet_read", "trip", id.toString(), "SUCCESS", null, Map.of("children", children.size()));
            return new DaySheet((String) t[0], (String) t[1], (LocalDate) t[2], line, staffOf(jdbc, id), children);
        });
    }

    private List<StaffView> staffOf(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("""
            select s.staff_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.role
              from trip_staff s join person p on p.tenant_id = s.tenant_id and p.id = s.staff_person_id
             where s.trip_id = ? order by s.role, 2
            """, (rs, i) -> new StaffView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), id);
    }

    private Readiness readiness(JdbcTemplate jdbc, UUID id) {
        PlanView plan = jdbc.query("select risk_assessment, max_students_per_staff, emergency_line from trip_plan where trip_id = ?",
            (rs, i) -> new PlanView(rs.getString(1), rs.getInt(2), rs.getString(3)), id).stream().findFirst().orElse(null);
        List<StaffView> staff = staffOf(jdbc, id);
        int consenting = jdbc.queryForObject("""
            select count(*) from trip_participant p where p.trip_id = ? and p.status = 'INVITED'
               and (select c.decision from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id
                     order by c.decided_at desc, c.id limit 1) = 'GIVEN'
            """, Integer.class, id);
        int awaiting = jdbc.queryForObject("""
            select count(*) from trip_participant p where p.trip_id = ? and p.status = 'INVITED'
               and not exists (select 1 from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id)
            """, Integer.class, id);
        int needed = plan == null ? 0 : (consenting + plan.maxStudentsPerStaff() - 1) / plan.maxStudentsPerStaff();
        List<String> problems = new java.util.ArrayList<>();
        if (plan == null) {
            problems.add("Write the risk assessment and set the staff ratio.");
        }
        if (staff.stream().noneMatch(s -> "LEAD".equals(s.role()))) {
            problems.add("Name a lead for the trip.");
        }
        if (plan != null && staff.size() < needed) {
            problems.add("Add " + (needed - staff.size()) + " more staff: " + consenting + " children need " + needed + " adults.");
        }
        if (awaiting > 0) {
            problems.add(awaiting + " children have not been answered for yet.");
        }
        return new Readiness(plan, staff, consenting, awaiting, needed, problems.isEmpty(), problems);
    }

    // ---- the list of students --------------------------------------------------------------------------------

    @PostMapping("/trips/{id}/participants")
    public InviteResult invite(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody InviteBatch req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, tripCampus(jdbc, id));
            int added = 0;
            for (UUID studentId : req.studentIds()) {
                try {
                    added += jdbc.update("""
                        insert into trip_participant (tenant_id, trip_id, student_person_id) values (?, ?, ?)
                        on conflict (tenant_id, trip_id, student_person_id) do nothing
                        """, ctx.tenant().value(), id, studentId);
                } catch (DataIntegrityViolationException e) {
                    String m = String.valueOf(e.getMostSpecificCause().getMessage());
                    if (m.contains("trip full")) {
                        throw new ApiException(HttpStatus.CONFLICT, "trip_full", "This trip has no seats left.");
                    }
                    if (m.contains("not open")) {
                        throw new ApiException(HttpStatus.CONFLICT, "trip_closed", "This trip is no longer open.");
                    }
                    throw ApiException.badRequest("invalid_student", "Only students enrolled this academic year can be invited.");
                }
            }
            audit.write(jdbc, ctx, "trip.students_invited", "trip", id.toString(), "SUCCESS", null, Map.of("count", added));
            return new InviteResult(added, req.studentIds().size() - added);
        });
    }

    @PostMapping("/trip-participants/{id}/remove")
    public Map<String, String> remove(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID tripId = jdbc.query("select trip_id from trip_participant where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, tripCampus(jdbc, tripId));
            int n = jdbc.update("update trip_participant set status = 'REMOVED' where id = ? and status = 'INVITED'", id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_removed", "This student is already off the list.");
            }
            audit.write(jdbc, ctx, "trip.student_removed", "trip_participant", id.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "REMOVED");
        });
    }

    @GetMapping("/trips/{id}/participants")
    public List<Participant> participants(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, tripCampus(jdbc, id));
            return jdbc.query("""
                select p.id, p.student_person_id, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')),
                       coalesce((select c.decision from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id
                                  order by c.decided_at desc, c.id limit 1), 'NONE'),
                       exists (select 1 from trip_headcount h where h.trip_id = p.trip_id and h.student_person_id = p.student_person_id and h.checkpoint = 'DEPARTED'),
                       exists (select 1 from trip_headcount h where h.trip_id = p.trip_id and h.student_person_id = p.student_person_id and h.checkpoint = 'RETURNED')
                  from trip_participant p join person s on s.tenant_id = p.tenant_id and s.id = p.student_person_id
                 where p.trip_id = ? and p.status = 'INVITED' order by 3
                """, (rs, i) -> new Participant(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                    rs.getBoolean(5), rs.getBoolean(6)), id);
        });
    }

    // ---- the trip fee ----------------------------------------------------------------------------------------

    /**
     * Invoices the trip fee to every child on the list whose guardians' latest answer is "given". One invoice per child
     * per trip: the batch key makes a second request skip children already invoiced instead of billing them twice.
     * Billing is a fee action, so it needs the fee permission at the campus (finance, group admin); the trip right is not required.
     */
    @PostMapping("/trips/{id}/invoices")
    public InvoiceTripResult invoiceFee(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody InvoiceTrip req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = tripCampus(jdbc, id);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_MANAGE, Resource.ordinary("invoice", null, access.campusPath(jdbc, ctx, campusId), null));
            record Fee(String name, long cost, String status, LocalDate on, UUID yearId) { }
            Fee trip = jdbc.queryForObject("select name, cost_paise, status, trip_date, academic_year_id from trip where id = ?",
                (rs, i) -> new Fee(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class)), id);
            if ("CANCELLED".equals(trip.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "trip_cancelled", "This trip was cancelled, so no fee can be invoiced.");
            }
            if (jdbc.queryForObject("select count(*) from trip t join workflow_request w on w.tenant_id = t.tenant_id and w.id = t.workflow_request_id where t.id = ? and w.status <> 'APPROVED'", Long.class, id) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "not_approved", "This trip has not been approved yet.");
            }
            if (trip.cost() <= 0) {
                throw ApiException.badRequest("no_fee", "This trip has no fee.");
            }
            if (req.dueOn().isAfter(trip.on())) {
                throw ApiException.badRequest("due_after_trip", "The fee must be due on or before the day of the trip.");
            }
            String batchKey = "trip-" + id;
            List<UUID> students = jdbc.queryForList("""
                select p.student_person_id from trip_participant p
                 where p.trip_id = ? and p.status = 'INVITED'
                   and coalesce((select c.decision from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id
                                  order by c.decided_at desc, c.id limit 1), 'NONE') = 'GIVEN'
                 order by p.student_person_id
                """, UUID.class, id);
            int without = jdbc.queryForObject("select count(*) from trip_participant where trip_id = ? and status = 'INVITED'", Integer.class, id) - students.size();
            int invoiced = 0;
            int already = 0;
            try {
                for (UUID student : students) {
                    if (jdbc.queryForObject("select count(*) from invoice where batch_key = ? and student_person_id = ?", Integer.class, batchKey, student) > 0) {
                        already++;
                        continue;
                    }
                    String number = jdbc.queryForObject("select fee_next_invoice_number(?)", String.class, trip.yearId());
                    UUID invoice = jdbc.queryForObject("""
                        insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, batch_key, issued_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """, UUID.class, ctx.tenant().value(), campusId, trip.yearId(), student, number, req.dueOn(), trip.cost(), batchKey, ctx.actor().personId());
                    jdbc.update("insert into invoice_line (tenant_id, invoice_id, fee_head_id, description, amount_paise) values (?, ?, null, ?, ?)",
                        ctx.tenant().value(), invoice, "Trip: " + trip.name(), trip.cost());
                    invoiced++;
                }
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "invoicing_failed", "The fee could not be invoiced. Try again, and check the trip list.");
            }
            audit.write(jdbc, ctx, "trip.fee_invoiced", "trip", id.toString(), "SUCCESS", null,
                Map.of("invoiced", invoiced, "alreadyInvoiced", already, "withoutConsent", without));
            return new InvoiceTripResult(invoiced, already, without, (long) invoiced * trip.cost());
        });
    }

    // ---- consent ---------------------------------------------------------------------------------------------

    @PostMapping("/trips/{id}/consent")
    public ConsentView consent(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ConsentCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), req.studentId()).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.CONSENT_GIVE, Resource.ordinary("trip", id, path, req.studentId()));
            boolean earlier = jdbc.queryForObject("select count(*) from trip_consent where trip_id = ? and student_person_id = ?", Long.class, id, req.studentId()) > 0;
            try {
                jdbc.update("insert into trip_consent (tenant_id, trip_id, student_person_id, guardian_person_id, decision, note, signed_name, medical_declaration, emergency_phone) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.studentId(), ctx.actor().personId(), req.decision(), req.note() == null ? null : req.note().trim(),
                    blank(req.signedName()), blank(req.medicalDeclaration()), blank(req.emergencyPhone()));
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("not been approved")) {
                    throw new ApiException(HttpStatus.CONFLICT, "not_approved", "This trip has not been approved yet.");
                }
                if (m.contains("deadline")) {
                    throw new ApiException(HttpStatus.CONFLICT, "deadline_passed", "The consent deadline for this trip has passed. Please contact the school.");
                }
                if (m.contains("declaration") || m.contains("sign with") || m.contains("phone number")) {
                    throw ApiException.badRequest("declaration_needed", m.contains("only a consent")
                        ? "A declaration goes only with a consent for a trip that asks for one."
                        : "This trip needs your full name as a signature, a medical declaration (write none if there is nothing) and a phone number for the day.");
                }
                if (m.contains("not open")) {
                    throw new ApiException(HttpStatus.CONFLICT, "trip_closed", "This trip is no longer open.");
                }
                throw ApiException.notFound();
            }
            audit.write(jdbc, ctx, "trip.consent_" + req.decision().toLowerCase(), "trip", id.toString(), "SUCCESS", null, Map.of("studentId", req.studentId().toString()));
            return new ConsentView(id, req.studentId(), req.decision(), earlier);
        });
    }

    @GetMapping("/students/{studentId}/trips")
    public List<ChildTrip> child(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.TRIP_READ, Resource.ordinary("trip", studentId, path, studentId));
            LocalDate today = LocalDate.now(IST);
            return jdbc.query("""
                select t.id, t.name, t.destination, t.trip_date, t.cost_paise, t.consent_deadline, t.status,
                       coalesce((select c.decision from trip_consent c where c.trip_id = t.id and c.student_person_id = p.student_person_id
                                  order by c.decided_at desc, c.id limit 1), 'NONE'), t.requires_declaration
                  from trip_participant p join trip t on t.tenant_id = p.tenant_id and t.id = p.trip_id
                 where p.student_person_id = ? and p.status = 'INVITED' and t.status <> 'CANCELLED' and t.trip_date >= ? - 30
                   and (t.workflow_request_id is null or exists (select 1 from workflow_request w where w.tenant_id = t.tenant_id and w.id = t.workflow_request_id and w.status = 'APPROVED'))
                 order by t.trip_date
                """, (rs, i) -> new ChildTrip(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class),
                    rs.getLong(5), rs.getObject(6, LocalDate.class), rs.getString(7), rs.getString(8),
                    "PLANNED".equals(rs.getString(7)) && !today.isAfter(rs.getObject(6, LocalDate.class)), rs.getBoolean(9)), studentId, today);
        });
    }

    // ---- headcount -------------------------------------------------------------------------------------------

    @PostMapping("/trips/{id}/headcount")
    public HeadcountResult headcount(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody HeadcountCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = tripCampus(jdbc, id);
            authz.requireOrNotFound(jdbc, ctx, Permission.TRIP_HEADCOUNT, Resource.ordinary("trip", id, access.campusPath(jdbc, ctx, campusId), null));
            int n;
            try {
                n = jdbc.update("""
                    insert into trip_headcount (tenant_id, trip_id, student_person_id, checkpoint, recorded_by) values (?, ?, ?, ?, ?)
                    on conflict (tenant_id, trip_id, student_person_id, checkpoint) do nothing
                    """, ctx.tenant().value(), id, req.studentId(), req.checkpoint(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("consent")) {
                    throw ApiException.badRequest("no_consent", "This child does not have a guardian's consent for the trip.");
                }
                if (m.contains("departed")) {
                    throw ApiException.badRequest("not_departed", "Record that the child left before recording their return.");
                }
                if (m.contains("not started")) {
                    throw ApiException.badRequest("not_started", "The trip has not started yet.");
                }
                throw ApiException.badRequest("trip_cancelled", "This trip was cancelled.");
            }
            return new HeadcountResult(req.studentId(), req.checkpoint(), n == 0);
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private static final String VIEW_SQL = """
        select t.id, t.name, t.destination, t.trip_date, t.cost_paise, t.consent_deadline, t.capacity, t.status,
               (select count(*) from trip_participant p where p.trip_id = t.id and p.status = 'INVITED'),
               (select count(*) from trip_participant p where p.trip_id = t.id and p.status = 'INVITED'
                   and (select c.decision from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id order by c.decided_at desc, c.id limit 1) = 'GIVEN'),
               (select count(*) from trip_participant p where p.trip_id = t.id and p.status = 'INVITED'
                   and (select c.decision from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id order by c.decided_at desc, c.id limit 1) = 'DECLINED'),
               (select count(*) from trip_headcount h where h.trip_id = t.id and h.checkpoint = 'DEPARTED'),
               (select count(*) from trip_headcount h where h.trip_id = t.id and h.checkpoint = 'RETURNED'),
               (select w.status from workflow_request w where w.tenant_id = t.tenant_id and w.id = t.workflow_request_id)
          from trip t
        """;

    private static final org.springframework.jdbc.core.RowMapper<TripView> VIEW = (rs, i) -> new TripView(rs.getObject(1, UUID.class), rs.getString(2),
        rs.getString(3), rs.getObject(4, LocalDate.class), rs.getLong(5), rs.getObject(6, LocalDate.class), (Integer) rs.getObject(7), rs.getString(8),
        rs.getInt(9), rs.getInt(10), rs.getInt(11), rs.getInt(12), rs.getInt(13), rs.getString(14));

    private TripView one(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(VIEW_SQL + " where t.id = ?", VIEW, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private UUID tripCampus(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id from trip where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void read(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.TRIP_READ, Resource.ordinary("trip", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.TRIP_MANAGE, Resource.ordinary("trip", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
