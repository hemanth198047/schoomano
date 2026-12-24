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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M18 co-curricular. Campus administrators run clubs, sports and arts activities with an optional seat limit and put
 * enrolled students in them; whoever leads a session records who came. Membership is made and withdrawn, attendance is
 * permanent and idempotent, and a guardian sees their own child's activities and attendance.
 */
@RestController
@RequestMapping("/api/v1")
public class ActivityController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;

    public ActivityController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record ActivityCreate(@NotBlank @Size(min = 2, max = 80) String name, @NotNull @Pattern(regexp = "CLUB|SPORT|ARTS|OTHER") String kind,
                                 @Min(1) @Max(500) Integer capacity, @Size(min = 2, max = 80) String leadName, Boolean requiresConsent) { }

    public record ActivityView(UUID id, String name, String kind, Integer capacity, String leadName, String status, int members, int sessions,
                               long feePaise, boolean requiresConsent) { }

    public record MemberCreate(@NotNull UUID studentId) { }

    public record MemberView(UUID id, UUID studentId, String name, LocalDate joinedOn) { }

    public record WaitlistView(UUID id, UUID studentId, String name, int position, java.time.OffsetDateTime addedAt) { }

    public record SessionCreate(@NotNull LocalDate sessionDate, @Size(min = 2, max = 200) String topic) { }

    public record SessionView(UUID id, LocalDate sessionDate, String topic, int present, int absent) { }

    public record Mark(@NotNull UUID studentId, boolean present) { }

    public record MarkBatch(@NotEmpty @Size(max = 200) List<@Valid Mark> marks) { }

    public record MarkResult(int recorded, int alreadyRecorded) { }

    public record AttendanceView(UUID studentId, String name, boolean present) { }

    /** Leave a field out to keep it. An empty lead name clears it. The seat limit can be raised, or lowered down to the current members. */
    public record ActivityChange(@Min(1) @Max(500) Integer capacity, @Size(max = 80) String leadName,
                                 @Min(0) @Max(10000000) Long feePaise) { }

    public record InvoiceActivity(@NotNull LocalDate dueOn) { }

    public record InvoiceActivityResult(int invoiced, int alreadyInvoiced, long totalPaise) { }

    public record AchievementCreate(@NotNull UUID studentId, @NotBlank @Size(min = 3, max = 120) String title,
                                    @NotNull @Pattern(regexp = "SCHOOL|DISTRICT|STATE|NATIONAL|INTERNATIONAL") String level,
                                    @NotNull LocalDate achievedOn, @Size(max = 300) String note) { }

    public record AchievementVoid(@NotBlank @Size(min = 10, max = 300) String reason) { }

    public record AchievementView(UUID id, UUID activityId, String activityName, UUID studentId, String studentName, String title,
                                  String level, LocalDate achievedOn, String note, boolean voided, String voidReason) { }

    public record ChildActivity(UUID activityId, String name, String kind, String leadName, LocalDate joinedOn, int sessions, int attended) { }

    public record ReportRow(UUID id, String name, String kind, String status, int members, int waiting, int sessions,
                            Integer attendancePercent, int achievements, int lowAttendance) { }

    public record ParticipationRow(UUID studentId, String name, LocalDate joinedOn, int sessions, int attended, Integer percent) { }

    // ---- activities ------------------------------------------------------------------------------------------

    @PostMapping("/academic-years/{yearId}/activities")
    @ResponseStatus(HttpStatus.CREATED)
    public ActivityView create(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody ActivityCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            manage(jdbc, ctx, year.campusId());
            try {
                UUID id = jdbc.queryForObject("""
                    insert into activity (tenant_id, campus_id, academic_year_id, name, kind, capacity, lead_name, requires_consent) values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), year.campusId(), yearId, req.name().trim(), req.kind(), req.capacity(),
                    req.leadName() == null ? null : req.leadName().trim(), Boolean.TRUE.equals(req.requiresConsent()));
                audit.write(jdbc, ctx, "activity.created", "activity", id.toString(), "SUCCESS", null, Map.of());
                return one(jdbc, id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_activity", "This year already has an activity with that name.");
            }
        });
    }

    @GetMapping("/academic-years/{yearId}/activities")
    public List<ActivityView> list(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            read(jdbc, ctx, year.campusId());
            return jdbc.query(VIEW_SQL + " where a.academic_year_id = ? order by a.status, a.name", VIEW, yearId);
        });
    }

    /** B153: one line per activity for the year: members, sessions, how well they are attended, achievements. */
    @GetMapping("/academic-years/{yearId}/activities/report")
    public List<ReportRow> report(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            read(jdbc, ctx, year.campusId());
            return jdbc.query("""
                select a.id, a.name, a.kind, a.status,
                       (select count(*) from activity_member m where m.activity_id = a.id and m.status = 'ACTIVE'),
                       (select count(*) from activity_waitlist w where w.activity_id = a.id and w.status = 'WAITING'),
                       (select count(*) from activity_session s where s.activity_id = a.id),
                       (select case when count(*) = 0 then null else round(100.0 * count(*) filter (where t.present) / count(*))::int end
                          from activity_attendance t join activity_session s on s.tenant_id = t.tenant_id and s.id = t.session_id
                         where s.activity_id = a.id),
                       (select count(*) from activity_achievement x where x.activity_id = a.id and x.voided_at is null),
                       (select count(*) from (
                          select m.student_person_id
                            from activity_member m
                            join activity_attendance t on t.tenant_id = m.tenant_id and t.student_person_id = m.student_person_id
                            join activity_session s on s.tenant_id = t.tenant_id and s.id = t.session_id and s.activity_id = a.id
                           where m.activity_id = a.id and m.status = 'ACTIVE'
                           group by m.student_person_id
                          having count(*) >= 3 and 100.0 * count(*) filter (where t.present) / count(*) < 60) low)
                  from activity a where a.academic_year_id = ? order by a.status, a.name
                """, (rs, i) -> new ReportRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getInt(5), rs.getInt(6), rs.getInt(7), (Integer) rs.getObject(8), rs.getInt(9), rs.getInt(10)), yearId);
        });
    }

    /** B153: how often each current member attended this activity's sessions. */
    @GetMapping("/activities/{id}/participation")
    public List<ParticipationRow> participation(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, activityCampus(jdbc, id));
            return jdbc.query("""
                select m.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), m.joined_on,
                       count(t.id), count(t.id) filter (where t.present)
                  from activity_member m join person p on p.tenant_id = m.tenant_id and p.id = m.student_person_id
                  left join activity_session s on s.tenant_id = m.tenant_id and s.activity_id = m.activity_id
                  left join activity_attendance t on t.tenant_id = s.tenant_id and t.session_id = s.id and t.student_person_id = m.student_person_id
                 where m.activity_id = ? and m.status = 'ACTIVE'
                 group by m.student_person_id, 2, m.joined_on order by 2
                """, (rs, i) -> new ParticipationRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class),
                    rs.getInt(4), rs.getInt(5), rs.getInt(4) == 0 ? null : (int) Math.round(100.0 * rs.getInt(5) / rs.getInt(4))), id);
        });
    }

    @PatchMapping("/activities/{id}")
    public ActivityView change(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ActivityChange req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, activityCampus(jdbc, id));
            if (req.leadName() != null && !req.leadName().isBlank() && req.leadName().trim().length() < 2) {
                throw ApiException.badRequest("invalid_lead", "The lead's name needs at least two letters.");
            }
            int n;
            try {
                n = jdbc.update("""
                    update activity set capacity = coalesce(?, capacity), fee_paise = coalesce(?, fee_paise),
                           lead_name = case when ?::text is null then lead_name else nullif(btrim(?::text), '') end
                     where id = ? and status = 'OPEN'
                    """, req.capacity(), req.feePaise(), req.leadName(), req.leadName(), id);
            } catch (DataIntegrityViolationException e) {
                String why = String.valueOf(e.getMostSpecificCause().getMessage());
                throw new ApiException(HttpStatus.CONFLICT, why.contains("invoiced") ? "fee_fixed" : "below_members",
                    why.contains("invoiced") ? "Members have been invoiced, so the fee can no longer change."
                        : "The limit cannot be lower than the number of members.");
            }
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "activity_closed", "A closed activity cannot be changed.");
            }
            audit.write(jdbc, ctx, "activity.changed", "activity", id.toString(), "SUCCESS", null,
                Map.of("capacityChanged", req.capacity() != null, "leadChanged", req.leadName() != null));
            return one(jdbc, id);
        });
    }

    /**
     * Invoices the activity fee to every active member, one invoice each. A second request skips members already invoiced.
     * Billing is a fee action, so it needs FEE_MANAGE at the campus.
     */
    @PostMapping("/activities/{id}/invoices")
    public InvoiceActivityResult invoiceFee(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody InvoiceActivity req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = activityCampus(jdbc, id);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_MANAGE, Resource.ordinary("invoice", null, access.campusPath(jdbc, ctx, campusId), null));
            record Row(String name, long fee, String status, UUID yearId) { }
            Row a = jdbc.queryForObject("select name, fee_paise, status, academic_year_id from activity where id = ?",
                (rs, i) -> new Row(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getObject(4, UUID.class)), id);
            if (a.fee() <= 0) {
                throw ApiException.badRequest("no_fee", "This activity has no fee.");
            }
            String batchKey = "activity-" + id;
            List<UUID> students = jdbc.queryForList("select student_person_id from activity_member where activity_id = ? and status = 'ACTIVE' order by student_person_id",
                UUID.class, id);
            int invoiced = 0;
            int already = 0;
            try {
                for (UUID student : students) {
                    if (jdbc.queryForObject("select count(*) from invoice where batch_key = ? and student_person_id = ?", Integer.class, batchKey, student) > 0) {
                        already++;
                        continue;
                    }
                    String number = jdbc.queryForObject("select fee_next_invoice_number(?)", String.class, a.yearId());
                    UUID invoice = jdbc.queryForObject("""
                        insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, batch_key, issued_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """, UUID.class, ctx.tenant().value(), campusId, a.yearId(), student, number, req.dueOn(), a.fee(), batchKey, ctx.actor().personId());
                    jdbc.update("insert into invoice_line (tenant_id, invoice_id, fee_head_id, description, amount_paise) values (?, ?, null, ?, ?)",
                        ctx.tenant().value(), invoice, "Activity: " + a.name(), a.fee());
                    invoiced++;
                }
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "invoicing_failed", "The fee could not be invoiced. Try again, and check the member list.");
            }
            audit.write(jdbc, ctx, "activity.fee_invoiced", "activity", id.toString(), "SUCCESS", null, Map.of("invoiced", invoiced, "alreadyInvoiced", already));
            return new InvoiceActivityResult(invoiced, already, (long) invoiced * a.fee());
        });
    }

    @PostMapping("/activities/{id}/close")
    public ActivityView close(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, activityCampus(jdbc, id));
            int n = jdbc.update("update activity set status = 'CLOSED' where id = ? and status = 'OPEN'", id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This activity is already closed.");
            }
            audit.write(jdbc, ctx, "activity.closed", "activity", id.toString(), "SUCCESS", null, Map.of());
            return one(jdbc, id);
        });
    }

    // ---- members ---------------------------------------------------------------------------------------------

    @PostMapping("/activities/{id}/members")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> join(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody MemberCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, activityCampus(jdbc, id));
            try {
                UUID memberId = jdbc.queryForObject("insert into activity_member (tenant_id, activity_id, student_person_id) values (?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), id, req.studentId());
                audit.write(jdbc, ctx, "activity.member_joined", "student", req.studentId().toString(), "SUCCESS", null, Map.of("activityId", id.toString()));
                return Map.of("id", memberId);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("consent needed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "consent_needed", "A guardian has not given consent for this activity yet.");
                }
                if (m.contains("activity full")) {
                    throw new ApiException(HttpStatus.CONFLICT, "activity_full", "This activity has no seats left.");
                }
                if (m.contains("activity_one_active_member")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_member", "This student is already in the activity.");
                }
                if (m.contains("closed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "activity_closed", "This activity is closed.");
                }
                throw ApiException.badRequest("invalid_member", "Only students enrolled in this academic year can join.");
            }
        });
    }

    @GetMapping("/activities/{id}/members")
    public List<MemberView> members(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, activityCampus(jdbc, id));
            return jdbc.query("""
                select m.id, m.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), m.joined_on
                  from activity_member m join person p on p.tenant_id = m.tenant_id and p.id = m.student_person_id
                 where m.activity_id = ? and m.status = 'ACTIVE' order by 3
                """, (rs, i) -> new MemberView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, LocalDate.class)), id);
        });
    }

    @PostMapping("/activity-members/{id}/withdraw")
    public Map<String, String> withdraw(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID activityId = jdbc.query("select activity_id from activity_member where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, activityCampus(jdbc, activityId));
            int n = jdbc.update("update activity_member set status = 'WITHDRAWN', left_on = current_date where id = ? and status = 'ACTIVE'", id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_withdrawn", "This student has already left the activity.");
            }
            audit.write(jdbc, ctx, "activity.member_withdrawn", "activity_member", id.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "WITHDRAWN");
        });
    }

    // ---- waiting list ----------------------------------------------------------------------------------------

    @PostMapping("/activities/{id}/waitlist")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> wait(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody MemberCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, activityCampus(jdbc, id));
            try {
                UUID entry = jdbc.queryForObject("insert into activity_waitlist (tenant_id, activity_id, student_person_id, added_by) values (?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), id, req.studentId(), ctx.actor().personId());
                audit.write(jdbc, ctx, "activity.waitlist_added", "student", req.studentId().toString(), "SUCCESS", null, Map.of("activityId", id.toString()));
                return Map.of("id", entry);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("activity_waitlist_one_waiting")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_waiting", "This student is already on the waiting list.");
                }
                if (m.contains("seats left")) {
                    throw new ApiException(HttpStatus.CONFLICT, "seats_available", "This activity still has seats; add the student directly.");
                }
                if (m.contains("already a member")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_member", "This student is already in the activity.");
                }
                if (m.contains("closed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "activity_closed", "This activity is closed.");
                }
                throw ApiException.badRequest("invalid_member", "Only students enrolled in this academic year can wait.");
            }
        });
    }

    @GetMapping("/activities/{id}/waitlist")
    public List<WaitlistView> waitlist(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, activityCampus(jdbc, id));
            return jdbc.query("""
                select w.id, w.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')),
                       row_number() over (order by w.added_at, w.id), w.added_at
                  from activity_waitlist w join person p on p.tenant_id = w.tenant_id and p.id = w.student_person_id
                 where w.activity_id = ? and w.status = 'WAITING' order by w.added_at, w.id
                """, (rs, i) -> new WaitlistView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4),
                    rs.getObject(5, java.time.OffsetDateTime.class)), id);
        });
    }

    /** The first in line takes the seat that opened; nobody jumps the queue. */
    @PostMapping("/activity-waitlist/{id}/promote")
    public Map<String, UUID> promote(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            var row = jdbc.query("select activity_id, student_person_id, status, added_at from activity_waitlist where id = ?",
                (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getTimestamp(4)}, id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            UUID activityId = (UUID) row[0];
            UUID studentId = (UUID) row[1];
            manage(jdbc, ctx, activityCampus(jdbc, activityId));
            if (!"WAITING".equals(row[2])) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This waiting list entry is already closed.");
            }
            Boolean first = jdbc.queryForObject("""
                select not exists (select 1 from activity_waitlist o where o.activity_id = ? and o.status = 'WAITING'
                                      and (o.added_at, o.id) < (select added_at, id from activity_waitlist where id = ?))
                """, Boolean.class, activityId, id);
            if (!Boolean.TRUE.equals(first)) {
                throw new ApiException(HttpStatus.CONFLICT, "not_first_in_line", "Someone is ahead of this student on the waiting list.");
            }
            UUID memberId;
            try {
                memberId = jdbc.queryForObject("insert into activity_member (tenant_id, activity_id, student_person_id) values (?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), activityId, studentId);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("consent needed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "consent_needed", "A guardian has not given consent for this activity yet.");
                }
                if (m.contains("activity full")) {
                    throw new ApiException(HttpStatus.CONFLICT, "activity_full", "This activity has no seats left.");
                }
                if (m.contains("activity_one_active_member")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_member", "This student is already in the activity.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "activity_closed", "This activity is closed.");
            }
            jdbc.update("update activity_waitlist set status = 'PROMOTED', closed_by = ?, closed_at = now() where id = ?", ctx.actor().personId(), id);
            audit.write(jdbc, ctx, "activity.waitlist_promoted", "student", studentId.toString(), "SUCCESS", null, Map.of("activityId", activityId.toString()));
            return Map.of("memberId", memberId);
        });
    }

    @PostMapping("/activity-waitlist/{id}/remove")
    public Map<String, String> unwait(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID activityId = jdbc.query("select activity_id from activity_waitlist where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, activityCampus(jdbc, activityId));
            int n = jdbc.update("update activity_waitlist set status = 'REMOVED', closed_by = ?, closed_at = now() where id = ? and status = 'WAITING'",
                ctx.actor().personId(), id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_closed", "This waiting list entry is already closed.");
            }
            audit.write(jdbc, ctx, "activity.waitlist_removed", "activity_waitlist", id.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "REMOVED");
        });
    }

    // ---- sessions and attendance -----------------------------------------------------------------------------

    @PostMapping("/activities/{id}/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    public SessionView addSession(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody SessionCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            attend(jdbc, ctx, activityCampus(jdbc, id));
            try {
                UUID sid = jdbc.queryForObject("insert into activity_session (tenant_id, activity_id, session_date, topic) values (?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), id, req.sessionDate(), req.topic() == null ? null : req.topic().trim());
                return new SessionView(sid, req.sessionDate(), req.topic(), 0, 0);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("closed")) {
                    throw new ApiException(HttpStatus.CONFLICT, "activity_closed", "This activity is closed.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_session", "This activity already has a session on that day.");
            }
        });
    }

    @GetMapping("/activities/{id}/sessions")
    public List<SessionView> sessions(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, activityCampus(jdbc, id));
            return jdbc.query("""
                select s.id, s.session_date, s.topic,
                       (select count(*) from activity_attendance t where t.session_id = s.id and t.present),
                       (select count(*) from activity_attendance t where t.session_id = s.id and not t.present)
                  from activity_session s where s.activity_id = ? order by s.session_date desc
                """, (rs, i) -> new SessionView(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3), rs.getInt(4), rs.getInt(5)), id);
        });
    }

    @PostMapping("/activity-sessions/{id}/attendance")
    public MarkResult mark(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody MarkBatch req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID activityId = jdbc.query("select activity_id from activity_session where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            attend(jdbc, ctx, activityCampus(jdbc, activityId));
            int recorded = 0;
            for (Mark m : req.marks()) {
                try {
                    recorded += jdbc.update("""
                        insert into activity_attendance (tenant_id, session_id, student_person_id, present, recorded_by) values (?, ?, ?, ?, ?)
                        on conflict (tenant_id, session_id, student_person_id) do nothing
                        """, ctx.tenant().value(), id, m.studentId(), m.present(), ctx.actor().personId());
                } catch (DataIntegrityViolationException e) {
                    throw ApiException.badRequest("not_a_member", "Everyone marked must have been a member on the day, and the day cannot be in the future.");
                }
            }
            audit.write(jdbc, ctx, "activity.attendance_recorded", "activity_session", id.toString(), "SUCCESS", null, Map.of("count", recorded));
            return new MarkResult(recorded, req.marks().size() - recorded);
        });
    }

    @GetMapping("/activity-sessions/{id}/attendance")
    public List<AttendanceView> attendance(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID activityId = jdbc.query("select activity_id from activity_session where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            read(jdbc, ctx, activityCampus(jdbc, activityId));
            return jdbc.query("""
                select t.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), t.present
                  from activity_attendance t join person p on p.tenant_id = t.tenant_id and p.id = t.student_person_id
                 where t.session_id = ? order by 2
                """, (rs, i) -> new AttendanceView(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3)), id);
        });
    }

    // ---- achievements ----------------------------------------------------------------------------------------

    private static final String ACHIEVEMENT_SQL = """
        select x.id, x.activity_id, a.name, x.student_person_id, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')),
               x.title, x.level, x.achieved_on, x.note, x.voided_at is not null, x.void_reason
          from activity_achievement x join activity a on a.tenant_id = x.tenant_id and a.id = x.activity_id
          join person s on s.tenant_id = x.tenant_id and s.id = x.student_person_id
        """;

    private static final org.springframework.jdbc.core.RowMapper<AchievementView> ACHIEVEMENT = (rs, i) -> new AchievementView(
        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
        rs.getString(6), rs.getString(7), rs.getObject(8, LocalDate.class), rs.getString(9), rs.getBoolean(10), rs.getString(11));

    /** Whoever runs the activity's sessions (or manages activities) records what its members achieve. */
    @PostMapping("/activities/{id}/achievements")
    @ResponseStatus(HttpStatus.CREATED)
    public AchievementView addAchievement(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody AchievementCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = activityCampus(jdbc, id);
            if (!authz.check(jdbc, ctx, Permission.ACTIVITY_MANAGE, Resource.ordinary("activity", null, access.campusPath(jdbc, ctx, campusId), null)).allowed()) {
                attend(jdbc, ctx, campusId);
            }
            UUID created;
            try {
                created = jdbc.queryForObject("""
                    insert into activity_achievement (tenant_id, activity_id, student_person_id, title, level, achieved_on, note, recorded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), id, req.studentId(), req.title().trim(), req.level(), req.achievedOn(),
                    req.note() == null || req.note().isBlank() ? null : req.note().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_achievement",
                    "The student must have been a member of this activity on that date, and the date cannot be in the future.");
            }
            audit.write(jdbc, ctx, "activity.achievement_recorded", "student", req.studentId().toString(), "SUCCESS", null,
                Map.of("activityId", id.toString(), "level", req.level()));
            return jdbc.queryForObject(ACHIEVEMENT_SQL + " where x.id = ?", ACHIEVEMENT, created);
        });
    }

    @GetMapping("/activities/{id}/achievements")
    public List<AchievementView> achievements(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, activityCampus(jdbc, id));
            return jdbc.query(ACHIEVEMENT_SQL + " where x.activity_id = ? order by x.achieved_on desc, x.recorded_at desc", ACHIEVEMENT, id);
        });
    }

    @PostMapping("/activity-achievements/{id}/void")
    public AchievementView voidAchievement(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody AchievementVoid req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = jdbc.query("select a.campus_id from activity_achievement x join activity a on a.id = x.activity_id where x.id = ?",
                (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, campusId);
            int n = jdbc.update("update activity_achievement set voided_at = now(), voided_by = ?, void_reason = ? where id = ? and voided_at is null",
                ctx.actor().personId(), req.reason().trim(), id);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_voided", "This achievement was already voided.");
            }
            audit.write(jdbc, ctx, "activity.achievement_voided", "activity_achievement", id.toString(), "SUCCESS", null, Map.of());
            return jdbc.queryForObject(ACHIEVEMENT_SQL + " where x.id = ?", ACHIEVEMENT, id);
        });
    }

    /** A child's achievements, for the guardians and the staff who may see the child. Voided entries are left out. */
    @GetMapping("/students/{studentId}/achievements")
    public List<AchievementView> childAchievements(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("activity", studentId, path, studentId));
            return jdbc.query(ACHIEVEMENT_SQL + " where x.student_person_id = ? and x.voided_at is null order by x.achieved_on desc, x.recorded_at desc",
                ACHIEVEMENT, studentId);
        });
    }

    // ---- a child's activities --------------------------------------------------------------------------------

    @GetMapping("/students/{studentId}/activities")
    public List<ChildActivity> child(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("activity", studentId, path, studentId));
            return jdbc.query("""
                select a.id, a.name, a.kind, a.lead_name, m.joined_on,
                       (select count(*) from activity_attendance t join activity_session s on s.tenant_id = t.tenant_id and s.id = t.session_id
                         where s.activity_id = a.id and t.student_person_id = m.student_person_id),
                       (select count(*) from activity_attendance t join activity_session s on s.tenant_id = t.tenant_id and s.id = t.session_id
                         where s.activity_id = a.id and t.student_person_id = m.student_person_id and t.present)
                  from activity_member m join activity a on a.tenant_id = m.tenant_id and a.id = m.activity_id
                 where m.student_person_id = ? and m.status = 'ACTIVE' order by a.name
                """, (rs, i) -> new ChildActivity(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getObject(5, LocalDate.class), rs.getInt(6), rs.getInt(7)), studentId);
        });
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private static final String VIEW_SQL = """
        select a.id, a.name, a.kind, a.capacity, a.lead_name, a.status,
               (select count(*) from activity_member m where m.activity_id = a.id and m.status = 'ACTIVE'),
               (select count(*) from activity_session s where s.activity_id = a.id), a.fee_paise, a.requires_consent
          from activity a
        """;

    private static final org.springframework.jdbc.core.RowMapper<ActivityView> VIEW = (rs, i) -> new ActivityView(rs.getObject(1, UUID.class),
        rs.getString(2), rs.getString(3), (Integer) rs.getObject(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getInt(8), rs.getLong(9), rs.getBoolean(10));

    private ActivityView one(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(VIEW_SQL + " where a.id = ?", VIEW, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private UUID activityCampus(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id from activity where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void read(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("activity", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_MANAGE, Resource.ordinary("activity", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void attend(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_ATTENDANCE, Resource.ordinary("activity", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
