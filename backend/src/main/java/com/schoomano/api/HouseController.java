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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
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
 * M18 houses. A campus has houses; the office puts each enrolled child in one; staff who lead activities award or take away
 * points with a reason. Points are never edited, so the table of the year is simply the sum.
 */
@RestController
@RequestMapping("/api/v1")
public class HouseController {

    private final TenantTx tenantTx;
    private final Authorizer authz;
    private final AuditWriter audit;
    private final AcademicAccess access;

    public HouseController(TenantTx tenantTx, Authorizer authz, AuditWriter audit, AcademicAccess access) {
        this.tenantTx = tenantTx;
        this.authz = authz;
        this.audit = audit;
        this.access = access;
    }

    public record HouseCreate(@NotBlank @Size(min = 2, max = 40) String name, @Pattern(regexp = "#[0-9A-Fa-f]{6}") String colour) { }

    public record MemberSet(@NotNull UUID studentId) { }

    public record PointAward(@NotNull UUID academicYearId, UUID studentId, @Min(-100) @Max(100) int points, @NotBlank @Size(min = 3, max = 200) String reason) { }

    public record HouseView(UUID id, String name, String colour, String status, int members) { }

    public record StandingView(UUID houseId, String name, String colour, int points, int rank) { }

    public record PointView(UUID id, UUID houseId, String house, UUID studentId, String student, int points, String reason, String awardedBy, OffsetDateTime awardedAt) { }

    @PostMapping("/campuses/{campusId}/houses")
    @ResponseStatus(HttpStatus.CREATED)
    public HouseView create(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody HouseCreate req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, campusId);
            try {
                UUID id = jdbc.queryForObject("insert into house (tenant_id, campus_id, name, colour) values (?, ?, ?, ?) returning id",
                    UUID.class, ctx.tenant().value(), campusId, req.name().trim(), req.colour());
                audit.write(jdbc, ctx, "house.created", "house", id.toString(), "SUCCESS", null, Map.of());
                return houses(jdbc, "h.id = ?", id).get(0);
            } catch (DuplicateKeyException e) {
                throw new ApiException(HttpStatus.CONFLICT, "duplicate_house", "This campus already has a house with that name.");
            }
        });
    }

    @GetMapping("/campuses/{campusId}/houses")
    public List<HouseView> list(RequestContext ctx, @PathVariable UUID campusId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, campusId);
            return houses(jdbc, "h.campus_id = ?", campusId);
        });
    }

    @PostMapping("/houses/{id}/retire")
    public HouseView retire(RequestContext ctx, @PathVariable UUID id) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, houseCampus(jdbc, id));
            if (jdbc.update("update house set status = 'RETIRED' where id = ? and status = 'ACTIVE'", id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "already_retired", "This house is already retired.");
            }
            audit.write(jdbc, ctx, "house.retired", "house", id.toString(), "SUCCESS", null, Map.of());
            return houses(jdbc, "h.id = ?", id).get(0);
        });
    }

    /** Put a child in this house, or move them here from another. */
    @PutMapping("/houses/{id}/members")
    public Map<String, Object> assign(RequestContext ctx, @PathVariable UUID id, @Valid @RequestBody MemberSet req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            manage(jdbc, ctx, houseCampus(jdbc, id));
            try {
                UUID by = ctx.actor().personId();
                int moved = jdbc.update("""
                    insert into house_member (tenant_id, student_person_id, house_id, assigned_by) values (?, ?, ?, ?)
                    on conflict (tenant_id, student_person_id) do update set house_id = excluded.house_id, assigned_by = excluded.assigned_by, assigned_at = now()
                    """, ctx.tenant().value(), req.studentId(), id, by);
                audit.write(jdbc, ctx, "house.member_set", "student", req.studentId().toString(), "SUCCESS", null, Map.of("houseId", id.toString()));
                return Map.of("assigned", moved);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("retired")) {
                    throw new ApiException(HttpStatus.CONFLICT, "house_retired", "This house is retired.");
                }
                throw ApiException.badRequest("invalid_member", "Only a child enrolled at this campus can join its house.");
            }
        });
    }

    @PostMapping("/campuses/{campusId}/house-points")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, UUID> award(RequestContext ctx, @PathVariable UUID campusId, @Valid @RequestBody PointAward req) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            attend(jdbc, ctx, campusId);
            if (req.points() == 0) {
                throw ApiException.badRequest("invalid_points", "Points cannot be zero.");
            }
            UUID house = req.studentId() == null ? null : jdbc.query(
                "select house_id from house_member where student_person_id = ?", (rs, i) -> rs.getObject(1, UUID.class), req.studentId())
                .stream().findFirst().orElseThrow(() -> ApiException.badRequest("no_house", "This child is not in a house yet."));
            if (house == null) {
                throw ApiException.badRequest("child_required", "Name the child the points are for; the house follows from them.");
            }
            try {
                UUID id = jdbc.queryForObject("""
                    insert into house_point (tenant_id, house_id, academic_year_id, student_person_id, points, reason, awarded_by)
                    select ?, h.id, ?, ?, ?, ?, ? from house h where h.id = ? and h.campus_id = ? returning id
                    """, UUID.class, ctx.tenant().value(), req.academicYearId(), req.studentId(), req.points(), req.reason().trim(), ctx.actor().personId(), house, campusId);
                audit.write(jdbc, ctx, "house.points_awarded", "house", house.toString(), "SUCCESS", null, Map.of("points", req.points()));
                return Map.of("id", id);
            } catch (DataIntegrityViolationException e) {
                String m = String.valueOf(e.getMostSpecificCause().getMessage());
                if (m.contains("retired")) {
                    throw new ApiException(HttpStatus.CONFLICT, "house_retired", "This house is retired.");
                }
                throw ApiException.badRequest("invalid_points", "The year must belong to this campus and the child to a house here.");
            } catch (org.springframework.dao.EmptyResultDataAccessException e) {
                throw ApiException.notFound();
            }
        });
    }

    /** The table for a year: every active house with its total, highest first; equal totals share a rank. */
    @GetMapping("/campuses/{campusId}/house-standings")
    public List<StandingView> standings(RequestContext ctx, @PathVariable UUID campusId, @RequestParam UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, campusId);
            return jdbc.query("""
                select h.id, h.name, h.colour, coalesce(sum(p.points), 0)::int as total,
                       rank() over (order by coalesce(sum(p.points), 0) desc)::int
                  from house h left join house_point p on p.tenant_id = h.tenant_id and p.house_id = h.id and p.academic_year_id = ?
                 where h.campus_id = ? and h.status = 'ACTIVE'
                 group by h.id, h.name, h.colour order by total desc, h.name
                """, (rs, i) -> new StandingView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5)), yearId, campusId);
        });
    }

    @GetMapping("/campuses/{campusId}/house-points")
    public List<PointView> recent(RequestContext ctx, @PathVariable UUID campusId, @RequestParam UUID yearId) {
        return tenantTx.run(ctx.tenant(), jdbc -> {
            read(jdbc, ctx, campusId);
            return jdbc.query("""
                select p.id, p.house_id, h.name, p.student_person_id, trim(coalesce(s.given_name, '') || ' ' || coalesce(s.family_name, '')),
                       p.points, p.reason, trim(coalesce(a.given_name, '') || ' ' || coalesce(a.family_name, '')), p.awarded_at
                  from house_point p join house h on h.tenant_id = p.tenant_id and h.id = p.house_id
                  left join person s on s.tenant_id = p.tenant_id and s.id = p.student_person_id
                  join person a on a.tenant_id = p.tenant_id and a.id = p.awarded_by
                 where h.campus_id = ? and p.academic_year_id = ? order by p.awarded_at desc limit 50
                """, (rs, i) -> new PointView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class),
                    rs.getString(5), rs.getInt(6), rs.getString(7), rs.getString(8), rs.getTimestamp(9).toInstant().atOffset(ZoneOffset.UTC)), campusId, yearId);
        });
    }

    private List<HouseView> houses(JdbcTemplate jdbc, String where, Object arg) {
        return jdbc.query("""
            select h.id, h.name, h.colour, h.status, (select count(*) from house_member m where m.tenant_id = h.tenant_id and m.house_id = h.id)::int
              from house h where %s order by h.status, h.name
            """.formatted(where), (rs, i) -> new HouseView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5)), arg);
    }

    private UUID houseCampus(JdbcTemplate jdbc, UUID id) {
        return jdbc.query("select campus_id from house where id = ?", (rs, i) -> rs.getObject(1, UUID.class), id)
            .stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private void read(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_READ, Resource.ordinary("house", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void manage(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_MANAGE, Resource.ordinary("house", null, access.campusPath(jdbc, ctx, campusId), null));
    }

    private void attend(JdbcTemplate jdbc, RequestContext ctx, UUID campusId) {
        authz.requireOrNotFound(jdbc, ctx, Permission.ACTIVITY_ATTENDANCE, Resource.ordinary("house", null, access.campusPath(jdbc, ctx, campusId), null));
    }
}
