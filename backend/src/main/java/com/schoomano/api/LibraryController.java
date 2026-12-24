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
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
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
 * M20 library. A campus keeps a catalogue of titles with a number of copies. The librarian lends a copy to an enrolled
 * student or an active staff member of the same campus, may renew it twice, and records the return. Copies, membership and
 * the rule that nothing is deleted are enforced in the database. Teachers and the principal may look at the catalogue and loans.
 */
@RestController
@RequestMapping("/api/v1")
public class LibraryController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public LibraryController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record ItemCreate(@NotBlank @Size(max = 200) String title, @Size(max = 120) String author,
                             @Pattern(regexp = "^[0-9Xx-]{10,17}$") String isbn, @Size(max = 60) String category,
                             @Min(1) @Max(500) int copies) { }

    public record ItemChange(@NotBlank @Size(max = 200) String title, @Size(max = 120) String author,
                             @Pattern(regexp = "^[0-9Xx-]{10,17}$") String isbn, @Size(max = 60) String category,
                             @Min(1) @Max(500) int copies, boolean active) { }

    public record ItemView(UUID id, String title, String author, String isbn, String category, int copies, int onLoan, int available, boolean active) { }

    public record LoanCreate(@NotNull UUID borrowerId, @Min(1) @Max(60) int days) { }

    public record LoanView(UUID id, UUID itemId, String title, UUID borrowerId, String borrower, LocalDate issuedOn, LocalDate dueOn,
                           int renewals, LocalDate returnedOn, boolean overdue, int daysOverdue) { }

    @GetMapping("/campuses/{campusId}/library/items")
    public List<ItemView> items(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(required = false) String q) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.LIBRARY_READ, campusId);
            String like = q == null || q.isBlank() ? "%" : "%" + q.trim().toLowerCase().replace("%", "") + "%";
            return jdbc.query("""
                select i.id, i.title, i.author, i.isbn, i.category, i.copies, i.active,
                       (select count(*) from library_loan l where l.tenant_id = i.tenant_id and l.item_id = i.id and l.returned_on is null)
                  from library_item i
                 where i.campus_id = ? and (lower(i.title) like ? or lower(coalesce(i.author, '')) like ? or coalesce(i.isbn, '') like ?)
                 order by i.active desc, i.title limit 300
                """, (rs, n) -> new ItemView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                    rs.getInt(6), rs.getInt(8), rs.getBoolean(7) ? rs.getInt(6) - rs.getInt(8) : 0, rs.getBoolean(7)), campusId, like, like, like);
        });
    }

    @PostMapping("/campuses/{campusId}/library/items")
    @ResponseStatus(HttpStatus.CREATED)
    public ItemView add(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody ItemCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.LIBRARY_MANAGE, campusId);
            UUID id = jdbc.queryForObject("""
                insert into library_item (tenant_id, campus_id, title, author, isbn, category, copies, created_by) values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                """, UUID.class, ctx.tenant().value(), campusId, req.title().trim(), blank(req.author()), blank(req.isbn()), blank(req.category()),
                req.copies(), ctx.actor().personId());
            audit.write(jdbc, ctx, "library.item_added", "library_item", id.toString(), "SUCCESS", null, Map.of());
            return new ItemView(id, req.title().trim(), blank(req.author()), blank(req.isbn()), blank(req.category()), req.copies(), 0, req.copies(), true);
        });
    }

    @PutMapping("/library/items/{itemId}")
    public ItemView change(RequestContext ctx, @PathVariable UUID itemId, @Valid @RequestBody ItemChange req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOf(jdbc, itemId);
            require(jdbc, ctx, Permission.LIBRARY_MANAGE, campusId);
            try {
                jdbc.update("update library_item set title = ?, author = ?, isbn = ?, category = ?, copies = ?, active = ? where id = ?",
                    req.title().trim(), blank(req.author()), blank(req.isbn()), blank(req.category()), req.copies(), req.active(), itemId);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "copies_on_loan", "There are more copies out on loan than that.");
            }
            audit.write(jdbc, ctx, "library.item_changed", "library_item", itemId.toString(), "SUCCESS", null, Map.of());
            int out = jdbc.queryForObject("select count(*) from library_loan where item_id = ? and returned_on is null", Integer.class, itemId);
            return new ItemView(itemId, req.title().trim(), blank(req.author()), blank(req.isbn()), blank(req.category()), req.copies(), out,
                req.active() ? req.copies() - out : 0, req.active());
        });
    }

    @PostMapping("/library/items/{itemId}/loans")
    @ResponseStatus(HttpStatus.CREATED)
    public LoanView lend(RequestContext ctx, @PathVariable UUID itemId, @Valid @RequestBody LoanCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOf(jdbc, itemId);
            require(jdbc, ctx, Permission.LIBRARY_MANAGE, campusId);
            LocalDate today = LocalDate.now(IST);
            UUID id;
            try {
                id = jdbc.queryForObject("""
                    insert into library_loan (tenant_id, item_id, borrower_id, issued_on, due_on, issued_by) values (?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), itemId, req.borrowerId(), today, today.plusDays(req.days()), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("no copy")) {
                    throw new ApiException(HttpStatus.CONFLICT, "no_copy", "Every copy of this title is out.");
                }
                if (m.contains("withdrawn")) {
                    throw new ApiException(HttpStatus.CONFLICT, "withdrawn", "This title is withdrawn.");
                }
                if (m.contains("not a student or staff")) {
                    throw ApiException.badRequest("not_a_member", "Only enrolled students and staff of this campus can borrow.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "already_borrowed", "This person already has a copy of this title.");
            }
            audit.write(jdbc, ctx, "library.lent", "library_loan", id.toString(), "SUCCESS", null, Map.of("itemId", itemId.toString()));
            return loans(jdbc, "l.id = ?", id).get(0);
        });
    }

    @PostMapping("/library/loans/{loanId}/renew")
    public LoanView renew(RequestContext ctx, @PathVariable UUID loanId, @RequestParam(defaultValue = "14") @Min(1) @Max(30) int days) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOfLoan(jdbc, loanId);
            require(jdbc, ctx, Permission.LIBRARY_MANAGE, campusId);
            LocalDate base = LocalDate.now(IST);
            int n = jdbc.update("""
                update library_loan set renewals = renewals + 1, due_on = greatest(due_on, ?) + ?
                 where id = ? and returned_on is null and renewals < 2
                """, base, days, loanId);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "cannot_renew", "This loan is returned or has been renewed twice already.");
            }
            audit.write(jdbc, ctx, "library.renewed", "library_loan", loanId.toString(), "SUCCESS", null, Map.of());
            return loans(jdbc, "l.id = ?", loanId).get(0);
        });
    }

    @PostMapping("/library/loans/{loanId}/return")
    public LoanView giveBack(RequestContext ctx, @PathVariable UUID loanId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID campusId = campusOfLoan(jdbc, loanId);
            require(jdbc, ctx, Permission.LIBRARY_MANAGE, campusId);
            int n = jdbc.update("update library_loan set returned_on = ?, returned_by = ? where id = ? and returned_on is null",
                LocalDate.now(IST), ctx.actor().personId(), loanId);
            if (n == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_returned", "This loan is already returned.");
            }
            audit.write(jdbc, ctx, "library.returned", "library_loan", loanId.toString(), "SUCCESS", null, Map.of());
            return loans(jdbc, "l.id = ?", loanId).get(0);
        });
    }

    /** Open loans of the campus, overdue first. */
    @GetMapping("/campuses/{campusId}/library/loans")
    public List<LoanView> open(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.LIBRARY_READ, campusId);
            return loans(jdbc, "i.campus_id = ? and l.returned_on is null", campusId);
        });
    }

    /** Everything one person has borrowed, for the librarian. */
    @GetMapping("/campuses/{campusId}/library/borrowers/{personId}/loans")
    public List<LoanView> byBorrower(RequestContext ctx, @PathVariable UUID campusId, @PathVariable UUID personId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.LIBRARY_MANAGE, campusId);
            return loans(jdbc, "i.campus_id = ? and l.borrower_id = ?", campusId, personId);
        });
    }

    private UUID campusOf(JdbcTemplate jdbc, UUID itemId) {
        return jdbc.query("select campus_id from library_item where id = ?", (rs, i) -> rs.getObject(1, UUID.class), itemId)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private UUID campusOfLoan(JdbcTemplate jdbc, UUID loanId) {
        return jdbc.query("select i.campus_id from library_loan l join library_item i on i.tenant_id = l.tenant_id and i.id = l.item_id where l.id = ?",
            (rs, i) -> rs.getObject(1, UUID.class), loanId).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("library", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private List<LoanView> loans(JdbcTemplate jdbc, String where, Object... args) {
        LocalDate today = LocalDate.now(IST);
        RowMapper<LoanView> map = (rs, n) -> {
            LocalDate due = rs.getObject(7, LocalDate.class);
            LocalDate returned = rs.getObject(9, LocalDate.class);
            int late = returned == null && due.isBefore(today) ? (int) (today.toEpochDay() - due.toEpochDay()) : 0;
            return new LoanView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                rs.getObject(6, LocalDate.class), due, rs.getInt(8), returned, late > 0, late);
        };
        return jdbc.query("""
            select l.id, l.item_id, i.title, l.borrower_id,
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), l.issued_on, l.due_on, l.renewals, l.returned_on
              from library_loan l join library_item i on i.tenant_id = l.tenant_id and i.id = l.item_id
                   join person p on p.tenant_id = l.tenant_id and p.id = l.borrower_id
             where """ + " " + where + " order by (l.returned_on is null) desc, l.due_on, l.created_at limit 500", map, args);
    }
}
