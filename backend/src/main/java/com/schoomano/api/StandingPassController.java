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
 * M21: standing passes for regular guests (a weekly vendor, a visiting coach). A member of staff vouches for the guest on named
 * weekdays for up to a year; the gate checks them in against the pass, once a day, which creates the usual visit row.
 */
@RestController
@RequestMapping("/api/v1")
public class StandingPassController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public StandingPassController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record PassCreate(@NotBlank @Size(min = 2, max = 120) String visitorName, @Size(max = 120) String organisation,
                             @NotBlank @Size(min = 2, max = 200) String purpose, @NotEmpty @Size(max = 7) List<@NotNull Integer> weekdays,
                             @NotNull LocalDate validFrom, @NotNull LocalDate validUntil) { }

    public record Arrival(@Pattern(regexp = "^[0-9+ -]{6,20}$") String phone, @Pattern(regexp = "^[A-Za-z0-9-]{1,12}$") String badgeNo) { }

    public record PassView(UUID id, String visitorName, String organisation, String purpose, List<Integer> weekdays, LocalDate validFrom,
                           LocalDate validUntil, String host, String status) { }

    @PostMapping("/campuses/{campusId}/standing-passes")
    @ResponseStatus(HttpStatus.CREATED)
    public PassView create(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody PassCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_EXPECT, campusId);
            LocalDate today = LocalDate.now(IST);
            if (req.validFrom().isBefore(today) || req.validUntil().isBefore(req.validFrom()) || req.validUntil().isAfter(req.validFrom().plusDays(365))) {
                throw ApiException.badRequest("invalid_period", "Start today or later, and run for at most a year.");
            }
            if (req.weekdays().stream().anyMatch(d -> d < 1 || d > 7) || req.weekdays().stream().distinct().count() != req.weekdays().size()) {
                throw ApiException.badRequest("invalid_weekdays", "Choose each weekday once, from 1 (Monday) to 7 (Sunday).");
            }
            if (jdbc.queryForObject("select count(*) from staff_profile where person_id = ? and campus_id = ? and status = 'ACTIVE'", Long.class,
                ctx.actor().personId(), campusId) == 0) {
                throw ApiException.badRequest("no_profile", "Only staff of this campus can vouch for a guest.");
            }
            try {
                UUID id = jdbc.queryForObject("""
                    insert into standing_visitor_pass (tenant_id, campus_id, host_person_id, visitor_name, organisation, purpose, weekdays, valid_from, valid_until)
                    values (?, ?, ?, ?, ?, ?, ?::int[], ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, ctx.actor().personId(), req.visitorName().trim(),
                    req.organisation() == null || req.organisation().isBlank() ? null : req.organisation().trim(), req.purpose().trim(),
                    "{" + String.join(",", req.weekdays().stream().sorted().map(String::valueOf).toList()) + "}", req.validFrom(), req.validUntil());
                audit.write(jdbc, ctx, "visitor.pass_created", "standing_visitor_pass", id.toString(), "SUCCESS", null, Map.of());
                return rows(jdbc, "p.id = ?", id).get(0);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("at most 100")) {
                    throw new ApiException(HttpStatus.CONFLICT, "too_many_passes", "This campus already has 100 active passes. End some first.");
                }
                throw e;
            }
        });
    }

    /** view=today: passes the gate can use now. view=mine: the caller's active passes. */
    @GetMapping("/campuses/{campusId}/standing-passes")
    public List<PassView> list(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(defaultValue = "mine") String view) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            LocalDate today = LocalDate.now(IST);
            return switch (view) {
                case "today" -> {
                    require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
                    yield rows(jdbc, """
                        p.campus_id = ? and p.status = 'ACTIVE' and ? between p.valid_from and p.valid_until
                          and ? = any (p.weekdays)
                          and not exists (select 1 from standing_pass_arrival a where a.tenant_id = p.tenant_id and a.pass_id = p.id and a.arrived_on = ?)
                        """, campusId, today, today.getDayOfWeek().getValue(), today);
                }
                case "mine" -> {
                    require(jdbc, ctx, Permission.VISITOR_EXPECT, campusId);
                    yield rows(jdbc, "p.campus_id = ? and p.host_person_id = ? and p.status = 'ACTIVE'", campusId, ctx.actor().personId());
                }
                default -> throw ApiException.badRequest("invalid_view", "View must be today or mine.");
            };
        });
    }

    @PostMapping("/standing-passes/{id}/end")
    public PassView end(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            UUID host = jdbc.queryForList("select host_person_id from standing_visitor_pass where id = ?", UUID.class, id).stream().findFirst().orElseThrow(ApiException::notFound);
            if (!host.equals(ctx.actor().personId())) {
                throw ApiException.notFound();
            }
            if (jdbc.update("update standing_visitor_pass set status = 'ENDED', ended_at = now() where id = ? and status = 'ACTIVE'", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_ended", "This pass has already ended.");
            }
            audit.write(jdbc, ctx, "visitor.pass_ended", "standing_visitor_pass", id.toString(), "SUCCESS", null, Map.of());
            return rows(jdbc, "p.id = ?", id).get(0);
        });
    }

    @PostMapping("/standing-passes/{id}/arrive")
    public Map<String, Object> arrive(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody(required = false) Arrival req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            var row = jdbc.queryForList("select campus_id, host_person_id, visitor_name, organisation, purpose, status, valid_from, valid_until, weekdays "
                + "from standing_visitor_pass where id = ?", id).stream().findFirst().orElseThrow(ApiException::notFound);
            UUID campusId = (UUID) row.get("campus_id");
            require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
            LocalDate today = LocalDate.now(IST);
            if (!"ACTIVE".equals(row.get("status"))) {
                throw new ApiException(HttpStatus.CONFLICT, "pass_ended", "This pass has ended.");
            }
            LocalDate from = ((java.sql.Date) row.get("valid_from")).toLocalDate();
            LocalDate until = ((java.sql.Date) row.get("valid_until")).toLocalDate();
            boolean dayOk = Boolean.TRUE.equals(jdbc.queryForObject("select ? = any (weekdays) from standing_visitor_pass where id = ?", Boolean.class, today.getDayOfWeek().getValue(), id));
            if (today.isBefore(from) || today.isAfter(until) || !dayOk) {
                throw new ApiException(HttpStatus.CONFLICT, "not_today", "This pass is not for today.");
            }
            if (jdbc.queryForObject("select count(*) from standing_pass_arrival where pass_id = ? and arrived_on = ?", Long.class, id, today) > 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_arrived", "This guest was already checked in today.");
            }
            UUID host = (UUID) row.get("host_person_id");
            String name = (String) row.get("visitor_name");
            String purpose = (String) row.get("purpose");
            try {
                UUID visit = jdbc.queryForObject("""
                    insert into visitor_visit (tenant_id, campus_id, visitor_name, organisation, phone, purpose, host_person_id, badge_no, checked_in_by)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, name, row.get("organisation"), req == null ? null : req.phone(), purpose, host,
                    req == null ? null : req.badgeNo(), ctx.actor().personId());
                jdbc.update("insert into standing_pass_arrival (tenant_id, pass_id, visit_id, arrived_on) values (?, ?, ?, ?)", ctx.tenant().value(), id, visit, today);
                audit.write(jdbc, ctx, "visitor.checked_in", "visitor_visit", visit.toString(), "SUCCESS", null, Map.of("standingPass", true));
                jdbc.queryForObject("select notice_tell_staff('VISITOR', ?, ?, ?, ?::uuid[], null)", Integer.class, campusId,
                    "Visitor here to see you: " + name, name + " has arrived at the gate. Purpose: " + purpose + ".", "{" + host + "}");
                return Map.of("visitId", visit, "visitorName", name);
            } catch (DataIntegrityViolationException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("visitor_badge_in_use")) {
                    throw new ApiException(HttpStatus.CONFLICT, "badge_in_use", "That badge is already on someone inside.");
                }
                throw e;
            }
        });
    }

    private List<PassView> rows(JdbcTemplate jdbc, String where, Object... args) {
        return jdbc.query("""
            select p.id, p.visitor_name, p.organisation, p.purpose, p.weekdays, p.valid_from, p.valid_until,
                   trim(coalesce(h.given_name, '') || ' ' || coalesce(h.family_name, '')), p.status
              from standing_visitor_pass p join person h on h.tenant_id = p.tenant_id and h.id = p.host_person_id
             where """ + " " + where + " order by p.visitor_name, p.created_at limit 200", (rs, i) -> new PassView(rs.getObject(1, UUID.class),
                rs.getString(2), rs.getString(3), rs.getString(4), List.of((Integer[]) rs.getArray(5).getArray()), rs.getObject(6, LocalDate.class),
                rs.getObject(7, LocalDate.class), rs.getString(8), rs.getString(9)), args);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("visitor", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
