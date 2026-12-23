package com.schoomano.api;

import com.schoomano.domain.access.Permission;
import com.schoomano.domain.access.Resource;
import com.schoomano.platform.ApiException;
import com.schoomano.platform.AuditWriter;
import com.schoomano.platform.Authorizer;
import com.schoomano.platform.RequestContext;
import com.schoomano.platform.TenantTx;
import jakarta.validation.Valid;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B174 a ledger read from the money the school has recorded (fee payments, refunds, vendor payments), the same figures
 * consolidated over campuses, and bank statement lines matched to those records. Nothing here moves money.
 */
@RestController
@RequestMapping("/api/v1")
public class FinanceLedgerController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MAX_DAYS = 366;
    private static final int MAX_LINES = 500;

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public FinanceLedgerController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record Entry(String kind, UUID id, LocalDate on, String account, String direction, long amountPaise, String reference, String text, boolean matched) {
        long signed() {
            return "IN".equals(direction) ? amountPaise : -amountPaise;
        }
    }

    public record AccountTotal(String account, long inPaise, long outPaise) { }

    public record Ledger(LocalDate from, LocalDate to, List<Entry> entries, List<AccountTotal> accounts, long inPaise, long outPaise, long netPaise) { }

    public record CampusTotal(UUID campusId, String campus, long inPaise, long outPaise, long netPaise) { }

    public record Consolidated(LocalDate from, LocalDate to, List<CampusTotal> campuses, long inPaise, long outPaise, long netPaise) { }

    /** Every recorded movement of money for a campus in a range, with whether a bank line has been matched to it. */
    private static final String ENTRIES = """
        select * from (
          select 'PAYMENT' as kind, p.id, (p.completed_at at time zone 'Asia/Kolkata')::date as on_date, 'Fee income' as account, 'IN' as direction,
                 p.amount_paise, coalesce(p.reference, p.gateway_payment_id) as reference, 'Invoice ' || i.number as text
            from payment p join invoice i on i.tenant_id = p.tenant_id and i.id = p.invoice_id
           where i.campus_id = ? and p.status = 'SUCCEEDED'
          union all
          select 'REFUND', r.id, (r.created_at at time zone 'Asia/Kolkata')::date, 'Fee refunds', 'OUT', r.amount_paise, r.reference, 'Refund on invoice ' || i.number
            from payment_refund r join invoice i on i.tenant_id = r.tenant_id and i.id = r.invoice_id
           where i.campus_id = ?
          union all
          select 'VENDOR_PAYMENT', v.id, v.paid_on, 'Purchases: ' || b.category, 'OUT', v.amount_paise, v.reference, pr.title
            from vendor_payment v join purchase_request pr on pr.tenant_id = v.tenant_id and pr.id = v.request_id
                 join budget b on b.tenant_id = pr.tenant_id and b.id = pr.budget_id
           where pr.campus_id = ?
        ) e where e.on_date between ? and ? order by e.on_date, e.kind, e.id
        """;

    private void requireFinance(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.FEE_MANAGE, Resource.ordinary("ledger", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || to.isAfter(from.plusDays(MAX_DAYS))) {
            throw ApiException.badRequest("invalid_range", "Choose a range of up to a year, starting before it ends.");
        }
    }

    private List<Entry> entries(JdbcTemplate jdbc, UUID campusId, LocalDate from, LocalDate to) {
        return jdbc.query("select e.*, exists (select 1 from bank_line b where b.matched_kind = e.kind and b.matched_id = e.id) from (" + ENTRIES + ") e",
            (rs, i) -> new Entry(rs.getString(1), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
                rs.getLong(6), rs.getString(7), rs.getString(8), rs.getBoolean(9)), campusId, campusId, campusId, from, to);
    }

    private static Ledger ledger(LocalDate from, LocalDate to, List<Entry> entries) {
        Map<String, long[]> byAccount = new LinkedHashMap<>();
        long in = 0;
        long out = 0;
        for (Entry e : entries) {
            long[] t = byAccount.computeIfAbsent(e.account(), k -> new long[2]);
            if ("IN".equals(e.direction())) {
                t[0] += e.amountPaise();
                in += e.amountPaise();
            } else {
                t[1] += e.amountPaise();
                out += e.amountPaise();
            }
        }
        List<AccountTotal> accounts = byAccount.entrySet().stream().map(a -> new AccountTotal(a.getKey(), a.getValue()[0], a.getValue()[1])).toList();
        return new Ledger(from, to, entries, accounts, in, out, in - out);
    }

    @GetMapping("/campuses/{campusId}/ledger")
    public Ledger ledger(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        checkRange(from, to);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            return ledger(from, to, entries(jdbc, campusId, from, to));
        });
    }

    /** The same totals for every campus where the person may manage fees; a group office sees them side by side. */
    @GetMapping("/finance/consolidated")
    public Consolidated consolidated(RequestContext ctx, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        checkRange(from, to);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            List<CampusTotal> out = new ArrayList<>();
            for (Map<String, Object> c : jdbc.queryForList("select id, name from campus order by name")) {
                UUID campusId = (UUID) c.get("id");
                if (!authz.check(jdbc, ctx, Permission.FEE_MANAGE, Resource.ordinary("ledger", null, access.campusPath(jdbc, ctx, campusId), null)).allowed()) {
                    continue;
                }
                Ledger l = ledger(from, to, entries(jdbc, campusId, from, to));
                out.add(new CampusTotal(campusId, (String) c.get("name"), l.inPaise(), l.outPaise(), l.netPaise()));
            }
            return new Consolidated(from, to, out, out.stream().mapToLong(CampusTotal::inPaise).sum(), out.stream().mapToLong(CampusTotal::outPaise).sum(),
                out.stream().mapToLong(CampusTotal::netPaise).sum());
        });
    }

    // ---- bank lines ------------------------------------------------------------------------------------------

    public record LineIn(@NotNull LocalDate onDate, @NotBlank @Size(max = 200) String description, long amountPaise, @Size(max = 100) String reference) { }

    public record LinesIn(@NotEmpty @Size(max = MAX_LINES) List<@Valid LineIn> lines) { }

    public record Suggestion(String kind, UUID id, LocalDate on, String text) { }

    public record Line(UUID id, LocalDate onDate, String description, long amountPaise, String reference, String matchedKind, UUID matchedId, String matchedText,
                       List<Suggestion> suggestions) { }

    public record Reconciliation(LocalDate from, LocalDate to, List<Line> lines, int unmatchedLines, int unmatchedEntries, long unmatchedLinesPaise) { }

    public record MatchRequest(@NotNull @Pattern(regexp = "PAYMENT|REFUND|VENDOR_PAYMENT") String kind, @NotNull UUID id) { }

    @PostMapping("/campuses/{campusId}/bank-lines")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addLines(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody LinesIn req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            int added = 0;
            for (LineIn l : req.lines()) {
                if (l.amountPaise() == 0) {
                    throw ApiException.badRequest("zero_amount", "A bank line cannot be for nothing.");
                }
                String ref = l.reference() == null || l.reference().isBlank() ? null : l.reference().trim();
                String key = l.onDate() + "|" + l.description().trim() + "|" + l.amountPaise() + "|" + (ref == null ? "" : ref);
                added += jdbc.update("""
                    insert into bank_line (tenant_id, campus_id, on_date, description, amount_paise, reference, dedupe_key, created_by)
                    values (?, ?, ?, ?, ?, ?, md5(?), ?) on conflict (tenant_id, campus_id, dedupe_key) do nothing
                    """, ctx.tenant().value(), campusId, l.onDate(), l.description().trim(), l.amountPaise(), ref, key, ctx.actor().personId());
            }
            audit.write(jdbc, ctx, "finance.bank_lines_added", "campus", campusId.toString(), "SUCCESS", null, Map.of("added", added, "received", req.lines().size()));
            return Map.<String, Object>of("added", added, "skipped", req.lines().size() - added);
        });
    }

    @GetMapping("/campuses/{campusId}/bank-reconciliation")
    public Reconciliation reconciliation(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        checkRange(from, to);
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireFinance(jdbc, ctx, campusId);
            List<Entry> pool = entries(jdbc, campusId, from.minusDays(5), to.plusDays(5)).stream().filter(e -> !e.matched()).toList();
            List<Line> lines = jdbc.query("""
                select b.id, b.on_date, b.description, b.amount_paise, b.reference, b.matched_kind, b.matched_id
                  from bank_line b where b.campus_id = ? and b.on_date between ? and ? order by b.on_date, b.created_at, b.id
                """, (rs, i) -> {
                long amount = rs.getLong(4);
                LocalDate on = rs.getObject(2, LocalDate.class);
                String kind = rs.getString(6);
                List<Suggestion> sug = kind != null ? List.of() : pool.stream()
                    .filter(e -> e.signed() == amount && !e.on().isBefore(on.minusDays(5)) && !e.on().isAfter(on.plusDays(5)))
                    .limit(5).map(e -> new Suggestion(e.kind(), e.id(), e.on(), e.text())).toList();
                return new Line(rs.getObject(1, UUID.class), on, rs.getString(3), amount, rs.getString(5), kind, rs.getObject(7, UUID.class), null, sug);
            }, campusId, from, to);
            Map<UUID, String> texts = new java.util.HashMap<>();
            if (lines.stream().anyMatch(l -> l.matchedKind() != null)) {
                entries(jdbc, campusId, LocalDate.of(2000, 1, 1), LocalDate.of(2100, 1, 1)).forEach(e -> texts.put(e.id(), e.text()));
            }
            List<Line> named = lines.stream().map(l -> l.matchedKind() == null ? l
                : new Line(l.id(), l.onDate(), l.description(), l.amountPaise(), l.reference(), l.matchedKind(), l.matchedId(), texts.get(l.matchedId()), List.of())).toList();
            List<Line> open = named.stream().filter(l -> l.matchedKind() == null).toList();
            int unmatchedEntries = (int) entries(jdbc, campusId, from, to).stream().filter(e -> !e.matched()).count();
            return new Reconciliation(from, to, named, open.size(), unmatchedEntries, open.stream().mapToLong(Line::amountPaise).sum());
        });
    }

    private UUID lineCampus(JdbcTemplate jdbc, UUID lineId) {
        return jdbc.query("select campus_id from bank_line where id = ?", (rs, i) -> rs.getObject(1, UUID.class), lineId).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    @PostMapping("/bank-lines/{id}/match")
    public Map<String, Object> match(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody MatchRequest req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campus = lineCampus(jdbc, id);
            requireFinance(jdbc, ctx, campus);
            try {
                jdbc.update("update bank_line set matched_kind = ?, matched_id = ?, matched_by = ?, matched_at = now() where id = ?", req.kind(), req.id(), ctx.actor().personId(), id);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("bank_line_one_match")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_matched", "Another bank line is already matched to that record.");
                }
                String first = m.lines().findFirst().orElse("");
                throw new ApiException(HttpStatus.CONFLICT, "match_rejected", first.startsWith("ERROR: ") && !first.contains("violates")
                    ? Character.toUpperCase(first.charAt(7)) + first.substring(8) + "." : "This line cannot be matched to that record.");
            }
            audit.write(jdbc, ctx, "finance.bank_line_matched", "bank_line", id.toString(), "SUCCESS", null, Map.of("kind", req.kind(), "recordId", req.id().toString()));
            return Map.<String, Object>of("matched", true);
        });
    }

    @PostMapping("/bank-lines/{id}/unmatch")
    public Map<String, Object> unmatch(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campus = lineCampus(jdbc, id);
            requireFinance(jdbc, ctx, campus);
            jdbc.update("update bank_line set matched_kind = null, matched_id = null, matched_by = null, matched_at = null where id = ?", id);
            audit.write(jdbc, ctx, "finance.bank_line_unmatched", "bank_line", id.toString(), "SUCCESS", null, Map.of());
            return Map.<String, Object>of("matched", false);
        });
    }
}
