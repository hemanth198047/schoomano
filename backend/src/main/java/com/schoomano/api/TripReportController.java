package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** M19: one line per trip for the year: who was invited, how they answered, who left and who is still not back. */
@RestController
@RequestMapping("/api/v1")
public class TripReportController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AcademicAccess access;

    public TripReportController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.access = access;
    }

    public record TripLine(UUID tripId, String name, String destination, LocalDate tripDate, String status, long costPaise, int invited,
                           int given, int declined, int noAnswer, int departed, int returned, int notReturned, Integer consentPercent) { }

    public record Totals(int trips, int invited, int given, int declined, int noAnswer, int notReturned) { }

    public record TripReport(List<TripLine> trips, Totals totals) { }

    @GetMapping("/academic-years/{yearId}/trips/report")
    public TripReport report(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            authz.requireOrNotFound(jdbc, ctx, Permission.TRIP_READ, Resource.ordinary("trip", null, access.campusPath(jdbc, ctx, year.campusId()), null));
            List<TripLine> lines = jdbc.query("""
                with answer as (
                  select p.trip_id, p.student_person_id,
                         coalesce((select c.decision from trip_consent c where c.trip_id = p.trip_id and c.student_person_id = p.student_person_id
                                    order by c.decided_at desc, c.id limit 1), 'NONE') as decision,
                         exists (select 1 from trip_headcount h where h.trip_id = p.trip_id and h.student_person_id = p.student_person_id and h.checkpoint = 'DEPARTED') as went,
                         exists (select 1 from trip_headcount h where h.trip_id = p.trip_id and h.student_person_id = p.student_person_id and h.checkpoint = 'RETURNED') as back
                    from trip_participant p where p.status = 'INVITED')
                select t.id, t.name, t.destination, t.trip_date, t.status, t.cost_paise,
                       count(a.student_person_id)::int,
                       (count(*) filter (where a.decision = 'GIVEN'))::int,
                       (count(*) filter (where a.decision = 'DECLINED'))::int,
                       (count(*) filter (where a.decision = 'NONE'))::int,
                       (count(*) filter (where a.went))::int,
                       (count(*) filter (where a.back))::int,
                       (count(*) filter (where a.went and not a.back))::int
                  from trip t left join answer a on a.trip_id = t.id
                 where t.academic_year_id = ? group by t.id order by t.trip_date desc, t.name
                """, (rs, i) -> {
                    int invited = rs.getInt(7);
                    int given = rs.getInt(8);
                    return new TripLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getString(5),
                        rs.getLong(6), invited, given, rs.getInt(9), rs.getInt(10), rs.getInt(11), rs.getInt(12), rs.getInt(13),
                        invited == 0 ? null : Math.round(100f * given / invited));
                }, yearId);
            return new TripReport(lines, new Totals(lines.size(), lines.stream().mapToInt(TripLine::invited).sum(),
                lines.stream().mapToInt(TripLine::given).sum(), lines.stream().mapToInt(TripLine::declined).sum(),
                lines.stream().mapToInt(TripLine::noAnswer).sum(), lines.stream().mapToInt(TripLine::notReturned).sum()));
        });
    }
}
