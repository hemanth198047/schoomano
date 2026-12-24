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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B203 / M15: a chart of accounts each campus can edit and a double-entry journal. People with the fee right at the campus
 * keep the books. An entry balances (checked by the database), is never edited, and a mistake is put right by a reversal.
 * The trial balance adds the money the school already recorded (fee payments, refunds, vendor payments) under four fixed
 * account codes, so it covers everything and always balances. Nothing here moves money.
 */
@RestController
@RequestMapping("/api/v1")
public class JournalController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MAX_DAYS = 366;
    private static final int MAX_LINES = 20;

    /** The accounts that recorded money posts to, with the names used when the campus has not loaded its own. */
    private static final String[][] SYSTEM = {
        {"1000", "Bank", "ASSET"}, {"4000", "Fee income", "INCOME"}, {"4100", "Fee refunds", "INCOME"}, {"5000", "Purchases", "EXPENSE"}};

    private static final String[][] STANDARD = {
        {"1000", "Bank", "ASSET"}, {"1100", "Fees receivable", "ASSET"}, {"2000", "Payables", "LIABILITY"}, {"3000", "School fund", "EQUITY"},
        {"4000", "Fee income", "INCOME"}, {"4100", "Fee refunds", "INCOME"}, {"4900", "Other income", "INCOME"},
        {"5000", "Purchases", "EXPENSE"}, {"5100", "Salaries", "EXPENSE"}, {"5900", "Other expenses", "EXPENSE"}};

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public JournalController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record AccountCreate(@NotBlank @Pattern(regexp = "^[0-9A-Z]{2,10}$") String code, @NotBlank @Size(min = 2, max = 80) String name,
                                @NotBlank @Pattern(regexp = "ASSET|LIABILITY|EQUITY|INCOME|EXPENSE") String type) { }

    public record AccountEdit(@NotBlank @Size(min = 2, max = 80) String name, boolean active) { }

    public record AccountView(UUID id, String code, String name, String type, boolean active) { }

    public record LineInput(@NotNull UUID accountId, @Min(0) long debitPaise, @Min(0) long creditPaise) { }

    public record EntryCreate(@NotNull LocalDate on, @NotBlank @Size(min = 2, max = 200) String memo, @NotEmpty @Size(max = MAX_LINES) List<@Valid LineInput> lines) { }

    public record LineView(UUID accountId, String code, String name, long debitPaise, long creditPaise) { }

    public record EntryView(UUID id, LocalDate on, String memo, UUID reverses, UUID reversedBy, String by, List<LineView> lines) { }

    public record TrialRow(String code, String name, String type, long debitPaise, long creditPaise) { }

    public record TrialBalance(LocalDate from, LocalDate to, List<TrialRow> rows, long debitPaise, long creditPaise, boolean balanced) { }

    private void requireFinance(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.FEE_MANAGE, Resource.ordinary("ledger", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private UUID accountCampus(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id from gl_account where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    // ---- chart of accounts -----------------------------------------------------------------------------------

    @GetMapping("/campuses/{campusId}/chart-of-accounts")
    public List<AccountView> chart(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            return jdbc.query("select id, code, name, type, active from gl_account where campus_id = ? order by code",
                (rs, i) -> new AccountView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5)), campusId);
        });
    }

    @PostMapping("/campuses/{campusId}/chart-of-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountView addAccount(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody AccountCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            UUID id;
            try {
                id = jdbc.queryForObject("insert into gl_account (tenant_id, campus_id, code, name, type, created_by) values (?, ?, ?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), campusId, req.code(), req.name().trim(), req.type(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "code_taken", "This campus already has an account with that code.");
            }
            audit.write(jdbc, ctx, "finance.account_added", "gl_account", id.toString(), "SUCCESS", null, Map.of("code", req.code()));
            return new AccountView(id, req.code(), req.name().trim(), req.type(), true);
        });
    }

    /** Loads the usual accounts of a school's books; accounts the campus already has are left as they are. */
    @PostMapping("/campuses/{campusId}/chart-of-accounts/standard")
    public List<AccountView> standard(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            for (String[] a : STANDARD) {
                jdbc.update("insert into gl_account (tenant_id, campus_id, code, name, type, created_by) values (?, ?, ?, ?, ?, ?) on conflict (tenant_id, campus_id, code) do nothing",
                    ctx.tenant().value(), campusId, a[0], a[1], a[2], ctx.actor().personId());
            }
            audit.write(jdbc, ctx, "finance.chart_loaded", "campus", campusId.toString(), "SUCCESS", null, Map.of());
            return jdbc.query("select id, code, name, type, active from gl_account where campus_id = ? order by code",
                (rs, i) -> new AccountView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5)), campusId);
        });
    }

    @PutMapping("/chart-of-accounts/{id}")
    public AccountView editAccount(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody AccountEdit req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, accountCampus(jdbc, id));
            jdbc.update("update gl_account set name = ?, active = ? where id = ?", req.name().trim(), req.active(), id);
            audit.write(jdbc, ctx, "finance.account_edited", "gl_account", id.toString(), "SUCCESS", null, Map.of("active", req.active()));
            return jdbc.queryForObject("select id, code, name, type, active from gl_account where id = ?",
                (rs, i) -> new AccountView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5)), id);
        });
    }

    // ---- journal ---------------------------------------------------------------------------------------------

    @PostMapping("/campuses/{campusId}/journal")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryView post(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody EntryCreate req) {
        if (req.on().isAfter(LocalDate.now(IST))) {
            throw ApiException.badRequest("future_entry", "An entry cannot be dated in the future.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            return save(jdbc, ctx, campusId, req.on(), req.memo().trim(), null, req.lines());
        });
    }

    /** Puts a mistake right: a new entry on today's date with every line turned round. The original stays as it was. */
    @PostMapping("/journal-entries/{id}/reverse")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryView reverse(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Map<String, Object> e = jdbc.queryForList("select campus_id, memo from journal_entry where id = ?", id).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID campusId = (UUID) e.get("campus_id");
            requireFinance(jdbc, ctx, campusId);
            if (jdbc.queryForObject("select count(*) from journal_entry where reverses_id = ?", Long.class, id) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_reversed", "This entry has already been reversed.");
            }
            if (jdbc.queryForObject("select count(*) from journal_entry where id = ? and reverses_id is not null", Long.class, id) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "is_reversal", "A reversal cannot itself be reversed; post a new entry instead.");
            }
            List<LineInput> turned = jdbc.query("select account_id, debit_paise, credit_paise from journal_line where entry_id = ?",
                (rs, i) -> new LineInput(rs.getObject(1, UUID.class), rs.getLong(3), rs.getLong(2)), id);
            String memo = "Reversal of: " + e.get("memo");
            return save(jdbc, ctx, campusId, LocalDate.now(IST), memo.length() > 200 ? memo.substring(0, 200) : memo, id, turned);
        });
    }

    private EntryView save(JdbcTemplate jdbc, RequestContext ctx, UUID campusId, LocalDate on, String memo, UUID reverses, List<LineInput> lines) {
        long debit = 0;
        long credit = 0;
        for (LineInput l : lines) {
            if ((l.debitPaise() > 0) == (l.creditPaise() > 0)) {
                throw ApiException.badRequest("one_side", "Each line is either a debit or a credit, with an amount above zero.");
            }
            debit += l.debitPaise();
            credit += l.creditPaise();
        }
        if (lines.size() < 2) {
            throw ApiException.badRequest("two_lines", "An entry needs at least two lines.");
        }
        if (debit != credit) {
            throw ApiException.badRequest("not_balanced", "Debits and credits must be equal.");
        }
        UUID id;
        try {
            id = jdbc.queryForObject("insert into journal_entry (tenant_id, campus_id, on_date, memo, reverses_id, created_by) values (?, ?, ?, ?, ?, ?) returning id",
                UUID.class, ctx.tenant().value(), campusId, on, memo, reverses, ctx.actor().personId());
            for (LineInput l : lines) {
                jdbc.update("insert into journal_line (tenant_id, entry_id, account_id, debit_paise, credit_paise) values (?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, l.accountId(), l.debitPaise(), l.creditPaise());
            }
        } catch (DataIntegrityViolationException e) {
            String m = String.valueOf(e.getMostSpecificCause().getMessage());
            if (m.contains("switched off")) {
                throw new ApiException(HttpStatus.CONFLICT, "account_off", "One of the accounts is switched off.");
            }
            if (m.contains("another campus") || m.contains("journal_line_tenant_id_account_id_fkey")) {
                throw ApiException.badRequest("unknown_account", "Use accounts of this campus's chart.");
            }
            throw e;
        }
        audit.write(jdbc, ctx, reverses == null ? "finance.journal_posted" : "finance.journal_reversed", "journal_entry", id.toString(), "SUCCESS", null,
            Map.of("lines", lines.size(), "totalPaise", debit));
        return entry(jdbc, id);
    }

    @GetMapping("/campuses/{campusId}/journal")
    public List<EntryView> list(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        checkRange(from, to);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            List<UUID> ids = jdbc.queryForList("select id from journal_entry where campus_id = ? and on_date between ? and ? order by on_date, created_at, id limit 500",
                UUID.class, campusId, from, to);
            List<EntryView> out = new ArrayList<>();
            for (UUID id : ids) {
                out.add(entry(jdbc, id));
            }
            return out;
        });
    }

    private EntryView entry(JdbcTemplate jdbc, UUID id) {
        List<LineView> lines = jdbc.query("""
            select l.account_id, a.code, a.name, l.debit_paise, l.credit_paise from journal_line l join gl_account a on a.tenant_id = l.tenant_id and a.id = l.account_id
             where l.entry_id = ? order by l.debit_paise desc, a.code, l.id
            """, (rs, i) -> new LineView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getLong(5)), id);
        return jdbc.query("""
            select e.id, e.on_date, e.memo, e.reverses_id, (select r.id from journal_entry r where r.reverses_id = e.id),
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, ''))
              from journal_entry e left join person p on p.tenant_id = e.tenant_id and p.id = e.created_by where e.id = ?
            """, (rs, i) -> new EntryView(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3), rs.getObject(4, UUID.class),
                rs.getObject(5, UUID.class), rs.getString(6), lines), id).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    // ---- trial balance ---------------------------------------------------------------------------------------

    @GetMapping("/campuses/{campusId}/trial-balance")
    public TrialBalance trial(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        checkRange(from, to);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            Map<String, long[]> byCode = new LinkedHashMap<>();
            Map<String, String[]> names = new LinkedHashMap<>();
            for (String[] a : SYSTEM) {
                names.put(a[0], new String[] {a[1], a[2]});
            }
            jdbc.query("select code, name, type from gl_account where campus_id = ?", rs -> {
                names.put(rs.getString(1), new String[] {rs.getString(2), rs.getString(3)});
            }, campusId);
            jdbc.query("""
                select a.code, coalesce(sum(l.debit_paise), 0), coalesce(sum(l.credit_paise), 0)
                  from journal_line l join journal_entry e on e.tenant_id = l.tenant_id and e.id = l.entry_id
                       join gl_account a on a.tenant_id = l.tenant_id and a.id = l.account_id
                 where e.campus_id = ? and e.on_date between ? and ? group by a.code
                """, rs -> {
                    long[] t = byCode.computeIfAbsent(rs.getString(1), k -> new long[2]);
                    t[0] += rs.getLong(2);
                    t[1] += rs.getLong(3);
                }, campusId, from, to);
            // Recorded money posts in pairs: a payment is a debit to the bank and a credit to fee income, and so on.
            jdbc.query("select kind, coalesce(sum(amount_paise), 0) from (" + FinanceLedgerController.ENTRIES + ") e group by kind", rs -> {
                String kind = rs.getString(1);
                long sum = rs.getLong(2);
                String debit = switch (kind) { case "PAYMENT" -> "1000"; case "REFUND" -> "4100"; default -> "5000"; };
                String credit = switch (kind) { case "PAYMENT" -> "4000"; default -> "1000"; };
                byCode.computeIfAbsent(debit, k -> new long[2])[0] += sum;
                byCode.computeIfAbsent(credit, k -> new long[2])[1] += sum;
            }, campusId, campusId, campusId, from, to);
            List<TrialRow> rows = new ArrayList<>();
            long d = 0;
            long c = 0;
            for (Map.Entry<String, long[]> e : new java.util.TreeMap<>(byCode).entrySet()) {
                String[] n = names.getOrDefault(e.getKey(), new String[] {e.getKey(), "ASSET"});
                rows.add(new TrialRow(e.getKey(), n[0], n[1], e.getValue()[0], e.getValue()[1]));
                d += e.getValue()[0];
                c += e.getValue()[1];
            }
            return new TrialBalance(from, to, rows, d, c, d == c);
        });
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || to.isAfter(from.plusDays(MAX_DAYS))) {
            throw ApiException.badRequest("invalid_range", "Choose a range of up to a year, starting before it ends.");
        }
    }
}
