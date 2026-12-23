package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * B167 / M16 payroll records: what each staff member is paid for a month. Kept by those who manage HR; nobody else, including
 * the person, sees the figures here. A record is a draft until marked paid, and then final.
 */
@RestController
@RequestMapping("/api/v1")
public class PayrollController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public PayrollController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record PayrollSet(@NotNull @Min(0) Long basicPaise, @Min(0) Long allowancesPaise, @Min(0) Long deductionsPaise, @Size(max = 300) String note) { }

    public record PayView(UUID id, UUID personId, String name, String month, long basicPaise, long allowancesPaise, long deductionsPaise,
                          long netPaise, String note, String status, LocalDate paidOn) { }

    public record PayRun(String month, int people, long netPaise, int paid, List<PayView> entries) { }

    public record PaidRequest(LocalDate paidOn) { }

    private static final String SQL = """
        select e.id, e.person_id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), to_char(e.month, 'YYYY-MM'),
               e.basic_paise, e.allowances_paise, e.deductions_paise, e.net_paise, e.note, e.status, e.paid_on
          from payroll_entry e join person p on p.tenant_id = e.tenant_id and p.id = e.person_id
        """;

    private static PayView row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PayView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getLong(6),
            rs.getLong(7), rs.getLong(8), rs.getString(9), rs.getString(10), rs.getObject(11, LocalDate.class));
    }

    private static LocalDate firstOf(String month) {
        try {
            return YearMonth.parse(month).atDay(1);
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest("invalid_month", "Use a month like 2026-11.");
        }
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.HR_MANAGE, Resource.ordinary("payroll", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    /** Sets (or changes, while still a draft) one person's record for a month. */
    @PutMapping("/campuses/{campusId}/staff/{personId}/payroll/{month}")
    public PayView set(RequestContext ctx, @PathVariable UUID campusId, @PathVariable UUID personId, @PathVariable String month, @Valid @RequestBody PayrollSet req) {
        LocalDate first = firstOf(month);
        long allowances = req.allowancesPaise() == null ? 0 : req.allowancesPaise();
        long deductions = req.deductionsPaise() == null ? 0 : req.deductionsPaise();
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId);
            if (jdbc.queryForObject("select count(*) from staff_profile where person_id = ? and campus_id = ?", Integer.class, personId, campusId) == 0) {
                throw ApiException.notFound();
            }
            UUID id;
            try {
                List<UUID> existing = jdbc.queryForList("select id from payroll_entry where person_id = ? and month = ?", UUID.class, personId, first);
                if (existing.isEmpty()) {
                    id = jdbc.queryForObject("""
                        insert into payroll_entry (tenant_id, campus_id, person_id, month, basic_paise, allowances_paise, deductions_paise, note, created_by)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                        """, UUID.class, ctx.tenant().value(), campusId, personId, first, req.basicPaise(), allowances, deductions, note, ctx.actor().personId());
                } else {
                    id = existing.get(0);
                    jdbc.update("update payroll_entry set basic_paise = ?, allowances_paise = ?, deductions_paise = ?, note = ? where id = ?",
                        req.basicPaise(), allowances, deductions, note, id);
                }
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("final")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_paid", "This month is paid and cannot be changed.");
                }
                if (m.contains("in service")) {
                    throw ApiException.badRequest("not_in_service", "That person was not in service that month.");
                }
                throw ApiException.badRequest("invalid_pay", "Deductions cannot be more than basic pay and allowances together.");
            }
            audit.write(jdbc, ctx, "payroll.set", "payroll_entry", id.toString(), "SUCCESS", null, Map.of("month", month));
            return jdbc.query(SQL + " where e.id = ?", (rs, i) -> row(rs), id).get(0);
        });
    }

    @GetMapping("/campuses/{campusId}/payroll")
    public PayRun run(RequestContext ctx, @PathVariable UUID campusId, @RequestParam String month) {
        LocalDate first = firstOf(month);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId);
            List<PayView> entries = jdbc.query(SQL + " where e.campus_id = ? and e.month = ? order by 3, e.person_id", (rs, i) -> row(rs), campusId, first);
            audit.write(jdbc, ctx, "payroll.read", "campus", campusId.toString(), "SUCCESS", null, Map.of("month", month));
            return new PayRun(month, entries.size(), entries.stream().mapToLong(PayView::netPaise).sum(),
                (int) entries.stream().filter(e -> "PAID".equals(e.status())).count(), entries);
        });
    }

    @PostMapping("/payroll/{id}/paid")
    public PayView paid(RequestContext ctx, @PathVariable UUID id, @RequestBody(required = false) PaidRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campus = jdbc.query("select campus_id from payroll_entry where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, campus);
            LocalDate on = req == null || req.paidOn() == null ? LocalDate.now(IST) : req.paidOn();
            try {
                if (jdbc.update("update payroll_entry set status = 'PAID', paid_on = ?, paid_by = ? where id = ? and status = 'DRAFT'", on, ctx.actor().personId(), id) == 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_paid", "This record is already paid.");
                }
            } catch (DataIntegrityViolationException e) {
                throw ApiException.badRequest("future_day", "A record cannot be paid on a day that has not come.");
            }
            audit.write(jdbc, ctx, "payroll.paid", "payroll_entry", id.toString(), "SUCCESS", null, Map.of());
            return jdbc.query(SQL + " where e.id = ?", (rs, i) -> row(rs), id).get(0);
        });
    }

    @DeleteMapping("/payroll/{id}")
    public void remove(RequestContext ctx, @PathVariable UUID id) {
        tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campus = jdbc.query("select campus_id from payroll_entry where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
            manage(jdbc, ctx, campus);
            try {
                jdbc.update("delete from payroll_entry where id = ?", id);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "already_paid", "A paid record is final.");
            }
            audit.write(jdbc, ctx, "payroll.removed", "payroll_entry", id.toString(), "SUCCESS", null, Map.of());
            return null;
        });
    }

    // ---- payslips (B172) -------------------------------------------------------------------------------------

    public record Payslip(UUID id, String name, String employeeNo, String designation, String campus, String month, long basicPaise, long allowancesPaise,
                          long deductionsPaise, long netPaise, LocalDate paidOn, String note) { }

    private static final String SLIP_SQL = """
        select e.id, trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), sp.employee_no, sp.designation, c.name, to_char(e.month, 'YYYY-MM'),
               e.basic_paise, e.allowances_paise, e.deductions_paise, e.net_paise, e.paid_on, e.note, e.person_id, e.campus_id, e.status
          from payroll_entry e join person p on p.tenant_id = e.tenant_id and p.id = e.person_id
               join staff_profile sp on sp.tenant_id = e.tenant_id and sp.person_id = e.person_id
               join campus c on c.tenant_id = e.tenant_id and c.id = e.campus_id
        """;

    private static Payslip slip(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Payslip(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7),
            rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getObject(11, LocalDate.class), rs.getString(12));
    }

    /** A member of staff sees their own paid months, newest first. A month that is not yet paid is not shown. */
    @GetMapping("/me/payslips")
    public List<Payslip> mine(RequestContext ctx) {
        return tenantTx.run(ctx.tenant(), jdbc -> jdbc.query(SLIP_SQL + " where e.person_id = ? and e.status = 'PAID' order by e.month desc",
            (rs, i) -> slip(rs), ctx.actor().personId()));
    }

    /** One slip: the person it is for (once paid), or whoever manages HR on the campus. */
    @GetMapping("/payroll/{id}/slip")
    public Payslip oneSlip(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            record Found(Payslip slip, UUID person, UUID campus, String status) { }
            Found f = jdbc.query(SLIP_SQL + " where e.id = ?", (rs, i) -> new Found(slip(rs), rs.getObject(13, UUID.class), rs.getObject(14, UUID.class), rs.getString(15)), id)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            boolean own = f.person().equals(ctx.actor().personId()) && "PAID".equals(f.status());
            if (!own) {
                manage(jdbc, ctx, f.campus());
            }
            audit.write(jdbc, ctx, "payroll.slip_read", "payroll_entry", id.toString(), "SUCCESS", null, Map.of("own", own));
            return f.slip();
        });
    }
}
