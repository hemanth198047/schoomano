package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.domain.timetable.TimetableImport;
import com.schoomano.domain.timetable.TimetableImport.Catalog;
import com.schoomano.domain.timetable.TimetableImport.Existing;
import com.schoomano.domain.timetable.TimetableImport.Plan;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Bulk timetable upload (M05). The office sends the CSV text; the preview shows every row's outcome without saving
 * anything, and the import saves the whole file in one transaction only when no row has a problem. Both steps need
 * TIMETABLE_MANAGE at the campus. The import plans again at the moment of saving, so a file that was fine a minute
 * ago but clashes with a lesson added since is refused. Clashes between teachers or rooms are not a problem while the
 * year is a draft (the Timetable page lists them before publishing); once published, the database refuses them.
 */
@RestController
@RequestMapping("/api/v1/academic-years/{yearId}/timetable/import")
public class TimetableImportController {

    public record ImportRequest(@NotBlank @Size(max = 600_000) String csv) { }

    public record RowView(int line, String status, String message, String classLabel, String day, String period,
                          String subject, String teacher, String room) { }

    public record PreviewView(int toAdd, int unchanged, int problems, String fileProblem, boolean canImport, List<RowView> rows) { }

    public record ImportView(int added, int unchanged) { }

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public TimetableImportController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    @PostMapping("/preview")
    public PreviewView preview(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody ImportRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            return view(TimetableImport.plan(req.csv(), catalog(jdbc, yearId, year.campusId())));
        });
    }

    @PostMapping
    public ImportView commit(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody ImportRequest req) {
        return TimetableController.guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            Plan plan = TimetableImport.plan(req.csv(), catalog(jdbc, yearId, year.campusId()));
            if (plan.fileProblem() != null) {
                throw rejected(plan.fileProblem(), List.of(plan.fileProblem()));
            }
            if (plan.problems() > 0) {
                List<String> problems = plan.rows().stream().filter(r -> "PROBLEM".equals(r.status()))
                    .map(r -> "Line " + r.line() + ": " + r.message()).toList();
                throw rejected("Some lessons in the file need fixing. Nothing was saved.", problems);
            }
            if (plan.added() == 0) {
                throw rejected("Every lesson in the file is already in the timetable.", List.of());
            }
            for (TimetableImport.Row r : plan.rows()) {
                if ("NEW".equals(r.status())) {
                    jdbc.update("""
                        insert into timetable_entry (tenant_id, academic_year_id, class_section_id, day_of_week, period_id,
                                                     subject_id, teacher_person_id, room_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        """, ctx.tenant().value(), yearId, r.sectionId(), r.day(), r.periodId(), r.subjectId(), r.teacherId(), r.roomId());
                }
            }
            audit.write(jdbc, ctx, "timetable.imported", "academic_year", yearId.toString(), "SUCCESS", null,
                Map.of("added", plan.added(), "unchanged", plan.unchanged()));
            return new ImportView(plan.added(), plan.unchanged());
        }));
    }

    private static ApiException rejected(String detail, List<String> problems) {
        return new ApiException(HttpStatus.CONFLICT, "import_rejected", detail, Map.of("problems", problems));
    }

    private static PreviewView view(Plan plan) {
        List<RowView> rows = plan.rows().stream().map(r -> new RowView(r.line(), r.status(), r.message(), r.classLabel(),
            r.dayName(), r.periodLabel(), r.subjectName(), r.teacherName(), r.roomCode())).toList();
        return new PreviewView(plan.added(), plan.unchanged(), plan.problems(), plan.fileProblem(), plan.canApply(), rows);
    }

    private Catalog catalog(JdbcTemplate jdbc, UUID yearId, UUID campusId) {
        Map<String, TimetableImport.Section> sections = new HashMap<>();
        jdbc.query("""
            select s.id, g.programme_id, g.name || ' ' || s.code, p.code
              from class_section s join grade_level g on g.id = s.grade_level_id join programme p on p.id = g.programme_id
             where s.academic_year_id = ?
            """, rs -> {
                TimetableImport.Section found = new TimetableImport.Section(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
                String plain = TimetableImport.key(rs.getString(3));
                // The same label in two programmes cannot be told apart; the programme code in front can.
                sections.put(plain, sections.containsKey(plain) ? TimetableImport.AMBIGUOUS : found);
                sections.put(TimetableImport.key(rs.getString(4) + " " + rs.getString(3)), found);
            }, yearId);

        Map<String, UUID> periods = new HashMap<>();
        jdbc.query("select id, ordinal, label from period where campus_id = ? and not is_break", rs -> {
            UUID id = rs.getObject(1, UUID.class);
            periods.put(String.valueOf(rs.getInt(2)), id);
            periods.put(TimetableImport.key(rs.getString(3)), id);
        }, campusId);

        Map<UUID, Map<String, UUID>> subjects = new HashMap<>();
        jdbc.query("""
            select su.programme_id, su.id, su.name from subject su
              join programme p on p.id = su.programme_id
             where p.campus_id = ? and su.status = 'ACTIVE'
            """, rs -> {
                subjects.computeIfAbsent(rs.getObject(1, UUID.class), k -> new HashMap<>())
                    .put(TimetableImport.key(rs.getString(3)), rs.getObject(2, UUID.class));
            }, campusId);

        Map<String, Set<UUID>> teacherSets = new HashMap<>();
        jdbc.query("""
            select distinct t.id, trim(t.given_name || ' ' || coalesce(t.family_name, '')), t.given_name
              from person t join role_grant r on r.person_id = t.id and r.role_key = 'teacher'
             where t.status = 'ACTIVE' and r.valid_from <= now() and (r.valid_to is null or r.valid_to > now())
               and (r.scope_level = 'GROUP' or r.scope_id = ?
                    or (r.scope_level = 'PROGRAMME' and exists (select 1 from programme g where g.id = r.scope_id and g.campus_id = ?)))
            """, rs -> {
                UUID id = rs.getObject(1, UUID.class);
                teacherSets.computeIfAbsent(TimetableImport.key(rs.getString(2)), k -> new LinkedHashSet<>()).add(id);
                teacherSets.computeIfAbsent(TimetableImport.key(rs.getString(3)), k -> new LinkedHashSet<>()).add(id);
            }, campusId, campusId);
        Map<String, List<UUID>> teachers = new HashMap<>();
        teacherSets.forEach((k, v) -> teachers.put(k, new ArrayList<>(v)));

        Map<String, UUID> rooms = new HashMap<>();
        jdbc.query("select id, code from room where campus_id = ? and status = 'ACTIVE'",
            rs -> {
                rooms.put(TimetableImport.key(rs.getString(2)), rs.getObject(1, UUID.class));
            }, campusId);

        Map<String, Existing> existing = new HashMap<>();
        jdbc.query("""
            select class_section_id, day_of_week, period_id, subject_id, teacher_person_id, room_id
              from timetable_entry where academic_year_id = ?
            """, rs -> {
                existing.put(rs.getObject(1, UUID.class) + "|" + rs.getInt(2) + "|" + rs.getObject(3, UUID.class),
                    new Existing(rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class)));
            }, yearId);
        return new Catalog(sections, periods, subjects, teachers, rooms, existing);
    }

    private void requireManage(JdbcTemplate jdbc, RequestContext ctx, ScopePath path) {
        authz.requireOrNotFound(jdbc, ctx, Permission.TIMETABLE_READ, Resource.ordinary("timetable", null, path, null));
        authz.requireOrForbidden(jdbc, ctx, Permission.TIMETABLE_MANAGE, Resource.ordinary("timetable", null, path, null));
    }
}
