package com.schoomano.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.schoomano.domain.academic.GradeScale;
import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.assessment.AnnualWeighting;
import com.schoomano.domain.assessment.ClassStanding;
import com.schoomano.domain.assessment.ReportCalculator;
import com.schoomano.domain.assessment.ReportCalculator.Kind;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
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
 * B11 assessment and report cards (M09). A teacher creates an assessment (subject, term, maximum, weight), enters
 * marks, and locks it; a locked mark can still be corrected, but only with a written reason, and every change is
 * kept. Report cards are published for a whole class and term once every assessment is locked and every enrolled
 * child has a mark. A published card is a frozen snapshot (with the grade scale that applied); correcting it
 * publishes a new revision with a reason and the earlier ones stay.
 */
@RestController
@RequestMapping("/api/v1")
public class AssessmentController {

    private static final int MAX_BATCH = 200;

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;
    private final ObjectMapper json;

    public AssessmentController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access,
                                ScopeDirectory scopes, ObjectMapper json) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
        this.json = json;
    }

    public record CreateRequest(@NotNull UUID subjectId, @NotNull UUID termId,
                                @NotBlank @Size(min = 2, max = 80) String name,
                                @NotNull @DecimalMin("0.01") BigDecimal maxMarks,
                                @Min(1) @Max(100) int weightPercent, LocalDate heldOn) { }

    public record AssessmentView(UUID id, UUID sectionId, UUID subjectId, String subjectName, UUID termId, String termLabel,
                                 String name, BigDecimal maxMarks, int weightPercent, LocalDate heldOn, String status,
                                 int marksEntered, int students) { }

    public record MarkRow(UUID studentId, String schoolRef, String name, String kind, BigDecimal marks, Integer version) { }

    public record MarksView(AssessmentView assessment, List<MarkRow> marks) { }

    public record MarkEntry(@NotNull UUID studentId, @NotBlank String kind, BigDecimal marks) { }

    public record MarksRequest(@NotNull @Size(min = 1, max = MAX_BATCH) List<@Valid MarkEntry> entries,
                               @Size(max = 200) String reason) { }

    public record MarksResult(int created, int changed, int unchanged) { }

    public record SubjectLine(UUID subjectId, String name, BigDecimal percent, String grade, int assessments) { }

    public record StudentPreview(UUID studentId, String name, List<SubjectLine> subjects, BigDecimal overallPercent,
                                 String overallGrade, Integer publishedRevision, boolean changed, Integer rank, Integer classSize,
                                 BigDecimal classAverage, String comment, Map<String, String> coScholastic) { }

    public record CommentEntry(@NotNull UUID studentId, @Size(max = 500) String comment) { }

    public record CommentsRequest(@NotNull @Size(min = 1, max = MAX_BATCH) List<@Valid CommentEntry> entries) { }

    public record Preview(UUID sectionId, UUID termId, boolean ready, List<String> blockers, Integer gradeScaleVersion,
                          List<StudentPreview> students) { }

    public record PublishRequest(@Size(max = 200) String reason) { }

    public record PublishResult(int published, int unchanged) { }

    public record ReportCardView(UUID id, UUID termId, String termLabel, String sectionLabel, int revision,
                                 String revisionReason, List<SubjectLine> subjects, BigDecimal overallPercent,
                                 String overallGrade, JsonNode gradeScale, OffsetDateTime publishedAt, BigDecimal classAverage,
                                 String teacherComment, Map<String, String> coScholastic) { }

    public static final java.util.List<String> AREAS = java.util.List.of("ART", "PHYSICAL_EDUCATION", "WORK_EDUCATION", "DISCIPLINE");

    public record AreaEntry(@NotNull UUID studentId, @NotBlank String area, String grade) { }

    public record AreasRequest(@NotNull @Size(min = 1, max = MAX_BATCH) List<@Valid AreaEntry> entries) { }

    public record AreaGrades(UUID sectionId, UUID termId, List<String> areas, Map<UUID, Map<String, String>> grades) { }

    // ---- assessments ----------------------------------------------------------------------------------------

    @PostMapping("/sections/{sectionId}/assessments")
    @ResponseStatus(HttpStatus.CREATED)
    public AssessmentView create(RequestContext ctx, @PathVariable UUID sectionId, @Valid @RequestBody CreateRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireWrite(jdbc, ctx, sectionId);
            TeachingRule.requireMayTeach(jdbc, ctx, sectionId, req.subjectId(), java.time.LocalDate.now(), "set its assessments");
            UUID id = UUID.randomUUID();
            try {
                jdbc.update("""
                    insert into assessment (id, tenant_id, class_section_id, subject_id, term_id, name, max_marks, weight_percent, held_on, created_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, ctx.tenant().value(), sectionId, req.subjectId(), req.termId(), req.name().trim(),
                    req.maxMarks(), req.weightPercent(), req.heldOn(), ctx.actor().personId());
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_assessment", "This class already has an assessment with that name for this subject and term.");
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_assessment", "The subject and term must belong to this class's programme and year.");
            }
            audit.write(jdbc, ctx, "assessment.created", "assessment", id.toString(), "SUCCESS", null,
                Map.of("sectionId", sectionId, "name", req.name().trim(), "maxMarks", req.maxMarks(), "weightPercent", req.weightPercent()));
            return view(jdbc, id);
        });
    }

    @GetMapping("/sections/{sectionId}/assessments")
    public List<AssessmentView> list(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam(required = false) UUID termId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, sectionId);
            return jdbc.query(VIEW_SQL + " where a.class_section_id = ? and (?::uuid is null or a.term_id = ?) order by t.starts_on, sub.name, a.name",
                (rs, i) -> mapView(rs), sectionId, termId, termId);
        });
    }

    @GetMapping("/assessments/{id}/marks")
    public MarksView marks(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AssessmentView a = viewOrNotFound(jdbc, id);
            requireRead(jdbc, ctx, a.sectionId());
            return new MarksView(a, jdbc.query("""
                select p.id, p.school_ref, trim(p.given_name || ' ' || coalesce(p.family_name, '')), m.kind, m.marks, m.version
                  from student_enrollment e
                  join person p on p.id = e.student_person_id
                  left join assessment_mark m on m.assessment_id = ? and m.student_person_id = p.id
                 where e.class_section_id = ? and e.status = 'ENROLLED'
                 order by p.given_name, p.family_name
                """, (rs, i) -> new MarkRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getBigDecimal(5), (Integer) rs.getObject(6)), id, a.sectionId()));
        });
    }

    @PutMapping("/assessments/{id}/marks")
    public MarksResult enter(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody MarksRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AssessmentView a = viewOrNotFound(jdbc, id);
            requireWrite(jdbc, ctx, a.sectionId());
            TeachingRule.requireMayTeach(jdbc, ctx, a.sectionId(), a.subjectId(), java.time.LocalDate.now(), "enter its marks");
            boolean locked = "LOCKED".equals(a.status());
            String reason = req.reason() == null ? null : req.reason().trim();
            if (locked && (reason == null || reason.length() < 5)) {
                throw ApiException.badRequest("reason_required", "This assessment is locked. Say why the marks are changing (at least 5 characters).");
            }
            Set<UUID> enrolled = Set.copyOf(jdbc.queryForList(
                "select student_person_id from student_enrollment where class_section_id = ? and status = 'ENROLLED'", UUID.class, a.sectionId()));
            Map<UUID, MarkEntry> wanted = new LinkedHashMap<>();
            for (MarkEntry e : req.entries()) {
                if (!enrolled.contains(e.studentId())) {
                    throw ApiException.badRequest("not_in_class", "A student in this list is not in this class.");
                }
                Kind kind = kind(e.kind());
                if (kind == Kind.SCORED) {
                    if (e.marks() == null || e.marks().signum() < 0 || e.marks().compareTo(a.maxMarks()) > 0 || e.marks().scale() > 2) {
                        throw ApiException.badRequest("invalid_marks", "Marks must be between 0 and " + a.maxMarks().stripTrailingZeros().toPlainString() + ", with at most two decimals.");
                    }
                } else if (e.marks() != null) {
                    throw ApiException.badRequest("invalid_marks", "Absent and exempt students have no marks.");
                }
                if (wanted.put(e.studentId(), e) != null) {
                    throw ApiException.badRequest("duplicate_student", "A student appears twice in this list.");
                }
            }
            Map<UUID, Object[]> current = new HashMap<>();
            jdbc.query("select student_person_id, id, kind, marks from assessment_mark where assessment_id = ?",
                rs -> { current.put(rs.getObject(1, UUID.class), new Object[] {rs.getObject(2, UUID.class), rs.getString(3), rs.getBigDecimal(4)}); }, id);
            int created = 0;
            int changed = 0;
            int unchanged = 0;
            for (MarkEntry e : wanted.values()) {
                Object[] cur = current.get(e.studentId());
                if (cur == null) {
                    jdbc.update("""
                        insert into assessment_mark (tenant_id, assessment_id, student_person_id, kind, marks, change_reason, updated_by)
                        values (?, ?, ?, ?, ?, ?, ?)
                        """, ctx.tenant().value(), id, e.studentId(), e.kind(), e.marks(), locked ? reason : null, ctx.actor().personId());
                    created++;
                } else if (cur[1].equals(e.kind()) && sameMarks((BigDecimal) cur[2], e.marks())) {
                    unchanged++;
                } else {
                    jdbc.update("update assessment_mark set kind = ?, marks = ?, change_reason = ?, updated_by = ? where id = ?",
                        e.kind(), e.marks(), locked ? reason : null, ctx.actor().personId(), cur[0]);
                    changed++;
                }
            }
            if (locked && (created + changed) > 0) {
                audit.write(jdbc, ctx, "assessment.marks_corrected", "assessment", id.toString(), "SUCCESS", reason,
                    Map.of("created", created, "changed", changed));
            }
            return new MarksResult(created, changed, unchanged);
        });
    }

    @PostMapping("/assessments/{id}/lock")
    public AssessmentView lock(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AssessmentView a = viewOrNotFound(jdbc, id);
            requireWrite(jdbc, ctx, a.sectionId());
            TeachingRule.requireMayTeach(jdbc, ctx, a.sectionId(), a.subjectId(), java.time.LocalDate.now(), "lock its assessments");
            if ("LOCKED".equals(a.status())) {
                return a;
            }
            jdbc.update("update assessment set status = 'LOCKED', locked_by = ?, locked_at = now() where id = ?", ctx.actor().personId(), id);
            audit.write(jdbc, ctx, "assessment.locked", "assessment", id.toString(), "SUCCESS", null, Map.of("sectionId", a.sectionId()));
            return view(jdbc, id);
        });
    }

    // ---- report cards ---------------------------------------------------------------------------------------

    public record WeightEntry(@NotNull UUID termId, @Min(1) @Max(100) int weightPercent) { }

    public record WeightsRequest(@NotNull @Size(min = 1, max = 12) List<@Valid WeightEntry> weights) { }

    public record WeightView(UUID termId, String label, int weightPercent) { }

    public record AnnualStudent(UUID studentId, String name, BigDecimal overallPercent, String grade, Integer rank, List<TermPercent> terms) { }

    public record TermPercent(UUID termId, String label, int weightPercent, BigDecimal percent) { }

    public record AnnualSummary(UUID sectionId, boolean ready, List<String> blockers, List<AnnualStudent> students) { }

    /** B158: how much each term counts towards the year, for one programme. The weights must add up to 100. */
    @PutMapping("/academic-years/{yearId}/programmes/{programmeId}/term-weights")
    public List<WeightView> setWeights(RequestContext ctx, @PathVariable UUID yearId, @PathVariable UUID programmeId, @Valid @RequestBody WeightsRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            Resource scope = Resource.ordinary("assessment", yearId, access.campusPath(jdbc, ctx, year.campusId()), null);
            authz.requireOrNotFound(jdbc, ctx, Permission.ASSESSMENT_READ, scope);
            authz.requireOrForbidden(jdbc, ctx, Permission.REPORT_PUBLISH, scope);
            if (req.weights().stream().mapToInt(WeightEntry::weightPercent).sum() != 100) {
                throw ApiException.badRequest("weights_not_100", "The term weights must add up to 100.");
            }
            if (req.weights().stream().map(WeightEntry::termId).distinct().count() != req.weights().size()) {
                throw ApiException.badRequest("duplicate_term", "Each term can be listed once.");
            }
            List<UUID> terms = jdbc.queryForList("select id from academic_term where academic_year_id = ? and programme_id = ?", UUID.class, yearId, programmeId);
            if (!terms.containsAll(req.weights().stream().map(WeightEntry::termId).toList()) || terms.size() != req.weights().size()) {
                throw ApiException.badRequest("wrong_terms", "Give a weight to every term of this programme and year, and to no other.");
            }
            try {
                jdbc.update("delete from term_weight where term_id in (select id from academic_term where academic_year_id = ? and programme_id = ?)", yearId, programmeId);
                for (WeightEntry w : req.weights()) {
                    jdbc.update("insert into term_weight (tenant_id, term_id, weight_percent, set_by) values (?, ?, ?, ?)",
                        ctx.tenant().value(), w.termId(), w.weightPercent(), ctx.actor().personId());
                }
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw ApiException.badRequest("weights_not_100", "The term weights must add up to 100.");
            }
            audit.write(jdbc, ctx, "report_card.term_weights_set", "academic_year", yearId.toString(), "SUCCESS", null, Map.of("programmeId", programmeId.toString()));
            return weights(jdbc, yearId, programmeId);
        });
    }

    @GetMapping("/academic-years/{yearId}/programmes/{programmeId}/term-weights")
    public List<WeightView> getWeights(RequestContext ctx, @PathVariable UUID yearId, @PathVariable UUID programmeId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            authz.requireOrNotFound(jdbc, ctx, Permission.ASSESSMENT_READ, Resource.ordinary("assessment", yearId, access.campusPath(jdbc, ctx, year.campusId()), null));
            return weights(jdbc, yearId, programmeId);
        });
    }

    private List<WeightView> weights(JdbcTemplate jdbc, UUID yearId, UUID programmeId) {
        return jdbc.query("""
            select t.id, t.label, w.weight_percent from academic_term t left join term_weight w on w.term_id = t.id
             where t.academic_year_id = ? and t.programme_id = ? order by t.starts_on
            """, (rs, i) -> new WeightView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)), yearId, programmeId);
    }

    /** B158: the year's percentage for every child in a class, once every weighted term can be reported. */
    @GetMapping("/sections/{sectionId}/annual-summary")
    public AnnualSummary annual(RequestContext ctx, @PathVariable UUID sectionId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, sectionId);
            List<Object[]> terms = jdbc.query("""
                select t.id, t.label, w.weight_percent, t.ends_on
                  from class_section s join grade_level g on g.id = s.grade_level_id
                  join academic_term t on t.programme_id = g.programme_id and t.academic_year_id = s.academic_year_id
                  left join term_weight w on w.term_id = t.id
                 where s.id = ? order by t.starts_on
                """, (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), (Integer) rs.getObject(3), rs.getObject(4, java.time.LocalDate.class)}, sectionId);
            List<String> blockers = new ArrayList<>();
            if (terms.isEmpty() || terms.stream().anyMatch(t -> t[2] == null) || terms.stream().mapToInt(t -> (Integer) t[2]).sum() != 100) {
                blockers.add("Set the term weights (adding up to 100) for this programme and year first.");
                return new AnnualSummary(sectionId, false, blockers, List.of());
            }
            Map<UUID, List<TermPercent>> perStudent = new java.util.LinkedHashMap<>();
            Map<UUID, String> names = new HashMap<>();
            JsonNode lastScale = null;
            for (Object[] t : terms) {
                Computation c = compute(jdbc, sectionId, (UUID) t[0]);
                if (!c.blockers().isEmpty()) {
                    c.blockers().forEach(b -> blockers.add(t[1] + ": " + b));
                    continue;
                }
                lastScale = c.scaleJson();
                for (StudentResult r : c.students()) {
                    names.put(r.studentId(), r.name());
                    perStudent.computeIfAbsent(r.studentId(), k -> new ArrayList<>()).add(new TermPercent((UUID) t[0], (String) t[1], (Integer) t[2], r.overall()));
                }
            }
            if (!blockers.isEmpty()) {
                return new AnnualSummary(sectionId, false, blockers, List.of());
            }
            List<GradeScale.Band> bands = new ArrayList<>();
            for (JsonNode b : lastScale.get("bands")) {
                bands.add(new GradeScale.Band(b.get("grade").asText(), b.get("minPercent").asInt()));
            }
            GradeScale scale = new GradeScale(bands);
            List<Object[]> rows = new ArrayList<>();
            for (Map.Entry<UUID, List<TermPercent>> e : perStudent.entrySet()) {
                if (e.getValue().size() != terms.size()) {
                    blockers.add(names.get(e.getKey()) + " was not graded in every term.");
                    continue;
                }
                BigDecimal overall = AnnualWeighting.combine(e.getValue().stream().map(x -> new AnnualWeighting.Term(x.weightPercent(), x.percent())).toList());
                rows.add(new Object[] {e.getKey(), overall, e.getValue()});
            }
            if (!blockers.isEmpty()) {
                return new AnnualSummary(sectionId, false, blockers, List.of());
            }
            List<ClassStanding.Standing> standing = ClassStanding.of(rows.stream().map(r -> (BigDecimal) r[1]).toList());
            List<AnnualStudent> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                Object[] r = rows.get(i);
                @SuppressWarnings("unchecked")
                List<TermPercent> tp = (List<TermPercent>) r[2];
                out.add(new AnnualStudent((UUID) r[0], names.get((UUID) r[0]), (BigDecimal) r[1], scale.gradeFor(((BigDecimal) r[1]).doubleValue()), standing.get(i).rank(), tp));
            }
            out.sort(java.util.Comparator.comparing(AnnualStudent::rank).thenComparing(AnnualStudent::name));
            return new AnnualSummary(sectionId, true, List.of(), out);
        });
    }

    @GetMapping("/sections/{sectionId}/report-preview")
    public Preview preview(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam UUID termId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, sectionId);
            return toPreview(compute(jdbc, sectionId, termId));
        });
    }

    /** Teacher comments for a term's report cards. An empty comment removes it. Audited as report_card.comments_saved. */
    @PutMapping("/sections/{sectionId}/report-comments")
    public Map<String, Integer> saveComments(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam UUID termId,
                                             @Valid @RequestBody CommentsRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireWrite(jdbc, ctx, sectionId);
            TeachingRule.requireClassTeacher(jdbc, ctx, sectionId, "write its report comments");
            Integer inTerm = jdbc.queryForObject("""
                select count(*) from class_section s join grade_level g on g.id = s.grade_level_id
                  join academic_term t on t.id = ? and t.programme_id = g.programme_id and t.academic_year_id = s.academic_year_id
                 where s.id = ?
                """, Integer.class, termId, sectionId);
            if (inTerm == null || inTerm == 0) {
                throw ApiException.notFound();
            }
            Set<UUID> enrolled = new HashSet<>(jdbc.queryForList(
                "select student_person_id from student_enrollment where class_section_id = ? and status = 'ENROLLED'", UUID.class, sectionId));
            int saved = 0;
            for (CommentEntry e : req.entries()) {
                if (!enrolled.contains(e.studentId())) {
                    throw ApiException.badRequest("not_in_class", "A student in this list is not in this class.");
                }
                String text = e.comment() == null ? "" : e.comment().trim();
                if (text.isEmpty()) {
                    jdbc.update("delete from report_card_comment where student_person_id = ? and term_id = ?", e.studentId(), termId);
                } else {
                    jdbc.update("""
                        insert into report_card_comment (tenant_id, student_person_id, term_id, comment, written_by)
                        values (?, ?, ?, ?, ?)
                        on conflict (tenant_id, student_person_id, term_id)
                        do update set comment = excluded.comment, written_by = excluded.written_by, written_at = now()
                        """, ctx.tenant().value(), e.studentId(), termId, text, ctx.actor().personId());
                }
                saved++;
            }
            audit.write(jdbc, ctx, "report_card.comments_saved", "class_section", sectionId.toString(), "SUCCESS", null,
                Map.of("termId", termId, "count", saved));
            return Map.of("saved", saved);
        });
    }

    /** The co-scholastic grades (art, PE, work education, discipline) already written for a class and term. */
    @GetMapping("/sections/{sectionId}/co-scholastic")
    public AreaGrades areas(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam UUID termId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, sectionId);
            return new AreaGrades(sectionId, termId, AREAS, areaGrades(jdbc, sectionId, termId));
        });
    }

    /** Writes co-scholastic grades (A to E); an empty grade removes one. The class teacher writes them; publishing freezes them onto the card. */
    @PutMapping("/sections/{sectionId}/co-scholastic")
    public AreaGrades saveAreas(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam UUID termId, @Valid @RequestBody AreasRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireWrite(jdbc, ctx, sectionId);
            TeachingRule.requireClassTeacher(jdbc, ctx, sectionId, "grade its co-scholastic areas");
            Integer inTerm = jdbc.queryForObject("""
                select count(*) from class_section s join grade_level g on g.id = s.grade_level_id
                  join academic_term t on t.id = ? and t.programme_id = g.programme_id and t.academic_year_id = s.academic_year_id
                 where s.id = ?
                """, Integer.class, termId, sectionId);
            if (inTerm == null || inTerm == 0) {
                throw ApiException.notFound();
            }
            Set<UUID> enrolled = new HashSet<>(jdbc.queryForList(
                "select student_person_id from student_enrollment where class_section_id = ? and status = 'ENROLLED'", UUID.class, sectionId));
            for (AreaEntry e : req.entries()) {
                if (!AREAS.contains(e.area())) {
                    throw ApiException.badRequest("invalid_area", "Area must be one of " + String.join(", ", AREAS) + ".");
                }
                if (!enrolled.contains(e.studentId())) {
                    throw ApiException.badRequest("not_in_class", "A student in this list is not in this class.");
                }
                String grade = e.grade() == null ? "" : e.grade().trim().toUpperCase();
                if (grade.isEmpty()) {
                    jdbc.update("delete from report_card_area where student_person_id = ? and term_id = ? and area = ?", e.studentId(), termId, e.area());
                } else if (!grade.matches("[A-E]")) {
                    throw ApiException.badRequest("invalid_grade", "A co-scholastic grade is A, B, C, D or E.");
                } else {
                    jdbc.update("""
                        insert into report_card_area (tenant_id, student_person_id, term_id, area, grade, written_by) values (?, ?, ?, ?, ?, ?)
                        on conflict (tenant_id, student_person_id, term_id, area)
                        do update set grade = excluded.grade, written_by = excluded.written_by, written_at = now()
                        """, ctx.tenant().value(), e.studentId(), termId, e.area(), grade, ctx.actor().personId());
                }
            }
            audit.write(jdbc, ctx, "report_card.areas_saved", "class_section", sectionId.toString(), "SUCCESS", null,
                Map.of("termId", termId, "count", req.entries().size()));
            return new AreaGrades(sectionId, termId, AREAS, areaGrades(jdbc, sectionId, termId));
        });
    }

    private static Map<UUID, Map<String, String>> areaGrades(JdbcTemplate jdbc, UUID sectionId, UUID termId) {
        Map<UUID, Map<String, String>> out = new java.util.LinkedHashMap<>();
        jdbc.query("""
            select a.student_person_id, a.area, a.grade from report_card_area a
             where a.term_id = ? and a.student_person_id in (select student_person_id from student_enrollment where class_section_id = ?)
             order by a.area
            """, rs -> { out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.TreeMap<>()).put(rs.getString(2), rs.getString(3)); }, termId, sectionId);
        return out;
    }

    @PostMapping("/sections/{sectionId}/report-cards/publish")
    public PublishResult publish(RequestContext ctx, @PathVariable UUID sectionId, @RequestParam UUID termId,
                                 @Valid @RequestBody(required = false) PublishRequest req) {
        String reason = req == null || req.reason() == null ? null : req.reason().trim();
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = access.sectionPath(jdbc, ctx, sectionId);
            authz.requireOrNotFound(jdbc, ctx, Permission.ASSESSMENT_READ, Resource.ordinary("assessment", sectionId, path, null));
            authz.requireOrForbidden(jdbc, ctx, Permission.REPORT_PUBLISH, Resource.ordinary("report_card", sectionId, path, null));
            TeachingRule.requireClassTeacher(jdbc, ctx, sectionId, "publish its report cards");
            Computation c = compute(jdbc, sectionId, termId);
            if (!c.blockers().isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT, "not_ready", "Report cards cannot be published yet.", Map.of("problems", c.blockers()));
            }
            List<StudentResult> todo = c.students().stream().filter(StudentResult::changed).toList();
            boolean revising = todo.stream().anyMatch(s -> s.publishedRevision() != null);
            if (revising && (reason == null || reason.length() < 5)) {
                throw ApiException.badRequest("reason_required", "Say why these report cards are being corrected (at least 5 characters).");
            }
            String scaleJson = write(c.scaleJson());
            for (StudentResult s : todo) {
                int revision = s.publishedRevision() == null ? 1 : s.publishedRevision() + 1;
                jdbc.update("""
                    insert into report_card (tenant_id, student_person_id, term_id, class_section_id, revision, revision_reason,
                                             grade_scale_version, grade_scale, subjects, overall_percent, overall_grade, published_by,
                                             class_average, class_rank, class_size, teacher_comment, co_scholastic)
                    values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                    """, ctx.tenant().value(), s.studentId(), termId, sectionId, revision, revision == 1 ? null : reason,
                    c.scaleVersion(), scaleJson, write(s.lines()), s.overall(), s.grade(), ctx.actor().personId(),
                    s.classAverage(), s.rank(), s.classSize(), s.comment(),
                    s.coScholastic().isEmpty() ? null : write(s.coScholastic()));
            }
            if (!todo.isEmpty()) {
                audit.write(jdbc, ctx, revising ? "report_card.revised" : "report_card.published", "class_section", sectionId.toString(),
                    "SUCCESS", reason, Map.of("termId", termId, "count", todo.size(), "gradeScaleVersion", c.scaleVersion()));
            }
            return new PublishResult(todo.size(), c.students().size() - todo.size());
        });
    }

    /** Latest revision of each term's card for one child. Guardians need view-academic; staff need academic read in scope. */
    @GetMapping("/students/{studentId}/report-cards")
    public List<ReportCardView> forStudent(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_ACADEMIC, Resource.ordinary("report_card", null, path, studentId));
            return jdbc.query("""
                select distinct on (r.term_id) r.id, r.term_id, t.label, g.name || ' ' || s.code, r.revision, r.revision_reason,
                       r.subjects::text, r.overall_percent, r.overall_grade, r.grade_scale::text, r.published_at, r.class_average, r.teacher_comment, r.co_scholastic::text
                  from report_card r
                  join academic_term t on t.id = r.term_id
                  join class_section s on s.id = r.class_section_id
                  join grade_level g on g.id = s.grade_level_id
                 where r.student_person_id = ?
                 order by r.term_id, r.revision desc
                """, (rs, i) -> new ReportCardView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                    rs.getInt(5), rs.getString(6), lines(rs.getString(7)), rs.getBigDecimal(8), rs.getString(9), parse(rs.getString(10)),
                    rs.getObject(11, OffsetDateTime.class), rs.getBigDecimal(12), rs.getString(13), coMap(rs.getString(14))), studentId).stream()
                .sorted(java.util.Comparator.comparing(ReportCardView::publishedAt).reversed()).toList();
        });
    }

    /** One published report card as a PDF, for the same people who may read it: guardians of the child, and staff with academic read in scope. */
    @GetMapping("/report-cards/{id}/card.pdf")
    public org.springframework.http.ResponseEntity<byte[]> cardPdf(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> r = jdbc.queryForList("""
                select r.student_person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')) as student, t.label as term,
                       g.name || ' ' || s.code as section, r.revision, r.subjects::text as subjects, r.overall_percent, r.overall_grade,
                       r.published_at, r.class_average, r.teacher_comment, r.co_scholastic::text as co, le.name as school, c.name as campus
                  from report_card r
                  join person p on p.id = r.student_person_id
                  join academic_term t on t.id = r.term_id
                  join class_section s on s.id = r.class_section_id
                  join grade_level g on g.id = s.grade_level_id
                  join academic_year y on y.id = s.academic_year_id
                  join campus c on c.tenant_id = y.tenant_id and c.id = y.campus_id
                  join legal_entity le on le.tenant_id = c.tenant_id and le.id = c.legal_entity_id
                 where r.id = ?
                """, id).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID studentId = (UUID) r.get("student_person_id");
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.STUDENT_READ_ACADEMIC, Resource.ordinary("report_card", null, path, studentId));
            var lines = new ArrayList<com.schoomano.domain.fees.SimplePdf.Line>();
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line(String.valueOf(r.get("school")), 16, true));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line(String.valueOf(r.get("campus")), 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("REPORT CARD, " + r.get("term"), 14, true));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Student: " + r.get("student"), 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Class: " + r.get("section"), 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Subject                                              Percent      Grade", 10, true));
            for (SubjectLine l : lines(String.valueOf(r.get("subjects")))) {
                String name = l.name().length() > 40 ? l.name().substring(0, 40) : l.name();
                lines.add(new com.schoomano.domain.fees.SimplePdf.Line(name + "  -  " + l.percent().setScale(1, java.math.RoundingMode.HALF_UP).toPlainString() + "%  -  " + l.grade(), 11, false));
            }
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Overall: " + ((BigDecimal) r.get("overall_percent")).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString()
                + "%, grade " + r.get("overall_grade"), 12, true));
            if (r.get("class_average") != null) {
                lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Class average: " + ((BigDecimal) r.get("class_average")).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString() + "%", 11, false));
            }
            Map<String, String> co = coMap((String) r.get("co"));
            if (!co.isEmpty()) {
                lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
                lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Co-scholastic areas", 11, true));
                co.forEach((area, grade) -> lines.add(new com.schoomano.domain.fees.SimplePdf.Line(area.replace('_', ' ').toLowerCase(java.util.Locale.ROOT) + ": " + grade, 11, false)));
            }
            if (r.get("teacher_comment") != null) {
                lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
                lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Teacher's comment", 11, true));
                String comment = String.valueOf(r.get("teacher_comment"));
                for (int i = 0; i < comment.length() && i < 1200; i += 90) {
                    lines.add(new com.schoomano.domain.fees.SimplePdf.Line(comment.substring(i, Math.min(comment.length(), i + 90)), 11, false));
                }
            }
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Revision " + r.get("revision") + ", published "
                + ((OffsetDateTime) r.get("published_at")).atZoneSameInstant(java.time.ZoneId.of("Asia/Kolkata")).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")) + ".", 9, false));
            audit.write(jdbc, ctx, "report_card.downloaded", "report_card", id.toString(), "SUCCESS", null, Map.of("revision", r.get("revision")));
            return org.springframework.http.ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"report-card-" + id.toString().substring(0, 8) + ".pdf\"")
                .header("X-Content-Type-Options", "nosniff")
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-store")
                .body(com.schoomano.domain.fees.SimplePdf.document(lines));
        });
    }

    // ---- computation ----------------------------------------------------------------------------------------

    private record StudentResult(UUID studentId, String name, List<SubjectLine> lines, BigDecimal overall, String grade,
                                 Integer publishedRevision, boolean changed, Integer rank, Integer classSize, BigDecimal classAverage,
                                 String comment, Map<String, String> coScholastic) { }

    private record Computation(UUID sectionId, UUID termId, List<String> blockers, JsonNode scaleJson, Integer scaleVersion,
                               List<StudentResult> students) { }

    private Computation compute(JdbcTemplate jdbc, UUID sectionId, UUID termId) {
        Map<String, Object> term = jdbc.queryForList("""
            select t.ends_on, g.programme_id, y.campus_id from class_section s
              join grade_level g on g.id = s.grade_level_id
              join academic_year y on y.id = s.academic_year_id
              join academic_term t on t.id = ? and t.programme_id = g.programme_id and t.academic_year_id = s.academic_year_id
             where s.id = ?
            """, termId, sectionId).stream().findFirst().orElseThrow(ApiException::notFound);
        List<String> blockers = new ArrayList<>();

        List<Object[]> assessments = jdbc.query("""
            select a.id, a.name, a.status, a.max_marks, a.weight_percent, a.subject_id, sub.name
              from assessment a join subject sub on sub.id = a.subject_id
             where a.class_section_id = ? and a.term_id = ? order by sub.name, a.name
            """, (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4),
                rs.getBigDecimal(5), rs.getObject(6, UUID.class), rs.getString(7)}, sectionId, termId);
        if (assessments.isEmpty()) {
            blockers.add("There are no assessments for this class and term.");
        }
        List<String> open = assessments.stream().filter(a -> "OPEN".equals(a[2])).map(a -> a[6] + " – " + a[1]).toList();
        if (!open.isEmpty()) {
            blockers.add("Not locked yet: " + String.join(", ", open) + ".");
        }

        List<Object[]> students = jdbc.query("""
            select p.id, trim(p.given_name || ' ' || coalesce(p.family_name, '')) from student_enrollment e
              join person p on p.id = e.student_person_id
             where e.class_section_id = ? and e.status = 'ENROLLED' order by p.given_name, p.family_name
            """, (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}, sectionId);
        if (students.isEmpty()) {
            blockers.add("There are no enrolled students in this class.");
        }

        Map<String, Object[]> marks = new HashMap<>();
        jdbc.query("""
            select m.assessment_id, m.student_person_id, m.kind, m.marks from assessment_mark m
              join assessment a on a.id = m.assessment_id where a.class_section_id = ? and a.term_id = ?
            """, rs -> { marks.put(rs.getObject(1, UUID.class) + "|" + rs.getObject(2, UUID.class), new Object[] {rs.getString(3), rs.getBigDecimal(4)}); },
            sectionId, termId);
        int missing = 0;
        for (Object[] s : students) {
            for (Object[] a : assessments) {
                if (!marks.containsKey(a[0] + "|" + s[0])) {
                    missing++;
                }
            }
        }
        if (missing > 0) {
            blockers.add(missing + (missing == 1 ? " mark is" : " marks are") + " missing (enter a score, absent or exempt for every student).");
        }

        List<Object[]> scale = jdbc.query("""
            select version, value::text from config_version
             where config_key = ? and status = 'PUBLISHED'
               and ((scope_level = 'PROGRAMME' and scope_id = ?) or (scope_level = 'CAMPUS' and scope_id = ?))
               and effective_from <= ?::date::timestamptz and (effective_to is null or effective_to > ?::date::timestamptz)
             order by (scope_level = 'CAMPUS') desc, version desc limit 1
            """, (rs, i) -> new Object[] {rs.getInt(1), rs.getString(2)}, GradeScale.CONFIG_KEY, term.get("programme_id"),
            term.get("campus_id"), term.get("ends_on"), term.get("ends_on"));
        GradeScale gradeScale = null;
        JsonNode scaleJson = null;
        Integer scaleVersion = null;
        if (scale.isEmpty()) {
            blockers.add("No grade scale is in force for this programme at the end of the term.");
        } else {
            scaleJson = parse((String) scale.get(0)[1]);
            scaleVersion = (Integer) scale.get(0)[0];
            List<GradeScale.Band> bands = new ArrayList<>();
            for (JsonNode b : scaleJson.get("bands")) {
                bands.add(new GradeScale.Band(b.get("grade").asText(), b.get("minPercent").asInt()));
            }
            gradeScale = new GradeScale(bands);
        }

        List<StudentResult> results = new ArrayList<>();
        if (blockers.isEmpty()) {
            Map<UUID, Object[]> published = new HashMap<>();
            jdbc.query("""
                select distinct on (student_person_id) student_person_id, revision, subjects::text, overall_percent, class_rank, teacher_comment, co_scholastic::text
                  from report_card where class_section_id = ? and term_id = ? order by student_person_id, revision desc
                """, rs -> { published.put(rs.getObject(1, UUID.class), new Object[] {rs.getInt(2), rs.getString(3), rs.getBigDecimal(4), (Integer) rs.getObject(5), rs.getString(6), rs.getString(7)}); },
                sectionId, termId);
            Map<UUID, String> comments = new HashMap<>();
            jdbc.query("select student_person_id, comment from report_card_comment where term_id = ? and student_person_id in (select student_person_id from student_enrollment where class_section_id = ?)",
                rs -> { comments.put(rs.getObject(1, UUID.class), rs.getString(2)); }, termId, sectionId);
            Map<UUID, Map<String, String>> areas = areaGrades(jdbc, sectionId, termId);
            List<Object[]> drafts = new ArrayList<>();
            for (Object[] s : students) {
                List<ReportCalculator.Result> inputs = new ArrayList<>();
                for (Object[] a : assessments) {
                    Object[] m = marks.get(a[0] + "|" + s[0]);
                    inputs.add(new ReportCalculator.Result((UUID) a[5], (String) a[6], (UUID) a[0], (BigDecimal) a[3], (BigDecimal) a[4],
                        Kind.valueOf((String) m[0]), (BigDecimal) m[1]));
                }
                ReportCalculator.Outcome out = ReportCalculator.calculate(inputs, gradeScale);
                if (out == null) {
                    blockers.add(s[1] + " has nothing to grade (every assessment is exempt).");
                    continue;
                }
                List<SubjectLine> lines = out.subjects().stream()
                    .map(x -> new SubjectLine(x.subjectId(), x.subjectName(), x.percent(), x.grade(), x.assessments())).toList();
                drafts.add(new Object[] {s[0], s[1], lines, out.overallPercent(), out.overallGrade()});
            }
            List<ClassStanding.Standing> standing = ClassStanding.of(drafts.stream().map(d -> (BigDecimal) d[3]).toList());
            for (int i = 0; i < drafts.size(); i++) {
                Object[] d = drafts.get(i);
                @SuppressWarnings("unchecked")
                List<SubjectLine> lines = (List<SubjectLine>) d[2];
                BigDecimal overall = (BigDecimal) d[3];
                ClassStanding.Standing st = standing.get(i);
                String comment = comments.get((UUID) d[0]);
                Object[] pub = published.get((UUID) d[0]);
                // Older cards carry no rank, so a missing published rank is not a difference.
                boolean changed = pub == null || !sameLines(lines((String) pub[1]), lines)
                    || ((BigDecimal) pub[2]).compareTo(overall) != 0
                    || (pub[3] != null && !pub[3].equals(st.rank()))
                    || !java.util.Objects.equals(pub[4], comment)
                    || !coMap((String) pub[5]).equals(areas.getOrDefault((UUID) d[0], Map.of()));
                results.add(new StudentResult((UUID) d[0], (String) d[1], lines, overall, (String) d[4],
                    pub == null ? null : (Integer) pub[0], changed, st.rank(), st.size(), st.classAverage(), comment,
                    areas.getOrDefault((UUID) d[0], Map.of())));
            }
        }
        return new Computation(sectionId, termId, List.copyOf(blockers), scaleJson, scaleVersion, results);
    }

    private static Preview toPreview(Computation c) {
        return new Preview(c.sectionId(), c.termId(), c.blockers().isEmpty(), c.blockers(), c.scaleVersion(),
            c.students().stream().map(s -> new StudentPreview(s.studentId(), s.name(), s.lines(), s.overall(), s.grade(),
                s.publishedRevision(), s.changed(), s.rank(), s.classSize(), s.classAverage(), s.comment(), s.coScholastic())).toList());
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private static final String VIEW_SQL = """
        select a.id, a.class_section_id, a.subject_id, sub.name, a.term_id, t.label, a.name, a.max_marks, a.weight_percent,
               a.held_on, a.status,
               (select count(*) from assessment_mark m where m.assessment_id = a.id),
               (select count(*) from student_enrollment e where e.class_section_id = a.class_section_id and e.status = 'ENROLLED')
          from assessment a
          join subject sub on sub.id = a.subject_id
          join academic_term t on t.id = a.term_id
        """;

    private static AssessmentView mapView(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new AssessmentView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4),
            rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getBigDecimal(8), rs.getInt(9),
            rs.getObject(10, LocalDate.class), rs.getString(11), rs.getInt(12), rs.getInt(13));
    }

    private AssessmentView view(JdbcTemplate jdbc, UUID id) {
        return viewOrNotFound(jdbc, id);
    }

    private AssessmentView viewOrNotFound(JdbcTemplate jdbc, UUID id) {
        return jdbc.query(VIEW_SQL + " where a.id = ?", (rs, i) -> mapView(rs), id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void requireRead(JdbcTemplate jdbc, RequestContext ctx, UUID sectionId) {
        ScopePath path = access.sectionPath(jdbc, ctx, sectionId);
        authz.requireOrNotFound(jdbc, ctx, Permission.ASSESSMENT_READ, Resource.ordinary("assessment", sectionId, path, null));
    }

    private void requireWrite(JdbcTemplate jdbc, RequestContext ctx, UUID sectionId) {
        ScopePath path = access.sectionPath(jdbc, ctx, sectionId);
        authz.requireOrNotFound(jdbc, ctx, Permission.ASSESSMENT_READ, Resource.ordinary("assessment", sectionId, path, null));
        authz.requireOrForbidden(jdbc, ctx, Permission.ASSESSMENT_WRITE, Resource.ordinary("assessment", sectionId, path, null));
    }

    private static Kind kind(String s) {
        try {
            return Kind.valueOf(s);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("invalid_kind", "Kind must be SCORED, ABSENT or EXEMPT.");
        }
    }

    private static boolean sameLines(List<SubjectLine> a, List<SubjectLine> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            SubjectLine x = a.get(i);
            SubjectLine y = b.get(i);
            if (!x.subjectId().equals(y.subjectId()) || x.percent().compareTo(y.percent()) != 0
                || !x.grade().equals(y.grade()) || x.assessments() != y.assessments()) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameMarks(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private Map<String, String> coMap(String text) {
        Map<String, String> out = new java.util.TreeMap<>();
        if (text != null) {
            parse(text).properties().forEach(e -> out.put(e.getKey(), e.getValue().asText()));
        }
        return out;
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<SubjectLine> lines(String text) {
        List<SubjectLine> out = new ArrayList<>();
        for (JsonNode n : parse(text)) {
            out.add(new SubjectLine(UUID.fromString(n.get("subjectId").asText()), n.get("name").asText(),
                n.get("percent").decimalValue(), n.get("grade").asText(), n.get("assessments").asInt()));
        }
        return out;
    }
}
