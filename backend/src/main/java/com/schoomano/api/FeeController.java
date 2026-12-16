package com.schoomano.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.domain.fees.Concessions;
import com.schoomano.platform.CsvCells;
import com.schoomano.domain.fees.InvoiceRules;
import com.schoomano.domain.fees.Instalments;
import com.schoomano.domain.tenancy.ScopePath;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.PaymentGateway;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.ScopeDirectory;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B8 fees (M14). Staff with FEE_MANAGE issue invoices and record cash, cheque and office UPI payments; guardians with
 * the pay-fees capability see their child's invoices and pay online. Online payments stay PENDING until the provider's
 * signed webhook arrives; the database applies each event once and refuses to take more than an invoice is worth.
 * Amounts are whole paise throughout.
 */
@RestController
@RequestMapping("/api/v1")
public class FeeController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;
    private final ScopeDirectory scopes;
    private final ObjectMapper json;
    private final ObjectProvider<PaymentGateway> gatewayProvider;

    public FeeController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access, ScopeDirectory scopes,
                         ObjectMapper json, ObjectProvider<PaymentGateway> gatewayProvider) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
        this.scopes = scopes;
        this.json = json;
        this.gatewayProvider = gatewayProvider;
    }

    // ---- views and requests ---------------------------------------------------------------------------------

    public record FeeHeadView(UUID id, String code, String name, String status) { }

    public record FeeHeadRequest(@NotBlank @Pattern(regexp = "[A-Z0-9-]{2,16}") String code, @NotBlank @Size(min = 2, max = 80) String name) { }

    public record LineRequest(UUID feeHeadId, @NotBlank @Size(min = 2, max = 120) String description, @Min(1) long amountPaise) { }

    public record InvoiceRequest(@NotNull UUID studentId, @NotNull LocalDate dueOn,
                                 @NotNull @Size(min = 1, max = InvoiceRules.MAX_LINES) List<@Valid LineRequest> lines) { }

    public record BulkRequest(@NotNull UUID sectionId, @NotNull LocalDate dueOn, @NotBlank @Size(min = 8, max = 60) String batchKey,
                              @NotNull @Size(min = 1, max = InvoiceRules.MAX_LINES) List<@Valid LineRequest> lines,
                              @Min(1) @jakarta.validation.constraints.Max(12) Integer instalments) { }

    public record PlanLineRequest(@NotNull UUID feeHeadId, @Min(1) @jakarta.validation.constraints.Max(100000000) long amountPaise) { }

    public record PlanRequest(@NotNull @Size(max = 10) List<@Valid PlanLineRequest> lines) { }

    public record PlanLine(UUID feeHeadId, String head, long amountPaise) { }

    public record GradePlan(UUID gradeLevelId, String grade, List<PlanLine> lines) { }

    public record ConcessionRequest(UUID feeHeadId, @NotNull @Pattern(regexp = "PERCENT|FIXED") String kind,
                                    @Min(1) @jakarta.validation.constraints.Max(100) Integer percent,
                                    @Min(1) @jakarta.validation.constraints.Max(100000000) Long amountPaise,
                                    @NotBlank @Size(min = 5, max = 200) String reason) { }

    public record ConcessionView(UUID id, String head, String kind, Integer percent, Long amountPaise, String reason, String by,
                                 OffsetDateTime createdAt, OffsetDateTime endedAt) { }

    public record LateRuleRequest(@NotNull UUID feeHeadId, @Min(0) @jakarta.validation.constraints.Max(60) int graceDays,
                                  @Min(1) @jakarta.validation.constraints.Max(10000000) long amountPaise) { }

    public record LateRuleView(UUID feeHeadId, String head, int graceDays, long amountPaise) { }

    public record LateRuleState(LateRuleView rule) { }

    public record OverdueItem(UUID invoiceId, String number, String studentName, LocalDate dueOn, long outstandingPaise) { }

    public record LineView(String description, long amountPaise) { }

    public record PaymentView(UUID id, long amountPaise, String method, String status, String reference, OffsetDateTime createdAt,
                              OffsetDateTime completedAt, long refundedPaise) { }

    public record RefundView(UUID id, UUID paymentId, long amountPaise, String method, String reference, String reason, String by,
                             OffsetDateTime at) { }

    public record RefundRequest(@Min(1) long amountPaise, @NotNull @Pattern(regexp = "CASH|CHEQUE|BANK_TRANSFER|UPI_OFFICE|ORIGINAL_METHOD") String method,
                                @Size(max = 100) String reference, @NotBlank @Size(min = 3, max = 200) String reason) { }

    public record InvoiceSummary(UUID id, String number, String status, UUID studentId, String studentName, LocalDate dueOn,
                                 long totalPaise, long paidPaise, boolean overdue) { }

    public record CreditView(String number, long amountPaise, String reason, String by, OffsetDateTime createdAt) { }

    public record CreditRequest(@Min(1) long amountPaise, @NotBlank @Size(min = 5, max = 200) String reason) { }

    public record InvoiceView(InvoiceSummary invoice, List<LineView> lines, List<PaymentView> payments, List<RefundView> refunds, List<CreditView> credits) { }

    public record OfflinePayment(@Min(1) long amountPaise, @NotNull @Pattern(regexp = "CASH|CHEQUE|UPI_OFFICE") String method,
                                 @Size(max = 60) String reference) { }

    public record PayRequest(Long amountPaise) { }

    public record OrderView(UUID paymentId, String orderId, long amountPaise, String provider, boolean sandbox) { }

    public record CancelRequest(@NotBlank @Size(min = 3, max = 200) String reason) { }

    public record SandboxCompletion(@NotBlank String orderId, @NotNull @Pattern(regexp = "SUCCEEDED|FAILED") String outcome) { }

    public record DayTotal(LocalDate date, String method, int payments, long totalPaise) { }

    public record ExceptionItem(String kind, String invoiceNumber, long amountPaise, OffsetDateTime at, String detail) { }

    public record Reconciliation(List<DayTotal> days, List<ExceptionItem> exceptions, long collectedPaise) { }

    // ---- fee heads ------------------------------------------------------------------------------------------

    @GetMapping("/campuses/{campusId}/fee-heads")
    public List<FeeHeadView> heads(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStaffRead(jdbc, ctx, access.campusPath(jdbc, ctx, campusId));
            return jdbc.query("select id, code, name, status from fee_head where campus_id = ? order by code",
                (rs, i) -> new FeeHeadView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)), campusId);
        });
    }

    @PostMapping("/campuses/{campusId}/fee-heads")
    @ResponseStatus(HttpStatus.CREATED)
    public FeeHeadView addHead(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody FeeHeadRequest req) {
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, campusId));
            UUID id = jdbc.queryForObject("insert into fee_head (tenant_id, campus_id, code, name) values (?, ?, ?, ?) returning id",
                UUID.class, ctx.tenant().value(), campusId, req.code(), req.name().trim());
            audit.write(jdbc, ctx, "fee.head_created", "fee_head", id.toString(), "SUCCESS", null, Map.of("code", req.code()));
            return new FeeHeadView(id, req.code(), req.name().trim(), "ACTIVE");
        }));
    }

    /** What each grade is normally charged this year (grades with no plan are left out). */
    @GetMapping("/academic-years/{yearId}/fee-plans")
    public List<GradePlan> plans(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireStaffRead(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            Map<UUID, GradePlan> byGrade = new java.util.LinkedHashMap<>();
            jdbc.query("""
                select g.id, g.name, h.id, h.name, l.amount_paise
                  from fee_plan_line l join grade_level g on g.id = l.grade_level_id join fee_head h on h.id = l.fee_head_id
                 where l.academic_year_id = ? order by g.ordinal, h.code
                """, rs -> {
                GradePlan plan = byGrade.computeIfAbsent(rs.getObject(1, UUID.class), k -> {
                    try {
                        return new GradePlan(k, rs.getString(2), new java.util.ArrayList<>());
                    } catch (java.sql.SQLException e) {
                        throw new IllegalStateException(e);
                    }
                });
                plan.lines().add(new PlanLine(rs.getObject(3, UUID.class), rs.getString(4), rs.getLong(5)));
            }, yearId);
            return List.copyOf(byGrade.values());
        });
    }

    /** Replace a grade's plan. An empty list clears it. */
    @PutMapping("/academic-years/{yearId}/grades/{gradeId}/fee-plan")
    public GradePlan setPlan(RequestContext ctx, @PathVariable UUID yearId, @PathVariable UUID gradeId, @Valid @RequestBody PlanRequest req) {
        if (req.lines().stream().map(PlanLineRequest::feeHeadId).distinct().count() != req.lines().size()) {
            throw ApiException.badRequest("duplicate_head", "Each fee head can appear once in a plan.");
        }
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            Integer ok = jdbc.queryForObject("""
                select count(*) from grade_level g join programme p on p.id = g.programme_id where g.id = ? and p.campus_id = ?
                """, Integer.class, gradeId, year.campusId());
            if (ok == null || ok == 0) {
                throw ApiException.notFound();
            }
            jdbc.update("delete from fee_plan_line where academic_year_id = ? and grade_level_id = ?", yearId, gradeId);
            for (PlanLineRequest l : req.lines()) {
                jdbc.update("insert into fee_plan_line (tenant_id, academic_year_id, grade_level_id, fee_head_id, amount_paise, created_by) values (?, ?, ?, ?, ?, ?)",
                    ctx.tenant().value(), yearId, gradeId, l.feeHeadId(), l.amountPaise(), ctx.actor().personId());
            }
            audit.write(jdbc, ctx, "fee.plan_set", "grade_level", gradeId.toString(), "SUCCESS", null,
                Map.of("yearId", yearId.toString(), "lines", req.lines().size()));
            return plans(jdbc, yearId, gradeId);
        }));
    }

    private GradePlan plans(JdbcTemplate jdbc, UUID yearId, UUID gradeId) {
        List<PlanLine> lines = jdbc.query("""
            select h.id, h.name, l.amount_paise from fee_plan_line l join fee_head h on h.id = l.fee_head_id
             where l.academic_year_id = ? and l.grade_level_id = ? order by h.code
            """, (rs, i) -> new PlanLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)), yearId, gradeId);
        String name = jdbc.queryForObject("select name from grade_level where id = ?", String.class, gradeId);
        return new GradePlan(gradeId, name, lines);
    }

    // ---- concessions ----------------------------------------------------------------------------------------

    @GetMapping("/academic-years/{yearId}/students/{studentId}/fee-concessions")
    public List<ConcessionView> concessions(RequestContext ctx, @PathVariable UUID yearId, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            return listConcessions(jdbc, yearId, studentId);
        });
    }

    @PostMapping("/academic-years/{yearId}/students/{studentId}/fee-concessions")
    @ResponseStatus(HttpStatus.CREATED)
    public ConcessionView addConcession(RequestContext ctx, @PathVariable UUID yearId, @PathVariable UUID studentId,
                                        @Valid @RequestBody ConcessionRequest req) {
        boolean percent = "PERCENT".equals(req.kind());
        if (percent ? req.percent() == null || req.amountPaise() != null : req.amountPaise() == null || req.percent() != null) {
            throw ApiException.badRequest("invalid_concession", percent ? "Give a percentage, and no amount." : "Give an amount, and no percentage.");
        }
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into fee_concession (tenant_id, academic_year_id, student_person_id, fee_head_id, kind, percent, amount_paise, reason, created_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), yearId, studentId, req.feeHeadId(), req.kind(), req.percent(), req.amountPaise(),
                    req.reason().trim(), ctx.actor().personId());
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "concession_running", "This child already has a running concession for that fee head. End it first.");
            }
            audit.write(jdbc, ctx, "fee.concession_added", "fee_concession", id.toString(), "SUCCESS", null,
                Map.of("studentId", studentId.toString(), "kind", req.kind()));
            return listConcessions(jdbc, yearId, studentId).stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow(ApiException::notFound);
        }));
    }

    /** Ending a concession changes no invoice already issued; it stops applying to the next one. */
    @PostMapping("/fee-concessions/{concessionId}/end")
    public Map<String, String> endConcession(RequestContext ctx, @PathVariable UUID concessionId) {
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            UUID yearId = jdbc.query("select academic_year_id from fee_concession where id = ?", (rs, i) -> rs.getObject(1, UUID.class), concessionId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            jdbc.update("update fee_concession set revoked_at = now(), revoked_by = ? where id = ?", ctx.actor().personId(), concessionId);
            audit.write(jdbc, ctx, "fee.concession_ended", "fee_concession", concessionId.toString(), "SUCCESS", null, Map.of());
            return Map.of("status", "ENDED");
        }));
    }

    private List<ConcessionView> listConcessions(JdbcTemplate jdbc, UUID yearId, UUID studentId) {
        return jdbc.query("""
            select c.id, h.name, c.kind, c.percent, c.amount_paise, c.reason, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')),
                   c.created_at, c.revoked_at
              from fee_concession c
              left join fee_head h on h.tenant_id = c.tenant_id and h.id = c.fee_head_id
              join person p on p.tenant_id = c.tenant_id and p.id = c.created_by
             where c.academic_year_id = ? and c.student_person_id = ? order by c.created_at desc
            """, (rs, i) -> new ConcessionView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4) == null ? null : rs.getInt(4),
                (Long) rs.getObject(5), rs.getString(6), rs.getString(7), rs.getObject(8, OffsetDateTime.class), rs.getObject(9, OffsetDateTime.class)),
            yearId, studentId);
    }

    // ---- invoices -------------------------------------------------------------------------------------------

    private static final String SUMMARY_SQL = """
        select i.id, i.number, i.status, i.student_person_id, trim(p.given_name || ' ' || coalesce(p.family_name, '')),
               i.due_on, i.total_paise, i.paid_paise,
               (i.status in ('ISSUED','PARTIALLY_PAID') and i.due_on < (now() at time zone 'Asia/Kolkata')::date)
          from invoice i join person p on p.id = i.student_person_id
        """;

    private static InvoiceSummary summary(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new InvoiceSummary(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class),
            rs.getString(5), rs.getObject(6, LocalDate.class), rs.getLong(7), rs.getLong(8), rs.getBoolean(9));
    }

    // ---- late fees (B119) -------------------------------------------------------------------------------------

    @GetMapping("/campuses/{campusId}/fee-late-rule")
    public LateRuleState lateRule(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStaffRead(jdbc, ctx, access.campusPath(jdbc, ctx, campusId));
            return new LateRuleState(loadLateRule(jdbc, campusId));
        });
    }

    @PutMapping("/campuses/{campusId}/fee-late-rule")
    public LateRuleState setLateRule(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody LateRuleRequest req) {
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, campusId));
            int n = jdbc.update("""
                update fee_late_rule set fee_head_id = ?, grace_days = ?, amount_paise = ?, updated_by = ? where campus_id = ?
                """, req.feeHeadId(), req.graceDays(), req.amountPaise(), ctx.actor().personId(), campusId);
            if (n == 0) {
                jdbc.update("""
                    insert into fee_late_rule (tenant_id, campus_id, fee_head_id, grace_days, amount_paise, updated_by) values (?, ?, ?, ?, ?, ?)
                    """, ctx.tenant().value(), campusId, req.feeHeadId(), req.graceDays(), req.amountPaise(), ctx.actor().personId());
            }
            audit.write(jdbc, ctx, "fee.late_rule_set", "campus", campusId.toString(), "SUCCESS", null,
                Map.of("graceDays", req.graceDays(), "amountPaise", req.amountPaise()));
            return new LateRuleState(loadLateRule(jdbc, campusId));
        }));
    }

    @DeleteMapping("/campuses/{campusId}/fee-late-rule")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeLateRule(RequestContext ctx, @PathVariable UUID campusId) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, campusId));
            jdbc.update("delete from fee_late_rule where campus_id = ?", campusId);
            audit.write(jdbc, ctx, "fee.late_rule_removed", "campus", campusId.toString(), "SUCCESS", null, Map.of());
            return null;
        });
    }

    private LateRuleView loadLateRule(JdbcTemplate jdbc, UUID campusId) {
        return jdbc.query("""
            select r.fee_head_id, h.name, r.grace_days, r.amount_paise from fee_late_rule r
              join fee_head h on h.tenant_id = r.tenant_id and h.id = r.fee_head_id where r.campus_id = ?
            """, (rs, i) -> new LateRuleView(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getLong(4)), campusId)
            .stream().findFirst().orElse(null);
    }

    /** Unpaid invoices past their due date plus the grace, that have not had a late fee yet. */
    private List<OverdueItem> overdue(JdbcTemplate jdbc, UUID yearId, int graceDays) {
        return jdbc.query("""
            select i.id, i.number, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), i.due_on, i.total_paise - i.paid_paise
              from invoice i join person p on p.tenant_id = i.tenant_id and p.id = i.student_person_id
             where i.academic_year_id = ? and i.status in ('ISSUED', 'PARTIALLY_PAID')
               and (i.batch_key is null or i.batch_key not like 'late:%')
               and i.due_on + ? < (now() at time zone 'Asia/Kolkata')::date
               and not exists (select 1 from invoice l where l.tenant_id = i.tenant_id and l.student_person_id = i.student_person_id
                                  and l.batch_key = 'late:' || i.id)
             order by i.due_on, i.number
            """, (rs, i) -> new OverdueItem(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class), rs.getLong(5)),
            yearId, graceDays);
    }

    @GetMapping("/academic-years/{yearId}/late-fees")
    public List<OverdueItem> lateFeesDue(RequestContext ctx, @PathVariable UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireStaffRead(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            LateRuleView rule = loadLateRule(jdbc, year.campusId());
            if (rule == null) {
                throw new ApiException(HttpStatus.CONFLICT, "no_late_rule", "Set the late fee for this campus first.");
            }
            return overdue(jdbc, yearId, rule.graceDays());
        });
    }

    /** Charges the late fee, as one new invoice per overdue invoice, due in 14 days. Safe to repeat: each is charged once. */
    @PostMapping("/academic-years/{yearId}/late-fees")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> chargeLateFees(RequestContext ctx, @PathVariable UUID yearId) {
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            LateRuleView rule = loadLateRule(jdbc, year.campusId());
            if (rule == null) {
                throw new ApiException(HttpStatus.CONFLICT, "no_late_rule", "Set the late fee for this campus first.");
            }
            LocalDate due = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).plusDays(14);
            int charged = 0;
            for (OverdueItem item : overdue(jdbc, yearId, rule.graceDays())) {
                UUID student = jdbc.queryForObject("select student_person_id from invoice where id = ?", UUID.class, item.invoiceId());
                createInvoice(jdbc, ctx, year, student, due,
                    List.of(new LineRequest(rule.feeHeadId(), "Late fee for " + item.number(), rule.amountPaise())), "late:" + item.invoiceId(), false);
                charged++;
            }
            audit.write(jdbc, ctx, "fee.late_fees_charged", "academic_year", yearId.toString(), "SUCCESS", null,
                Map.of("charged", charged, "amountPaise", rule.amountPaise()));
            return Map.<String, Object>of("charged", charged, "totalPaise", charged * rule.amountPaise());
        }));
    }

    @PostMapping("/academic-years/{yearId}/invoices")
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceView issue(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody InvoiceRequest req) {
        checkLines(req.lines());
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            UUID id = createInvoice(jdbc, ctx, year, req.studentId(), req.dueOn(), req.lines(), null);
            if (id == null) {
                throw new ApiException(HttpStatus.CONFLICT, "fully_waived", "This child's concession covers the whole invoice, so none was issued.");
            }
            audit.write(jdbc, ctx, "fee.invoice_issued", "invoice", id.toString(), "SUCCESS", null,
                Map.of("studentId", req.studentId().toString(), "lines", req.lines().size()));
            return detail(jdbc, id);
        }));
    }

    /** One invoice per enrolled student of a class. The batch key makes a repeated request skip, not duplicate. */
    @PostMapping("/academic-years/{yearId}/invoices/bulk")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> issueForSection(RequestContext ctx, @PathVariable UUID yearId, @Valid @RequestBody BulkRequest req) {
        checkLines(req.lines());
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireManage(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            List<UUID> students = jdbc.queryForList("""
                select e.student_person_id from student_enrollment e
                 where e.class_section_id = ? and e.academic_year_id = ? and e.status = 'ENROLLED' order by e.student_person_id
                """, UUID.class, req.sectionId(), yearId);
            int count = req.instalments() == null ? 1 : req.instalments();
            int created = 0;
            int skipped = 0;
            int waived = 0;
            for (UUID s : students) {
                boolean exists = jdbc.queryForObject("select count(*) from invoice where batch_key = ? and student_person_id = ?",
                    Integer.class, count == 1 ? req.batchKey() : req.batchKey() + "/1", s) > 0;
                if (exists) {
                    skipped++;
                } else if (count == 1) {
                    if (createInvoice(jdbc, ctx, year, s, req.dueOn(), req.lines(), req.batchKey()) == null) {
                        waived++;
                    } else {
                        created++;
                    }
                } else if (createInstalments(jdbc, ctx, year, s, req.dueOn(), req.lines(), req.batchKey(), count)) {
                    created++;
                } else {
                    waived++;
                }
            }
            audit.write(jdbc, ctx, "fee.invoices_issued_for_class", "class_section", req.sectionId().toString(), "SUCCESS", null,
                Map.of("created", created, "skipped", skipped, "waived", waived, "batchKey", req.batchKey(), "instalments", count));
            return Map.<String, Object>of("created", created, "skipped", skipped, "waived", waived, "instalments", count);
        }));
    }

    private UUID createInvoice(JdbcTemplate jdbc, RequestContext ctx, AcademicAccess.Year year, UUID studentId, LocalDate dueOn,
                               List<LineRequest> asked, String batchKey) {
        return createInvoice(jdbc, ctx, year, studentId, dueOn, asked, batchKey, true);
    }

    private UUID createInvoice(JdbcTemplate jdbc, RequestContext ctx, AcademicAccess.Year year, UUID studentId, LocalDate dueOn,
                               List<LineRequest> asked, String batchKey, boolean withConcessions) {
        List<LineRequest> lines = withConcessions ? afterConcessions(jdbc, year, studentId, asked) : asked;
        return lines.isEmpty() ? null : insertInvoice(jdbc, ctx, year, studentId, dueOn, lines, batchKey);
    }

    /** What the child owes after any running concession is taken off. Empty when it covers everything. */
    private List<LineRequest> afterConcessions(JdbcTemplate jdbc, AcademicAccess.Year year, UUID studentId, List<LineRequest> asked) {
        List<Concessions.Concession> running = jdbc.query(
            "select fee_head_id, percent, amount_paise from fee_concession where academic_year_id = ? and student_person_id = ? and revoked_at is null",
            (rs, i) -> new Concessions.Concession(rs.getObject(1, UUID.class), rs.getObject(2) == null ? null : rs.getInt(2), (Long) rs.getObject(3)), year.id(), studentId);
        if (running.isEmpty()) {
            return asked;
        }
        var result = Concessions.apply(asked.stream().map(l -> new Concessions.Line(l.feeHeadId(), l.description().trim(), l.amountPaise())).toList(), running);
        return result.lines().stream().map(l -> new LineRequest(l.feeHeadId(), l.description(), l.amountPaise())).toList();
    }

    /** One invoice per instalment, due a month apart. The concession is taken off the whole amount before it is split. */
    private boolean createInstalments(JdbcTemplate jdbc, RequestContext ctx, AcademicAccess.Year year, UUID studentId, LocalDate dueOn,
                                      List<LineRequest> asked, String batchKey, int count) {
        List<LineRequest> lines = afterConcessions(jdbc, year, studentId, asked);
        if (lines.isEmpty()) {
            return false;
        }
        var parts = Instalments.split(lines.stream().map(l -> new Instalments.Line(l.feeHeadId(), l.description().trim(), l.amountPaise())).toList(), count);
        for (int k = 0; k < parts.size(); k++) {
            if (parts.get(k).isEmpty()) {
                continue;
            }
            insertInvoice(jdbc, ctx, year, studentId, dueOn.plusMonths(k),
                parts.get(k).stream().map(l -> new LineRequest(l.feeHeadId(), l.description(), l.amountPaise())).toList(), batchKey + "/" + (k + 1));
        }
        return true;
    }

    private UUID insertInvoice(JdbcTemplate jdbc, RequestContext ctx, AcademicAccess.Year year, UUID studentId, LocalDate dueOn,
                               List<LineRequest> lines, String batchKey) {
        long total = lines.stream().mapToLong(LineRequest::amountPaise).sum();
        String number = jdbc.queryForObject("select fee_next_invoice_number(?)", String.class, year.id());
        UUID id = jdbc.queryForObject("""
            insert into invoice (tenant_id, campus_id, academic_year_id, student_person_id, number, due_on, total_paise, batch_key, issued_by)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
            """, UUID.class, ctx.tenant().value(), year.campusId(), year.id(), studentId, number, dueOn, total, batchKey,
            ctx.actor().personId());
        for (LineRequest l : lines) {
            jdbc.update("insert into invoice_line (tenant_id, invoice_id, fee_head_id, description, amount_paise) values (?, ?, ?, ?, ?)",
                ctx.tenant().value(), id, l.feeHeadId(), l.description().trim(), l.amountPaise());
        }
        return id;
    }

    private static void checkLines(List<LineRequest> lines) {
        List<String> problems = InvoiceRules.problems(lines.stream().map(LineRequest::amountPaise).toList());
        if (!problems.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_invoice", "The invoice needs a few changes.", Map.<String, Object>of("problems", problems));
        }
    }

    @GetMapping("/academic-years/{yearId}/invoices")
    public List<InvoiceSummary> list(RequestContext ctx, @PathVariable UUID yearId, @RequestParam(required = false) String status,
                                     @RequestParam(required = false) UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            AcademicAccess.Year year = access.loadYear(jdbc, ctx, yearId);
            requireStaffRead(jdbc, ctx, access.campusPath(jdbc, ctx, year.campusId()));
            return jdbc.query(SUMMARY_SQL + """
                 where i.academic_year_id = ? and (?::text is null or i.status = ?::text) and (?::uuid is null or i.student_person_id = ?::uuid)
                 order by i.number desc limit 500
                """, FeeController::summary, yearId, status, status, studentId, studentId);
        });
    }

    /** A child's invoices: staff with FEE_READ in scope, or a guardian with the pay-fees capability. */
    @GetMapping("/students/{studentId}/invoices")
    public List<InvoiceSummary> forStudent(RequestContext ctx, @PathVariable UUID studentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            ScopePath path = scopes.studentPath(jdbc, ctx.tenant(), studentId).orElseThrow(ApiException::notFound);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, Resource.ordinary("invoice", null, path, studentId));
            return jdbc.query(SUMMARY_SQL + " where i.student_person_id = ? order by i.issued_at desc", FeeController::summary, studentId);
        });
    }

    @GetMapping("/invoices/{invoiceId}")
    public InvoiceView invoice(RequestContext ctx, @PathVariable UUID invoiceId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Inv inv = load(jdbc, ctx, invoiceId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, inv.resource());
            return detail(jdbc, invoiceId);
        });
    }

    @PostMapping("/invoices/{invoiceId}/cancel")
    public InvoiceView cancel(RequestContext ctx, @PathVariable UUID invoiceId, @Valid @RequestBody CancelRequest req) {
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            Inv inv = load(jdbc, ctx, invoiceId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, inv.resource());
            authz.requireOrForbidden(jdbc, ctx, Permission.FEE_MANAGE, inv.resource());
            jdbc.update("update invoice set status = 'CANCELLED', cancelled_at = now(), cancel_reason = ? where id = ?", req.reason().trim(), invoiceId);
            audit.write(jdbc, ctx, "fee.invoice_cancelled", "invoice", invoiceId.toString(), "SUCCESS", req.reason().trim(), Map.of());
            return detail(jdbc, invoiceId);
        }));
    }

    /** Lowers what is owed on an open invoice (a waiver or a correction) and keeps a numbered credit note. */
    @PostMapping("/invoices/{invoiceId}/credit-notes")
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceView credit(RequestContext ctx, @PathVariable UUID invoiceId, @Valid @RequestBody CreditRequest req) {
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            Inv inv = load(jdbc, ctx, invoiceId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, inv.resource());
            authz.requireOrForbidden(jdbc, ctx, Permission.FEE_MANAGE, inv.resource());
            String number;
            try {
                number = jdbc.queryForObject("""
                    insert into credit_note (tenant_id, invoice_id, number, amount_paise, reason, created_by)
                    values (?, ?, 'pending', ?, ?, ?) returning number
                    """, String.class, ctx.tenant().value(), invoiceId, req.amountPaise(), req.reason().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("credit")) {
                    throw new ApiException(HttpStatus.CONFLICT, "credit_rejected", "That credit is not allowed here: it must be for an open invoice, "
                        + "no more than what is still unpaid, and not the whole invoice (cancel it instead).");
                }
                throw e;
            }
            audit.write(jdbc, ctx, "fee.credit_note_raised", "invoice", invoiceId.toString(), "SUCCESS", req.reason().trim(),
                Map.of("invoice", inv.number(), "creditNote", number, "amountPaise", req.amountPaise()));
            return detail(jdbc, invoiceId);
        }));
    }

    // ---- payments -------------------------------------------------------------------------------------------

    /**
     * Records money handed back against a payment, in part or in full. The invoice shows less paid afterwards, and money that was
     * held as needs-refund is settled the same way. The refunds of a payment never add up to more than it.
     */
    @PostMapping("/payments/{paymentId}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceView refund(RequestContext ctx, @PathVariable UUID paymentId, @Valid @RequestBody RefundRequest req) {
        if (("CHEQUE".equals(req.method()) || "BANK_TRANSFER".equals(req.method())) && (req.reference() == null || req.reference().isBlank())) {
            throw ApiException.badRequest("reference_required", "Enter the cheque number or the transfer reference.");
        }
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            UUID invoiceId = jdbc.query("select invoice_id from payment where id = ?", (rs, i) -> rs.getObject(1, UUID.class), paymentId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            Inv inv = load(jdbc, ctx, invoiceId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, inv.resource());
            authz.requireOrForbidden(jdbc, ctx, Permission.FEE_MANAGE, inv.resource());
            try {
                UUID id = jdbc.queryForObject("""
                    insert into payment_refund (tenant_id, payment_id, invoice_id, amount_paise, method, reference, reason, refunded_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), paymentId, invoiceId, req.amountPaise(), req.method(),
                    req.reference() == null || req.reference().isBlank() ? null : req.reference().trim(), req.reason().trim(), ctx.actor().personId());
                audit.write(jdbc, ctx, "fee.payment_refunded", "payment", paymentId.toString(), "SUCCESS", req.reason().trim(),
                    Map.of("invoice", inv.number(), "refundId", id.toString(), "amountPaise", req.amountPaise(), "method", req.method()));
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("exceed") || m.contains("only money")) {
                    throw new ApiException(HttpStatus.CONFLICT, "refund_rejected", m.contains("exceed")
                        ? "That is more than is left to refund on this payment." : "Only money that was taken can be refunded.");
                }
                throw e;
            }
            return detail(jdbc, invoiceId);
        }));
    }

    /** Cash, cheque or office UPI taken at the counter. Repeating the Idempotency-Key returns the first payment. */
    @PostMapping("/invoices/{invoiceId}/payments/offline")
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceView recordOffline(RequestContext ctx, @PathVariable UUID invoiceId,
                                     @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody OfflinePayment req) {
        requireKey(key);
        if ("CHEQUE".equals(req.method()) && (req.reference() == null || req.reference().isBlank())) {
            throw ApiException.badRequest("reference_required", "Enter the cheque number.");
        }
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            Inv inv = load(jdbc, ctx, invoiceId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, inv.resource());
            authz.requireOrForbidden(jdbc, ctx, Permission.FEE_MANAGE, inv.resource());
            var existing = jdbc.query("select invoice_id, amount_paise from payment where idempotency_key = ?",
                (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2)}, key).stream().findFirst();
            if (existing.isPresent()) {
                if (!existing.get()[0].equals(invoiceId) || (long) existing.get()[1] != req.amountPaise()) {
                    throw new ApiException(HttpStatus.CONFLICT, "idempotency_key_reused", "That key was used for a different payment. Use a new key.");
                }
                return detail(jdbc, invoiceId);
            }
            String problem = InvoiceRules.paymentProblem(inv.total(), inv.paid(), req.amountPaise());
            if (problem != null || "CANCELLED".equals(inv.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "payment_rejected", problem != null ? problem : "The invoice is cancelled.");
            }
            UUID id = jdbc.queryForObject("""
                insert into payment (tenant_id, invoice_id, amount_paise, method, status, reference, idempotency_key, created_by, completed_at)
                values (?, ?, ?, ?, 'SUCCEEDED', ?, ?, ?, now()) returning id
                """, UUID.class, ctx.tenant().value(), invoiceId, req.amountPaise(), req.method(),
                req.reference() == null ? null : req.reference().trim(), key, ctx.actor().personId());
            audit.write(jdbc, ctx, "fee.payment_recorded", "payment", id.toString(), "SUCCESS", null,
                Map.of("invoice", inv.number(), "amountPaise", req.amountPaise(), "method", req.method()));
            return detail(jdbc, invoiceId);
        }));
    }

    /** A guardian starts an online payment for all or part of what is due. Needs the pay-fees capability. */
    @PostMapping("/invoices/{invoiceId}/pay")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderView pay(RequestContext ctx, @PathVariable UUID invoiceId,
                         @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody(required = false) PayRequest req) {
        requireKey(key);
        PaymentGateway gateway = gatewayProvider.getIfAvailable();
        if (gateway == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "payments_unavailable", "Online payment is not set up for this school yet.");
        }
        return guarded(() -> tenantTx.run(ctx.tenant(), jdbc -> {
            Inv inv = load(jdbc, ctx, invoiceId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, inv.resource());
            authz.requireOrForbidden(jdbc, ctx, Permission.FEE_PAY, inv.resource());
            var existing = jdbc.query("select id, invoice_id, amount_paise, gateway_order_id from payment where idempotency_key = ?",
                (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3), rs.getString(4)}, key)
                .stream().findFirst();
            if (existing.isPresent()) {
                if (!existing.get()[1].equals(invoiceId)) {
                    throw new ApiException(HttpStatus.CONFLICT, "idempotency_key_reused", "That key was used for a different payment. Use a new key.");
                }
                return new OrderView((UUID) existing.get()[0], (String) existing.get()[3], (long) existing.get()[2], gateway.name(), gateway.sandbox());
            }
            long due = inv.total() - inv.paid();
            long amount = req == null || req.amountPaise() == null ? due : req.amountPaise();
            String problem = "CANCELLED".equals(inv.status()) ? "The invoice is cancelled." : InvoiceRules.paymentProblem(inv.total(), inv.paid(), amount);
            if (problem != null) {
                throw new ApiException(HttpStatus.CONFLICT, "payment_rejected", problem);
            }
            String order = gateway.createOrder(inv.number(), amount);
            UUID id = jdbc.queryForObject("""
                insert into payment (tenant_id, invoice_id, amount_paise, method, status, gateway_order_id, idempotency_key, created_by)
                values (?, ?, ?, 'GATEWAY', 'PENDING', ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), invoiceId, amount, order, key, ctx.actor().personId());
            audit.write(jdbc, ctx, "fee.payment_started", "payment", id.toString(), "SUCCESS", null,
                Map.of("invoice", inv.number(), "amountPaise", amount));
            return new OrderView(id, order, amount, gateway.name(), gateway.sandbox());
        }));
    }

    /**
     * Sandbox only: stands in for the provider's checkout page. It builds a signed event for the caller's own pending
     * payment and sends it through exactly the same code as a real webhook.
     */
    @PostMapping("/payments/sandbox/complete")
    public Map<String, Object> sandboxComplete(RequestContext ctx, @Valid @RequestBody SandboxCompletion req) {
        PaymentGateway gateway = gatewayProvider.getIfAvailable();
        if (gateway == null || !gateway.sandbox()) {
            throw ApiException.notFound();
        }
        record Own(UUID invoiceId, long amount) { }
        Own own = tenantTx.run(ctx.tenant(), jdbc -> {
            var row = jdbc.query("select invoice_id, amount_paise from payment where gateway_order_id = ? and created_by = ?",
                (rs, i) -> new Own(rs.getObject(1, UUID.class), rs.getLong(2)), req.orderId(), ctx.actor().personId()).stream().findFirst()
                .orElseThrow(ApiException::notFound);
            return row;
        });
        String body = write(Map.of("eventId", "sbx-" + UUID.randomUUID(), "orderId", req.orderId(), "paymentId", "pay_" + UUID.randomUUID().toString().substring(0, 12),
            "amountPaise", own.amount(), "status", req.outcome()));
        return Map.of("outcome", applyEvent(gateway.name(), body));
    }

    /** The provider's webhook. The signature over the raw body is the only credential. Always 200 once authentic. */
    @PostMapping("/payments/webhook")
    public Map<String, Object> webhook(@RequestHeader(value = "X-Signature", required = false) String signature, @RequestBody String body) {
        PaymentGateway gateway = gatewayProvider.getIfAvailable();
        if (gateway == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "payments_unavailable", "Online payment is not set up.");
        }
        if (!gateway.verify(body, signature)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_signature", "The signature does not match.");
        }
        return Map.of("outcome", applyEvent(gateway.name(), body));
    }

    private String applyEvent(String provider, String body) {
        JsonNode n;
        try {
            n = json.readTree(body);
        } catch (JsonProcessingException e) {
            throw ApiException.badRequest("invalid_event", "The event could not be read.");
        }
        String event = text(n, "eventId");
        String order = text(n, "orderId");
        String status = text(n, "status");
        if (event == null || order == null || status == null || !n.hasNonNull("amountPaise") || !n.get("amountPaise").canConvertToLong()) {
            throw ApiException.badRequest("invalid_event", "The event is missing required fields.");
        }
        String paymentRef = text(n, "paymentId");
        long amount = n.get("amountPaise").asLong();
        return tenantTx.runWithoutTenant(jdbc -> jdbc.queryForObject("select fee_apply_gateway_event(?, ?, ?, ?, ?, ?)", String.class,
            provider, event, order, paymentRef, amount, status));
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asText() : null;
    }

    // ---- reconciliation -------------------------------------------------------------------------------------

    /** What came in per day and method, and what a person must look at: refunds due, mismatches, stale pending payments. */
    @GetMapping("/campuses/{campusId}/fees/reconciliation")
    public Reconciliation reconciliation(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStaffRead(jdbc, ctx, access.campusPath(jdbc, ctx, campusId));
            List<DayTotal> days = jdbc.query("""
                select (p.completed_at at time zone 'Asia/Kolkata')::date, p.method, count(*), sum(p.amount_paise)
                  from payment p join invoice i on i.id = p.invoice_id
                 where i.campus_id = ? and p.status = 'SUCCEEDED'
                   and (p.completed_at at time zone 'Asia/Kolkata')::date between ? and ?
                 group by 1, 2 order by 1, 2
                """, (rs, i) -> new DayTotal(rs.getObject(1, LocalDate.class), rs.getString(2), rs.getInt(3), rs.getLong(4)), campusId, from, to);
            List<ExceptionItem> ex = new ArrayList<>();
            ex.addAll(jdbc.query("""
                select i.number, p.amount_paise - coalesce((select sum(r.amount_paise) from payment_refund r where r.payment_id = p.id), 0),
                       p.completed_at, 'Money was taken but the invoice could not accept it. Refund it.'
                  from payment p join invoice i on i.id = p.invoice_id where i.campus_id = ? and p.status = 'NEEDS_REFUND'
                   and p.amount_paise > coalesce((select sum(r.amount_paise) from payment_refund r where r.payment_id = p.id), 0) order by p.completed_at
                """, (rs, i) -> new ExceptionItem("REFUND_DUE", rs.getString(1), rs.getLong(2), rs.getObject(3, OffsetDateTime.class), rs.getString(4)), campusId));
            ex.addAll(jdbc.query("""
                select i.number, p.amount_paise, e.received_at, 'The provider reported ' || e.amount_paise || ' paise for an order of ' || p.amount_paise || '. Check with the provider.'
                  from gateway_event e join payment p on p.gateway_order_id = e.order_id join invoice i on i.id = p.invoice_id
                 where i.campus_id = ? and e.outcome = 'AMOUNT_MISMATCH' and p.status = 'PENDING' order by e.received_at
                """, (rs, i) -> new ExceptionItem("AMOUNT_MISMATCH", rs.getString(1), rs.getLong(2), rs.getObject(3, OffsetDateTime.class), rs.getString(4)), campusId));
            ex.addAll(jdbc.query("""
                select i.number, p.amount_paise, p.created_at, 'Started more than a day ago and never confirmed by the provider.'
                  from payment p join invoice i on i.id = p.invoice_id
                 where i.campus_id = ? and p.status = 'PENDING' and p.created_at < now() - interval '1 day' order by p.created_at
                """, (rs, i) -> new ExceptionItem("STALE_PENDING", rs.getString(1), rs.getLong(2), rs.getObject(3, OffsetDateTime.class), rs.getString(4)), campusId));
            return new Reconciliation(days, ex, days.stream().mapToLong(DayTotal::totalPaise).sum());
        });
    }

    /**
     * Every payment taken in a date range as a spreadsheet, for the school's books: when, which invoice and child, how it was
     * paid, the cheque or order reference and the amount in rupees. Money that has to be refunded is included and marked.
     * Cells are made safe to open in a spreadsheet; the export is audited; a range is at most a year and 10,000 rows.
     */
    @GetMapping("/campuses/{campusId}/fees/ledger")
    public ResponseEntity<byte[]> ledger(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        if (to.isBefore(from) || from.plusDays(366).isBefore(to)) {
            throw ApiException.badRequest("invalid_range", "Choose dates in order, no more than a year apart.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireStaffRead(jdbc, ctx, access.campusPath(jdbc, ctx, campusId));
            List<List<String>> rows = jdbc.query("""
                select (t.at at time zone 'Asia/Kolkata')::date, to_char(t.at at time zone 'Asia/Kolkata', 'HH24:MI'),
                       t.id, i.number, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')), coalesce(s.school_ref, ''),
                       t.method, t.ref, t.amount_paise, t.status
                  from (select p.id, p.invoice_id, p.completed_at as at, p.method, coalesce(p.reference, coalesce(p.gateway_payment_id, '')) as ref,
                               p.amount_paise, p.status
                          from payment p where p.status in ('SUCCEEDED', 'NEEDS_REFUND')
                        union all
                        select r.id, r.invoice_id, r.created_at, r.method, coalesce(r.reference, ''), -r.amount_paise, 'REFUNDED'
                          from payment_refund r) t
                       join invoice i on i.id = t.invoice_id
                       join person s on s.tenant_id = i.tenant_id and s.id = i.student_person_id
                 where i.campus_id = ? and (t.at at time zone 'Asia/Kolkata')::date between ? and ?
                 order by t.at, t.id limit 10001
                """, (rs, n) -> {
                    long paise = rs.getLong(9);
                    String status = rs.getString(10);
                    long abs = Math.abs(paise);
                    return List.of(rs.getObject(1, LocalDate.class).toString(), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), (paise < 0 ? "-" : "") + (abs / 100) + "." + String.format("%02d", abs % 100),
                        "NEEDS_REFUND".equals(status) ? "REFUND DUE" : "REFUNDED".equals(status) ? "REFUNDED" : "RECEIVED");
                }, campusId, from, to);
            boolean truncated = rows.size() > 10000;
            List<List<String>> kept = truncated ? rows.subList(0, 10000) : rows;
            StringBuilder csv = new StringBuilder(CsvCells.line(List.of("date", "time", "payment_id", "invoice", "student", "student_ref",
                "method", "reference", "amount_inr", "status")));
            for (List<String> r : kept) {
                csv.append(CsvCells.lineWithAmount(r, 8));
            }
            audit.write(jdbc, ctx, "fee.ledger_exported", "campus", campusId.toString(), "SUCCESS", null,
                Map.of("from", from.toString(), "to", to.toString(), "rows", kept.size()));
            ResponseEntity.BodyBuilder ok = ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"fee-ledger-" + from + "-to-" + to + ".csv\"")
                .header("X-Export-Rows", Integer.toString(kept.size()));
            if (truncated) {
                ok = ok.header("X-Export-Truncated", "true");
            }
            return ok.body(csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        });
    }

    /** A receipt for money taken, as a one-page PDF. Fee staff and the child's guardians may download it. */
    @GetMapping("/payments/{paymentId}/receipt.pdf")
    public ResponseEntity<byte[]> receipt(RequestContext ctx, @PathVariable UUID paymentId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Object[] pay = jdbc.query("select invoice_id, amount_paise, method, reference, status, completed_at from payment where id = ?",
                (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                    rs.getObject(6, OffsetDateTime.class)}, paymentId).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID invoiceId = (UUID) pay[0];
            Inv inv = load(jdbc, ctx, invoiceId);
            authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, inv.resource());
            if (!"SUCCEEDED".equals(pay[4]) && !"NEEDS_REFUND".equals(pay[4])) {
                throw new ApiException(HttpStatus.CONFLICT, "no_receipt", "A receipt is given once the money has been taken.");
            }
            Object[] who = jdbc.queryForObject("""
                select le.name, c.name, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')), i.due_on
                  from invoice i join campus c on c.tenant_id = i.tenant_id and c.id = i.campus_id
                  join legal_entity le on le.tenant_id = c.tenant_id and le.id = c.legal_entity_id
                  join person s on s.tenant_id = i.tenant_id and s.id = i.student_person_id where i.id = ?
                """, (rs, i) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class)}, invoiceId);
            long refunded = jdbc.queryForObject("select coalesce(sum(amount_paise), 0) from payment_refund where payment_id = ?", Long.class, paymentId);
            long amount = (long) pay[1];
            String when = pay[5] == null ? "" : ((OffsetDateTime) pay[5]).atZoneSameInstant(java.time.ZoneId.of("Asia/Kolkata"))
                .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a")) + " IST";
            String number = "R-" + paymentId.toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
            var lines = new java.util.ArrayList<com.schoomano.domain.fees.SimplePdf.Line>();
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line((String) who[0], 16, true));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line((String) who[1], 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("PAYMENT RECEIPT " + number, 14, true));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Student: " + who[2], 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Invoice: " + inv.number(), 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Received: " + when, 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Amount: Rs. " + rupees(amount), 12, true));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Method: " + ((String) pay[2]).replace('_', ' ').toLowerCase(java.util.Locale.ROOT)
                + (pay[3] == null ? "" : " (" + pay[3] + ")"), 11, false));
            if (refunded > 0) {
                lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Refunded since: Rs. " + rupees(refunded), 11, false));
            }
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Invoice total: Rs. " + rupees(inv.total()), 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Paid so far: Rs. " + rupees(inv.paid()), 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("Balance: Rs. " + rupees(inv.total() - inv.paid()), 11, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("", 10, false));
            lines.add(new com.schoomano.domain.fees.SimplePdf.Line("This is a computer-generated receipt.", 9, false));
            audit.write(jdbc, ctx, "fee.receipt_downloaded", "payment", paymentId.toString(), "SUCCESS", null, Map.of("invoice", inv.number()));
            return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"receipt-" + number + ".pdf\"")
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(com.schoomano.domain.fees.SimplePdf.page(lines));
        });
    }

    private static String rupees(long paise) {
        return (paise < 0 ? "-" : "") + (Math.abs(paise) / 100) + "." + String.format("%02d", Math.abs(paise) % 100);
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    private record Inv(UUID id, String number, String status, long total, long paid, UUID studentId, ScopePath path) {
        Resource resource() {
            return Resource.ordinary("invoice", id, path, studentId);
        }
    }

    /** Loads an invoice with its campus path; the caller then asks the policy (staff scope or guardian capability). */
    private Inv load(JdbcTemplate jdbc, RequestContext ctx, UUID invoiceId) {
        Optional<Object[]> row = jdbc.query("select campus_id, number, status, total_paise, paid_paise, student_person_id from invoice where id = ?",
            (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5), rs.getObject(6, UUID.class)},
            invoiceId).stream().findFirst();
        Object[] r = row.orElseThrow(ApiException::notFound);
        return new Inv(invoiceId, (String) r[1], (String) r[2], (long) r[3], (long) r[4], (UUID) r[5], access.campusPath(jdbc, ctx, (UUID) r[0]));
    }

    private InvoiceView detail(JdbcTemplate jdbc, UUID id) {
        InvoiceSummary s = jdbc.queryForObject(SUMMARY_SQL + " where i.id = ?", FeeController::summary, id);
        List<LineView> lines = jdbc.query("select description, amount_paise from invoice_line where invoice_id = ? order by id",
            (rs, i) -> new LineView(rs.getString(1), rs.getLong(2)), id);
        List<PaymentView> payments = jdbc.query("""
            select p.id, p.amount_paise, p.method, p.status, p.reference, p.created_at, p.completed_at,
                   coalesce((select sum(r.amount_paise) from payment_refund r where r.payment_id = p.id), 0)
              from payment p where p.invoice_id = ? order by p.created_at
            """, (rs, i) -> new PaymentView(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
            rs.getObject(6, OffsetDateTime.class), rs.getObject(7, OffsetDateTime.class), rs.getLong(8)), id);
        List<RefundView> refunds = jdbc.query("""
            select r.id, r.payment_id, r.amount_paise, r.method, r.reference, r.reason,
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), r.created_at
              from payment_refund r join person p on p.tenant_id = r.tenant_id and p.id = r.refunded_by
             where r.invoice_id = ? order by r.created_at, r.id
            """, (rs, i) -> new RefundView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3), rs.getString(4), rs.getString(5),
            rs.getString(6), rs.getString(7), rs.getObject(8, OffsetDateTime.class)), id);
        List<CreditView> credits = jdbc.query("""
            select c.number, c.amount_paise, c.reason, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), c.created_at
              from credit_note c join person p on p.tenant_id = c.tenant_id and p.id = c.created_by
             where c.invoice_id = ? order by c.created_at, c.number
            """, (rs, i) -> new CreditView(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getObject(5, OffsetDateTime.class)), id);
        return new InvoiceView(s, lines, payments, refunds, credits);
    }

    private void requireStaffRead(JdbcTemplate jdbc, RequestContext ctx, ScopePath path) {
        authz.requireOrNotFound(jdbc, ctx, Permission.FEE_READ, Resource.ordinary("invoice", null, path, null));
    }

    private void requireManage(JdbcTemplate jdbc, RequestContext ctx, ScopePath path) {
        requireStaffRead(jdbc, ctx, path);
        authz.requireOrForbidden(jdbc, ctx, Permission.FEE_MANAGE, Resource.ordinary("invoice", null, path, null));
    }

    private static void requireKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 100) {
            throw ApiException.badRequest("idempotency_key_required", "Send an Idempotency-Key of 8 to 100 characters.");
        }
    }

    private String write(Map<String, Object> m) {
        try {
            return json.writeValueAsString(m);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The database's own refusals become plain messages. */
    private static <T> T guarded(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataIntegrityViolationException e) {
            String raw = e.getMostSpecificCause().getMessage();
            String first = raw == null ? "" : raw.lines().findFirst().orElse("");
            String message = "That change is not allowed.";
            if (first.contains("duplicate key") && first.contains("code")) {
                message = "A fee head with that code already exists.";
            } else if (first.contains("duplicate key")) {
                message = "That already exists.";
            } else if (first.startsWith("ERROR: ") && first.length() > 7) {
                String text = first.substring(7).trim();
                message = Character.toUpperCase(text.charAt(0)) + text.substring(1) + ".";
            }
            throw new ApiException(HttpStatus.CONFLICT, "fee_rejected", message);
        }
    }
}
