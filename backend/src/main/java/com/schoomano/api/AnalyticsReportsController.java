package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B171 more M25 analytics: assessment figures, a monthly attendance trend, a comparison across the campuses the person may
 * see, saved report views and alert thresholds. Like the other figures these are counts and averages; a class with fewer
 * than five children is never listed on its own.
 */
@RestController
@RequestMapping("/api/v1")
public class AnalyticsReportsController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int SMALL_GROUP = 5;
    private static final Set<String> METRICS = Set.of("ATTENDANCE_PERCENT", "FEES_COLLECTED_PERCENT", "STAFF_ATTENDANCE_PERCENT");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AcademicAccess access;
    private final AuditWriter audit;

    public AnalyticsReportsController(TenantTx tenantTx, Authorizer authz, AcademicAccess access, AuditWriter audit) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.access = access;
        this.audit = audit;
    }

    private void requireAnalytics(org.springframework.jdbc.core.JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ANALYTICS_READ, Resource.ordinary("analytics", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private static Double percent(long part, long whole) {
        return whole == 0 ? null : Math.round(part * 1000.0 / whole) / 10.0;
    }

    // ---- assessment figures and attendance trend -----------------------------------------------------------------

    public record ClassAverage(String section, int children, Double averagePercent) { }

    public record SubjectAverage(String subject, int marks, Double averagePercent) { }

    public record TermAverage(String term, int marks, Double averagePercent) { }

    public record AssessmentFigures(UUID yearId, List<ClassAverage> classes, int hiddenSmallClasses, List<SubjectAverage> subjects, List<TermAverage> terms) { }

    /** Average of marks as a percentage of the maximum, over assessments that have been locked. Absent and exempt marks are left out. */
    @GetMapping("/academic-years/{yearId}/analytics/assessments")
    public AssessmentFigures assessments(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireAnalytics(jdbc, ctx, year.campusId());
            String base = """
                  from assessment_mark m join assessment a on a.tenant_id = m.tenant_id and a.id = m.assessment_id
                       join class_section c on c.tenant_id = a.tenant_id and c.id = a.class_section_id
                 where c.academic_year_id = ? and a.status = 'LOCKED' and m.kind = 'SCORED' and a.max_marks > 0
                """;
            record Row(String section, int children, Double avg) { }
            List<Row> rows = jdbc.query("""
                select g.name || ' ' || c.code, count(distinct m.student_person_id)::int, round(avg(m.marks * 100.0 / a.max_marks), 1)::float8
                  from assessment_mark m join assessment a on a.tenant_id = m.tenant_id and a.id = m.assessment_id
                       join class_section c on c.tenant_id = a.tenant_id and c.id = a.class_section_id
                       join grade_level g on g.tenant_id = c.tenant_id and g.id = c.grade_level_id
                 where c.academic_year_id = ? and a.status = 'LOCKED' and m.kind = 'SCORED' and a.max_marks > 0
                 group by g.name, c.code, g.ordinal order by g.ordinal, c.code
                """, (rs, i) -> new Row(rs.getString(1), rs.getInt(2), rs.getObject(3, Double.class)), yearId);
            List<ClassAverage> classes = rows.stream().filter(r -> r.children() >= SMALL_GROUP).map(r -> new ClassAverage(r.section(), r.children(), r.avg())).toList();
            int hidden = (int) rows.stream().filter(r -> r.children() < SMALL_GROUP).count();
            // Subjects and terms mix several classes; a subject or term built on fewer than five children's marks is not listed.
            List<SubjectAverage> subjects = jdbc.query("""
                select s.name, count(*)::int, round(avg(m.marks * 100.0 / a.max_marks), 1)::float8
                """ + base.replace("where c.academic_year_id", "join subject s on s.tenant_id = a.tenant_id and s.id = a.subject_id where c.academic_year_id") + """
                 group by s.name having count(distinct m.student_person_id) >= 5 order by s.name
                """, (rs, i) -> new SubjectAverage(rs.getString(1), rs.getInt(2), rs.getObject(3, Double.class)), yearId);
            List<TermAverage> terms = jdbc.query("""
                select t.label, count(*)::int, round(avg(m.marks * 100.0 / a.max_marks), 1)::float8
                """ + base.replace("where c.academic_year_id", "join academic_term t on t.tenant_id = a.tenant_id and t.id = a.term_id where c.academic_year_id") + """
                 group by t.label, t.starts_on having count(distinct m.student_person_id) >= 5 order by t.starts_on
                """, (rs, i) -> new TermAverage(rs.getString(1), rs.getInt(2), rs.getObject(3, Double.class)), yearId);
            return new AssessmentFigures(yearId, classes, hidden, subjects, terms);
        });
    }

    public record MonthPoint(String month, int marks, int attended, Double percent) { }

    @GetMapping("/academic-years/{yearId}/analytics/trend")
    public List<MonthPoint> trend(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireAnalytics(jdbc, ctx, year.campusId());
            return jdbc.query("""
                select to_char(s.on_date, 'YYYY-MM'), count(*)::int, (count(*) filter (where m.status in ('PRESENT','LATE')))::int
                  from attendance_mark m join attendance_session s on s.tenant_id = m.tenant_id and s.id = m.session_id
                       join class_section c on c.tenant_id = s.tenant_id and c.id = s.class_section_id
                 where c.academic_year_id = ? group by 1 order by 1
                """, (rs, i) -> new MonthPoint(rs.getString(1), rs.getInt(2), rs.getInt(3), percent(rs.getInt(3), rs.getInt(2))), yearId);
        });
    }

    // ---- comparison across campuses --------------------------------------------------------------------------------

    public record CampusFigures(UUID campusId, String campus, int enrolled, Double attendancePercent, Double feesCollectedPercent) { }

    /** The last 30 days of attendance and the year's fees, for every campus where the person may read analytics. */
    @GetMapping("/analytics/campuses")
    public List<CampusFigures> campuses(RequestContext ctx) {
        LocalDate today = LocalDate.now(IST);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            List<CampusFigures> out = new ArrayList<>();
            List<Map<String, Object>> rows = jdbc.queryForList("""
                select c.id, c.name, (select y.id from academic_year y where y.campus_id = c.id and y.starts_on <= ? and y.ends_on >= ? order by y.starts_on desc limit 1) as year_id
                  from campus c order by c.name
                """, today, today);
            for (Map<String, Object> r : rows) {
                UUID campusId = (UUID) r.get("id");
                UUID yearId = (UUID) r.get("year_id");
                if (yearId == null || !authz.check(jdbc, ctx, Permission.ANALYTICS_READ, Resource.ordinary("analytics", null, access.campusPath(jdbc, ctx, campusId), null)).allowed()) {
                    continue;
                }
                out.add(figures(jdbc, campusId, (String) r.get("name"), yearId, today));
            }
            return out;
        });
    }

    private CampusFigures figures(org.springframework.jdbc.core.JdbcTemplate jdbc, UUID campusId, String name, UUID yearId, LocalDate today) {
        int enrolled = jdbc.queryForObject("select count(*)::int from student_enrollment where campus_id = ? and academic_year_id = ? and status = 'ENROLLED'", Integer.class, campusId, yearId);
        long[] att = new long[2];
        jdbc.query("""
            select count(*), count(*) filter (where m.status in ('PRESENT','LATE'))
              from attendance_mark m join attendance_session s on s.tenant_id = m.tenant_id and s.id = m.session_id
                   join class_section c on c.tenant_id = s.tenant_id and c.id = s.class_section_id
             where c.academic_year_id = ? and s.on_date between ? and ?
            """, rs -> { att[0] = rs.getLong(1); att[1] = rs.getLong(2); }, yearId, today.minusDays(29), today);
        long[] fee = new long[2];
        jdbc.query("select coalesce(sum(total_paise), 0), coalesce(sum(paid_paise), 0) from invoice where campus_id = ? and academic_year_id = ? and status <> 'CANCELLED'",
            rs -> { fee[0] = rs.getLong(1); fee[1] = rs.getLong(2); }, campusId, yearId);
        return new CampusFigures(campusId, name, enrolled, percent(att[1], att[0]), percent(fee[1], fee[0]));
    }

    // ---- saved report views ----------------------------------------------------------------------------------------

    public record SavedReport(UUID id, String name, int rangeDays) { }

    public record SaveReport(@NotBlank @Size(min = 2, max = 60) String name, @Min(7) @Max(92) int rangeDays) { }

    @GetMapping("/campuses/{campusId}/analytics/saved-reports")
    public List<SavedReport> savedReports(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireAnalytics(jdbc, ctx, campusId);
            return jdbc.query("select id, name, range_days from analytics_saved_report where campus_id = ? and person_id = ? order by name",
                (rs, i) -> new SavedReport(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)), campusId, ctx.actor().personId());
        });
    }

    @PostMapping("/campuses/{campusId}/analytics/saved-reports")
    @ResponseStatus(HttpStatus.CREATED)
    public SavedReport saveReport(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody SaveReport req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireAnalytics(jdbc, ctx, campusId);
            try {
                UUID id = jdbc.queryForObject("""
                    insert into analytics_saved_report (tenant_id, person_id, campus_id, name, range_days) values (?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), ctx.actor().personId(), campusId, req.name().trim(), req.rangeDays());
                return new SavedReport(id, req.name().trim(), req.rangeDays());
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "name_taken", "You already have a saved report with that name.");
            }
        });
    }

    @DeleteMapping("/analytics/saved-reports/{id}")
    public Map<String, Object> deleteSavedReport(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            int n = jdbc.update("delete from analytics_saved_report where id = ? and person_id = ?", id, ctx.actor().personId());
            if (n == 0) {
                throw ApiException.notFound();
            }
            return Map.<String, Object>of("deleted", true);
        });
    }

    // ---- alert thresholds ------------------------------------------------------------------------------------------

    public record Threshold(String metric, int minPercent) { }

    public record SetThreshold(@Min(1) @Max(100) int minPercent) { }

    @GetMapping("/campuses/{campusId}/analytics/thresholds")
    public List<Threshold> thresholds(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireAnalytics(jdbc, ctx, campusId);
            return jdbc.query("select metric, min_percent from analytics_threshold where campus_id = ? order by metric",
                (rs, i) -> new Threshold(rs.getString(1), rs.getInt(2)), campusId);
        });
    }

    @PutMapping("/campuses/{campusId}/analytics/thresholds/{metric}")
    public Threshold setThreshold(RequestContext ctx, @PathVariable UUID campusId, @PathVariable String metric, @Valid @RequestBody SetThreshold req) {
        if (!METRICS.contains(metric)) {
            throw ApiException.badRequest("unknown_metric", "Unknown figure.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireAnalytics(jdbc, ctx, campusId);
            jdbc.update("""
                insert into analytics_threshold (tenant_id, campus_id, metric, min_percent, updated_by) values (?, ?, ?, ?, ?)
                on conflict (tenant_id, campus_id, metric) do update set min_percent = excluded.min_percent, updated_by = excluded.updated_by, updated_at = now()
                """, ctx.tenant().value(), campusId, metric, req.minPercent(), ctx.actor().personId());
            audit.write(jdbc, ctx, "analytics.threshold_set", "campus", campusId.toString(), "SUCCESS", null, Map.of("metric", metric, "minPercent", req.minPercent()));
            return new Threshold(metric, req.minPercent());
        });
    }

    @DeleteMapping("/campuses/{campusId}/analytics/thresholds/{metric}")
    public Map<String, Object> clearThreshold(RequestContext ctx, @PathVariable UUID campusId, @PathVariable String metric) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireAnalytics(jdbc, ctx, campusId);
            jdbc.update("delete from analytics_threshold where campus_id = ? and metric = ?", campusId, metric);
            return Map.<String, Object>of("cleared", true);
        });
    }

    public record Alert(String metric, String what, Double actualPercent, int minPercent) { }

    /** Figures that are under the campus's thresholds right now (attendance over the last 30 days, fees for the year, staff attendance). */
    @GetMapping("/academic-years/{yearId}/analytics/alerts")
    public List<Alert> alerts(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false) LocalDate on) {
        LocalDate today = on != null ? on : LocalDate.now(IST);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireAnalytics(jdbc, ctx, year.campusId());
            List<Threshold> set = jdbc.query("select metric, min_percent from analytics_threshold where campus_id = ?",
                (rs, i) -> new Threshold(rs.getString(1), rs.getInt(2)), year.campusId());
            List<Alert> out = new ArrayList<>();
            CampusFigures f = figures(jdbc, year.campusId(), "", yearId, today);
            for (Threshold t : set) {
                switch (t.metric()) {
                    case "ATTENDANCE_PERCENT" -> {
                        if (f.attendancePercent() != null && f.attendancePercent() < t.minPercent()) {
                            out.add(new Alert(t.metric(), "School attendance, last 30 days", f.attendancePercent(), t.minPercent()));
                        }
                        jdbc.query("""
                            select g.name || ' ' || c.code, count(*), count(*) filter (where m.status in ('PRESENT','LATE')),
                                   (select count(*) from student_enrollment e where e.class_section_id = c.id and e.status = 'ENROLLED')
                              from attendance_mark m join attendance_session s on s.tenant_id = m.tenant_id and s.id = m.session_id
                                   join class_section c on c.tenant_id = s.tenant_id and c.id = s.class_section_id
                                   join grade_level g on g.tenant_id = c.tenant_id and g.id = c.grade_level_id
                             where c.academic_year_id = ? and s.on_date between ? and ?
                             group by g.name, c.code, c.id, g.ordinal order by g.ordinal, c.code
                            """, rs -> {
                            Double p = percent(rs.getLong(3), rs.getLong(2));
                            if (rs.getInt(4) >= SMALL_GROUP && p != null && p < t.minPercent()) {
                                out.add(new Alert(t.metric(), rs.getString(1) + " attendance, last 30 days", p, t.minPercent()));
                            }
                        }, yearId, today.minusDays(29), today);
                    }
                    case "FEES_COLLECTED_PERCENT" -> {
                        if (f.feesCollectedPercent() != null && f.feesCollectedPercent() < t.minPercent()) {
                            out.add(new Alert(t.metric(), "Fees collected this year", f.feesCollectedPercent(), t.minPercent()));
                        }
                    }
                    default -> {
                        long[] sa = new long[2];
                        jdbc.query("select count(*), count(*) filter (where status in ('PRESENT','LATE','HALF_DAY')) from staff_attendance where campus_id = ? and on_date between ? and ?",
                            rs -> { sa[0] = rs.getLong(1); sa[1] = rs.getLong(2); }, year.campusId(), today.minusDays(29), today);
                        Double p = percent(sa[1], sa[0]);
                        if (p != null && p < t.minPercent()) {
                            out.add(new Alert(t.metric(), "Staff attendance, last 30 days", p, t.minPercent()));
                        }
                    }
                }
            }
            return out;
        });
    }
}
