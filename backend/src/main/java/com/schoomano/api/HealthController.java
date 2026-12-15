package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.access.Sensitivity;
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
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * M12 student health. The full record and the infirmary log sit in the restricted health partition: only the school
 * nurse (or an assigned case-team member or break-glass holder) can read or write them, everyone else gets "not
 * found". Teachers and other operational staff see just the short emergency flag. Every read of a record is audited.
 */
@RestController
@RequestMapping("/api/v1")
public class HealthController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;

    public HealthController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
    }

    public record RecordUpdate(@Pattern(regexp = "^(A\\+|A-|B\\+|B-|AB\\+|AB-|O\\+|O-)$") String bloodGroup,
                               @Size(max = 2000) String allergies, @Size(max = 2000) String conditions,
                               @Size(max = 2000) String medicines, @Size(min = 2, max = 80) String emergencyFlag) { }

    public record VisitCreate(@NotBlank @Size(min = 2, max = 1000) String complaint, @Size(max = 1000) String actionTaken,
                              @NotNull @Pattern(regexp = "^(RETURNED_TO_CLASS|SENT_HOME|REFERRED|OTHER)$") String outcome,
                              boolean guardianInformed, boolean notifyGuardians) { }

    public record VisitView(UUID id, OffsetDateTime visitedAt, String complaint, String actionTaken, String outcome,
                            boolean guardianInformed, String recordedBy, int guardiansNotified) { }

    public record HealthView(UUID studentId, String studentName, String bloodGroup, String allergies, String conditions,
                             String medicines, String emergencyFlag, OffsetDateTime updatedAt, String updatedBy,
                             List<VisitView> visits) { }

    public record Flag(UUID studentId, String studentName, String flag) { }

    @PutMapping("/students/{studentId}/health-record")
    public HealthView save(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody RecordUpdate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            try {
                jdbc.update("""
                    insert into health_record (tenant_id, student_person_id, blood_group, allergies, conditions, medicines, emergency_flag, updated_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?)
                    on conflict (tenant_id, student_person_id) do update
                       set blood_group = excluded.blood_group, allergies = excluded.allergies, conditions = excluded.conditions,
                           medicines = excluded.medicines, emergency_flag = excluded.emergency_flag, updated_by = excluded.updated_by
                    """, ctx.tenant().value(), studentId, blankToNull(req.bloodGroup()), blankToNull(req.allergies()),
                    blankToNull(req.conditions()), blankToNull(req.medicines()), blankToNull(req.emergencyFlag()), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_record", "Health information is kept for enrolled students, and the flag needs 2 to 80 characters.");
            }
            audit.write(jdbc, ctx, "health.record_saved", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return view(jdbc, studentId);
        });
    }

    @GetMapping("/students/{studentId}/health-record")
    public HealthView read(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            audit.write(jdbc, ctx, "health.record_viewed", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return view(jdbc, studentId);
        });
    }

    @PostMapping("/students/{studentId}/health-visits")
    @ResponseStatus(HttpStatus.CREATED)
    public VisitView visit(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody VisitCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into health_visit (tenant_id, student_person_id, complaint, action_taken, outcome, guardian_informed, recorded_by)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), studentId, req.complaint().trim(), blankToNull(req.actionTaken()),
                    req.outcome(), req.guardianInformed() || req.notifyGuardians(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_visit", "A visit needs an enrolled student and a short description.");
            }
            audit.write(jdbc, ctx, "health.visit_recorded", "health_visit", id.toString(), "SUCCESS", null,
                Map.of("studentId", studentId.toString(), "outcome", req.outcome()));
            int told = 0;
            if (req.notifyGuardians()) {
                Integer n = jdbc.queryForObject("select health_notify_guardians(?)", Integer.class, id);
                told = n == null ? 0 : n;
                audit.write(jdbc, ctx, "health.guardians_notified", "health_visit", id.toString(), "SUCCESS", null,
                    Map.of("studentId", studentId.toString(), "guardians", told));
            }
            VisitView row = jdbc.query(VISIT_SQL + " where v.id = ?", (rs, i) -> visitRow(rs), id).get(0);
            return new VisitView(row.id(), row.visitedAt(), row.complaint(), row.actionTaken(), row.outcome(), row.guardianInformed(),
                row.recordedBy(), told);
        });
    }

    public record VaccinationCreate(@NotBlank @Size(min = 2, max = 80) String vaccine, @Size(max = 40) String dose,
                                    @NotNull java.time.LocalDate givenOn, @Size(max = 40) String batchNumber,
                                    @Size(max = 500) String note) { }

    public record VoidRequest(@NotBlank @Size(min = 10, max = 300) String reason) { }

    public record VaccinationView(UUID id, String vaccine, String dose, java.time.LocalDate givenOn, String batchNumber, String note,
                                  OffsetDateTime recordedAt, String recordedBy, boolean voided, String voidReason) { }

    private static final String VACCINATION_SQL = """
        select v.id, v.vaccine, v.dose, v.given_on, v.batch_number, v.note, v.recorded_at,
               trim(coalesce(r.given_name, '') || ' ' || coalesce(r.family_name, '')), v.voided_at is not null, v.void_reason
          from health_vaccination v left join person r on r.tenant_id = v.tenant_id and r.id = v.recorded_by
        """;

    private static VaccinationView vaccinationRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VaccinationView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, java.time.LocalDate.class),
            rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class), rs.getString(8), rs.getBoolean(9), rs.getString(10));
    }

    /** Vaccination records, newest first, voided ones included and marked. Same access as the health record; reading is audited. */
    @GetMapping("/students/{studentId}/vaccinations")
    public List<VaccinationView> vaccinations(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            audit.write(jdbc, ctx, "health.vaccinations_viewed", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(VACCINATION_SQL + " where v.student_person_id = ? order by v.given_on desc, v.recorded_at desc",
                (rs, i) -> vaccinationRow(rs), studentId);
        });
    }

    @PostMapping("/students/{studentId}/vaccinations")
    @ResponseStatus(HttpStatus.CREATED)
    public VaccinationView addVaccination(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody VaccinationCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into health_vaccination (tenant_id, student_person_id, vaccine, dose, given_on, batch_number, note, recorded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), studentId, req.vaccine().trim(), blankToNull(req.dose()), req.givenOn(),
                    blankToNull(req.batchNumber()), blankToNull(req.note()), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_vaccination", "A vaccination needs an enrolled child, a vaccine name and a date that is not in the future.");
            }
            audit.write(jdbc, ctx, "health.vaccination_recorded", "health_vaccination", id.toString(), "SUCCESS", null,
                Map.of("studentId", studentId.toString(), "vaccine", req.vaccine().trim()));
            return jdbc.query(VACCINATION_SQL + " where v.id = ?", (rs, i) -> vaccinationRow(rs), id).get(0);
        });
    }

    @PostMapping("/students/{studentId}/vaccinations/{vaccinationId}/void")
    public VaccinationView voidVaccination(RequestContext ctx, @PathVariable UUID studentId, @PathVariable UUID vaccinationId,
                                           @Valid @RequestBody VoidRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            int n = jdbc.update("""
                update health_vaccination set voided_at = now(), voided_by = ?, void_reason = ?
                 where id = ? and student_person_id = ? and voided_at is null
                """, ctx.actor().personId(), req.reason().trim(), vaccinationId, studentId);
            if (n == 0) {
                throw ApiException.notFound();
            }
            audit.write(jdbc, ctx, "health.vaccination_voided", "health_vaccination", vaccinationId.toString(), "SUCCESS", req.reason().trim(),
                Map.of("studentId", studentId.toString()));
            return jdbc.query(VACCINATION_SQL + " where v.id = ?", (rs, i) -> vaccinationRow(rs), vaccinationId).get(0);
        });
    }

    public record ScreeningCreate(@NotNull @Pattern(regexp = "^(VISION|HEARING|DENTAL|GROWTH|OTHER)$") String kind,
                                  @NotNull @Pattern(regexp = "^(NORMAL|FOLLOW_UP)$") String result,
                                  @Size(max = 500) String findings, @NotNull java.time.LocalDate screenedOn) { }

    public record ScreeningView(UUID id, String kind, String result, String findings, java.time.LocalDate screenedOn,
                                OffsetDateTime recordedAt, String recordedBy, boolean voided, String voidReason) { }

    private static final String SCREENING_SQL = """
        select v.id, v.kind, v.result, v.findings, v.screened_on, v.recorded_at,
               trim(coalesce(r.given_name, '') || ' ' || coalesce(r.family_name, '')), v.voided_at is not null, v.void_reason
          from health_screening v left join person r on r.tenant_id = v.tenant_id and r.id = v.recorded_by
        """;

    private static ScreeningView screeningRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ScreeningView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, java.time.LocalDate.class),
            rs.getObject(6, OffsetDateTime.class), rs.getString(7), rs.getBoolean(8), rs.getString(9));
    }

    /** Screenings, newest first, voided ones included and marked. Same access as the health record; reading is audited. */
    @GetMapping("/students/{studentId}/screenings")
    public List<ScreeningView> screenings(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            audit.write(jdbc, ctx, "health.screenings_viewed", "student", studentId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SCREENING_SQL + " where v.student_person_id = ? order by v.screened_on desc, v.recorded_at desc",
                (rs, i) -> screeningRow(rs), studentId);
        });
    }

    @PostMapping("/students/{studentId}/screenings")
    @ResponseStatus(HttpStatus.CREATED)
    public ScreeningView addScreening(RequestContext ctx, @PathVariable UUID studentId, @Valid @RequestBody ScreeningCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into health_screening (tenant_id, student_person_id, kind, result, findings, screened_on, recorded_by)
                    values (?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), studentId, req.kind(), req.result(), blankToNull(req.findings()), req.screenedOn(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("invalid_screening", "A screening needs an enrolled child, a date that is not in the future, and findings when the child needs follow-up.");
            }
            audit.write(jdbc, ctx, "health.screening_recorded", "health_screening", id.toString(), "SUCCESS", null,
                Map.of("studentId", studentId.toString(), "kind", req.kind(), "result", req.result()));
            return jdbc.query(SCREENING_SQL + " where v.id = ?", (rs, i) -> screeningRow(rs), id).get(0);
        });
    }

    @PostMapping("/students/{studentId}/screenings/{screeningId}/void")
    public ScreeningView voidScreening(RequestContext ctx, @PathVariable UUID studentId, @PathVariable UUID screeningId,
                                       @Valid @RequestBody VoidRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRestricted(jdbc, ctx, studentId);
            int n = jdbc.update("""
                update health_screening set voided_at = now(), voided_by = ?, void_reason = ?
                 where id = ? and student_person_id = ? and voided_at is null
                """, ctx.actor().personId(), req.reason().trim(), screeningId, studentId);
            if (n == 0) {
                throw ApiException.notFound();
            }
            audit.write(jdbc, ctx, "health.screening_voided", "health_screening", screeningId.toString(), "SUCCESS", req.reason().trim(),
                Map.of("studentId", studentId.toString()));
            return jdbc.query(SCREENING_SQL + " where v.id = ?", (rs, i) -> screeningRow(rs), screeningId).get(0);
        });
    }

    /** The only health information teachers and other operational staff may see: one short emergency line. */
    @GetMapping("/students/{studentId}/health-flag")
    public Flag flag(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.HEALTH_OPERATIONAL_FLAG_READ, Resource.ordinary("health_flag", studentId, path, studentId));
            return jdbc.query("""
                select p.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')) as name, h.emergency_flag
                  from person p left join health_record h on h.tenant_id = p.tenant_id and h.student_person_id = p.id where p.id = ?
                """, (rs, i) -> new Flag(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("emergency_flag")), studentId).get(0);
        });
    }

    /** Children with an emergency flag across a year, for staff on the campus. */
    @GetMapping("/academic-years/{yearId}/health-flags")
    public List<Flag> flags(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            ScopePath campus = access.campusPath(jdbc, ctx, year.campusId());
            authz.requireOrNotFound(jdbc, ctx, Permission.HEALTH_OPERATIONAL_FLAG_READ, Resource.ordinary("health_flag", null, campus, null));
            audit.write(jdbc, ctx, "health.flags_listed", "academic_year", yearId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query("""
                select p.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')) as name, h.emergency_flag
                  from health_record h join person p on p.tenant_id = h.tenant_id and p.id = h.student_person_id
                 where h.emergency_flag is not null
                   and exists (select 1 from student_enrollment e where e.student_person_id = h.student_person_id and e.academic_year_id = ?)
                 order by name
                """, (rs, i) -> new Flag(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("emergency_flag")), yearId);
        });
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private void requireRestricted(JdbcTemplate jdbc, RequestContext ctx, UUID studentId) {
        ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
        authz.requireOrNotFound(jdbc, ctx, Permission.HEALTH_RECORD_READ,
            new Resource("health_record", studentId, path, Sensitivity.HEALTH, studentId, Set.of()));
    }

    private static final String VISIT_SQL = """
        select v.id, v.visited_at, v.complaint, v.action_taken, v.outcome, v.guardian_informed,
               trim(coalesce(r.given_name, '') || ' ' || coalesce(r.family_name, '')) as recorder
          from health_visit v left join person r on r.tenant_id = v.tenant_id and r.id = v.recorded_by
        """;

    private static VisitView visitRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VisitView(rs.getObject("id", UUID.class), rs.getObject("visited_at", OffsetDateTime.class), rs.getString("complaint"),
            rs.getString("action_taken"), rs.getString("outcome"), rs.getBoolean("guardian_informed"), rs.getString("recorder"), 0);
    }

    private HealthView view(JdbcTemplate jdbc, UUID studentId) {
        List<VisitView> visits = jdbc.query(VISIT_SQL + " where v.student_person_id = ? order by v.visited_at desc limit 50",
            (rs, i) -> visitRow(rs), studentId);
        return jdbc.query("""
            select p.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')) as name,
                   h.blood_group, h.allergies, h.conditions, h.medicines, h.emergency_flag, h.updated_at,
                   trim(coalesce(u.given_name, '') || ' ' || coalesce(u.family_name, '')) as updater
              from person p
              left join health_record h on h.tenant_id = p.tenant_id and h.student_person_id = p.id
              left join person u on u.tenant_id = h.tenant_id and u.id = h.updated_by
             where p.id = ?
            """, (rs, i) -> new HealthView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("blood_group"),
                rs.getString("allergies"), rs.getString("conditions"), rs.getString("medicines"), rs.getString("emergency_flag"),
                rs.getObject("updated_at", OffsetDateTime.class), rs.getString("updater"), visits), studentId).get(0);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
