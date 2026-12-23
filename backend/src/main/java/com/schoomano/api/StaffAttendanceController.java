package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** B151 staff attendance (M16): HR keeps a daily register of the campus's staff and reads a month's summary. */
@RestController
@RequestMapping("/api/v1")
public class StaffAttendanceController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public StaffAttendanceController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record Mark(@NotNull UUID personId, @NotNull @Pattern(regexp = "PRESENT|LATE|HALF_DAY|ABSENT|ON_LEAVE") String status,
                       @Size(max = 300) String note) { }

    public record MarkRequest(@NotNull LocalDate date, @NotEmpty @Size(max = 300) List<@Valid Mark> marks) { }

    public record Row(UUID personId, String name, String designation, String status, String note, boolean approvedLeave) { }

    public record SummaryRow(UUID personId, String name, int present, int late, int halfDays, int absent, int onLeave) { }

    @GetMapping("/campuses/{campusId}/staff-attendance")
    public List<Row> day(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate date) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.HR_READ, Resource.ordinary("staff_attendance", null, access.campusPath(jdbc, ctx, campusId), null));
            return jdbc.query("""
                select s.person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.designation, a.status, a.note,
                       exists (select 1 from leave_request l where l.person_id = s.person_id and l.status = 'APPROVED'
                                and ? between l.from_date and l.to_date)
                  from staff_profile s
                  join person p on p.tenant_id = s.tenant_id and p.id = s.person_id
                  left join staff_attendance a on a.tenant_id = s.tenant_id and a.person_id = s.person_id and a.on_date = ?
                 where s.campus_id = ? and s.joined_on <= ? and (s.left_on is null or s.left_on >= ?)
                 order by 2
                """, (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBoolean(6)),
                date, date, campusId, date, date);
        });
    }

    @PutMapping("/campuses/{campusId}/staff-attendance")
    public Map<String, Object> mark(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody MarkRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.HR_MANAGE, Resource.ordinary("staff_attendance", null, access.campusPath(jdbc, ctx, campusId), null));
            int saved = 0;
            for (Mark m : req.marks()) {
                try {
                    jdbc.update("""
                        insert into staff_attendance (tenant_id, campus_id, person_id, on_date, status, note, marked_by)
                        values (?, ?, ?, ?, ?, ?, ?)
                        on conflict (tenant_id, person_id, on_date) do update
                           set status = excluded.status, note = excluded.note, marked_by = excluded.marked_by
                        """, ctx.tenant().value(), campusId, m.personId(), req.date(), m.status(),
                        m.note() == null || m.note().isBlank() ? null : m.note().trim(), ctx.actor().personId());
                    saved++;
                } catch (DataIntegrityViolationException e) {
                    String raw = String.valueOf(e.getMostSpecificCause().getMessage());
                    String first = raw.lines().findFirst().orElse("");
                    String why = first.startsWith("ERROR: ") && first.length() > 7 && !first.contains("violates")
                        ? Character.toUpperCase(first.charAt(7)) + first.substring(8) + "."
                        : "That mark is not allowed for this person and day.";
                    throw new ApiException(HttpStatus.CONFLICT, "attendance_rejected", why);
                }
            }
            audit.write(jdbc, ctx, "hr.staff_attendance_marked", "campus", campusId.toString(), "SUCCESS", null,
                Map.of("date", req.date().toString(), "marks", saved));
            return Map.of("saved", saved);
        });
    }

    @GetMapping("/campuses/{campusId}/staff-attendance/summary")
    public List<SummaryRow> summary(RequestContext ctx, @PathVariable UUID campusId, @RequestParam String month) {
        YearMonth ym;
        try {
            ym = YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest("invalid_month", "Use a month like 2027-01.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            authz.requireOrNotFound(jdbc, ctx, Permission.HR_READ, Resource.ordinary("staff_attendance", null, access.campusPath(jdbc, ctx, campusId), null));
            return jdbc.query("""
                select s.person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')),
                       count(*) filter (where a.status = 'PRESENT'), count(*) filter (where a.status = 'LATE'),
                       count(*) filter (where a.status = 'HALF_DAY'), count(*) filter (where a.status = 'ABSENT'),
                       count(*) filter (where a.status = 'ON_LEAVE')
                  from staff_profile s
                  join person p on p.tenant_id = s.tenant_id and p.id = s.person_id
                  left join staff_attendance a on a.tenant_id = s.tenant_id and a.person_id = s.person_id and a.on_date between ? and ?
                 where s.campus_id = ?
                 group by s.person_id, p.given_name, p.family_name
                 order by 2
                """, (rs, i) -> new SummaryRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7)),
                ym.atDay(1), ym.atEndOfMonth(), campusId);
        });
    }
}
