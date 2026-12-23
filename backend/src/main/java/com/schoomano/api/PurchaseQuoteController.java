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
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * B173 quotes for a purchase request, compared side by side, and the purchase order as a document. Quotes are gathered
 * while the request waits; the approver chooses one, and anything but the cheapest needs a reason.
 */
@RestController
@RequestMapping("/api/v1")
public class PurchaseQuoteController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public PurchaseQuoteController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record QuoteCreate(@NotNull UUID vendorId, @Min(1) long amountPaise, @Min(0) @Max(365) Integer deliveryDays, @Size(max = 300) String note) { }

    public record Choose(@Size(max = 300) String reason) { }

    public record QuoteView(UUID id, UUID vendorId, String vendor, long amountPaise, Integer deliveryDays, String note, boolean cheapest, boolean chosen,
                            String chosenReason, String chosenBy, OffsetDateTime chosenAt) { }

    public record Order(String number, String campus, String vendor, String vendorContact, String title, String description, String category, long amountPaise,
                        String requestedBy, LocalDate requestedOn, String approvedBy, String status, Integer deliveryDays, String quoteNote) { }

    private record Req(UUID id, UUID campusId, UUID requestedBy, String status) { }

    private Req load(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select id, campus_id, requested_by, status from purchase_request where id = ?",
            (rs, i) -> new Req(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4)), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private Resource scope(JdbcTemplate jdbc, RequestContext ctx, Req r) {
        return Resource.ordinary("purchase_request", r.id(), access.campusPath(jdbc, ctx, r.campusId()), null);
    }

    /** Everyone with procurement read access, and the person who asked, may look. Anyone else gets "not found". */
    private void requireRead(JdbcTemplate jdbc, RequestContext ctx, Req r) {
        Resource scope = scope(jdbc, ctx, r);
        if (authz.check(jdbc, ctx, Permission.PROCUREMENT_READ, scope).allowed()) {
            return;
        }
        authz.requireOrNotFound(jdbc, ctx, Permission.PROCUREMENT_REQUEST, scope);
        if (!ctx.actor().personId().equals(r.requestedBy())) {
            throw ApiException.notFound();
        }
    }

    private List<QuoteView> quotes(JdbcTemplate jdbc, UUID requestId) {
        return jdbc.query("""
            select q.id, q.vendor_id, v.name, q.amount_paise, q.delivery_days, q.note, q.amount_paise = min(q.amount_paise) over (), q.chosen, q.chosen_reason,
                   trim(coalesce(p.given_name, '') || ' ' || coalesce(p.family_name, '')), q.chosen_at
              from purchase_quote q join vendor v on v.tenant_id = q.tenant_id and v.id = q.vendor_id
                   left join person p on p.tenant_id = q.tenant_id and p.id = q.chosen_by
             where q.request_id = ? order by q.amount_paise, v.name
            """, (rs, i) -> new QuoteView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getLong(4), rs.getObject(5, Integer.class),
                rs.getString(6), rs.getBoolean(7), rs.getBoolean(8), rs.getString(9), rs.getString(10), rs.getObject(11, OffsetDateTime.class)), requestId);
    }

    @PostMapping("/purchase-requests/{id}/quotes")
    @ResponseStatus(HttpStatus.CREATED)
    public List<QuoteView> add(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody QuoteCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Req r = load(jdbc, id);
            authz.requireOrNotFound(jdbc, ctx, Permission.PROCUREMENT_REQUEST, scope(jdbc, ctx, r));
            if (jdbc.queryForObject("select count(*) from vendor where id = ? and campus_id = ?", Integer.class, req.vendorId(), r.campusId()) == 0) {
                throw ApiException.badRequest("unknown_vendor", "Choose a vendor of this campus.");
            }
            try {
                jdbc.update("insert into purchase_quote (tenant_id, request_id, vendor_id, amount_paise, delivery_days, note, created_by) values (?, ?, ?, ?, ?, ?, ?)",
                    ctx.tenant().value(), id, req.vendorId(), req.amountPaise(), req.deliveryDays(),
                    req.note() == null || req.note().isBlank() ? null : req.note().trim(), ctx.actor().personId());
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("purchase_quote_tenant_id_request_id_vendor_id_key")) {
                    throw new ApiException(HttpStatus.CONFLICT, "vendor_quoted", "This vendor already has a quote on this request.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "quotes_closed", "Quotes can be added while the request waits for a decision, up to six.");
            }
            audit.write(jdbc, ctx, "procurement.quote_added", "purchase_request", id.toString(), "SUCCESS", null, Map.of("amountPaise", req.amountPaise()));
            return quotes(jdbc, id);
        });
    }

    @GetMapping("/purchase-requests/{id}/quotes")
    public List<QuoteView> list(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireRead(jdbc, ctx, load(jdbc, id));
            return quotes(jdbc, id);
        });
    }

    @PostMapping("/quotes/{quoteId}/choose")
    public List<QuoteView> choose(RequestContext ctx, @PathVariable UUID quoteId, @RequestBody(required = false) Choose req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID requestId = jdbc.query("select request_id from purchase_quote where id = ?", (rs, i) -> rs.getObject(1, UUID.class), quoteId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            Req r = load(jdbc, requestId);
            authz.requireOrNotFound(jdbc, ctx, Permission.PROCUREMENT_APPROVE, scope(jdbc, ctx, r));
            String reason = req == null || req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
            try {
                jdbc.update("update purchase_quote set chosen = true, chosen_reason = ?, chosen_by = ?, chosen_at = now() where id = ?", reason, ctx.actor().personId(), quoteId);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("not the cheapest")) {
                    throw ApiException.badRequest("reason_needed", "Say why this quote is chosen when it is not the cheapest (5 to 300 characters).");
                }
                if (m.contains("purchase_quote_one_chosen")) {
                    throw new ApiException(HttpStatus.CONFLICT, "already_chosen", "A quote has already been chosen for this request.");
                }
                if (m.contains("chosen_reason")) {
                    throw ApiException.badRequest("reason_needed", "A reason is 5 to 300 characters.");
                }
                throw new ApiException(HttpStatus.CONFLICT, "quotes_closed", "Quotes cannot change once the request is decided.");
            }
            audit.write(jdbc, ctx, "procurement.quote_chosen", "purchase_request", requestId.toString(), "SUCCESS", reason, Map.of("quoteId", quoteId.toString()));
            return quotes(jdbc, requestId);
        });
    }

    @DeleteMapping("/quotes/{quoteId}")
    public List<QuoteView> remove(RequestContext ctx, @PathVariable UUID quoteId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID requestId = jdbc.query("select request_id from purchase_quote where id = ?", (rs, i) -> rs.getObject(1, UUID.class), quoteId)
                .stream().findFirst().orElseThrow(ApiException::notFound);
            Req r = load(jdbc, requestId);
            authz.requireOrNotFound(jdbc, ctx, Permission.PROCUREMENT_REQUEST, scope(jdbc, ctx, r));
            try {
                jdbc.update("delete from purchase_quote where id = ?", quoteId);
            } catch (DataIntegrityViolationException e) {
                throw new ApiException(HttpStatus.CONFLICT, "quotes_closed", "The chosen quote, or a quote on a decided request, cannot be removed.");
            }
            audit.write(jdbc, ctx, "procurement.quote_removed", "purchase_request", requestId.toString(), "SUCCESS", null, Map.of());
            return quotes(jdbc, requestId);
        });
    }

    /** The purchase order for an approved request, ready to print: number, vendor, what and how much, who asked and who approved. */
    @GetMapping("/purchase-requests/{id}/order")
    public Order order(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            Req r = load(jdbc, id);
            requireRead(jdbc, ctx, r);
            if (!"APPROVED".equals(r.status()) && !"PAID".equals(r.status())) {
                throw new ApiException(HttpStatus.CONFLICT, "not_approved", "A purchase order exists once the request is approved.");
            }
            return jdbc.query("""
                select 'PO-' || to_char(r.requested_at, 'YYYY') || '-' || upper(substr(r.id::text, 1, 6)), c.name, v.name, v.contact, r.title, r.description, b.category,
                       r.amount_paise, trim(coalesce(rp.given_name, '') || ' ' || coalesce(rp.family_name, '')), r.requested_at::date,
                       trim(coalesce(dp.given_name, '') || ' ' || coalesce(dp.family_name, '')), r.status, q.delivery_days, q.note
                  from purchase_request r join campus c on c.tenant_id = r.tenant_id and c.id = r.campus_id
                       join budget b on b.tenant_id = r.tenant_id and b.id = r.budget_id
                       left join vendor v on v.tenant_id = r.tenant_id and v.id = coalesce(r.vendor_id, (select cq.vendor_id from purchase_quote cq where cq.request_id = r.id and cq.chosen))
                       left join purchase_quote q on q.tenant_id = r.tenant_id and q.request_id = r.id and q.chosen
                       left join person rp on rp.tenant_id = r.tenant_id and rp.id = r.requested_by
                       left join person dp on dp.tenant_id = r.tenant_id and dp.id = r.decided_by
                 where r.id = ?
                """, (rs, i) -> new Order(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getLong(8), rs.getString(9), rs.getObject(10, LocalDate.class), rs.getString(11), rs.getString(12), rs.getObject(13, Integer.class), rs.getString(14)), id).get(0);
        });
    }
}
