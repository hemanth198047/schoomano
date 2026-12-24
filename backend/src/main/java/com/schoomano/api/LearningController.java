package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.domain.documents.UploadRules;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.FileScanner;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import com.schoomano.platform.UploadedFile;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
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
 * B13 curriculum and learning (M07, M08). Administrators keep the syllabus of each grade and subject; teachers mark
 * which units a class has been taught and set homework; guardians with the view-academic capability see their
 * child's homework. Coverage is permanent once recorded, and homework can only be cancelled, never quietly edited.
 */
@RestController
@RequestMapping("/api/v1")
public class LearningController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;

    private final FileScanner scanner;
    private final AttachmentStore files;

    public LearningController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes, FileScanner scanner, AttachmentStore files) {
        this.files = files;
        this.scanner = scanner;
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record UnitCreate(@NotNull UUID subjectId, UUID termId, @NotBlank @Size(min = 2, max = 120) String title,
                             @Size(max = 1000) String outcomes) { }

    public record Unit(UUID id, UUID subjectId, String subjectName, UUID termId, int ordinal, String title, String outcomes) { }

    /** Replaces the title and outcomes of a unit; missing outcomes clears them. The term and position are not touched. */
    public record UnitChange(@NotBlank @Size(min = 2, max = 120) String title, @Size(max = 1000) String outcomes) { }

    public record UnitMove(@NotBlank String direction) { }

    public record SubmissionMark(@NotBlank @Pattern(regexp = "SUBMITTED|LATE|EXCUSED|MISSING") String status, @Size(max = 500) String feedback) { }

    /** One child's standing on one piece of homework. status is null until the teacher records something. */
    public record SubmissionRow(UUID studentId, String studentName, String status, String feedback, OffsetDateTime markedAt, OffsetDateTime acknowledgedAt) { }

    public record ProgressRow(UUID homeworkId, String status, String feedback, OffsetDateTime acknowledgedAt) { }

    public record CoverageCreate(@NotNull UUID unitId, LocalDate coveredOn) { }

    public record CoverageUnit(UUID id, int ordinal, String title, String outcomes, LocalDate coveredOn) { }

    public record Coverage(UUID subjectId, int total, int covered, List<CoverageUnit> units) { }

    public record HomeworkCreate(@NotNull UUID subjectId, @NotBlank @Size(min = 2, max = 120) String title,
                                 @Size(max = 2000) String instructions, @NotNull LocalDate dueOn) { }

    public record Homework(UUID id, UUID sectionId, UUID subjectId, String subjectName, String title, String instructions,
                           LocalDate assignedOn, LocalDate dueOn, String status) { }

    // ---- syllabus -------------------------------------------------------------------------------------------

    @GetMapping("/grade-levels/{gradeId}/curriculum")
    public List<Unit> syllabus(RequestContext ctx, @PathVariable UUID gradeId, @RequestParam(required = false) UUID subjectId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, gradeId, Permission.LEARNING_READ, false);
            return jdbc.query(UNIT_SQL + " where u.grade_level_id = ? and (?::uuid is null or u.subject_id = ?) order by s.name, u.ordinal",
                (rs, i) -> unit(rs), gradeId, subjectId, subjectId);
        });
    }

    @PostMapping("/grade-levels/{gradeId}/curriculum")
    @ResponseStatus(HttpStatus.CREATED)
    public Unit addUnit(RequestContext ctx, @PathVariable UUID gradeId, @Valid @RequestBody UnitCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, gradeId, Permission.CURRICULUM_MANAGE, true);
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into curriculum_unit (tenant_id, grade_level_id, subject_id, term_id, ordinal, title, outcomes, created_by)
                    values (?, ?, ?, ?, (select coalesce(max(ordinal), 0) + 1 from curriculum_unit where grade_level_id = ? and subject_id = ?),
                            ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), gradeId, req.subjectId(), req.termId(), gradeId, req.subjectId(),
                    req.title().trim(), blank(req.outcomes()), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_unit", "The subject and term must belong to this grade's programme.");
            }
            audit.write(jdbc, ctx, "curriculum.unit_added", "curriculum_unit", id.toString(), "SUCCESS", null,
                Map.of("gradeLevelId", gradeId.toString(), "subjectId", req.subjectId().toString()));
            return jdbc.query(UNIT_SQL + " where u.id = ?", (rs, i) -> unit(rs), id).get(0);
        });
    }

    @PatchMapping("/curriculum-units/{id}")
    public Unit changeUnit(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody UnitChange req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, unitGrade(jdbc, id), Permission.CURRICULUM_MANAGE, true);
            jdbc.update("update curriculum_unit set title = ?, outcomes = ? where id = ?", req.title().trim(), blank(req.outcomes()), id);
            audit.write(jdbc, ctx, "curriculum.unit_changed", "curriculum_unit", id.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(UNIT_SQL + " where u.id = ?", (rs, i) -> unit(rs), id).get(0);
        });
    }

    /** Swaps a unit with the one before (UP) or after (DOWN) it in the same subject. Moving past either end changes nothing. */
    @PostMapping("/curriculum-units/{id}/move")
    public List<Unit> moveUnit(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody UnitMove req) {
        boolean up = "UP".equals(req.direction());
        if (!up && !"DOWN".equals(req.direction())) {
            throw ApiException.badRequest("invalid_direction", "Direction must be UP or DOWN.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID grade = unitGrade(jdbc, id);
            requireGrade(jdbc, ctx, grade, Permission.CURRICULUM_MANAGE, true);
            record Pos(UUID subjectId, int ordinal) { }
            Pos me = jdbc.queryForObject("select subject_id, ordinal from curriculum_unit where id = ?",
                (rs, i) -> new Pos(rs.getObject(1, UUID.class), rs.getInt(2)), id);
            record Neighbour(UUID id, int ordinal) { }
            List<Neighbour> other = jdbc.query("select id, ordinal from curriculum_unit where grade_level_id = ? and subject_id = ? and ordinal "
                + (up ? "< ? order by ordinal desc" : "> ? order by ordinal") + " limit 1",
                (rs, i) -> new Neighbour(rs.getObject(1, UUID.class), rs.getInt(2)), grade, me.subjectId(), me.ordinal());
            if (!other.isEmpty()) {
                Neighbour n = other.get(0);
                jdbc.update("update curriculum_unit set ordinal = 1000 where id = ?", id);
                jdbc.update("update curriculum_unit set ordinal = ? where id = ?", me.ordinal(), n.id());
                jdbc.update("update curriculum_unit set ordinal = ? where id = ?", n.ordinal(), id);
                audit.write(jdbc, ctx, "curriculum.unit_moved", "curriculum_unit", id.toString(), "SUCCESS", null, Map.of("direction", req.direction()));
            }
            return jdbc.query(UNIT_SQL + " where u.grade_level_id = ? and u.subject_id = ? order by u.ordinal",
                (rs, i) -> unit(rs), grade, me.subjectId());
        });
    }

    /** Removes a unit no class has covered yet. The others keep their numbers; a gap does not matter. */
    @DeleteMapping("/curriculum-units/{id}")
    public void removeUnit(RequestContext ctx, @PathVariable UUID id) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            UUID grade = unitGrade(jdbc, id);
            requireGrade(jdbc, ctx, grade, Permission.CURRICULUM_MANAGE, true);
            try {
                jdbc.update("delete from curriculum_unit where id = ?", id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "unit_covered", "A class has already covered this unit, so it cannot be removed.");
            }
            audit.write(jdbc, ctx, "curriculum.unit_removed", "curriculum_unit", id.toString(), "SUCCESS", null, Map.of());
            return null;
        });
    }

    private UUID unitGrade(JdbcTemplate jdbc, UUID unitId) {
        return jdbc.queryForList("select grade_level_id from curriculum_unit where id = ?", UUID.class, unitId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    // ---- scheme of work -------------------------------------------------------------------------------------

    /** Sets or clears the term and the planned number of periods of a unit. */
    public record ScheduleBody(UUID termId, @Min(1) @Max(100) Integer plannedPeriods, @Size(max = 120) String boardRef) { }

    public record SchemeUnit(UUID id, int ordinal, String title, Integer plannedPeriods, int planPeriods, String boardRef) { }

    public record SchemeTerm(UUID termId, String label, LocalDate startsOn, LocalDate endsOn, List<SchemeUnit> units, int plannedPeriods) { }

    public record Scheme(List<SchemeTerm> terms, List<SchemeUnit> unscheduled) { }

    @PostMapping("/curriculum-units/{id}/schedule")
    public SchemeUnit schedule(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody ScheduleBody req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, unitGrade(jdbc, id), Permission.CURRICULUM_MANAGE, true);
            try {
                jdbc.update("update curriculum_unit set term_id = ?, planned_periods = ?, board_ref = ? where id = ?",
                    req.termId(), req.plannedPeriods(), blank(req.boardRef()), id);
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_schedule", "The term must belong to this grade's programme, periods must be 1 to 100, and a board reference 2 to 120 characters.");
            }
            audit.write(jdbc, ctx, "curriculum.unit_scheduled", "curriculum_unit", id.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SCHEME_UNIT_SQL + " where u.id = ?", (rs, i) -> schemeUnit(rs), id).get(0);
        });
    }

    private static final String SCHEME_UNIT_SQL = """
        select u.id, u.ordinal, u.title, u.planned_periods, u.term_id,
               coalesce((select max(l.periods) from lesson_plan l where l.unit_id = u.id), 0), u.board_ref
          from curriculum_unit u
        """;

    private static SchemeUnit schemeUnit(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new SchemeUnit(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), (Integer) rs.getObject(4), rs.getInt(6), rs.getString(7));
    }

    /** One subject's year laid out by term: which units fall in which term, with planned periods against what lesson plans cover. */
    @GetMapping("/grade-levels/{gradeId}/scheme")
    public Scheme scheme(RequestContext ctx, @PathVariable UUID gradeId, @RequestParam UUID subjectId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, gradeId, Permission.LEARNING_READ, false);
            record Row(UUID term, SchemeUnit unit) { }
            List<Row> rows = jdbc.query(SCHEME_UNIT_SQL + " where u.grade_level_id = ? and u.subject_id = ? order by u.ordinal",
                (rs, i) -> new Row(rs.getObject(5, UUID.class), schemeUnit(rs)), gradeId, subjectId);
            List<SchemeTerm> terms = jdbc.query("""
                select t.id, t.label, t.starts_on, t.ends_on
                  from academic_term t join grade_level g on g.programme_id = t.programme_id
                 where g.id = ? order by t.starts_on desc limit 12
                """, (rs, i) -> {
                    UUID tid = rs.getObject(1, UUID.class);
                    List<SchemeUnit> units = rows.stream().filter(r -> tid.equals(r.term())).map(Row::unit).toList();
                    return new SchemeTerm(tid, rs.getString(2), rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class), units,
                        units.stream().mapToInt(u -> u.plannedPeriods() == null ? 0 : u.plannedPeriods()).sum());
                }, gradeId);
            List<SchemeUnit> unscheduled = rows.stream().filter(r -> r.term() == null || terms.stream().noneMatch(t -> t.termId().equals(r.term())))
                .map(Row::unit).toList();
            return new Scheme(terms.stream().sorted(java.util.Comparator.comparing(SchemeTerm::startsOn)).toList(), unscheduled);
        });
    }

    // ---- lesson plans ---------------------------------------------------------------------------------------

    public record PlanBody(@NotBlank @Size(min = 2, max = 120) String title, @NotBlank @Size(min = 5, max = 1000) String objectives,
                           @Size(max = 3000) String activities, @Size(max = 1000) String resources,
                           @NotNull @Min(1) @Max(20) Integer periods) { }

    public record PlanFile(UUID id, String fileName, String contentType, int sizeBytes, String by, OffsetDateTime at) { }

    public record Plan(UUID id, UUID unitId, String title, String objectives, String activities, String resources, int periods,
                       UUID authorId, String author, OffsetDateTime updatedAt, List<PlanFile> files) { }

    private static final String PLAN_SQL = """
        select l.id, l.unit_id, l.title, l.objectives, l.activities, l.resources, l.periods, l.author_id,
               trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), l.updated_at
          from lesson_plan l left join person p on p.id = l.author_id
        """;

    private static Plan plan(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Plan(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5),
            rs.getString(6), rs.getInt(7), rs.getObject(8, UUID.class), rs.getString(9), rs.getObject(10, OffsetDateTime.class), List.of());
    }

    /** The same plans with the names of their attached files (never the bytes). */
    private static List<Plan> withFiles(JdbcTemplate jdbc, List<Plan> plans) {
        if (plans.isEmpty()) {
            return plans;
        }
        Map<UUID, List<PlanFile>> byPlan = new java.util.HashMap<>();
        jdbc.query("""
            select f.plan_id, f.id, f.file_name, f.content_type, f.size_bytes, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), f.uploaded_at
              from lesson_plan_file f left join person p on p.id = f.uploaded_by
             where f.plan_id = any (?::uuid[]) order by f.uploaded_at, f.id
            """, rs -> {
                byPlan.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                    .add(new PlanFile(rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class)));
            }, "{" + String.join(",", plans.stream().map(p -> p.id().toString()).toList()) + "}");
        return plans.stream().map(p -> new Plan(p.id(), p.unitId(), p.title(), p.objectives(), p.activities(), p.resources(), p.periods(),
            p.authorId(), p.author(), p.updatedAt(), byPlan.getOrDefault(p.id(), List.of()))).toList();
    }

    /** Colleagues in the campus can read each other's plans for a unit. */
    @GetMapping("/curriculum-units/{unitId}/lesson-plans")
    public List<Plan> plans(RequestContext ctx, @PathVariable UUID unitId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, unitGrade(jdbc, unitId), Permission.LEARNING_READ, false);
            return withFiles(jdbc, jdbc.query(PLAN_SQL + " where l.unit_id = ? order by l.created_at", (rs, i) -> plan(rs), unitId));
        });
    }

    @PostMapping("/curriculum-units/{unitId}/lesson-plans")
    @ResponseStatus(HttpStatus.CREATED)
    public Plan addPlan(RequestContext ctx, @PathVariable UUID unitId, @Valid @RequestBody PlanBody req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireGrade(jdbc, ctx, unitGrade(jdbc, unitId), Permission.LEARNING_WRITE, true);
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into lesson_plan (tenant_id, unit_id, title, objectives, activities, resources, periods, author_id)
                    values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), unitId, req.title().trim(), req.objectives().trim(), blank(req.activities()),
                    blank(req.resources()), req.periods(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_plan", "A unit has at most 20 lesson plans.");
            }
            audit.write(jdbc, ctx, "lesson_plan.added", "lesson_plan", id.toString(), "SUCCESS", null, Map.of("unitId", unitId.toString()));
            return withFiles(jdbc, jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id)).get(0);
        });
    }

    /** Only the author revises a plan. */
    @PutMapping("/lesson-plans/{id}")
    public Plan changePlan(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody PlanBody req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Plan p = jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
            requireGrade(jdbc, ctx, unitGrade(jdbc, p.unitId()), Permission.LEARNING_WRITE, true);
            if (!p.authorId().equals(ctx.actor().personId())) {
                throw ApiException.forbidden("Only the teacher who wrote a plan can change it.");
            }
            jdbc.update("update lesson_plan set title = ?, objectives = ?, activities = ?, resources = ?, periods = ? where id = ?",
                req.title().trim(), req.objectives().trim(), blank(req.activities()), blank(req.resources()), req.periods(), id);
            audit.write(jdbc, ctx, "lesson_plan.changed", "lesson_plan", id.toString(), "SUCCESS", null, Map.of());
            return withFiles(jdbc, jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id)).get(0);
        });
    }

    /** The author, or whoever manages the syllabus, can remove a plan. */
    @DeleteMapping("/lesson-plans/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removePlan(RequestContext ctx, @PathVariable UUID id) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            Plan p = jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID grade = unitGrade(jdbc, p.unitId());
            if (p.authorId().equals(ctx.actor().personId())) {
                requireGrade(jdbc, ctx, grade, Permission.LEARNING_WRITE, true);
            } else {
                requireGrade(jdbc, ctx, grade, Permission.CURRICULUM_MANAGE, true);
            }
            jdbc.update("delete from lesson_plan where id = ?", id);
            audit.write(jdbc, ctx, "lesson_plan.removed", "lesson_plan", id.toString(), "SUCCESS", null, Map.of());
            return null;
        });
    }

    /** Attaches a worksheet, slides or photo to a plan. Only the plan's author; the file is checked and scanned before it is kept. */
    @PostMapping("/lesson-plans/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public Plan attachToPlan(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Plan p = jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
            requireGrade(jdbc, ctx, unitGrade(jdbc, p.unitId()), Permission.LEARNING_WRITE, true);
            if (!p.authorId().equals(ctx.actor().personId())) {
                throw ApiException.forbidden("Only the teacher who wrote a plan can attach files to it.");
            }
            UUID fileId;
            AttachmentStore.Home stored = files.keep(jdbc, ctx, up.bytes());
            try {
                fileId = jdbc.queryForObject("""
                    insert into lesson_plan_file (tenant_id, plan_id, file_name, content_type, size_bytes, sha256, content, storage_key, uploaded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), id, up.fileName(), up.contentType(), up.bytes().length, up.sha256(), stored.content(), stored.key(),
                    ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                files.forget(ctx, stored);
                throw new ApiException(HttpStatus.CONFLICT, "too_many_files", "A lesson plan can have at most 5 files.");
            }
            audit.write(jdbc, ctx, "lesson_plan.file_added", "lesson_plan", id.toString(), "SUCCESS", null,
                Map.of("fileId", fileId.toString(), "contentType", up.contentType(), "bytes", up.bytes().length));
            return withFiles(jdbc, jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id)).get(0);
        });
    }

    /** Colleagues who can read the plan can download its files. Always as an attachment, and every download is recorded. */
    @GetMapping("/lesson-plans/{id}/files/{fileId}")
    public ResponseEntity<byte[]> planFile(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Plan p = jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
            requireGrade(jdbc, ctx, unitGrade(jdbc, p.unitId()), Permission.LEARNING_READ, false);
            List<Map<String, Object>> rows = jdbc.queryForList(
                "select file_name, content_type, content, storage_key, sha256 from lesson_plan_file where id = ? and plan_id = ?", fileId, id);
            if (rows.isEmpty()) {
                throw ApiException.notFound();
            }
            Map<String, Object> r = rows.get(0);
            audit.write(jdbc, ctx, "lesson_plan.file_read", "lesson_plan", id.toString(), "SUCCESS", null, Map.of("fileId", fileId.toString()));
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, UploadRules.contentDisposition((String) r.get("file_name")))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType((String) r.get("content_type")))
                .body(files.read(ctx, r));
        });
    }

    /** The author, or whoever manages the syllabus, can take a file off a plan. */
    @DeleteMapping("/lesson-plans/{id}/files/{fileId}")
    public Plan removePlanFile(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Plan p = jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID grade = unitGrade(jdbc, p.unitId());
            if (p.authorId().equals(ctx.actor().personId())) {
                requireGrade(jdbc, ctx, grade, Permission.LEARNING_WRITE, true);
            } else {
                requireGrade(jdbc, ctx, grade, Permission.CURRICULUM_MANAGE, true);
            }
            List<String> planKeys = jdbc.queryForList("select storage_key from lesson_plan_file where id = ? and plan_id = ? and storage_key is not null", String.class, fileId, id);
            String planKey = planKeys.isEmpty() ? null : planKeys.get(0);
            if (jdbc.update("delete from lesson_plan_file where id = ? and plan_id = ?", fileId, id) == 0) {
                throw ApiException.notFound();
            }
            files.forgetKey(ctx, planKey);
            audit.write(jdbc, ctx, "lesson_plan.file_removed", "lesson_plan", id.toString(), "SUCCESS", null, Map.of("fileId", fileId.toString()));
            return withFiles(jdbc, jdbc.query(PLAN_SQL + " where l.id = ?", (rs, i) -> plan(rs), id)).get(0);
        });
    }

    // ---- lesson log -----------------------------------------------------------------------------------------

    public record LogBody(@NotNull UUID subjectId, @NotNull LocalDate taughtOn, UUID periodId, UUID lessonPlanId,
                          @NotBlank @Size(min = 3, max = 500) String summary) { }

    public record LogEntry(UUID id, LocalDate taughtOn, UUID subjectId, String subjectName, UUID periodId, String periodLabel,
                           UUID lessonPlanId, String planTitle, String summary, String recordedBy, OffsetDateTime updatedAt) { }

    public record Slot(UUID periodId, String periodLabel, java.time.LocalTime startsAt, UUID subjectId, String subjectName,
                       String teacher, LogEntry logged) { }

    private static final String LOG_SQL = """
        select l.id, l.taught_on, l.subject_id, sb.name, l.period_id, pd.label, l.lesson_plan_id, lp.title, l.summary,
               trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), l.updated_at
          from lesson_log l
          join subject sb on sb.id = l.subject_id
          left join period pd on pd.id = l.period_id
          left join lesson_plan lp on lp.id = l.lesson_plan_id
          left join person p on p.id = l.recorded_by
        """;

    private static LogEntry logEntry(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new LogEntry(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getObject(3, UUID.class), rs.getString(4),
            rs.getObject(5, UUID.class), rs.getString(6), rs.getObject(7, UUID.class), rs.getString(8), rs.getString(9), rs.getString(10),
            rs.getObject(11, OffsetDateTime.class));
    }

    /** Records what was taught in one period of one class. Saving the same slot again corrects it. */
    @PutMapping("/sections/{sectionId}/lesson-log")
    public LogEntry saveLog(RequestContext ctx, @PathVariable UUID sectionId, @Valid @RequestBody LogBody req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_WRITE, true);
            requireMayLog(jdbc, ctx, sectionId, req.subjectId(), req.taughtOn());
            try {
                jdbc.update("""
                    insert into lesson_log (tenant_id, class_section_id, subject_id, taught_on, period_id, lesson_plan_id, summary, recorded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?)
                    on conflict (tenant_id, class_section_id, subject_id, taught_on, (coalesce(period_id, '00000000-0000-0000-0000-000000000000'::uuid)))
                    do update set summary = excluded.summary, lesson_plan_id = excluded.lesson_plan_id
                    """, ctx.tenant().value(), sectionId, req.subjectId(), req.taughtOn(), req.periodId(), req.lessonPlanId(),
                    req.summary().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_log", "Log a lesson for today or the last 30 days, with a lesson period of this campus and a plan for this grade and subject.");
            }
            LogEntry saved = jdbc.query(LOG_SQL + """
                 where l.class_section_id = ? and l.subject_id = ? and l.taught_on = ?
                   and coalesce(l.period_id, '00000000-0000-0000-0000-000000000000'::uuid) = coalesce(?::uuid, '00000000-0000-0000-0000-000000000000'::uuid)
                """, (rs, i) -> logEntry(rs), sectionId, req.subjectId(), req.taughtOn(), req.periodId()).get(0);
            audit.write(jdbc, ctx, "lesson_log.saved", "lesson_log", saved.id().toString(), "SUCCESS", null, Map.of());
            return saved;
        });
    }

    private void requireMayLog(JdbcTemplate jdbc, RequestContext ctx, UUID sectionId, UUID subjectId, LocalDate on) {
        TeachingRule.requireMayTeach(jdbc, ctx, sectionId, subjectId, on, "log its lessons");
    }

    /** Plans a teacher could name when logging a lesson: those for this class's grade and the subject. */
    @GetMapping("/sections/{sectionId}/lesson-log/plans")
    public List<Map<String, Object>> loggablePlans(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam UUID subjectId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_READ, false);
            return jdbc.queryForList("""
                select l.id, l.title, u.title as "unitTitle"
                  from lesson_plan l
                  join curriculum_unit u on u.id = l.unit_id
                  join class_section s on s.grade_level_id = u.grade_level_id
                 where s.id = ? and u.subject_id = ?
                 order by u.ordinal, l.created_at limit 200
                """, sectionId, subjectId);
        });
    }

    /** The class's lesson log, newest first. Defaults to the last 14 days. */
    @GetMapping("/sections/{sectionId}/lesson-log")
    public List<LogEntry> log(RequestContext ctx, @PathVariable UUID sectionId,
                              @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_READ, false);
            LocalDate end = to == null ? LocalDate.now() : to;
            LocalDate start = from == null ? end.minusDays(14) : from;
            if (start.isAfter(end) || start.plusDays(120).isBefore(end)) {
                throw ApiException.badRequest("invalid_range", "Ask for at most 120 days, with the start before the end.");
            }
            return jdbc.query(LOG_SQL + " where l.class_section_id = ? and l.taught_on between ? and ? order by l.taught_on desc, pd.ordinal nulls last, l.recorded_at limit 300",
                (rs, i) -> logEntry(rs), sectionId, start, end);
        });
    }

    /** The class's timetable for a date, with what has been logged against each period. Drives the "log today's lessons" list. */
    @GetMapping("/sections/{sectionId}/lesson-log/slots")
    public List<Slot> slots(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam LocalDate date) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_READ, false);
            int dow = date.getDayOfWeek().getValue();
            List<Object[]> rows = jdbc.query("""
                select e.period_id, pd.label, pd.starts_at, e.subject_id, sb.name,
                       trim(coalesce(t.given_name, '') || ' ' || coalesce(t.family_name, ''))
                  from timetable_entry e
                  join timetable_publication tp on tp.tenant_id = e.tenant_id and tp.academic_year_id = e.academic_year_id and tp.status = 'PUBLISHED'
                  join period pd on pd.id = e.period_id
                  join subject sb on sb.id = e.subject_id
                  left join person t on t.id = e.teacher_person_id
                 where e.class_section_id = ? and e.day_of_week = ? order by pd.ordinal
                """, (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, java.time.LocalTime.class),
                    rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6)}, sectionId, dow);
            List<LogEntry> logged = jdbc.query(LOG_SQL + " where l.class_section_id = ? and l.taught_on = ?", (rs, i) -> logEntry(rs), sectionId, date);
            return rows.stream().map(r -> new Slot((UUID) r[0], (String) r[1], (java.time.LocalTime) r[2], (UUID) r[3], (String) r[4], (String) r[5],
                logged.stream().filter(l -> r[0].equals(l.periodId()) && r[3].equals(l.subjectId())).findFirst().orElse(null))).toList();
        });
    }

    // ---- coverage -------------------------------------------------------------------------------------------

    @GetMapping("/sections/{sectionId}/coverage")
    public Coverage coverage(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam UUID subjectId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_READ, false);
            List<CoverageUnit> units = jdbc.query("""
                select u.id, u.ordinal, u.title, u.outcomes, c.covered_on
                  from class_section s
                  join curriculum_unit u on u.grade_level_id = s.grade_level_id and u.subject_id = ?
                  left join unit_coverage c on c.unit_id = u.id and c.class_section_id = s.id
                 where s.id = ? order by u.ordinal
                """, (rs, i) -> new CoverageUnit(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), rs.getString(4),
                    rs.getObject(5, LocalDate.class)), subjectId, sectionId);
            return new Coverage(subjectId, units.size(), (int) units.stream().filter(u -> u.coveredOn() != null).count(), units);
        });
    }

    @PostMapping("/sections/{sectionId}/coverage")
    @ResponseStatus(HttpStatus.CREATED)
    public CoverageUnit markCovered(RequestContext ctx, @PathVariable UUID sectionId, @Valid @RequestBody CoverageCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_WRITE, true);
            LocalDate on = req.coveredOn() != null ? req.coveredOn() : jdbc.queryForObject("select current_date", LocalDate.class);
            try {
                jdbc.update("""
                    insert into unit_coverage (tenant_id, class_section_id, unit_id, covered_on, recorded_by) values (?, ?, ?, ?, ?)
                    """, ctx.tenant().value(), sectionId, req.unitId(), on, ctx.actor().personId());
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "already_covered", "This class is already marked as having covered that unit.");
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_coverage", "That unit is not in this class's grade, or the date is in the future.");
            }
            audit.write(jdbc, ctx, "curriculum.unit_covered", "curriculum_unit", req.unitId().toString(), "SUCCESS", null,
                Map.of("sectionId", sectionId.toString(), "coveredOn", on.toString()));
            return jdbc.query("select u.id, u.ordinal, u.title, u.outcomes, c.covered_on from curriculum_unit u join unit_coverage c on c.unit_id = u.id where u.id = ? and c.class_section_id = ?",
                (rs, i) -> new CoverageUnit(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), rs.getString(4),
                    rs.getObject(5, LocalDate.class)), req.unitId(), sectionId).get(0);
        });
    }

    // ---- homework -------------------------------------------------------------------------------------------

    @PostMapping("/sections/{sectionId}/homework")
    @ResponseStatus(HttpStatus.CREATED)
    public Homework setHomework(RequestContext ctx, @PathVariable UUID sectionId, @Valid @RequestBody HomeworkCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_WRITE, true);
            TeachingRule.requireMayTeach(jdbc, ctx, sectionId, req.subjectId(), LocalDate.now(), "set its homework");
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into homework (tenant_id, class_section_id, subject_id, title, instructions, due_on, created_by)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), sectionId, req.subjectId(), req.title().trim(), blank(req.instructions()),
                    req.dueOn(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_homework", "Choose a subject of this class, with a due date that is today or later.");
            }
            audit.write(jdbc, ctx, "homework.set", "homework", id.toString(), "SUCCESS", null,
                Map.of("sectionId", sectionId.toString(), "dueOn", req.dueOn().toString()));
            return homework(jdbc, id);
        });
    }

    @GetMapping("/sections/{sectionId}/homework")
    public List<Homework> sectionHomework(RequestContext ctx, @PathVariable UUID sectionId,
                                          @RequestParam(defaultValue = "false") boolean includePast) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireSection(jdbc, ctx, sectionId, Permission.LEARNING_READ, false);
            return jdbc.query(HW_SQL + " where h.class_section_id = ? and (? or h.due_on >= current_date - 7) order by h.due_on desc, h.created_at desc",
                (rs, i) -> hw(rs), sectionId, includePast);
        });
    }

    @PostMapping("/homework/{id}/cancel")
    public Homework cancel(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Homework h = homework(jdbc, id);
            requireSection(jdbc, ctx, h.sectionId(), Permission.LEARNING_WRITE, true);
            TeachingRule.requireMayTeach(jdbc, ctx, h.sectionId(), h.subjectId(), LocalDate.now(), "cancel its homework");
            if (!"CANCELLED".equals(h.status())) {
                jdbc.update("update homework set status = 'CANCELLED' where id = ?", id);
                audit.write(jdbc, ctx, "homework.cancelled", "homework", id.toString(), "SUCCESS", null, Map.of("sectionId", h.sectionId().toString()));
            }
            return homework(jdbc, id);
        });
    }

    /** Active homework for one child: due from last week onwards. Guardians need view-academic. */
    @GetMapping("/students/{studentId}/homework")
    public List<Homework> studentHomework(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_ACADEMIC, Resource.ordinary("homework", null, path, studentId));
            return jdbc.query(HW_SQL + """
                 join student_enrollment e on e.class_section_id = h.class_section_id and e.student_person_id = ? and e.status = 'ENROLLED'
                 where h.status = 'ACTIVE' and h.due_on >= current_date - 7 order by h.due_on, h.created_at
                """, (rs, i) -> hw(rs), studentId);
        });
    }

    // ---- homework progress ------------------------------------------------------------------------------------

    /** Every child of the class with what the teacher recorded and whether a guardian has seen it. */
    @GetMapping("/homework/{id}/submissions")
    public List<SubmissionRow> submissions(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Homework h = homework(jdbc, id);
            requireSection(jdbc, ctx, h.sectionId(), Permission.LEARNING_READ, false);
            return jdbc.query("""
                select p.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.status, s.feedback, s.marked_at, a.acknowledged_at
                  from student_enrollment e join person p on p.tenant_id = e.tenant_id and p.id = e.student_person_id
                       left join homework_submission s on s.tenant_id = e.tenant_id and s.homework_id = ? and s.student_person_id = e.student_person_id
                       left join homework_acknowledgement a on a.tenant_id = e.tenant_id and a.homework_id = ? and a.student_person_id = e.student_person_id
                 where e.class_section_id = ? and e.status = 'ENROLLED' order by 2, p.id
                """, (rs, i) -> new SubmissionRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getObject(5, OffsetDateTime.class), rs.getObject(6, OffsetDateTime.class)), id, id, h.sectionId());
        });
    }

    /** Records or changes what happened for one child: handed in, late, excused or missing, with an optional comment. */
    @PutMapping("/homework/{id}/submissions/{studentId}")
    public SubmissionRow mark(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID studentId, @Valid @RequestBody SubmissionMark req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Homework h = homework(jdbc, id);
            requireSection(jdbc, ctx, h.sectionId(), Permission.LEARNING_WRITE, true);
            TeachingRule.requireMayTeach(jdbc, ctx, h.sectionId(), h.subjectId(), LocalDate.now(), "record its homework");
            if ("CANCELLED".equals(h.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "homework_cancelled", "This homework was cancelled.");
            }
            try {
                jdbc.update("""
                    insert into homework_submission (tenant_id, homework_id, student_person_id, status, feedback, marked_by)
                    values (?, ?, ?, ?, ?, ?)
                    on conflict (tenant_id, homework_id, student_person_id)
                    do update set status = excluded.status, feedback = excluded.feedback, marked_by = excluded.marked_by, marked_at = clock_timestamp()
                    """, ctx.tenant().value(), id, studentId, req.status(), blank(req.feedback()), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("not_in_class", "That child is not in this class.");
            }
            audit.write(jdbc, ctx, "homework.marked", "homework", id.toString(), "SUCCESS", null,
                Map.of("studentId", studentId.toString(), "status", req.status()));
            return submissions(jdbc, id, h.sectionId(), studentId);
        });
    }

    /** Where one child stands on each current piece of homework. Guardians need view-academic. */
    @GetMapping("/students/{studentId}/homework-progress")
    public List<ProgressRow> progress(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudentAcademic(jdbc, ctx, studentId);
            return jdbc.query("""
                select h.id, s.status, s.feedback, a.acknowledged_at
                  from homework h join student_enrollment e on e.tenant_id = h.tenant_id and e.class_section_id = h.class_section_id
                       and e.student_person_id = ? and e.status = 'ENROLLED'
                       left join homework_submission s on s.tenant_id = h.tenant_id and s.homework_id = h.id and s.student_person_id = e.student_person_id
                       left join homework_acknowledgement a on a.tenant_id = h.tenant_id and a.homework_id = h.id and a.student_person_id = e.student_person_id
                 where h.status = 'ACTIVE' and h.due_on >= current_date - 7
                """, (rs, i) -> new ProgressRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, OffsetDateTime.class)),
                studentId);
        });
    }

    /** A guardian says they have seen this homework. Safe to press again. */
    @PostMapping("/students/{studentId}/homework/{homeworkId}/acknowledge")
    public ProgressRow acknowledge(RequestContext ctx, @PathVariable UUID studentId, @PathVariable UUID homeworkId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudentAcademic(jdbc, ctx, studentId);
            // The acknowledgement says "a parent has seen this", so only a guardian with academic access can make it, not staff who can read the child.
            if (jdbc.queryForObject("""
                select count(*) from guardian_relationship
                 where guardian_person_id = ? and student_person_id = ? and status = 'ACTIVE' and can_view_academic
                   and valid_from <= now() and (valid_to is null or valid_to > now())
                """, Long.class, ctx.actor().personId(), studentId) == 0) {
                throw ApiException.notFound();
            }
            int added;
            try {
                added = jdbc.update("""
                    insert into homework_acknowledgement (tenant_id, homework_id, student_person_id, acknowledged_by) values (?, ?, ?, ?)
                    on conflict (tenant_id, homework_id, student_person_id) do nothing
                    """, ctx.tenant().value(), homeworkId, studentId, ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.notFound();
            }
            if (added > 0) {
                audit.write(jdbc, ctx, "homework.acknowledged", "homework", homeworkId.toString(), "SUCCESS", null, Map.of("studentId", studentId.toString()));
            }
            return jdbc.query("""
                select h.id, s.status, s.feedback, a.acknowledged_at
                  from homework h left join homework_submission s on s.tenant_id = h.tenant_id and s.homework_id = h.id and s.student_person_id = ?
                       left join homework_acknowledgement a on a.tenant_id = h.tenant_id and a.homework_id = h.id and a.student_person_id = ?
                 where h.id = ?
                """, (rs, i) -> new ProgressRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, OffsetDateTime.class)),
                studentId, studentId, homeworkId).stream().findFirst().orElseThrow(ApiException::notFound);
        });
    }

    private SubmissionRow submissions(JdbcTemplate jdbc, UUID homeworkId, UUID sectionId, UUID studentId) {
        return jdbc.query("""
            select p.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), s.status, s.feedback, s.marked_at, a.acknowledged_at
              from person p
                   left join homework_submission s on s.tenant_id = p.tenant_id and s.homework_id = ? and s.student_person_id = p.id
                   left join homework_acknowledgement a on a.tenant_id = p.tenant_id and a.homework_id = ? and a.student_person_id = p.id
             where p.id = ?
            """, (rs, i) -> new SubmissionRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getObject(5, OffsetDateTime.class), rs.getObject(6, OffsetDateTime.class)), homeworkId, homeworkId, studentId).get(0);
    }

    private void requireStudentAcademic(JdbcTemplate jdbc, RequestContext ctx, UUID studentId) {
        ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
        authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_ACADEMIC, Resource.ordinary("homework", null, path, studentId));
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private static final String UNIT_SQL = """
        select u.id, u.subject_id, s.name, u.term_id, u.ordinal, u.title, u.outcomes
          from curriculum_unit u join subject s on s.id = u.subject_id
        """;
    private static final String HW_SQL = """
        select h.id, h.class_section_id, h.subject_id, s.name, h.title, h.instructions, h.assigned_on, h.due_on, h.status
          from homework h join subject s on s.id = h.subject_id
        """;

    private static Unit unit(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Unit(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class),
            rs.getInt(5), rs.getString(6), rs.getString(7));
    }

    private static Homework hw(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Homework(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4),
            rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class), rs.getString(9));
    }

    private Homework homework(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(HW_SQL + " where h.id = ?", (rs, i) -> hw(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void requireGrade(JdbcTemplate jdbc, RequestContext ctx, UUID gradeId, Permission permission, boolean write) {
        UUID campusId = jdbc.queryForList("select p.campus_id from grade_level g join programme p on p.id = g.programme_id where g.id = ?",
            UUID.class, gradeId).stream().findFirst().orElseThrow(ApiException::notFound);
        ScopePath path = access.campusPath(jdbc, ctx, campusId);
        Resource r = Resource.ordinary("curriculum", gradeId, path, null);
        authz.requireOrNotFound(jdbc, ctx, Permission.LEARNING_READ, r);
        if (write) {
            authz.requireOrForbidden(jdbc, ctx, permission, r);
        }
    }

    private void requireSection(JdbcTemplate jdbc, RequestContext ctx, UUID sectionId, Permission permission, boolean write) {
        ScopePath path = access.sectionPath(jdbc, ctx, sectionId);
        Resource r = Resource.ordinary("learning", sectionId, path, null);
        authz.requireOrNotFound(jdbc, ctx, Permission.LEARNING_READ, r);
        if (write) {
            authz.requireOrForbidden(jdbc, ctx, permission, r);
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ---- a child's own work, added by a guardian or the class's teacher -----------------------------------------------

    private UUID workId(JdbcTemplate jdbc, UUID homeworkId, UUID studentId) {
        return jdbc.queryForList("select id from student_work where homework_id = ? and student_person_id = ?", UUID.class, homeworkId, studentId)
            .stream().findFirst().orElse(null);
    }

    /** Anyone who may already read the child's schoolwork may read the child's work. */
    @GetMapping("/students/{studentId}/homework/{homeworkId}/work")
    public List<AttachmentStore.FileView> studentWork(RequestContext ctx, @PathVariable UUID studentId, @PathVariable UUID homeworkId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudentAcademic(jdbc, ctx, studentId);
            UUID id = workId(jdbc, homeworkId, studentId);
            return id == null ? List.of() : files.list(jdbc, "STUDENT_WORK", id);
        });
    }

    /** Only a guardian of the child, or the teacher of the class, may add work; never after the homework is cancelled. */
    @PostMapping("/students/{studentId}/homework/{homeworkId}/work")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addStudentWork(RequestContext ctx, @PathVariable UUID studentId, @PathVariable UUID homeworkId,
                                                         @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudentAcademic(jdbc, ctx, studentId);
            Homework h = homework(jdbc, homeworkId);
            boolean guardian = jdbc.queryForObject("""
                select count(*) from guardian_relationship where guardian_person_id = ? and student_person_id = ? and status = 'ACTIVE'
                   and can_view_academic and (valid_to is null or valid_to > now())
                """, Long.class, ctx.actor().personId(), studentId) > 0;
            if (!guardian) {
                requireSection(jdbc, ctx, h.sectionId(), Permission.LEARNING_WRITE, true);
                TeachingRule.requireMayTeach(jdbc, ctx, h.sectionId(), h.subjectId(), LocalDate.now(), "add a child's work to its homework");
            }
            UUID id = workId(jdbc, homeworkId, studentId);
            if (id == null) {
                try {
                    id = jdbc.queryForObject("insert into student_work (tenant_id, homework_id, student_person_id, created_by) values (?, ?, ?, ?) returning id",
                        UUID.class, ctx.tenant().value(), homeworkId, studentId, ctx.actor().personId());
                } catch (DataIntegrityViolationException e) {
                    throw ApiException.notFound();
                }
            }
            files.add(jdbc, ctx, "STUDENT_WORK", id, up);
            return files.list(jdbc, "STUDENT_WORK", id);
        });
    }

    @GetMapping("/students/{studentId}/homework/{homeworkId}/work/{fileId}")
    public ResponseEntity<byte[]> studentWorkFile(RequestContext ctx, @PathVariable UUID studentId, @PathVariable UUID homeworkId, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStudentAcademic(jdbc, ctx, studentId);
            UUID id = workId(jdbc, homeworkId, studentId);
            if (id == null) {
                throw ApiException.notFound();
            }
            return files.download(jdbc, ctx, "STUDENT_WORK", id, fileId);
        });
    }

    // ---- worksheets kept with homework -----------------------------------------------------------------------

    @PostMapping("/homework/{id}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentStore.FileView> addHomeworkFile(RequestContext ctx, @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        UploadedFile up = UploadedFile.accept(file, scanner);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Homework h = homework(jdbc, id);
            requireSection(jdbc, ctx, h.sectionId(), Permission.LEARNING_WRITE, true);
            TeachingRule.requireMayTeach(jdbc, ctx, h.sectionId(), h.subjectId(), LocalDate.now(), "attach to its homework");
            files.add(jdbc, ctx, "HOMEWORK", id, up);
            return files.list(jdbc, "HOMEWORK", id);
        });
    }

    /** Staff who can read the class, and guardians of a child enrolled in it, may see the worksheets. */
    private void requireHomeworkRead(JdbcTemplate jdbc, RequestContext ctx, Homework h) {
        try {
            requireSection(jdbc, ctx, h.sectionId(), Permission.LEARNING_READ, false);
            return;
        } catch (ApiException e) {
            // not staff of this class: a guardian of an enrolled child may still read it
        }
        List<UUID> kids = jdbc.queryForList("select student_person_id from student_enrollment where class_section_id = ? and status = 'ENROLLED'", UUID.class, h.sectionId());
        for (UUID kid : kids) {
            java.util.Optional<ScopePath> path = scopes.studentPath(jdbc, ctx.tenant(), kid);
            if (path.isPresent() && authz.check(jdbc, ctx, Permission.STUDENT_READ_ACADEMIC, Resource.ordinary("homework", null, path.get(), kid)).allowed()) {
                return;
            }
        }
        throw ApiException.notFound();
    }

    @GetMapping("/homework/{id}/files")
    public List<AttachmentStore.FileView> homeworkFiles(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireHomeworkRead(jdbc, ctx, homework(jdbc, id));
            return files.list(jdbc, "HOMEWORK", id);
        });
    }

    @GetMapping("/homework/{id}/files/{fileId}")
    public ResponseEntity<byte[]> homeworkFile(RequestContext ctx, @PathVariable UUID id, @PathVariable UUID fileId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireHomeworkRead(jdbc, ctx, homework(jdbc, id));
            return files.download(jdbc, ctx, "HOMEWORK", id, fileId);
        });
    }
}
