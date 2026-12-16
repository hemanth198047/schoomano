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
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Attendance by lesson (M06). The daily class register is unchanged; here the teacher taking a lesson (or the substitute for that
 * day, or the office) records who is in the room, and a guardian can see their own child's lessons next to the day's mark.
 */
@RestController
@RequestMapping("/api/v1")
public class PeriodAttendanceController {

    private static final ZoneId SCHOOL_ZONE = ZoneId.of("Asia/Kolkata");
    private static final Set<String> STATUSES = Set.of("PRESENT", "ABSENT", "LATE");
    private static final int MAX_DAYS = 92;

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;
    private final Clock clock;

    public PeriodAttendanceController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes, Clock clock) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
        this.clock = clock;
    }

    public record Lesson(UUID periodId, int ordinal, String label, String startsAt, String endsAt, String subject, String teacher,
                         boolean substituted, boolean taken, boolean mayMark) { }

    public record Pupil(UUID id, String name) { }

    public record Mark(UUID periodId, UUID studentId, String status) { }

    public record Day(UUID sectionId, String sectionLabel, LocalDate date, List<Lesson> lessons, List<Pupil> students, List<Mark> marks) { }

    public record MarkRequest(@NotNull UUID studentId, @NotBlank String status) { }

    public record BatchRequest(@NotNull LocalDate date, @NotNull UUID periodId, @NotNull @Size(min = 1, max = 200) List<@Valid MarkRequest> marks) { }

    public record ChildLesson(LocalDate date, int ordinal, String label, String subject, String status, String dayStatus) { }

    public record ChildLessons(UUID studentId, LocalDate from, LocalDate to, List<ChildLesson> lessons, int missed, int late,
                               int missedWhilePresentForTheDay) { }

    @GetMapping("/sections/{sectionId}/period-attendance")
    public Day day(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam(required = false) LocalDate date) {
        LocalDate d = date != null ? date : LocalDate.now(clock.withZone(SCHOOL_ZONE));
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = sectionPath(jdbc, ctx, sectionId);
            authz.requireOrNotFound(jdbc, ctx, Permission.ATTENDANCE_READ, Resource.ordinary("attendance", sectionId, path, null));
            boolean office = isOffice(jdbc, ctx);
            String label = jdbc.queryForObject("select g.name || ' ' || s.code from class_section s join grade_level g on g.id = s.grade_level_id where s.id = ?",
                String.class, sectionId);
            UUID me = ctx.actor().personId();
            List<Lesson> lessons = jdbc.query("""
                select p.id, p.ordinal, p.label, to_char(p.starts_at, 'HH24:MI'), to_char(p.ends_at, 'HH24:MI'), s.name,
                       trim(t.given_name || ' ' || coalesce(t.family_name, '')), sub.id is not null, t.id,
                       exists (select 1 from period_attendance a where a.class_section_id = e.class_section_id and a.on_date = ? and a.period_id = p.id)
                  from timetable_entry e
                  join period p on p.id = e.period_id
                  join subject s on s.id = e.subject_id
                  left join substitution sub on sub.timetable_entry_id = e.id and sub.on_date = ?
                  join person t on t.id = coalesce(sub.substitute_person_id, e.teacher_person_id)
                 where e.class_section_id = ? and e.day_of_week = ?
                 order by p.ordinal
                """, (rs, i) -> new Lesson(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                    rs.getString(7), rs.getBoolean(8), rs.getBoolean(10), office || me.equals(rs.getObject(9, UUID.class))),
                d, d, sectionId, d.getDayOfWeek().getValue());
            List<Pupil> students = jdbc.query("""
                select p.id, trim(p.given_name || ' ' || coalesce(p.family_name, ''))
                  from student_enrollment e join person p on p.id = e.student_person_id
                 where e.class_section_id = ? and e.status = 'ENROLLED' order by p.given_name, p.family_name
                """, (rs, i) -> new Pupil(rs.getObject(1, UUID.class), rs.getString(2)), sectionId);
            List<Mark> marks = jdbc.query("select period_id, student_person_id, status from period_attendance where class_section_id = ? and on_date = ?",
                (rs, i) -> new Mark(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)), sectionId, d);
            return new Day(sectionId, label, d, lessons, students, marks);
        });
    }

    @PostMapping("/sections/{sectionId}/period-attendance")
    public Day mark(RequestContext ctx, @PathVariable UUID sectionId, @Valid @RequestBody BatchRequest req) {
        Set<UUID> seen = new HashSet<>();
        for (MarkRequest m : req.marks()) {
            if (!STATUSES.contains(m.status())) {
                throw ApiException.badRequest("invalid_status", "Status must be PRESENT, ABSENT or LATE.");
            }
            if (!seen.add(m.studentId())) {
                throw ApiException.badRequest("duplicate_student", "A student appears twice.");
            }
        }
        guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = sectionPath(jdbc, ctx, sectionId);
            authz.requireOrNotFound(jdbc, ctx, Permission.ATTENDANCE_READ, Resource.ordinary("attendance", sectionId, path, null));
            // The office corrects; a teacher marks. Which one applies depends on the person's roles.
            authz.requireOrForbidden(jdbc, ctx, isOffice(jdbc, ctx) ? Permission.ATTENDANCE_CORRECT : Permission.ATTENDANCE_MARK,
                Resource.ordinary("attendance", sectionId, path, null));
            List<UUID> teachers = jdbc.queryForList("""
                select coalesce(sub.substitute_person_id, e.teacher_person_id)
                  from timetable_entry e left join substitution sub on sub.timetable_entry_id = e.id and sub.on_date = ?
                 where e.class_section_id = ? and e.period_id = ? and e.day_of_week = ?
                """, UUID.class, req.date(), sectionId, req.periodId(), req.date().getDayOfWeek().getValue());
            if (teachers.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT, "no_lesson", "This class has no lesson then.");
            }
            if (!isOffice(jdbc, ctx) && !teachers.get(0).equals(ctx.actor().personId())) {
                throw ApiException.forbidden("Only the teacher taking this lesson, or the office, can mark it.");
            }
            Set<UUID> enrolled = new HashSet<>(jdbc.queryForList(
                "select student_person_id from student_enrollment where class_section_id = ? and status = 'ENROLLED'", UUID.class, sectionId));
            for (MarkRequest m : req.marks()) {
                if (!enrolled.contains(m.studentId())) {
                    throw new ApiException(HttpStatus.CONFLICT, "attendance_rejected", "A student here is not in this class.");
                }
                jdbc.update("""
                    insert into period_attendance (tenant_id, class_section_id, on_date, period_id, student_person_id, status, marked_by)
                    values (?, ?, ?, ?, ?, ?, ?)
                    on conflict (tenant_id, class_section_id, on_date, period_id, student_person_id)
                    do update set status = excluded.status, marked_by = excluded.marked_by, marked_at = now()
                     where period_attendance.status is distinct from excluded.status
                    """, ctx.tenant().value(), sectionId, req.date(), req.periodId(), m.studentId(), m.status(), ctx.actor().personId());
            }
            audit.write(jdbc, ctx, "attendance.lesson_marked", "class_section", sectionId.toString(), "SUCCESS", null,
                Map.of("date", req.date().toString(), "periodId", req.periodId().toString(), "students", req.marks().size()));
            return null;
        }));
        return day(ctx, sectionId, req.date());
    }

    /** A guardian (or staff in scope) sees one child's lessons, with the day's mark beside each so a missed lesson stands out. */
    @GetMapping("/students/{studentId}/period-attendance")
    public ChildLessons forStudent(RequestContext ctx, @PathVariable UUID studentId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw ApiException.badRequest("invalid_range", "Choose a range of at most " + MAX_DAYS + " days.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.ATTENDANCE_READ, Resource.ordinary("attendance", null, path, studentId));
            List<ChildLesson> rows = jdbc.query("""
                select a.on_date, p.ordinal, p.label, coalesce(s.name, ''), a.status,
                       (select m.status from attendance_mark m join attendance_session x on x.id = m.session_id
                         where m.student_person_id = a.student_person_id and x.class_section_id = a.class_section_id and x.on_date = a.on_date)
                  from period_attendance a
                  join period p on p.id = a.period_id
                  left join timetable_entry e on e.class_section_id = a.class_section_id and e.period_id = a.period_id
                                             and e.day_of_week = extract(isodow from a.on_date)::int
                  left join subject s on s.id = e.subject_id
                 where a.student_person_id = ? and a.on_date between ? and ?
                 order by a.on_date, p.ordinal
                """, (rs, i) -> new ChildLesson(rs.getObject(1, LocalDate.class), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)),
                studentId, from, to);
            int missed = (int) rows.stream().filter(r -> r.status().equals("ABSENT")).count();
            int late = (int) rows.stream().filter(r -> r.status().equals("LATE")).count();
            int whilePresent = (int) rows.stream().filter(r -> r.status().equals("ABSENT") && ("PRESENT".equals(r.dayStatus()) || "LATE".equals(r.dayStatus()))).count();
            return new ChildLessons(studentId, from, to, rows, missed, late, whilePresent);
        });
    }

    private static boolean isOffice(JdbcTemplate jdbc, RequestContext ctx) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (select 1 from role_grant g where g.person_id = ? and g.role_key in ('group_admin', 'campus_admin', 'principal')
                              and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now()))
            """, Boolean.class, ctx.actor().personId()));
    }

    private ScopePath sectionPath(JdbcTemplate jdbc, RequestContext ctx, UUID sectionId) {
        UUID yearId = jdbc.queryForList("select academic_year_id from class_section where id = ?", UUID.class, sectionId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
        AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
        return access.campusPath(jdbc, ctx, year.campusId());
    }

    private static <T> T guarded(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataIntegrityViolationException e) {
            String raw = e.getMostSpecificCause().getMessage();
            String first = raw == null ? "" : raw.lines().findFirst().orElse("");
            String message = "That change is not allowed.";
            if (first.startsWith("ERROR: ") && first.length() > 7) {
                String text = first.substring(7).trim();
                message = Character.toUpperCase(text.charAt(0)) + text.substring(1) + ".";
            }
            throw new ApiException(HttpStatus.CONFLICT, "attendance_rejected", message);
        }
    }
}
