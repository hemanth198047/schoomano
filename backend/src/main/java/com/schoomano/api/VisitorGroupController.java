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
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * M21: a group arriving together (a delegation, an audit team) is booked in with one request, and visitors who have been
 * inside a long time can be listed and their hosts reminded. Each visitor still gets a visit row of their own, so check-out,
 * badges and the register work exactly as for single visitors.
 */
@RestController
@RequestMapping("/api/v1")
public class VisitorGroupController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public VisitorGroupController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record Guest(@NotBlank @Size(min = 2, max = 120) String name, @Pattern(regexp = "^[0-9+ -]{6,20}$") String phone) { }

    public record GroupCheckIn(@NotEmpty @Size(max = 25) List<@Valid @NotNull Guest> guests, @Size(max = 120) String organisation,
                               @NotBlank @Size(min = 2, max = 200) String purpose, UUID hostPersonId,
                               @Pattern(regexp = "AADHAAR|PASSPORT|DRIVING_LICENCE|VOTER_ID|PAN|EMPLOYEE_ID|OTHER") String idChecked) { }

    public record GroupResult(int checkedIn, List<UUID> visitIds) { }

    public record LongStay(UUID id, String visitorName, String host, OffsetDateTime checkedInAt, long minutesInside) { }

    public record RegisterLine(UUID id, String visitorName, String organisation, String purpose, String host, OffsetDateTime checkedInAt,
                               OffsetDateTime checkedOutAt, String idChecked) { }

    public record Reminded(int hosts, int visitors) { }

    @PostMapping("/campuses/{campusId}/visits/group")
    @ResponseStatus(HttpStatus.CREATED)
    public GroupResult checkInGroup(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody GroupCheckIn req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
            if (req.hostPersonId() != null && jdbc.queryForObject(
                "select count(*) from staff_profile where person_id = ? and campus_id = ? and status = 'ACTIVE'", Long.class, req.hostPersonId(), campusId) == 0) {
                throw ApiException.badRequest("unknown_host", "Choose a member of this campus's staff to visit.");
            }
            List<UUID> ids = new ArrayList<>();
            for (Guest g : req.guests()) {
                ids.add(jdbc.queryForObject("""
                    insert into visitor_visit (tenant_id, campus_id, visitor_name, organisation, phone, purpose, host_person_id, checked_in_by, id_checked)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                    """, UUID.class, ctx.tenant().value(), campusId, g.name().trim(),
                    req.organisation() == null || req.organisation().isBlank() ? null : req.organisation().trim(),
                    g.phone() == null || g.phone().isBlank() ? null : g.phone().trim(), req.purpose().trim(), req.hostPersonId(),
                    ctx.actor().personId(), req.idChecked()));
            }
            audit.write(jdbc, ctx, "visitor.group_checked_in", "campus", campusId.toString(), "SUCCESS", null, Map.of("guests", ids.size()));
            if (req.hostPersonId() != null) {
                jdbc.queryForObject("select notice_tell_staff('VISITOR', ?, ?, ?, ?::uuid[], null)", Integer.class, campusId,
                    "A group of " + ids.size() + " is here to see you",
                    ids.size() + " visitors have arrived at the gate, starting with " + req.guests().get(0).name().trim() + ". Purpose: " + req.purpose().trim() + ".",
                    "{" + req.hostPersonId() + "}");
            }
            return new GroupResult(ids.size(), ids);
        });
    }

    /** People who have been inside for at least the given number of hours (default 3), longest first. */
    @GetMapping("/campuses/{campusId}/visits/long-stay")
    public List<LongStay> longStay(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(defaultValue = "3") int hours) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireHours(hours);
            require(jdbc, ctx, Permission.VISITOR_READ, campusId);
            return longStayRows(jdbc, campusId, hours);
        });
    }

    /** Tells each host that visitors of theirs are still inside. Pressing it again reminds again; it is a person's choice, not a timer. */
    @PostMapping("/campuses/{campusId}/visits/remind-hosts")
    public Reminded remind(RequestContext ctx, @PathVariable UUID campusId, @RequestParam(defaultValue = "3") int hours) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            requireHours(hours);
            require(jdbc, ctx, Permission.VISITOR_RECORD, campusId);
            List<Map<String, Object>> rows = jdbc.queryForList("""
                select host_person_id, string_agg(visitor_name, ', ' order by checked_in_at) as names, count(*) as n
                  from visitor_visit where campus_id = ? and checked_out_at is null and host_person_id is not null
                   and checked_in_at <= clock_timestamp() - make_interval(hours => ?)
                 group by host_person_id
                """, campusId, hours);
            int visitors = 0;
            for (Map<String, Object> r : rows) {
                long n = ((Number) r.get("n")).longValue();
                visitors += (int) n;
                jdbc.queryForObject("select notice_tell_staff('VISITOR', ?, ?, ?, ?::uuid[], null)", Integer.class, campusId,
                    "Your visitor is still inside",
                    "Still on campus after " + hours + " hours or more: " + r.get("names") + ". Please see them out or tell the gate.",
                    "{" + r.get("host_person_id") + "}");
            }
            audit.write(jdbc, ctx, "visitor.hosts_reminded", "campus", campusId.toString(), "SUCCESS", null,
                Map.of("hosts", rows.size(), "visitors", visitors, "hours", hours));
            return new Reminded(rows.size(), visitors);
        });
    }

    /** The visit register for a date range (India time, at most 92 days, newest first, 2000 lines). Reading it is audited. */
    @GetMapping("/campuses/{campusId}/visits/register")
    public List<RegisterLine> register(RequestContext ctx, @PathVariable UUID campusId, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        if (to.isBefore(from) || java.time.temporal.ChronoUnit.DAYS.between(from, to) > 92) {
            throw ApiException.badRequest("range_too_long", "Choose dates in order, no more than 92 days apart.");
        }
        return tenantTx.run(ctx.tenant(), jdbc -> {
            require(jdbc, ctx, Permission.VISITOR_READ, campusId);
            ZoneId ist = ZoneId.of("Asia/Kolkata");
            List<RegisterLine> rows = jdbc.query("""
                select v.id, v.visitor_name, v.organisation, v.purpose, trim(coalesce(h.given_name, '') || ' ' || coalesce(h.family_name, '')),
                       v.checked_in_at, v.checked_out_at, v.id_checked
                  from visitor_visit v left join person h on h.tenant_id = v.tenant_id and h.id = v.host_person_id
                 where v.campus_id = ? and v.checked_in_at >= ? and v.checked_in_at < ? order by v.checked_in_at desc limit 2000
                """, (rs, i) -> new RegisterLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5) == null || rs.getString(5).isBlank() ? null : rs.getString(5), rs.getObject(6, OffsetDateTime.class),
                    rs.getObject(7, OffsetDateTime.class), rs.getString(8)), campusId,
                from.atStartOfDay(ist).toOffsetDateTime(), to.plusDays(1).atStartOfDay(ist).toOffsetDateTime());
            audit.write(jdbc, ctx, "visitor.register_read", "campus", campusId.toString(), "SUCCESS", null, Map.of("from", from.toString(), "to", to.toString()));
            return rows;
        });
    }

    private static void requireHours(int hours) {
        if (hours < 1 || hours > 24) {
            throw ApiException.badRequest("invalid_hours", "Hours must be from 1 to 24.");
        }
    }

    private List<LongStay> longStayRows(JdbcTemplate jdbc, UUID campusId, int hours) {
        return jdbc.query("""
            select v.id, v.visitor_name, trim(coalesce(h.given_name, '') || ' ' || coalesce(h.family_name, '')), v.checked_in_at,
                   (extract(epoch from clock_timestamp() - v.checked_in_at) / 60)::bigint
              from visitor_visit v left join person h on h.tenant_id = v.tenant_id and h.id = v.host_person_id
             where v.campus_id = ? and v.checked_out_at is null and v.checked_in_at <= clock_timestamp() - make_interval(hours => ?)
             order by v.checked_in_at limit 300
            """, (rs, i) -> new LongStay(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3) == null || rs.getString(3).isBlank() ? null : rs.getString(3),
                rs.getObject(4, OffsetDateTime.class), rs.getLong(5)), campusId, hours);
    }

    private void require(JdbcTemplate jdbc, RequestContext ctx, Permission permission, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, permission, Resource.ordinary("visitor", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
